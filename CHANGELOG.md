# Changelog

## 0.0.4（2026-12-28）

### 播放健壮性：坏帧跳过接入播放链路（同步忆潮 `6b55f0ea`）
- `qiny-core` 的 `PlaybackPump` 改走 `InProcessDecoder.decodeSkippingCorrupt`：FLAC 坏帧（CRC-16 不符）由自研解码核重同步到下一个有效帧头，整帧皆坏时按上一帧块长补等长静音，时间轴不塌、前后好帧照常播放；不再因单个坏帧抛错中断整首播放。未提供容错的格式仍按解码失败抛出。
- `qiny-native` 的 `FlacNativeDecoder` 每个实例只记一条 `FLAC 坏帧已跳过` 日志（`Log.w`），连续损坏区间不刷屏。
- 新增 `PlaybackPumpTest` 回归用例，覆盖坏帧补静音后前后好帧照常写出、播放不中断。

### 音频输出：共享模式退出音频焦点争抢（同步忆潮 `073dd494`）
- `QinyPlayer` 共享输出不再申请音频焦点、不再响应焦点丢失/闪避：不与其它应用争抢，声音统一交系统混音器混合，其它应用起播或通知提示音不会打断本播放。
- **破坏性 API 变更**：`QinyPlayerConfig` 移除 `handleAudioFocus` / `resumeOnFocusGain` / `duckVolumeFactor`；`QinyPlayerState` 移除 `hasAudioFocus`；`QinyPlayerListener` 移除 `onAudioFocusDenied()`。`pauseOnBecomingNoisy`（耳机拔出暂停）与 `handleWakeLock` 保留。
- `UsbExclusiveOutput` / `UsbAudioOutput` 的 `releaseForFocusLoss()` / `reclaimAfterFocusLoss()` 更名为 `releaseSuspendedClaim()` / `reclaimSuspendedClaim()`（语义改为换路暂挂交还与下次起播收回，保留开关与授权）。

### 音频质量：共享输出按主输出采样率由应用重采样（同步忆潮 `d8f78f94` / `3f4d95eb` / `222be88e`）
- 新增纯 JVM `io.github.qiny.core.engine.SharedResamplingSink` 与 `SharedOutputSampleRate`：源采样率与主输出混音采样率不同时先用重采样核（`PcmResamplerFactory`）对齐到主输出率再以浮点 AudioTrack 输出，保留源位深进核、增益仍由内层施加；相同采样率、读不到目标率、比例表过大或关闭时完全透传；曲末排空余量与重采样尾巴再标记结束，冲刷同步复位。
- `QinyPlayerConfig` 新增 `sharedResamplerFactory: PcmResamplerFactory? = null`：传入 `qiny-native` 的 `NativePcmResamplerFactory` 即在默认共享输出启用应用重采样（默认 null 直通，不引原生库时行为不变）；`QinyPlayerState.appResampling` 上报当前是否正由应用重采样。
- `qiny-player` 新增 `PrimaryOutputSampleRate`：Android 13+ 以媒体属性对应的实际输出设备判定是否主输出，读不到时回退全部已连接设备；蓝牙 / HDMI / USB / 助听器 / 蓝牙 LE Audio 等独立通路设备在位时直通。
- `UsbAudioOutput` 的共享分支内置同一重采样装饰器（直接用 `qiny-native` 的重采样器），独占分支不经装饰。
- 接口与滤波器上移：`PcmSampleResampler` / `PcmResamplerFactory` / `ResamplerFilter` 移入 `qiny-core`（纯 JVM），`qiny-native` 旧包名保留 `typealias` 兼容；**修正 Kaiser 窗按抽头序号取值导致的相位错位**，44.1k→48k 23.6 kHz 镜像从约 -71 dB 压到 -150 dB 以下，补多相仿真回归断言。

### 容器健壮性：拦截失真容器采样率进入输出（同步忆潮 `a1b66f9a`）
- 新增 `io.github.qiny.core.container.PlausibleSampleRate`（合理区间 7350–768000 Hz）：`Mp4Codec.parseAudioSpecificConfig` 拒绝显式非法采样率；MP4/ALAC 的 cookie 采样率失真时回退样本入口采样率（仅信任常见档位），仍不可信按损坏容器拒绝；`AlacSpecificConfig.parse` 改用同一区间校验。
- 补 `AlacSpecificConfigTest`、`Mp4ContainerTest` 回归用例（1 Hz 拒绝、>768 kHz 拒绝、768 kHz 边界通过、cookie 失真回退、双失真拒绝、AAC 非法采样率拒绝）。

### 测试与验证
- JVM 单测 **578 条全部通过**（0 failure / 0 error / 0 skipped），新增 `SharedResamplingSinkTest`（17）、`ResamplerFilterTest`（7）、`PrimaryOutputSampleRateTest`（4）、`PlaybackPumpTest` 坏帧用例及 MP4/ALAC 采样率用例。
- `lintDebug` 全部 0 error / 0 warning；全 4 ABI Release 构建、签名 APK（仅 v2 签名）与 `publishToMavenLocal` 通过；`:qiny-native` / `:qiny-player` 仪器测试由 GitHub Actions `device-tests` 在 API 34 模拟器验证。

## 0.0.3（2026-12-26）

### 媒体通知与元数据（`:qiny-media`）：真实标签自动加载与封面修复
- 新增公开 `QinyTrackMetadataLoader.load(...)`：`qiny-tag` 内嵌标签优先、平台 `MediaMetadataRetriever` 兜底；支持本地路径、`file://` 与 `content://`（经 ContentResolver 文件描述符 + FileChannel 绝对位置随机读的内部 `TagSource`，直接解析 WAV 尾部 `ID3 ` 块等大容器，不整文件入内存）；封面居中裁方形解码失败再回退平台读取器。
- `QinyMediaBridge` 默认开启异步内嵌元数据加载（`QinyNotificationConfig.autoLoadMetadata = true`，默认 true），改为**逐字段合并**：宿主显式非空字段 > 内嵌标签 > 队列项 `title`/`artist` > 文件名兜底；`QinyMediaService` 的 `metadata` 回调默认返回 `null`，不再用队列兜底标题覆盖真实标签标题（修复长标签/URI 场景标题显示原始路径或硬编码文本）。
- 修复 WAV 等内嵌封面未展示正确封面的问题：`QinyMediaSession` 同时写入 `METADATA_KEY_MEDIA_ID`、`TITLE`、`ARTIST`、`ALBUM`、`ART`、`ALBUM_ART`、`DURATION`；通知 `contentText` 为艺术家、`subText` 为专辑；`largeIcon` 只在有真实封面时设置，`fallbackArtworkToAppIcon` 默认 `false`（不再拿应用图标冒充专辑封面，需要旧行为可显式开启 `fallbackArtworkToAppIcon = true`）。
- 新增 `QinyMediaBridge.invalidateMetadataCache(mediaId: String? = null)`：标签写入或封面修改后清缓存立即重读；缓存最近 8 首元数据与封面。
- `MediaSession` 初始化本地音量流为 `AudioManager.STREAM_MUSIC`（音频属性正确使用 `USAGE_MEDIA` / `CONTENT_TYPE_MUSIC`），外部音量接管期间平滑切换 `setPlaybackToRemote` 与 `setPlaybackToLocal`。

### USB 独占音量与链路查询（`:qiny-usb`、`:qiny-core`、`:qiny-player`、`:qiny-media`）
- 新增纯 Kotlin `ExclusiveVolume`（对齐忆潮）：数字音量 `-80..0dB`、默认 `-30dB`、0.5dB 步进（160 步）；硬件音量默认区间自下而上 25% 并按设备 `res` 步进对齐，连续音量（`res <= 0`）按区间宽度自适应约 100 档，上下限收口到 `[-80dB, 0dB]`；数字与硬件音量独立记忆、互斥生效，软件提供 `softwareGain(): Float?`（硬件接管时为 `null`）。
- **多级自回退策略内建进 `UsbAudioOutput`，无需宿主写胶水**：DAC 硬件音量优先（先 `previewHardwareValue` 写设备成功再让软件让位）→ 读不到硬件区间或写硬件失败（初次/调档失败重试后仍失败）立即回退独占数字音量（宁可多衰减也不停在旧高音量）→ 无会话/让出/路由退回共享时软件立即接回并交还本地音量。控制传输在 IO 线程 `Mutex` 串行执行并校验会话身份。
- 音量查询与控制直达接口：`volumeScale()` / `volumeScaleState: StateFlow<ExclusiveVolumeScale>`（最小/最大/当前 1/256 dB、步长、档位序号、`fraction`、`label`/`minLabel`/`maxLabel` 分贝文本、`isHardwareControlled`、`policy: ExclusiveVolumePolicy`），以及 `minVolumeUnits` / `maxVolumeUnits` / `currentVolumeUnits`、`minVolumeStep` / `maxVolumeStep` / `currentVolumeStep`、`setVolumeStep(step): Boolean`、`setVolumeFraction(fraction): Boolean`、`adjustVolume(direction): Boolean`、`setHardwareVolumePreferred(preferred)`、`isHardwareVolumePreferred`、`refreshExclusiveVolumePolicy()`；新增 `formatVolumeDb(units): String`。音量默认自动持久化到库私有 SharedPreferences（`persistVolume` 可关，`preferHardwareVolume` 可关）。
- 全链路只读查询：新增 `UsbAudioChainSnapshot`（`source` 原始格式 / `decoded` 解码器与 PCM / `output` 请求规格与设备真实规格及平台混音速率 `platformMixSampleRate`、是否重采样 / `route` / `usbState` / `usbClaimed` / `deviceName` / `deviceInfo` / `bitPerfect`（非独占统一 `forRoute` 报 `SHARED_OUTPUT`）/ `volume` / `lastExclusiveFailure`）；`UsbAudioOutput.chainSnapshot: StateFlow<UsbAudioChainSnapshot>` 与同步 `queryAudioChain(): UsbAudioChainSnapshot` 随时可查。
- 音量外层叠加去重：`:qiny-core` `ReroutableOutputSink` 新增默认方法 `isExternalVolumeControlActive(): Boolean = false`；`OutputSinkRouter` 仅在 `USB_EXCLUSIVE` 路由承接期间返回 true（不含离开后 1.5s noisy 宽限窗）；`ReroutableVolumePcmSink` 此时不再把外层播放器音量叠乘进 PCM 增益块，避免与独占硬件音量双重衰减或破坏直通位完美。
- 外部音量与机身音量键：`qiny-media` 新增 `QinyExternalVolume`（`scale: StateFlow<QinyVolumeScale?>`、`setStep`、`adjustVolume`）与 `QinyVolumeScale`，`QinyMediaBridge.externalVolume` 与 `QinyMediaService.install(..., externalVolume = ...)` / `Provider.externalVolume()` 支持运行期接管/归还 MediaSession 远端音量（`VolumeProviderCompat` 支持非 0 `minStep` 偏移），不引入 `media` 与 `usb` 反向依赖。
- `UsbExclusiveDac` 新增 `readHardwareVolume(): Int?` 读取设备当前硬件音量。
- `UsbAudioOutput` 的 `appVolume` / `hardwareVolumeControlled` 构造参数改为可空 lambda（默认 `null` 走内建 `ExclusiveVolume` 策略），传入非空时仍覆盖对应一侧供高级宿主自管。

### 文档与示例
- 新增 `docs/CONTROL_AND_QUERY.md`（音量策略/接口返回/线程要求/自由度、全链路查询字段说明、元数据与通知控制、外部音量接入示例），并在 `README.md` 加入口链接。
- Demo：移除硬编码 `"轻音 Qiny Demo"` 艺术家覆盖；内置合成样片首次自动写入演示标签与内嵌封面；自动发现应用外部目录 `DEMON'S_SHOT.wav`，支持 `--es audio_path` / `--es audio_uri` 与 SAF 选曲（带持久读取权限与文件名初始标题）；播放卡片展示真实封面缩略图/标题/艺术家/专辑；USB 接管时音量条切换为独占分贝/档位并显示策略原因与硬件优先开关；新增全链路快照展示与主动查询按钮；接入独占音量到 MediaSession 远端音量。

### 测试与验证
- 新增 `ExclusiveVolumeTest`（刻度、默认 25%、回退策略、栅格与连续区间自适应、预演与格式化）、`VolumePcmSinkTest`（外部音量控制时外层不叠乘），扩充 `OutputSinkRouterTest`（外部音量控制标记只在独占路由成立）。
- 修复 0.0.2 遗留的 androidTest 编译/断言失配（仅测试代码）：`AlacNativeDecoderTest` / `FlacNativeDecoderTest` 补 `io.github.qiny.codec.*` 中 `AlacSpecificConfig` / `FlacSpecificConfig` / `FlacContainer` 的导入；`QinyPlayerDeviceTest` 按 0.0.2「默认平台解码」契约显式传 `decoderPlugins = listOf(LosslessDecoderFactory)` 以继续验证自研 FLAC/ALAC 链路。
- JVM 单测 **549 条全部通过**（0 failure / 0 error / 0 skipped）；模拟器仪器测试 `:qiny-native` **21/21**、`:qiny-player` **5/5** 全部通过；`lintDebug` 全部 **0 error / 0 warning**；全 4 ABI Release 构建、签名 APK（仅 v2 签名）与 `publishToMavenLocal` 通过；`DEMON'S_SHOT.wav` 在模拟器上以本地路径与 SAF `content://` 两种方式实测通知封面、MediaSession 标题/艺术家/专辑正确。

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
