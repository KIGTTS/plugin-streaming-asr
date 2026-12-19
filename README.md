# 流式语音识别

KIGTTS的流式语音识别独立仓库。本仓库采用 **MIT**，完整文本见[LICENSE](LICENSE)，来源与第三方许可见[NOTICE.md](NOTICE.md)。SDK的许可不会覆盖插件的许可。

1.0.1 内置普通话、粤语、英语、日语和韩语识别，也可以让它自动判断语言。安装后可离线使用，升级时保留已选的自定义识别包。

停止聆听，在「语音识别 → 流式语音识别 → 识别语言」切换。普通话默认使用轻量 Zipformer，边说边出字。自动识别和其他四种语言由 SenseVoiceSmall 定期刷新字幕，停顿或松手后确认整句。选择自定义识别包后，支持的语言由该包决定。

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
