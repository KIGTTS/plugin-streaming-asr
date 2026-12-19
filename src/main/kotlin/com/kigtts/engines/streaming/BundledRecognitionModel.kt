package com.kigtts.engines.streaming

import java.io.File

/** Installed and verified by the plugin host. The recognizer reads the ONNX files in place. */
internal object BundledRecognitionModel {
    const val ID = "bundled-zh14m"
    const val MULTILINGUAL = "bundled-sensevoice"
    val languages = linkedMapOf("auto" to "自动识别", "zh" to "普通话", "yue" to "粤语",
        "en" to "英语", "ja" to "日语", "ko" to "韩语")

    fun multilingual(assets: File): RecognitionPack? {
        val directory = File(assets, "models/sensevoice")
        val files = mapOf("model" to "model.int8.onnx", "tokens" to "tokens.txt")
        if (!files.values.all { safePackFile(directory, it).let { file -> file.isFile && file.length() > 0 } }) return null
        return RecognitionPack(MULTILINGUAL, directory, "SenseVoice", languages.keys.filterNot { it == "auto" },
            OnlineArchitecture.SENSEVOICE, files)
    }

    fun readFrom(assets: File): RecognitionPack? {
        val directory = File(assets, "models/zh14m")
        if (!directory.exists()) return null
        return RecognitionPack.read(directory).copy(id = ID)
    }
}
