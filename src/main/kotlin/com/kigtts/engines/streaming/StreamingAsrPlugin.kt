package com.kigtts.engines.streaming

import com.kigtts.plugin.api.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class StreamingAsrPlugin : KigPlugin {
    override val descriptor = PluginDescriptor("engine.streaming-asr", "流式语音识别",
        "离线识别普通话、粤语、英语、日语和韩语，支持自动识别", version = "1.0.2")
    override val localization = PluginLocalization("zh-CN", listOf("zh-CN", "zh-TW", "en", "ko", "ja"))
    private var strings = PluginStrings(emptyMap())
    private lateinit var settings: RecognitionSettings
    private lateinit var engine: IncrementalAsrEngine
    override val asr: AsrEngine get() = engine

    override suspend fun attach(environment: PluginEnvironment) {
        strings = PluginStrings.fromAssets(environment.assets)
        settings = RecognitionSettings(environment.storage, environment.assets)
        engine = IncrementalAsrEngine(settings, copy = { key, args, fallback ->
            strings.text(key, environment.locale, args, fallback)
        })
    }

    override val contributions get() = contributions(PluginContext("", ""))
    override fun contributions(context: PluginContext) = PluginContributions(drawerEntries = listOf(
        DrawerEntry("settings", strings.text("settings.title", context.locale, fallback = "流式识别设置"),
            "settings", PluginIcon.SETTINGS, settingsPage = true)))

    override fun page(pageId: String, context: PluginContext): PluginPage? {
        fun copy(key: String, fallback: String) = strings.text(key, context.locale, fallback = fallback)
        val active = settings.current()
        val languages = BundledRecognitionModel.languages
        return when (pageId) {
            "settings" -> PluginPage(pageId, copy("settings.title", "流式识别设置"), listOf(
                PageBlock.Group(copy("settings.group", "识别设置"), listOf(
                    PageBlock.Input(copy("language.title", "识别语言"),
                        copy("language."+active.language, languages.getValue(active.language)), "recognition-language",
                        icon = PluginIcon.MIC, symbol = "language"),
                    PageBlock.Input(copy("settings.threads", "推理线程"), active.threads.toString(),
                        "threads", icon = PluginIcon.SETTINGS)))))
            "recognition-language" -> PluginPage(pageId, copy("language.title", "识别语言"), emptyList(),
                management = ManagementList(pageId, languages.map { (code, name) ->
                    val action = "select-language/$code"
                    ManagementItem(code, copy("language.$code", name), icon = PluginIcon.MIC,
                        selected = active.language == code, primaryAction = action, selection = ManagementSelection(action))
                }))
            else -> null
        }
    }

    override suspend fun close() { if (::engine.isInitialized) engine.close() }
    override suspend fun execute(actionId: String, context: PluginContext): PluginOutcome = withContext(Dispatchers.IO) {
        fun copy(key: String, fallback: String) = strings.text(key, context.locale, fallback = fallback)
        try {
            when {
                actionId == "settings" || actionId == "recognition-language" -> PluginOutcome.OpenPage(actionId)
                actionId.startsWith("select-language/") -> {
                    settings.chooseLanguage(actionId.substringAfter('/'))
                    PluginOutcome.RefreshUi
                }
                actionId == "threads" -> PluginOutcome.TextInput(copy("action.threads", "推理线程（1–4）"),
                    "threads-save", settings.current().threads.toString())
                actionId == "threads-save" -> {
                    val value = context.inputs["value"]?.trim()?.toIntOrNull()?.takeIf { it in 1..4 }
                        ?: return@withContext PluginOutcome.Message(copy("action.invalid_threads", "请输入 1 到 4 之间的整数"))
                    settings.setThreads(value)
                    PluginOutcome.RefreshUi
                }
                else -> PluginOutcome.OpenPage("settings")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RecognitionInProgress) {
            PluginOutcome.Message(copy("action.stop_first", "请先停止识别，再修改设置"))
        } catch (_: Exception) {
            PluginOutcome.Message(copy("action.failed", "无法保存识别设置"))
        }
    }
}
