package com.kigtts.engines.streaming

import com.kigtts.plugin.api.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MultilingualTest {
    private val root = Files.createTempDirectory("language-test").toFile()
    private val env = object : PluginEnvironment {
        override val storage = PluginStorage(File(root, "data"))
        override val assets = File(root, "assets")
        override suspend fun download(url: String, relativePath: String, sha256: String?): File = error("Unexpected download")
    }
    private fun store() = RecognitionPackStore(env.storage, BundledRecognitionModel.readFrom(env.assets),
        BundledRecognitionModel.multilingual(env.assets))

    @Before fun setup() {
        File("src/main/assets/i18n").copyRecursively(File(env.assets, "i18n"))
        File("src/main/assets/models/zh14m").copyRecursively(File(env.assets, "models/zh14m"))
        val model = File(env.assets, "models/sensevoice").apply { mkdirs() }
        listOf("model.int8.onnx", "tokens.txt").forEach { File(model, it).writeText("fixture") }
    }
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun pickerIsLocalizedPersistsAndDoesNotConfuseTheListFilterWithRecognition() = runBlocking<Unit> {
        val plugin = StreamingAsrPlugin()
        val context = PluginContext("", "", locale = "en")
        plugin.attach(env)
        val picker = "recognition-language"
        for (page in listOf("packs","settings")) {
            val input = plugin.page(page, context)!!.blocks.filterIsInstance<PageBlock.Group>()
                .flatMap { it.children }.filterIsInstance<PageBlock.Input>().single { it.actionId == picker }
            assertEquals("Recognition language", input.title)
            assertEquals("Mandarin", input.value)
            assertEquals(PluginOutcome.OpenPage(picker), plugin.execute(input.actionId, context))
        }
        val worker = store()
        val names = listOf("Auto-detect", "Mandarin", "Cantonese", "English", "Japanese", "Korean")
        val rows = plugin.page(picker, context)!!.management!!.items
        assertEquals(names, rows.map { it.title })
        for (row in rows) {
            assertEquals(PluginOutcome.RefreshUi, plugin.execute(row.selection!!.action, context))
            val selected = worker.selected()!!
            if (row.id == "zh") assertEquals(BundledRecognitionModel.ID, selected.id)
            else {
                assertEquals(BundledRecognitionModel.MULTILINGUAL, selected.id)
                assertEquals(row.id, selected.senseVoiceLanguage)
            }
        }
        plugin.execute("filter/en", context)
        assertTrue(plugin.execute("select-language/unknown", context) is PluginOutcome.Message)
        plugin.close()
        plugin.attach(env)
        for ((locale, name) in mapOf("zh-CN" to "韩语", "zh-TW" to "韓語", "en" to "Korean", "ja" to "韓国語", "ko" to "한국어")) {
            assertEquals(name, plugin.page(picker, context.copy(locale = locale))!!.management!!.items.single { it.selected }.title)
        }
        val imported = worker.import(fixture(root, "en", "Custom English"))
        assertEquals("ko", worker.selected()!!.senseVoiceLanguage)
        plugin.execute("use/${imported.id}", context)
        assertEquals(imported.id, worker.selected()!!.id)
        assertFalse(plugin.page(picker, context)!!.management!!.items.any { it.selected })
        plugin.close()
    }

    private class Probe : UtteranceDecoder {
        val sizes = mutableListOf<Int>()
        var closed = false
        override fun recognize(samples: FloatArray): String {
            sizes += samples.size
            return "audio-${samples.size}"
        }
        override fun close() { closed = true }
    }

    @Test fun languageChangeReplacesResidentDecoderAndBatchRunsOnce() = runBlocking<Unit> {
        val worker = store()
        val ui = store()
        val loaded = mutableListOf<Pair<String,Probe>>()
        val engine = IncrementalAsrEngine(worker) { pack, _, streaming ->
            val probe = Probe()
            loaded += pack.senseVoiceLanguage to probe
            SenseVoiceSession(probe, streaming)
        }
        ui.chooseLanguage("en")
        engine.control(AsrControl(AsrControlOp.PREPARE))
        val signal = PcmAudio(ByteArray(32000) { 12 })
        val pause = PcmAudio(ByteArray(32000))
        val events = engine.recognizeStream(flowOf(signal, pause, signal, pause), RecognitionConfig()).toList()
        assertEquals(2, events.filterIsInstance<RecognitionEvent.Final>().size)
        assertTrue(events[1] is RecognitionEvent.Partial)
        assertEquals(1, loaded.size)
        ui.chooseLanguage("ja")
        val tail = engine.recognizeStream(flowOf(signal), RecognitionConfig()).toList()
        assertTrue(loaded.first().second.closed)
        assertEquals(listOf("en","ja"), loaded.map { it.first })
        assertTrue(tail.last() is RecognitionEvent.Final)
        engine.recognize(signal, RecognitionConfig())
        assertEquals(1, loaded.last().second.sizes.size)
        engine.close()
        assertTrue(loaded.all { it.second.closed })
    }

    @Test fun silenceNeverDecodesAndContinuousSpeechIsBounded() {
        val probe = Probe()
        val session = SenseVoiceSession(probe, true)
        repeat(600) { session.accept(FloatArray(1600)); assertFalse(session.ready()) }
        session.finishInput()
        assertFalse(session.ready())
        session.reset()
        var ends = 0
        repeat(245) {
            session.accept(FloatArray(1600) { 0.04f })
            if (session.ready()) session.decode()
            if (session.endpoint()) { ends++; session.reset() }
        }
        assertEquals(2, ends)
        assertTrue(probe.sizes.all { it <= 12 * 16000 })
        session.finishInput()
        assertTrue(session.ready())
        session.decode()
        assertFalse(session.ready())
    }
}
