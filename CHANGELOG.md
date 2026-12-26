# Changelog

## 0.0.1（首个正式发布版本）

### 发布
- 首个正式发布：GitHub 仓库 <https://github.com/Evilgodxu/Qiny>，发布标签 `v0.0.1`，Release 附件包含 `qiny-core` / `qiny-codec` / `qiny-player` 的 JAR/AAR、sources jar、按 Maven 目录结构打包的 `qiny-maven-0.0.1.zip` 与示例 APK `qiny-sample-0.0.1-debug.apk`。
- 许可证：以 **MIT License** 发布（版权人自有代码，可自由使用、修改、商用与闭源分发）。
- 同步修复上游忆潮音乐（YiChaoMusic）同源 `flacStreamHeader` 位打包缺陷（`SystemDecoderSpecs.kt`）并在上游 `SystemDecoderSpecsTest` 增加逐位断言回归用例。

### 新增
- 从忆潮音乐（EchoTide / YiChaoMusic，基线提交 `a5d24970`）抽离轻量纯 Kotlin 播放引擎与自研无损解码核，建立独立仓库 Qiny（轻音）。
- 三层模块解耦：
  - `:qiny-core`（纯 JVM）：时间线、命令串行引擎循环、解码泵、输出参数闸门、队列纯函数工具、容器接口与数据源接口。
  - `:qiny-codec`（AAR，`libqiny_codec.so`）：FLAC / ALAC / APE / PCM / AIFF-C 自研无损解码、10 种容器解复用、原生多相重采样、`LosslessDecoderFactory` 与离线 `LosslessAudioDecoder` API。
  - `:qiny-player`（AAR）：`QinyPlayer` 统一门面、`AudioTrack` 浮点输出、MediaCodec 有损补充与优先级回退、`StateFlow` 状态/规格快照、音频焦点与 duck 闪避、WakeLock、耳机拔出暂停、队列增删移动与不打断当前曲目的随机播放。
- 双 ABI 支持：`arm64-v8a` 与 `x86_64`（适配 Android 手机与 x86_64 模拟器），`minSdk` 降至 `26`（API 31 的 `setStartThresholdInFrames` 做版本守卫）。
- 完整 Maven 发布脚本（含 sources jar、POM、模块元数据）与 JNI 混淆保护 `consumer-rules.pro`。
- Compose 示例应用与自包含合成测试夹具生成脚本。

### 修复
- 修复从上游继承的 `flacStreamHeader`（MediaCodec FLAC `csd-0` 头）位打包优先级缺陷：Kotlin 中缀 `shl` 与 `or` 同级左结合导致前项被连续左移，采样率溢出为 0、声道变为 1；现逐项加括号并附 `FlacStreamHeaderTest` 防回归单测。
- 示例/测试方法名去除空格以兼容 `minSdk 26` 下 DEX 方法名编码限制。

### 移除（解耦清理）
- 移除对 `MusicTrack`、数据层 ReplayGain 仓库、`DataStore`、Automix 双路混音、`OutputSinkRouter`/`UsbExclusivePcmSink` 硬编码耦合（自定义路由请实现 `PcmOutputSink` 经 `QinyPlayerConfig.sink` 注入）、`CrashLogManager` 以及自研有损核与 FDK AAC 源码。
