package com.kigtts.engines.streaming

import com.kigtts.plugin.api.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

internal fun createModelFixture(assets: File) {
    val directory = File(assets, "models/sensevoice").apply { mkdirs() }
    for (name in listOf("model.int8.onnx", "tokens.txt")) File(directory, name).writeText("fixture")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StreamingAsrPluginTest {
    private val root = Files.createTempDirectory("streaming-plugin-test").toFile()
    private val env = object : PluginEnvironment {
        override val storage = PluginStorage(File(root, "data"))
        override val assets = File(root, "assets")
        override suspend fun download(url: String, relativePath: String, sha256: String?): File = error("Unexpected download")
    }
    private val config get() = File(env.storage.configuration, "recognition-packs.json")
    private val context = PluginContext("", "")
    private fun worker() = RecognitionSettings(env.storage, env.assets)

    @Before fun setup() { createModelFixture(env.assets) }
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun descriptorAndPermissionsMatch() {
        val spec = JSONObject(File("plugin-spec.json").readText())
        val plugin = StreamingAsrPlugin()
        assertEquals(spec.getString("id"), plugin.descriptor.id)
        assertEquals(spec.getString("version"), plugin.descriptor.version)
        val caps = spec.getJSONArray("capabilities")
        assertEquals(setOf("asr-incremental", "asr-batch", "ui"), (0 until caps.length()).map { caps.getString(it) }.toSet())
        assertEquals(listOf("sensevoice"), File("src/main/assets/models").listFiles()!!.filter { it.isDirectory }.map { it.name })
    }

    @Test fun upgradesFromBothLightweightFormatsUseMandarinOnTheOnlyBuiltInModel() {
        for (data in listOf("""{"selected":"bundled-zh14m"}""", """{"selected":"bundled-zh14m","language":"zh"}""")) {
            config.writeText(data)
            val model = worker().current()
            assertEquals("zh", model.language)
            assertEquals(File(env.assets, "models/sensevoice/model.int8.onnx"), model.model)
        }
    }

    @Test fun importedPackIsNeverLoadedOrDeletedAndCannotHijackLanguage() {
        val file = File(env.storage.models,"old.onnx").apply { writeText("old") }
        config.writeText("""{"selected":"old-pack","language":"ja","threads":3,"filter":"en"}""")
        assertEquals("auto", worker().current().language)
        worker().chooseLanguage("zh")
        assertEquals(3, worker().current().threads)
        assertEquals("zh", worker().current().language)
        assertEquals("old", file.readText())
    }

    @Test fun legacyLanguageSelectionIsPreservedWhenChangingThreads() {
        config.writeText("""{"selected":"bundled-sensevoice","language":"yue","threads":4}""")
        val settings = worker()
        assertEquals(4, settings.current().threads)
        settings.setThreads(1)
        assertEquals("yue", worker().current().language)
        assertEquals(1, worker().current().threads)
        assertThrows(IllegalArgumentException::class.java) { settings.setThreads(5) }
    }

    @Test fun corruptPreferencesAndUnknownLanguageFallBackToAutomatic() {
        for (data in listOf("bad json", """{"language":"bogus"}""", "{}")) {
            config.writeText(data)
            assertEquals("auto", worker().current().language)
        }
    }

    @Test fun noPackManagementAndNoNetwork() = runBlocking<Unit> {
        val plugin = StreamingAsrPlugin()
        plugin.attach(env)
        assertEquals(EngineAvailability.READY, plugin.asr.info.availability)
        for (page in listOf("packs","catalog","pack/bundled-zh14m")) assertNull(plugin.page(page,context))
        val settings = plugin.page("settings",context)!!
        assertNull(settings.management)
        assertEquals(listOf("recognition-language","threads"), settings.blocks.filterIsInstance<PageBlock.Group>()
            .flatMap { it.children }.filterIsInstance<PageBlock.Input>().map { it.actionId })
        for (action in listOf("import","download","catalog-download/zh14m","use/bundled-zh14m","delete-confirm/old"))
            assertEquals(PluginOutcome.OpenPage("settings"), plugin.execute(action,context))
        assertEquals("auto", worker().current().language)
        assertTrue(plugin.execute("threads-save",context.copy(inputs=mapOf("value" to "7"))) is PluginOutcome.Message)
        assertEquals(PluginOutcome.RefreshUi,plugin.execute("threads-save",context.copy(inputs=mapOf("value" to "4"))))
        assertEquals(4,worker().current().threads)
        plugin.close()
    }

    @Test fun missingModelDoesNotFallBackToUserFiles() = runBlocking<Unit> {
        val settings = worker()
        settings.current().tokens.delete()
        createModelFixture(env.storage.models)
        val engine = IncrementalAsrEngine(settings)
        assertEquals(EngineAvailability.NEEDS_RESOURCES, engine.info.availability)
        try { engine.control(AsrControl(AsrControlOp.PREPARE)); fail("Missing assets") }
        catch (e: EngineException) { assertEquals(EngineError.NOT_CONFIGURED, e.code) }
    }

    @Test fun changesAreRejectedWhileListening() {
        val settings = worker()
        assertTrue(settings.session.tryLock())
        try { assertThrows(RecognitionInProgress::class.java) { settings.chooseLanguage("zh") } }
        finally { settings.session.unlock() }
        assertEquals("auto", settings.current().language)
    }
}
