package com.kigtts.engines.streaming

import com.kigtts.plugin.api.*
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.nio.file.AtomicMoveNotSupportedException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class RecognitionPackStore(val storage: PluginStorage, private val bundled: RecognitionPack? = null,
    private val multilingual: RecognitionPack? = null) {
    val session = Mutex()
    private val settingsFile = storage.file("config/recognition-packs.json").also { storage.configuration }
    private fun readSettings() = runCatching { JSONObject(settingsFile.readText()) }.getOrDefault(JSONObject())
    private var settings = readSettings()
    val threads get() = readSettings().optInt("threads", 2).coerceIn(1, 4)
    var filter: String
        get() = settings.optString("filter", "all")
        set(value) { change { settings.put("filter", value); save() } }
    private fun imports(): List<RecognitionPack> = storage.models.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("[a-f0-9-]{36}")) }
        .mapNotNull { runCatching { RecognitionPack.read(it) }.getOrNull() }
        .sortedWith(compareByDescending<RecognitionPack> { it.pinned }.thenBy { it.order }.thenBy { it.id })
    fun list(): List<RecognitionPack> = imports() + listOfNotNull(bundled, multilingual)
    fun isBundled(id: String): Boolean = bundled?.id == id || multilingual?.id == id
    val hasBundledModel: Boolean get() = bundled != null
    val hasLanguagePicker get() = multilingual != null
    // The settings page and the recording worker can be separate plugin instances.
    fun selected(): RecognitionPack? {
        val current = readSettings()
        val packs = list()
        val pack = packs.firstOrNull { it.id == current.optString("selected") } ?: packs.firstOrNull()
        if (pack == null || pack.id != multilingual?.id) return pack
        val language = current.optString("language").takeIf { it in BundledRecognitionModel.languages } ?: "auto"
        return pack.copy(senseVoiceLanguage = language)
    }
    fun chooseLanguage(code: String) = change {
        require(code in BundledRecognitionModel.languages)
        val pack = if (code == "zh" && bundled != null) bundled else requireNotNull(multilingual)
        settings.put("selected", pack.id).put("language", code).put("filter", "all")
        save()
    }
    fun choose(id: String) = change {
        require(list().any { it.id == id })
        if (id == multilingual?.id && settings.optString("language") == "zh") settings.put("language", "auto")
        settings.put("selected", id)
        save()
    }
    fun setThreads(value: Int) = change { require(value in 1..4); settings.put("threads", value); save() }
    fun edit(id: String, transform: (RecognitionPack) -> RecognitionPack) = change {
        val pack = imported(id); val changed = transform(pack)
        val original = File(pack.directory, "asr-pack.json").readText()
        try { atomicText(File(pack.directory, "asr-pack.json"), changed.json().toString()); RecognitionPack.read(pack.directory) }
        catch (error: Exception) { atomicText(File(pack.directory, "asr-pack.json"), original); throw error }
    }
    fun reorder(proposed: List<String>) = change {
        val all = imports(); val visible = all.filter { filter == "all" || filter in it.languages }
        val editableOrder = proposed.filterNot(::isBundled)
        ItemOrder.validate(editableOrder, visible.map { it.id })
        val pins = editableOrder.map { id -> visible.first { it.id == id }.pinned }
        require(pins.zipWithNext().none { !it.first && it.second })
        val combined = all.map { it.id }.toMutableList(); val slots = combined.indices.filter { combined[it] in editableOrder }
        slots.forEachIndexed { index, slot -> combined[slot] = editableOrder[index] }
        combined.forEachIndexed { index, id -> val pack = all.first { it.id == id }; atomicText(File(pack.directory, "asr-pack.json"), pack.copy(order = index.toLong()).json().toString()) }
    }
    fun import(source: File, replacing: String? = null): RecognitionPack {
        require(replacing == null || !isBundled(replacing)) { "内置模型随插件更新" }
        val stage = File(storage.temporary, "asr-import-${UUID.randomUUID()}").apply { mkdirs() }
        val backup = File(storage.temporary, "asr-previous-${UUID.randomUUID()}")
        try {
            PackArchive.extract(source, stage)
            val detected = OfficialPackDiscovery.describe(stage)
            val normalized = detected.copy(directory = stage, files = detected.files.mapValues { detected.file(it.key).relativeTo(stage).invariantSeparatorsPath })
            if (detected.directory != stage) File(detected.directory, "asr-pack.json").delete()
            atomicText(File(stage, "asr-pack.json"), normalized.json().toString()); RecognitionPack.read(stage)
            return change {
                val old = replacing?.let(::imported)
                val id = old?.id ?: UUID.randomUUID().toString()
                val candidate = normalized.copy(name = old?.name ?: normalized.name, remark = old?.remark ?: normalized.remark,
                    pinned = old?.pinned ?: normalized.pinned, order = old?.order ?: (imports().maxOfOrNull { it.order }?.plus(1) ?: 0))
                atomicText(File(stage, "asr-pack.json"), candidate.json().toString()); RecognitionPack.read(stage)
                val target = File(storage.models, id)
                if (old != null) require(target.renameTo(backup)) { "无法备份旧识别包" }
                if (!stage.renameTo(target)) { if (old != null) require(backup.renameTo(target)) { "旧包恢复失败，备份保留在 tmp" }; error("识别包安装失败") }
                if (settings.optString("selected").isBlank()) { settings.put("selected", id); save() }
                backup.deleteRecursively(); RecognitionPack.read(target)
            }
        } finally { stage.deleteRecursively() }
    }
    fun delete(id: String) = change {
        val target = imported(id).directory
        val retired = File(storage.temporary, "asr-delete-${UUID.randomUUID()}")
        require(target.renameTo(retired))
        if (settings.optString("selected") == id) { settings.remove("selected"); save() }
        retired.deleteRecursively()
    }
    fun export(id: String): File = change {
        val pack = imported(id)
        val output = File(storage.temporary, "asr-export-${UUID.randomUUID()}.kigasr")
        try {
            ZipOutputStream(output.outputStream()).use { zip ->
                pack.directory.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.relativeTo(pack.directory).invariantSeparatorsPath)); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                }
            }; output
        } catch (error: Exception) { output.delete(); throw error }
    }
    private fun imported(id: String): RecognitionPack {
        require(!isBundled(id)) { "内置模型随插件更新" }
        return imports().first { it.id == id }
    }
    private fun save() = atomicText(settingsFile, settings.toString())
    private inline fun <T> change(block: () -> T): T {
        if (!session.tryLock()) throw RecognitionInProgress()
        return try { settings = readSettings(); block() } finally { session.unlock() }
    }
}

internal class RecognitionInProgress : IllegalStateException("Recognition in progress")

internal fun atomicText(file: File, text: String) {
    val temporary = File(file.parentFile, ".${file.name}.tmp"); temporary.writeText(text, Charsets.UTF_8)
    try { Files.move(temporary.toPath(), file.toPath(), REPLACE_EXISTING, ATOMIC_MOVE) }
    catch (_: AtomicMoveNotSupportedException) { Files.move(temporary.toPath(), file.toPath(), REPLACE_EXISTING) }
    finally { temporary.delete() }
}
