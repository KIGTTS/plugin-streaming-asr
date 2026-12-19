package com.kigtts.engines.streaming

import com.kigtts.plugin.api.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock

/** Stream short previews and commit once at a pause or end of input. */
internal class IncrementalAsrEngine(private val settings: RecognitionSettings,
    private val copy: (String, Map<String, String>, String) -> String = { _, _, fallback -> fallback },
    private val create: (BundledRecognitionModel, Boolean) -> OnlineSession = { model, streaming ->
        SenseVoiceSession(SenseVoiceDecoder(model), streaming)
    },
) : ControlledAsrEngine {
    private var managed = false
    private var cached: OnlineSession? = null
    private var resourceKey: Pair<BundledRecognitionModel, Boolean>? = null
    override suspend fun control(command: AsrControl): Boolean = withContext(Dispatchers.IO) {
        settings.session.withLock {
            when (command.op) {
                AsrControlOp.PREPARE -> { managed = true; initialize(true) }
                AsrControlOp.RELEASE -> { managed = false; release() }
                AsrControlOp.SET_RESIDENT -> Unit
            }
            true
        }
    }
    override suspend fun close() { control(AsrControl(AsrControlOp.RELEASE)) }
    private fun release() { cached?.close(); cached = null; resourceKey = null }
    private fun finish(decoder: OnlineSession) {
        if (!managed) decoder.close()
        else if (!decoder.reopen()) release()
    }
    override val info get() = AsrInfo(inputFormat = AudioFormat(RATE), streaming = StreamingKind.INCREMENTAL,
        availability = if (settings.available) EngineAvailability.READY else EngineAvailability.NEEDS_RESOURCES)
    override fun recognizeStream(audio: Flow<PcmAudio>, config: RecognitionConfig): Flow<RecognitionEvent> = flow {
        settings.session.withLock {
            val decoder = initialize(true)
            try {
                emit(RecognitionEvent.Started); var previous = ""; var received = false
                suspend fun drain() { while (decoder.ready()) { currentCoroutineContext().ensureActive(); decoder.decode() } }
                val input = audio.buffer(48)
                input.collect { chunk ->
                    validate(chunk); currentCoroutineContext().ensureActive()
                    val sampleCount = chunk.bytes.size / 2
                    for (offset in 0 until sampleCount step (RATE / 10)) {
                        received = true
                        val count = minOf(RATE / 10, sampleCount - offset)
                        decoder.accept(samples(chunk, offset, count)); drain()
                        if (decoder.endpoint()) {
                            val text = decoder.text()
                            if (text.isNotBlank()) emit(RecognitionEvent.Final(RecognitionResult(text)))
                            else if (previous.isNotEmpty()) emit(RecognitionEvent.Partial(""))
                            decoder.reset(); previous = ""; received = false
                        } else {
                            val text = decoder.text()
                            if (text != previous) { emit(RecognitionEvent.Partial(text)); previous = text }
                        }
                    }
                }
                if (received) {
                    decoder.finishInput(); drain()
                    val text = decoder.text(); if (text.isNotBlank()) emit(RecognitionEvent.Final(RecognitionResult(text)))
                    else if (previous.isNotEmpty()) emit(RecognitionEvent.Partial(""))
                }
            } finally { finish(decoder) }
        }
    }.flowOn(Dispatchers.IO)
    override suspend fun recognize(audio: PcmAudio, config: RecognitionConfig): RecognitionResult = withContext(Dispatchers.IO) {
        settings.session.withLock {
            validate(audio)
            val maxSeconds = info.maxBatchSeconds
            require(audio.bytes.size <= RATE * 2 * maxSeconds) {
                copy("engine.duration", mapOf("seconds" to maxSeconds.toString()), "录音最多 $maxSeconds 秒")
            }
            if (audio.bytes.isEmpty()) return@withLock RecognitionResult("")
            val decoder = initialize(false)
            try {
                val sampleCount = audio.bytes.size / 2
                for (offset in 0 until sampleCount step (RATE / 10)) {
                    currentCoroutineContext().ensureActive(); decoder.accept(samples(audio, offset, minOf(RATE / 10, sampleCount - offset)))
                    while (decoder.ready()) { currentCoroutineContext().ensureActive(); decoder.decode() }
                }
                decoder.finishInput()
                while (decoder.ready()) { currentCoroutineContext().ensureActive(); decoder.decode() }
                RecognitionResult(decoder.text())
            } finally { finish(decoder) }
        }
    }
    private fun initialize(streaming: Boolean): OnlineSession {
        if (!settings.available) throw EngineException(EngineError.NOT_CONFIGURED,
            copy("engine.missing", emptyMap(), "内置识别模型不完整，请重新安装插件"))
        val model = settings.current()
        try {
            if (!managed) return create(model, streaming)
            val key = model to streaming
            if (resourceKey != key) {
                release()
                cached = create(model, streaming)
                resourceKey = key
            }
            return requireNotNull(cached)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { throw EngineException(EngineError.INITIALIZATION, copy("engine.initialization", emptyMap(), "无法加载流式识别模型"), error) }
        catch (error: LinkageError) { throw EngineException(EngineError.INITIALIZATION, copy("engine.library", emptyMap(), "无法加载流式识别运行库"), error) }
    }
    private fun validate(audio: PcmAudio) {
        if (audio.sampleRate != RATE || audio.channels != 1) {
            throw EngineException(EngineError.UNSUPPORTED_FORMAT,
                copy("engine.format", mapOf("rate" to RATE.toString()), "需要 $RATE Hz 单声道 PCM16"))
        }
    }
    private fun samples(audio: PcmAudio, offset: Int, count: Int) = FloatArray(count) { index ->
        val position = (offset + index) * 2
        (((audio.bytes[position].toInt() and 255) or (audio.bytes[position + 1].toInt() shl 8)).toShort().toFloat()) / 32768f
    }
    private companion object { const val RATE = BundledRecognitionModel.SAMPLE_RATE }
}
