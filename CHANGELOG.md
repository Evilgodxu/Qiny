# Changelog

## 0.0.2（2026-12-26）

### 新增：内置解码器彻底解耦（`:qiny-native` 可选 + 默认平台解码）
- 新建可选模块 `:qiny-native`（Android AAR，包根 `io.github.qiny.nativecodec`，含 4 ABI `libqiny_codec.so`）：自研无损核（`NativeCodec`、FLAC/ALAC/APE/PCM `*NativeDecoder`）、原生重采样（`NativeResampler` / `PcmResampler`）、`LosslessDecoderFactory`（`AudioDecoderPlugin`，name=`qiny.native-lossless`）、离线 `LosslessAudioDecoder`；JNI 符号与 `consumer-rules.pro`、`export.map` 同步迁移。
- `:qiny-codec` 变为**纯 Kotlin、无原生库**：保留 10 类容器解复用、`ContainerTrackOpener`（`decoderFactory` 必填）、PCM 转换工具与纯 Kotlin PCM / AIFF-C 回退解码器，不再包含 `.so` 与自研解码器。
- `:qiny-player` 默认只挂平台解码器：删除 `InProcessDecoderFactory` / `DecoderPriority`，新增 `PlatformDecoderFactory`（name=`qiny.platform`：`MediaCodec` + 纯 Kotlin PCM / AIFF-C）；`QinyPlayerConfig` 移除 `decoderPriority`，保留 `decoderPlugins = emptyList()` 与 `includeBuiltInDecoders = true`。不自研无损核也能播 FLAC/MP3/AAC/Opus 等平台支持格式，且默认产物无任何 `.so`。
- 自研接入：引入 `qiny-native` 后 `QinyPlayerConfig(decoderPlugins = listOf(LosslessDecoderFactory))` 即可，与第三方 `AudioDecoderPlugin` 走同一条链；`QinyDecoders.offlineFactory(plugins)` 只含显式插件。
- `:qiny-usb` 改为依赖 `qiny-native`（取重采样器）。

### 新增：`:qiny-media` 可选模块（MediaSession + 状态栏通知 + 前台服务）
- `QinyMediaService`：内置媒体播放前台服务（清单声明 `foregroundServiceType="mediaPlayback"`、`exported="false"`），处理播放/暂停/切换/停止/上一首/下一首/拖动/按 mediaId 点播；播放时 `startForeground`，暂停/停止退出前台保留通知。
- `QinyMediaBridge`：`MediaSessionCompat` + `MediaMetadataCompat` + `PlaybackStateCompat` + `MediaStyle` 通知（`androidx.media:media`），自动随 `player.state` / `player.audioInfo` 更新；`QinyNotificationConfig`（`smallIcon`、`contentIntent`、渠道与通知 id、按钮开关）、`QinyMediaMetadata`、`QinyMediaStateMapper`（纯映射）、`QinyForegroundHost`（供宿主自己的 Service 接入）。
- 宿主无需自己编写 MediaSession、通知渠道、按钮 Intent 与前台切换；`QinyMediaService.install(...)`（或 `Provider` 接口）配置播放器/图标/点击入口后 `start(...)` 即可。Android 13+ `POST_NOTIFICATIONS` 运行时授权仍由宿主申请。
- 新增 5 条 `QinyMediaStateMapper` JVM 单测；无 UI 代码。

### 新增：解码器可插拔、可独立
- `qiny-core` 新增 `AudioDecoderPlugin`（`ContainerDecoderFactory` + `name`）与线程安全的 `DecoderRegistry`（`register` / `registerFirst` / `unregister` / `clear`，单个插件异常不拖垮整条链）。
- 解码器与第三方插件地位相同：内置 `PlatformDecoderFactory`、自研 `LosslessDecoderFactory` 与任意第三方实现 `AudioDecoderPlugin` 均按同一规则装配。
- `QinyPlayerConfig` 新增 `decoderPlugins` 与 `includeBuiltInDecoders`；新增 `QinyDecoders.chain(...)` / `offlineFactory(...)` / `trackOpener(...)` 便于播放器与离线 `LosslessAudioDecoder.decodeAll(..., decoderFactory = ...)` 复用同一套插件链。
- `QinyPlayer` 新增 `refreshOutputRoute(...)` / `takeoverExclusive(...)`，并新增 `ReroutableVolumePcmSink` 保留自定义 `ReroutableOutputSink` 的换路能力。

### 新增：`:qiny-usb` 可选模块（USB 独占等时输出）
- 从忆潮音乐移植 USB Audio 独占链路：UAC1/UAC2 描述符解析（`UsbAudioDescriptorParser`）、类请求编码（`UsbAudioRequests` / `UsbAudioControl`）、采样率协商与时钟回读核验、硬件音量区间、接口接管/归还（`UsbExclusiveDac` / `UsbExclusiveOutput`）、设备档位选择（`planUsbOutput`）、PCM 子槽打包与 TPDF 抖动（`packToSubslot` / `TpdfDither`）、位完美核验（`evaluateBitPerfect`）。
- 原生等时核 `libqiny_usb.so`（`UsbIsoStream` + JNI，4 ABI），导出符号白名单 `export.map`，`consumer-rules.pro` 保护 `UsbIsoNative`。
- 写出端与选路：`UsbExclusivePcmSink`、`OutputSinkRouter`（共享 AudioTrack ↔ USB 独占，失败自动退回共享）、一站式 `UsbAudioOutput`（实现 `ReroutableOutputSink`，直接传给 `QinyPlayerConfig(sink = usb.sink)`，`bind(player)` 后支持播放中接管/改道）。
- 端口 8 组、134 条 JVM 单测（描述符解析、请求编码、档位选择、子槽打包、sink、路由等）。

### 新增：`:qiny-analysis` 可选模块（纯 JVM 频谱与增益）
- BS.1770-5 流式响度计（K 加权 + 两级门限，400ms 块 / 100ms 步进）与 4 倍过采样真峰值（`LoudnessMeter` / `TruePeakDetector`）。
- 纯 Kotlin FFT 与频谱图流水线（2048 窗 / 半窗跳步 / 512 频带 / 最多 2048 列，触顶等权归并），默认变换核 `KotlinSpectrumTransform`。
- 可替换接口：`SpectrumTransform`、`LoudnessAnalyzer`、解码入口 `TrackOpener`；`QinyAudioAnalyzer.measureLoudness` / `spectrogram` 直接吃 `TimelineEntry`。
- ReplayGain 标签值与线性增益工具：`formatReplayGainDb/Peak/ReferenceLoudness`、`parseReplayGainDb/Peak`、`replayGainLinear`、`replayGainTrackLinear`、`ReplayGainMeasurement.toTagValues()`。
- 端口并新增 26 条 JVM 单测。

### 新增：`:qiny-tag` 可选模块（纯 JVM 元数据读写）
- 统一入口 `QinyTags`：`read` / `readFields` / `readCover` / `plan` / `writeBytes` / `writeFile`（本地文件原子替换，MP4 优先原位改 moov 不搬 mdat）。
- 支持 MP3（ID3v2.3/2.4，TXXX ReplayGain、USLT、APIC、POPM）、FLAC（Vorbis Comment + PICTURE）、MP4/M4A（ilst、freeform、covr）、Ogg（OpusTags / Vorbis Comment + METADATA_BLOCK_PICTURE）、APE（APEv2 尾标签）、WAV（LIST/INFO + ID3 块）、AIFF（文本块 + ID3 块）。
- 格式处理器可注册替换：`TagFormatHandler` + `TagFormatRegistry`（`register` / `registerFirst` / `unregister`）。
- 端口并新增 55 条 JVM 单测。

### 新增：ABI 跟随宿主 + 示例 App 接入全部可选能力
- 原生模块 `:qiny-native` / `:qiny-usb` 默认构建全部 4 个 ABI（`armeabi-v7a` / `arm64-v8a` / `x86` / `x86_64`）并打进 AAR（`qiny-native-release.aar` 174.5 KB、`qiny-usb-release.aar` 202 KB，均含 4 ABI 的 `.so`）；宿主 App 用自身 `ndk.abiFilters` / `splits.abi` 决定进 APK 的 ABI；源码/复合构建可用 `-Pqiny.abis=arm64-v8a,x86_64` 或宿主根 `gradle.properties` 的 `qiny.abis` 裁剪构建产物。
- `:qiny-media` 的 `androidx.media` 依赖改为 `api`，宿主可直接使用公开 API 中的 `MediaSessionCompat` 等类型。
- 示例 App「轻音 Qiny Demo」接入全部可选模块与功能：Application 持有播放器并装入 `QinyMediaService`（状态栏 MediaStyle 通知 + 前台服务，Android 13+ 运行时申请通知权限）；解码器链可在「平台 + 自研无损插件」与「仅平台」间切换并重建恢复播放；USB 独占输出开关与状态/路由显示；当前曲目元数据读取与写入（`qiny-tag`）；响度/ReplayGain 测量、ReplayGain 写标签、频谱图生成（`qiny-analysis`）；发布构建打全 4 ABI。

### 修复（对齐忆潮行为）
- **媒体通知图标**：`QinyMediaBridge` 自动读取当前曲目内嵌封面（`qiny-tag` 解析 FLAC/MP3/MP4/Ogg/APE/WAV/AIFF，再退回 `MediaMetadataRetriever`），居中裁成 64dp 方形作为通知大图标与锁屏封面；无内嵌封面时用宿主应用图标兜底，保证播 WAV 等无封面文件也始终有图。通知补齐透明小图标占位（Demo 使用 `ic_notification_transparent`）、`setBadgeIconType(NONE)`、`FOREGROUND_SERVICE_IMMEDIATE`、播放时计时器、自带上一首/播放/暂停/下一首/停止矢量图标（对齐忆潮）。
- **USB 授权弹窗**：移植忆潮的 USB 接入入口 `UsbAttachEntryActivity`（清单默认禁用、仅匹配音频类 USB 设备），`UsbAudioOutput` 开关独占时自动启停该入口；插入 DAC 时拉起宿主并发送 `notifyUsbAttachConfirmed`，由 `UsbExclusiveOutput` 补发系统授权框；开关打开时设备已接入也会直接弹出授权框。
- **USB 拔出续播**：修正 `UsbAudioOutput` 状态回主线程、释放设备与换路顺序；独占写出失败自动 `onStreamFailed()`、设备不支持当前曲目自动 `yieldForUnsupportedTrack()`、路由离开独占后释放设备；`ReroutableOutputSink` 新增 `isExternalRouteActive()`（`OutputSinkRouter` 在独占期间及离开后 1.5 秒内为 true），`QinyPlayer` 在该窗口忽略 `ACTION_AUDIO_BECOMING_NOISY`，USB 拔出后自动退回共享 AudioTrack 并保持原位置继续播放，不再被当成耳机拔出暂停。
- **示例频谱预览**：Demo 生成频谱图后按忆潮配色渲染时频图并支持左右滑动预览；页面整体可纵向滚动，预览不再被挤出屏幕。
- **示例发布签名**：`app` 的 release 构建支持从本地 `local.properties`（不入库）读取 `KEYSTORE_PATH` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，沿用忆潮的 `jh.keystore` 并仅启用 v2 签名；未配置时保持未签名以便 CI 构建。

### 说明
- 可选模块均不改变既有 `qiny-core` / `qiny-codec` / `qiny-player` 的默认接入方式；不声明对应依赖就不会进入 APK。默认只引 `qiny-player` 时不含任何 `.so`，解码走平台 `MediaCodec`。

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
