# Qiny 架构说明

## 分层总览

```
┌─────────────────────────────────────────────────────────────┐
│ 宿主应用（Music App / 示例 App / 第三方 SDK）                 │
│   持有 QinyPlayer、收集 StateFlow、管理生命周期               │
└───────────────────────────┬─────────────────────────────────┘
                            ▼
┌─────────────────────────────────────────────────────────────┐
│ :qiny-player（Android AAR，io.github.qiny.player）            │
│   QinyPlayer 门面：队列镜像、循环/随机、音量与 duck            │
│   AudioTrackPcmSink / AudioTrackOutput / PcmGainPacker        │
│   InProcessDecoderFactory：Lossless + MediaCodec 优先级回退   │
│   AndroidTrackSources（文件/content/HTTP Range）/ WakeLock    │
└───────────────┬─────────────────────────────┬───────────────┘
                ▼                             ▼
┌─────────────────────────────────────┐ ┌──────────────────────┐
│ :qiny-codec（AAR，io.github.qiny.codec）│ │ :qiny-core（纯 JVM）  │
│   LosslessDecoderFactory             │ │  （也被 core 使用）    │
│   NativeCodec → libqiny_codec.so     │ │                      │
│   FLAC/ALAC/APE/PCM 自研 C++23 核     │ └──────────────────────┘
│   ResamplerCore（多相 sinc 重采样）    │
│   10 类容器解复用（纯 Kotlin）         │
│   LosslessAudioDecoder（离线解码）     │
└───────────────────┬─────────────────┘
                    ▼
┌─────────────────────────────────────────────────────────────┐
│ :qiny-core（纯 Kotlin/JVM，仅依赖 kotlinx-coroutines-core）    │
│   CorePlaybackEngine：命令 Channel 串行化循环 / 排空收尾       │
│   PlaybackCore + PlaybackTimeline：队列下标与循环规则          │
│   TransitionPlanner / Coordinator：输出参数提前准备与硬闸门   │
│   PlaybackPump：解复用 → 解码 → PcmTrimmer 首尾裁剪 → sink    │
│   SPI：PcmOutputSink、ReroutableOutputSink、TrackOpener、    │
│         ContainerDecoderFactory、OutputParametersLoader      │
└─────────────────────────────────────────────────────────────┘
```

## 模块职责与依赖方向

- `:qiny-core` **零 Android 依赖**（`android.jar` 不在 classpath），也不依赖协程 Android 调度器；线程创建与 `Process.setThreadPriority` 由 `:qiny-player` 的 `PlaybackCoreRuntime` 完成并传入 `CoroutineScope`。这样引擎核心可在普通 JVM 上用 `StandardTestDispatcher` 确定性测试时间推进、挂起与竞态。
- `:qiny-codec` 只通过 `:qiny-core` 的模型与 SPI 工作。原生库 `libqiny_codec.so` 包含无损核（FLAC/ALAC/APE/PCM）、`PcmWriter`、`MsbBitReader` 和 `ResamplerCore`，以 C++23 编译，关闭异常与 RTTI，符号仅导出 JNI 入口（`export.map`）。`NativeCodec` 与 `NativeResampler` 分别位于 `io.github.qiny.codec` 和 `io.github.qiny.codec.resample`，JNI 符号前缀一一对应。
- `:qiny-player` 对上层提供 `QinyPlayer` 门面和 `StateFlow` 状态，同时保留所有 `SPI` 开放给自定义集成：
  - 自定义数据源：`QinyMediaItem.sourceKey` 默认走 `androidTrackSourceOpener`（HTTP Range、`content://` 随机读通道、本地文件）；若传入自定义 `trackOpener`，可完全接管。
  - 自定义输出：默认 `AudioTrackPcmSink`（平台混音统一浮点输出 + `VolumeShaper` 淡入淡出），外包一层 `VolumePcmSink` 按块施加 `appVolume * duckFactor`，所以音量变化与焦点闪避无需使引擎缓存参数失效。
  - 输出参数闸门：`TransitionPlanner` 缓存每个 `entryKey` 的 `OutputParameters`（默认 1f，可通过 `outputParametersLoader` 读取 ReplayGain 或自定义响度参数）。`PlaybackCore.outputGate()` 对未提交项返回 `NotPrepared`，泵在闸门闭合时只等参数落定而不出块，避免新曲首块套用上一首增益。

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
