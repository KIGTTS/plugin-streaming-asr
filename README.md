# 流式语音识别

KIGTTS的流式语音识别独立仓库。本仓库采用 **MIT**，完整文本见[LICENSE](LICENSE)，来源与第三方许可见[NOTICE.md](NOTICE.md)。SDK的许可不会覆盖插件的许可。

1.0.2 统一使用内置 SenseVoiceSmall，安装后即可离线使用。停止聆听后，在「流式识别设置 → 识别语言」选择自动识别、普通话、粤语、英语、日语或韩语。说话时定期刷新字幕，停顿或松手后确认整句。

从旧版升级时，已选语言和推理线程数会保留。原来使用轻量中文模型的会继续识别普通话。原来使用自定义识别包的会切换到自动识别，保留旧文件。插件不再下载、导入或管理识别包。

## 构建

需要JDK17、Android SDK36、PowerShell7。克隆时获取已固定版本的SDK及共享组件，不需要克隆主程序。

```powershell
git clone --recurse-submodules https://github.com/KIGTTS/plugin-streaming-asr.git
cd plugin-streaming-asr
./gradlew.bat testDebugUnitTest assembleDebug
./Prepare-MultilingualModel.ps1
./Package.ps1 -SigningKey /path/to/publisher-private.der -AndroidSdk /path/to/android-sdk
```

签名打包会自动执行模型准备脚本，首次从固定的上游版本下载并验证 SHA-256。离线构建时可以先运行 `./Prepare-MultilingualModel.ps1 -SourceDirectory /path/to/sensevoice`，提供原始的 `model.int8.onnx` 和 `tokens.txt`。模型与许可随插件一起安装。

Linux/macOS 使用 `./gradlew`。编译产物在 `build/outputs/aar`，签名插件包在 `build/plugin-packages`。正式更新沿用发布者签名、插件 ID 和数据目录，已发布版本不可覆盖。

[SDK与接口](https://github.com/KIGTTS/plugin-sdk) · [官方源](https://modelscope.cn/datasets/LHTSTUDIO/KIGTTS-Official-Plugins)
