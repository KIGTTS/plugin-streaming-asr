package com.kigtts.engines.streaming

import com.kigtts.plugin.api.PluginStorage
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal data class BundledRecognitionModel(val model: File, val tokens: File, val language: String, val threads: Int) {
    companion object {
        const val SAMPLE_RATE = 16_000
        val languages = linkedMapOf("auto" to "自动识别", "zh" to "普通话", "yue" to "粤语",
            "en" to "英语", "ja" to "日语", "ko" to "韩语")
    }
}

internal class RecognitionInProgress : IllegalStateException("Recognition in progress")

/** Settings UI and worker may live in separate plugin instances. Never load user model paths. */
internal class RecognitionSettings(storage: PluginStorage, assets: File) {
    val session = Mutex()
    private val config = File(storage.configuration, "recognition-packs.json")
    private val model = File(assets, "models/sensevoice/model.int8.onnx")
    private val tokens = File(assets, "models/sensevoice/tokens.txt")
    val available get() = model.isFile && model.length() > 0 && tokens.isFile && tokens.length() > 0
    private fun read() = runCatching { JSONObject(config.readText()) }.getOrDefault(JSONObject())
    fun current(): BundledRecognitionModel {
        val prefs = read()
        val language = when (prefs.optString("selected")) {
            "bundled-zh14m" -> "zh"
            "", "bundled-sensevoice" -> prefs.optString("language").takeIf { it in BundledRecognitionModel.languages } ?: "auto"
            else -> "auto" // A prior imported pack could have a stale, unrelated language.
        }
        return BundledRecognitionModel(model, tokens, language, prefs.optInt("threads", 2).coerceIn(1, 4))
    }

    fun chooseLanguage(code: String) {
        require(code in BundledRecognitionModel.languages)
        update { it.copy(language = code) }
    }

    fun setThreads(threads: Int) {
        require(threads in 1..4)
        update { it.copy(threads = threads) }
    }

    private fun update(transform: (BundledRecognitionModel) -> BundledRecognitionModel) {
        if (!session.tryLock()) throw RecognitionInProgress()
        try {
            val value = transform(current())
            val text = JSONObject().put("language", value.language).put("threads", value.threads).toString()
            val temp = File.createTempFile("asr-", ".tmp", config.parentFile)
            try {
                temp.writeText(text)
                try { Files.move(temp.toPath(), config.toPath(), REPLACE_EXISTING, ATOMIC_MOVE) }
                catch (_: AtomicMoveNotSupportedException) { Files.move(temp.toPath(), config.toPath(), REPLACE_EXISTING) }
            } finally { temp.delete() }
        } finally { session.unlock() }
    }
}
