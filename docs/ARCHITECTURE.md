# Qiny 架构说明

## 分层总览

```
┌─────────────────────────────────────────────────────────────┐
│ 宿主应用（Music App / 示例 App / 第三方 SDK）                 │
│   持有 QinyPlayer、收集 StateFlow、管理生命周期               │
│   可选引 :qiny-media 即得 MediaSession + 状态栏通知 + 前台服务 │
└───────────────────────────┬─────────────────────────────────┘
                            ▼
┌─────────────────────────────────────────────────────────────┐
│ :qiny-player（Android AAR，io.github.qiny.player，无 .so）    │
│   QinyPlayer 门面：队列镜像、循环/随机、音量与 duck            │
│   AudioTrackPcmSink / AudioTrackOutput / PcmGainPacker        │
│   PlatformDecoderFactory：默认内置平台解码（MediaCodec +      │
│     纯 Kotlin PCM / AIFF-C）                                  │
│   QinyDecoders：decoderPlugins → 内置平台解码器               │
│   AndroidTrackSources（文件/content/HTTP Range）/ WakeLock    │
└───────────────┬─────────────────────────────┬───────────────┘
                ▼                             ▼
┌─────────────────────────────────────┐ ┌──────────────────────┐
│ :qiny-codec（AAR，纯 Kotlin，无 .so）│ │ :qiny-core（纯 JVM）  │
│   10 类容器解复用                     │ │  播放引擎 / 时间线 /  │
│   ContainerTrackOpener（工厂必填）    │ │  SPI（也被各模块使用）│
│   PCM 转换 / 纯 Kotlin PCM、AIFF-C    │ └──────────────────────┘
│   specific config                    │
└─────────────────────────────────────┘
                ▲
                │ 可选插件
┌─────────────────────────────────────┐
│ :qiny-native（可选 AAR，含 .so）      │
│   LosslessDecoderFactory（插件）      │
│   NativeCodec → libqiny_codec.so     │
│   FLAC/ALAC/APE/PCM 自研 C++23 核     │
│   ResamplerCore（多相 sinc 重采样）    │
│   LosslessAudioDecoder（离线解码）     │
└─────────────────────────────────────┘

## 模块职责与依赖方向

- `:qiny-core` **零 Android 依赖**（`android.jar` 不在 classpath），也不依赖协程 Android 调度器；线程创建与 `Process.setThreadPriority` 由 `:qiny-player` 的 `PlaybackCoreRuntime` 完成并传入 `CoroutineScope`。这样引擎核心可在普通 JVM 上用 `StandardTestDispatcher` 确定性测试时间推进、挂起与竞态。
- `:qiny-codec` 只通过 `:qiny-core` 的模型与 SPI 工作，纯 Kotlin，不含任何原生库或自研解码核：10 类容器解复用、`ContainerTrackOpener`（必须显式传 `decoderFactory`）、PCM 转换工具、纯 Kotlin PCM / AIFF-C 进程内解码器。`:qiny-player` 因此默认产物里没有 `.so`。
- `:qiny-native`（可选）承载自研无损核：原生库 `libqiny_codec.so` 包含无损核（FLAC/ALAC/APE/PCM）、`PcmWriter`、`MsbBitReader` 和 `ResamplerCore`，以 C++23 编译，关闭异常与 RTTI，符号仅导出 JNI 入口（`export.map`）。`NativeCodec` 与 `NativeResampler` 位于 `io.github.qiny.nativecodec` 与 `io.github.qiny.nativecodec.resample`，JNI 符号前缀一一对应。`LosslessDecoderFactory` 以 `AudioDecoderPlugin`（name=`qiny.native-lossless`）身份接入 `QinyPlayer`，也可通过 `LosslessAudioDecoder` 离线使用。
- `:qiny-player` 对上层提供 `QinyPlayer` 门面和 `StateFlow` 状态，同时保留所有 `SPI` 开放给自定义集成：
  - 自定义数据源：`QinyMediaItem.sourceKey` 默认走 `androidTrackSourceOpener`（HTTP Range、`content://` 随机读通道、本地文件）；若传入自定义 `trackOpener`，可完全接管。
  - 自定义输出：默认 `AudioTrackPcmSink`（平台混音统一浮点输出 + `VolumeShaper` 淡入淡出），外包一层 `VolumePcmSink` 按块施加 `appVolume * duckFactor`，所以音量变化与焦点闪避无需使引擎缓存参数失效。
  - 输出参数闸门：`TransitionPlanner` 缓存每个 `entryKey` 的 `OutputParameters`（默认 1f，可通过 `outputParametersLoader` 读取 ReplayGain 或自定义响度参数）。`PlaybackCore.outputGate()` 对未提交项返回 `NotPrepared`，泵在闸门闭合时只等参数落定而不出块，避免新曲首块套用上一首增益。

## 可选模块（不引入则零体积）

```
:qiny-player
   ├──sink（ReroutableOutputSink）──▶  :qiny-usb（可选）
   │                                   UsbAudioOutput = UsbExclusiveOutput + OutputSinkRouter
   │                                   + UsbExclusivePcmSink → libqiny_usb.so 等时 URB
   │                                   依赖 :qiny-native 取重采样器（随之带入 libqiny_codec.so）
   ├──decoderPlugins（AudioDecoderPlugin）──▶  :qiny-native（可选，自研无损核插件）
   │                                      /  第三方解码器 / 自定义容器
   ├──trackOpener / decoderFactory ──▶  :qiny-analysis（可选，纯 JVM）
   │                                     QinyAudioAnalyzer：TrackOpener → PCM → 响度/频谱
   └──（宿主应用持有一个 QinyPlayer）
:qiny-media（可选，依赖 player + androidx.media）
   QinyMediaService / QinyMediaBridge：MediaSessionCompat + MediaStyle 通知 + 前台服务
:qiny-tag（可选，纯 JVM）：QinyTags 直接读写文件字节，不依赖上述任何模块
```

- `:qiny-media` 只依赖 `:qiny-player` 与 `androidx.media:media`，不被其他模块反向依赖；它不做任何 UI，宿主持有 `QinyPlayer` 后调用 `QinyMediaService.install(...)` / `start(...)`，或用自己的 Service 包 `QinyMediaBridge`。清单自带 `QinyMediaService`（`foregroundServiceType="mediaPlayback"`）与 `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` / `POST_NOTIFICATIONS` 权限。`QinyMediaStateMapper` 是纯函数映射，便于 JVM 单测；`QinyMediaBridge` 订阅 `player.state` 与 `player.audioInfo`，自动维护会话元数据、播放状态、通知与前台进出。
- `:qiny-usb` 只依赖 core / native / player（经 native 传递 codec），不被它们反向依赖；移除依赖即可完全去掉 USB 与 `libqiny_usb.so`。
- 解码器链：`QinyDecoders.chain(plugins, includeBuiltIn)` 把用户插件（含 `qiny-native` 的 `LosslessDecoderFactory` 与任意第三方插件）排在默认内置 `PlatformDecoderFactory`（MediaCodec + 纯 Kotlin PCM/AIFF-C）之前；`includeBuiltInDecoders = false` 时内置平台解码器退出，只留用户插件；离线 `QinyDecoders.offlineFactory(plugins)` 只含显式传入的插件。
- `:qiny-analysis` 只依赖 `:qiny-core`（`TrackOpener` / `OpenedTrack` 均在 core），因此零 Android 依赖、可纯 JVM 单测；解码器与变换核、响度计全部可替换。
- `:qiny-tag` 纯 JVM，零第三方依赖；`TagFormatRegistry` 决定嗅探与重写顺序，可注册自定义 `TagFormatHandler`。

## 并发与释放契约

1. 引擎内部所有解复用、解码和写出都在同一个专用线程串行执行，外部方法（`load`、`select`、`play`、`pause`、`seekTo`）通过 `Channel` 投递到引擎循环并挂起等待结果，不存在多线程同时操作解码器或 `AudioTrack` 的问题。
2. `QinyPlayer` 对外方法可从任意线程调用：除 `release()` 外的命令通过 `Handler(Looper.getMainLooper())` 切到主线程再投递到引擎。镜像队列只在主线程读写，避免加锁复杂化。
3. `release()` 采用 `synchronized(releaseMonitor)` 保护的幂等同步清理，调用返回时已完成解绑接收器、释放 WakeLock、放弃音频焦点、关闭引擎/输出与取消协程作用域。

## 音频焦点状态机

- 调用 `play()` 时若 `handleAudioFocus = true`，先请求 `AUDIOFOCUS_GAIN`；请求未获准则回调 `onAudioFocusDenied` 且不强行起播。
- `AUDIOFOCUS_LOSS`：永久丢失，清除自动恢复标记并暂停。
- `AUDIOFOCUS_LOSS_TRANSIENT`：临时丢失，记录此前是否在播放并暂停；后续 `AUDIOFOCUS_GAIN` 若 `resumeOnFocusGain = true` 则恢复播放。
- `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`：不中断播放，将 `duckFactor` 设为 `duckVolumeFactor`（默认 0.2），下一块 PCM 立即生效；恢复焦点后还原为 1f。
- `ACTION_AUDIO_BECOMING_NOISY`（如耳机拔出）：`pauseOnBecomingNoisy = true` 时自动暂停。
