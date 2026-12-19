# 流式语音识别插件

插件代码采用 MIT 许可。模型与运行库随插件分发，主 APK 不包含模型。

- SenseVoiceSmall 由 Alibaba Group 的 FunAudioLLM 团队提供。内置 [sherpa-onnx 转换版](src/main/assets/models/sensevoice/NOTICE.md)，采用 [FunASR 模型许可](licenses/FunASR-MODEL_LICENSE.txt)。
- [sherpa-onnx 1.12.38](https://github.com/k2-fsa/sherpa-onnx/tree/v1.12.38/sherpa-onnx/kotlin-api) 的 OfflineRecognizer / OfflineStream Kotlin API，Apache-2.0。构建使用本仓库 libs 保存的固定 AAR 文件。
- ONNX Runtime Android 1.24.3，MIT，Maven `com.microsoft.onnxruntime:onnxruntime-android`。

旧版导入器使用的 Apache Commons Compress、IO、Codec、Lang 许可和 NOTICE 保留在 licenses/。1.0.2 已移除这些依赖以及轻量中文模型，旧版授权记录见 [1.0.1](https://github.com/KIGTTS/plugin-streaming-asr/blob/v1.0.1/NOTICE.md)。
