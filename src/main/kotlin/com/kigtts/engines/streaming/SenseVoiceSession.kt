package com.kigtts.engines.streaming

import com.k2fsa.sherpa.onnx.*

internal interface OnlineSession : AutoCloseable {
    fun accept(samples: FloatArray)
    fun ready(): Boolean
    fun decode()
    fun text(): String
    fun endpoint(): Boolean
    fun reset()
    fun reopen(): Boolean = false
    fun finishInput()
}

internal interface UtteranceDecoder : AutoCloseable {
    fun recognize(samples: FloatArray): String
}

internal class SenseVoiceDecoder(model: BundledRecognitionModel) : UtteranceDecoder {
    private val recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = BundledRecognitionModel.SAMPLE_RATE, featureDim = 80, dither = 0f),
        modelConfig = OfflineModelConfig(
            senseVoice = OfflineSenseVoiceModelConfig(model = model.model.path,
                language = model.language, useInverseTextNormalization = true),
            tokens = model.tokens.path, numThreads = model.threads, provider = "cpu", modelType = "sense_voice"),
        decodingMethod = "greedy_search"))

    override fun recognize(samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, BundledRecognitionModel.SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally { stream.release() }
    }

    override fun close() = recognizer.release()
}

/**
 * SenseVoice takes a complete utterance. Re-evaluate a bounded prefix for live
 * previews, then finalize at a pause or EOF. Keep the model, never the stream.
 */
internal class SenseVoiceSession(
    private val decoder: UtteranceDecoder, private val streaming: Boolean,
) : OnlineSession {
    private val buffer = FloatArray(if (streaming) RATE * 12 + RATE / 2 else RATE * 31)
    private var size = 0
    private var speechEnd = 0
    private var decodedEnd = 0
    private var nextPreview = PREVIEW
    private var finalizing = false
    private var hypothesis = ""

    override fun accept(samples: FloatArray) {
        require(size + samples.size <= buffer.size)
        samples.copyInto(buffer, size)
        size += samples.size
        var energy = 0f
        for (sample in samples) energy += sample * sample
        if (energy > samples.size * 0.003f * 0.003f) speechEnd = size
        if (!streaming) return
        if (speechEnd == 0 && size > PRE_ROLL) {
            buffer.copyInto(buffer, 0, size - PRE_ROLL, size)
            size = PRE_ROLL
        }
        if (speechEnd > 0 && (size - speechEnd >= PAUSE || size >= RATE * 12)) finalizing = true
    }

    override fun ready(): Boolean = if (finalizing) size > decodedEnd && speechEnd > 0
        else streaming && speechEnd >= nextPreview

    override fun decode() {
        val start = System.nanoTime()
        hypothesis = decoder.recognize(buffer.copyOf(maxOf(size, RATE / 4)))
        decodedEnd = size
        // Back off on slower devices instead of queuing ever more preview work.
        val cost = ((System.nanoTime() - start) / 1_000_000L).coerceIn(0, 3000).toInt()
        nextPreview = size + maxOf(PREVIEW, cost * (RATE / 1000) * 3)
    }

    override fun text() = hypothesis
    override fun endpoint() = finalizing
    override fun finishInput() { finalizing = true }
    override fun reset() {
        buffer.fill(0f, 0, size)
        size = 0
        speechEnd = 0
        decodedEnd = 0
        nextPreview = PREVIEW
        finalizing = false
        hypothesis = ""
    }
    override fun reopen(): Boolean { reset(); return true }
    override fun close() = decoder.close()

    private companion object {
        const val RATE = BundledRecognitionModel.SAMPLE_RATE
        const val PRE_ROLL = RATE / 5
        const val PREVIEW = RATE * 8 / 10
        const val PAUSE = RATE * 6 / 10
    }
}
