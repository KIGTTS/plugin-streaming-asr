package com.kigtts.engines.streaming

import com.kigtts.plugin.api.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock

/** Decode every available online chunk. Partial text always comes from the decoder's current hypothesis. */
internal class IncrementalAsrEngine(private val packs: RecognitionPackStore,
    private val copy: (String, Map<String, String>, String) -> String = { _, _, fallback -> fallback },
    private val create: (RecognitionPack, Int, Boolean) -> OnlineSession = { pack, threads, streaming ->
        if (pack.architecture == OnlineArchitecture.SENSEVOICE)
            SenseVoiceSession(SenseVoiceDecoder(pack, threads), streaming)
        else SherpaOnlineSession(pack, threads, streaming)
    },
) : ControlledAsrEngine {
    private var managed = false
    private var cached: OnlineSession? = null
    private var resourceKey: String? = null
    override suspend fun control(command: AsrControl): Boolean = withContext(Dispatchers.IO) {
        packs.session.withLock {
            when (command.op) {
                AsrControlOp.PREPARE -> { managed = true; initialize(selected(), true) }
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
    override val info get() = packs.selected().let { pack ->
        AsrInfo(inputFormat = AudioFormat(pack?.sampleRate ?: 16_000),
            streaming = StreamingKind.INCREMENTAL, availability = if (pack != null) EngineAvailability.READY else EngineAvailability.NEEDS_RESOURCES)
    }
    override fun recognizeStream(audio: Flow<PcmAudio>, config: RecognitionConfig): Flow<RecognitionEvent> = flow {
        packs.session.withLock {
            val pack = selected()
            val decoder = initialize(pack, true)
            try {
                emit(RecognitionEvent.Started); var previous = ""; var received = false; var utteranceSamples = 0L
                suspend fun drain() { while (decoder.ready()) { currentCoroutineContext().ensureActive(); decoder.decode() } }
                val input = if (pack.architecture == OnlineArchitecture.SENSEVOICE) audio.buffer(48) else audio
                input.collect { chunk ->
                    validate(chunk, pack); currentCoroutineContext().ensureActive()
                    val sampleCount = chunk.bytes.size / 2
                    for (offset in 0 until sampleCount step (pack.sampleRate / 10)) {
                        received = true
                        val count = minOf(pack.sampleRate / 10, sampleCount - offset)
                        decoder.accept(samples(chunk, offset, count)); drain(); utteranceSamples += count
                        val forced = pack.architecture != OnlineArchitecture.SENSEVOICE &&
                            utteranceSamples >= pack.sampleRate * MAX_UTTERANCE_SECONDS.toLong()
                        if (decoder.endpoint() || forced) {
                            if (pack.architecture == OnlineArchitecture.PARAFORMER || forced) {
                                decoder.accept(FloatArray(pack.sampleRate * (if (pack.architecture == OnlineArchitecture.PARAFORMER) 8 else 3) / 10)); drain()
                            }
                            val text = decoder.text()
                            if (text.isNotBlank()) emit(RecognitionEvent.Final(RecognitionResult(text)))
                            else if (previous.isNotEmpty()) emit(RecognitionEvent.Partial(""))
                            decoder.reset(); previous = ""; received = false; utteranceSamples = 0
                        } else {
                            val text = decoder.text()
                            if (text != previous) { emit(RecognitionEvent.Partial(text)); previous = text }
                        }
                    }
                }
                if (received) {
                    if (pack.architecture != OnlineArchitecture.SENSEVOICE)
                        decoder.accept(FloatArray(pack.sampleRate * (if (pack.architecture == OnlineArchitecture.PARAFORMER) 8 else 3) / 10))
                    decoder.finishInput(); drain()
                    val text = decoder.text(); if (text.isNotBlank()) emit(RecognitionEvent.Final(RecognitionResult(text)))
                    else if (previous.isNotEmpty()) emit(RecognitionEvent.Partial(""))
                }
            } finally { finish(decoder) }
        }
    }.flowOn(Dispatchers.IO)
    override suspend fun recognize(audio: PcmAudio, config: RecognitionConfig): RecognitionResult = withContext(Dispatchers.IO) {
        packs.session.withLock {
            val pack = selected(); validate(audio, pack)
            val maxSeconds = info.maxBatchSeconds
            require(audio.bytes.size <= pack.sampleRate * 2 * maxSeconds) {
                copy("engine.duration", mapOf("seconds" to maxSeconds.toString()), "录音最多 $maxSeconds 秒")
            }
            if (audio.bytes.isEmpty()) return@withLock RecognitionResult("")
            val decoder = initialize(pack, false)
            try {
                val sampleCount = audio.bytes.size / 2
                for (offset in 0 until sampleCount step (pack.sampleRate / 10)) {
                    currentCoroutineContext().ensureActive(); decoder.accept(samples(audio, offset, minOf(pack.sampleRate / 10, sampleCount - offset)))
                    while (decoder.ready()) { currentCoroutineContext().ensureActive(); decoder.decode() }
                }
                decoder.accept(FloatArray(pack.sampleRate * (if (pack.architecture == OnlineArchitecture.PARAFORMER) 8 else 3) / 10))
                decoder.finishInput()
                while (decoder.ready()) { currentCoroutineContext().ensureActive(); decoder.decode() }
                RecognitionResult(decoder.text())
            } finally { finish(decoder) }
        }
    }
    private fun selected() = packs.selected() ?: throw EngineException(EngineError.NOT_CONFIGURED, copy("engine.no_pack", emptyMap(), "请先选用一个流式识别包"))
    private fun initialize(pack: RecognitionPack, endpoints: Boolean): OnlineSession = try {
        val threads = packs.threads
        if (!managed) create(pack, threads, endpoints) else {
            val key = "${pack.directory.path}:${pack.directory.lastModified()}:${pack.files.entries.sortedBy { it.key }.map { pack.file(it.key).lastModified() }}:${pack.senseVoiceLanguage}:$threads:$endpoints"
            if (resourceKey != key) { release(); cached = create(pack, threads, endpoints); resourceKey = key }
            requireNotNull(cached)
        }
    }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { throw EngineException(EngineError.INITIALIZATION, copy("engine.initialization", emptyMap(), "无法加载流式识别模型"), error) }
        catch (error: LinkageError) { throw EngineException(EngineError.INITIALIZATION, copy("engine.library", emptyMap(), "无法加载流式识别运行库"), error) }
    private fun validate(audio: PcmAudio, pack: RecognitionPack) {
        if (audio.sampleRate != pack.sampleRate || audio.channels != 1) {
            val rate = pack.sampleRate
            throw EngineException(EngineError.UNSUPPORTED_FORMAT,
                copy("engine.format", mapOf("rate" to rate.toString()), "需要 $rate Hz 单声道 PCM16"))
        }
    }
    private fun samples(audio: PcmAudio, offset: Int, count: Int) = FloatArray(count) { index ->
        val position = (offset + index) * 2
        (((audio.bytes[position].toInt() and 255) or (audio.bytes[position + 1].toInt() shl 8)).toShort().toFloat()) / 32768f
    }
    companion object { internal const val MAX_UTTERANCE_SECONDS = 30 }
}
