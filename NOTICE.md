# 流式语音识别插件

插件代码采用 MIT 许可。内置模型随插件分发，主 APK 不包含模型。

- 中文 Zipformer 14M INT8 采用 Apache-2.0 许可，来源见 [模型说明](src/main/assets/models/zh14m/NOTICE.md)。
- SenseVoiceSmall 由 Alibaba Group 的 FunAudioLLM 团队提供。1.0.1 起内置 [sherpa-onnx 转换版](src/main/assets/models/sensevoice/NOTICE.md)，采用 [FunASR 模型许可](licenses/FunASR-MODEL_LICENSE.txt)。多语言识别使用 OfflineRecognizer，在有语音时定期重新识别当前短句，在停顿、句长上限和输入结束时确认结果。

- sherpa-onnx 1.12.38 的 OnlineRecognizer / OnlineStream Kotlin API，Apache-2.0。构建使用本仓库 libs 保存的固定 AAR 文件，独立打入本插件包，主程序没有运行库依赖。源：https://github.com/k2-fsa/sherpa-onnx/tree/v1.12.38/sherpa-onnx/kotlin-api 。在线模型列表：https://k2-fsa.github.io/sherpa/onnx/pretrained_models/online-transducer/index.html 。
- ONNX Runtime Android 1.24.3，MIT，Maven `com.microsoft.onnxruntime:onnxruntime-android`。
- Apache Commons Compress 1.28.0 / IO 2.20.0 / Codec 1.19.0 / Lang 3.18.0，Apache-2.0，仅用于插件内导入官方压缩包；对应许可证与 NOTICE 在 licenses/。
- 用户导入的可选模型许可证由发布者决定。导入与导出保留包内 LICENSE/NOTICE/原始说明；用户文件在本插件数据目录中。

在线模型每次输入后解码全部可用块，从模型当前假设产生 Partial，端点 Final 后重置。Paraformer 句尾追加 0.8 秒右上下文，其他在线模型 EOF 追加 0.3 秒静音。导入包的语言标记只用于管理和筛选。
