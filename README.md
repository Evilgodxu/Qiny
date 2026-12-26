# 轻音 Qiny

> 自研无损解码 + 纯 Kotlin 轻量播放引擎，解耦为可全域复用的通用 Android 音频组件。
> 独立仓库统一维护，面向所有开发者开放。

[English](README_EN.md) · [解耦与验证报告](docs/DECOUPLING_AND_VERIFICATION.md) · [架构说明](docs/ARCHITECTURE.md) · [控制与查询接口文档](docs/CONTROL_AND_QUERY.md) · [贡献指南](CONTRIBUTING.md)

![轻音 Qiny 示例在模拟器运行](docs/images/qiny-demo.png)

## 特性一览

- **默认平台解码**：`FLAC`、`ALAC`、`MP3`、`AAC`、`Opus`、`Vorbis`、`AMR` 由系统 `MediaCodec` 解码；线性 `PCM`、`AIFF-C` 由纯 Kotlin 进程内解码器处理。`QinyPlayer` 默认链不含任何原生库，不引入可选模块时 APK 里没有任何 `.so`。
- **自研无损解码核（可选模块 `qiny-native`，C++23，无第三方 FDK）**：`FLAC`、`ALAC`、`APE`、线性 `PCM`（WAV 8/16/24/32-bit、Float32/64、大小端）、`AIFF` 及 `AIFF-C`（µ-law / A-law / IMA4）；作为 `LosslessDecoderFactory` 插件按需接入，也可脱离播放器单独离线解码。
- **10 类容器解复用（纯 Kotlin）**：FLAC、WAV、AIFF、APE、MP4/M4A（含分片 MP4）、Ogg（FLAC/Opus/Vorbis）、Matroska（MKV）、MP3、ADTS AAC、AMR。
- **轻量通用播放引擎**：命令串行化循环、不可变时间线（`OFF` / `ALL` / `ONE` 循环）、提前输出参数闸门（每轨独立线性增益 / ReplayGain 扩展位）、首尾编码延迟/填充裁剪、淡入淡出、队列增删改与不打断当前曲目的随机排序。
- **Android 开箱即用能力**：`AudioTrack` 浮点输出、音频焦点（丢失暂停/恢复、瞬态 duck 闪避）、拔出耳机/蓝牙断开自动暂停、CPU `WakeLock`（可关）、`content://` / `file://` / 本地路径 / `HTTP Range` 在线流数据源。
- **ABI 跟随宿主配置 + 低门槛系统要求**：原生模块默认构建 `armeabi-v7a` / `arm64-v8a` / `x86` / `x86_64` 四个 ABI 并打进 AAR；宿主 App 用自己的 `ndk.abiFilters` 或 `splits.abi` 决定最终打进 APK 的 ABI（APK 里只保留宿主选中的 ABI）。从源码/复合构建时也可用 `-Pqiny.abis=arm64-v8a,x86_64` 或宿主根 `gradle.properties` 的 `qiny.abis=...` 直接裁剪本库构建产物。`minSdk = 26`（Android 8.0）。
- **不绑定宿主业务**：不依赖任何曲库模型、`DataStore`、UI 框架、崩溃日志组件或特定输出路由，核心引擎模块为**纯 JVM Kotlin**，可跑纯 JVM 单测。
- **原生友好 R8**：自带 `consumer-rules.pro` 保护 JNI 入口，消费方开启 R8 全模式/混淆可直接构建运行。
- **解码器可插拔**：`AudioDecoderPlugin` / `DecoderRegistry` + `QinyPlayerConfig.decoderPlugins`。默认只有平台内置 `PlatformDecoderFactory`；自研无损核（`qiny-native` 的 `LosslessDecoderFactory`）与任意第三方解码器都是普通插件，排在内置之前、可按名替换或摘除，`includeBuiltInDecoders = false` 可整体退出内置平台解码器。
- **可选模块（按需引入，不声明依赖就不进 APK）**：
  - `:qiny-native`：自研无损解码核与重采样原生库 `libqiny_codec.so`、离线 `LosslessAudioDecoder`、`LosslessDecoderFactory` 插件（默认不引入；需要自研无损解码/APE/位深保真时引入）。
  - `:qiny-media`：系统 `MediaSession` + MediaStyle 状态栏通知 + 媒体前台服务 `QinyMediaService`（纯桥接无 UI），宿主 App 不再自己写通知/锁屏/蓝牙控制。
  - `:qiny-usb`：USB Audio 独占等时输出（UAC1/UAC2 描述符解析、采样率协商、硬件音量、等时 URB 直送、位完美核验），接 `QinyPlayerConfig.sink` 即用。
  - `:qiny-analysis`：纯 JVM 整曲响度 / ReplayGain（BS.1770-5 + 4 倍过采样真峰值）与频谱图；解码走可替换的 `TrackOpener`，变换核与响度计均为接口。
  - `:qiny-tag`：纯 JVM 元数据读写（MP3/ID3v2、FLAC、MP4/M4A、Ogg、APE、WAV、AIFF），格式处理器可注册替换。

## 模块与坐标

| 模块 | 类型 | Maven 坐标 | 适用场景 |
| --- | --- | --- | --- |
| `:qiny-core` | 纯 Kotlin/JVM JAR | `io.github.qiny:qiny-core:0.0.3` | 纯播放状态机、时间线、自定义解码/输出管线的嵌入式集成 |
| `:qiny-codec` | Android AAR（无原生库） | `io.github.qiny:qiny-codec:0.0.3` | 10 类容器解复用、PCM 转换工具、纯 Kotlin PCM / AIFF-C 进程内解码器 |
| `:qiny-player` | Android AAR（无原生库） | `io.github.qiny:qiny-player:0.0.3` | 一键接入完整播放器（默认平台解码；传递依赖 core 与 codec） |
| `:qiny-native` | **可选** Android AAR（含 `libqiny_codec.so`） | `io.github.qiny:qiny-native:0.0.3` | 需要自研无损解码（FLAC/ALAC/APE/PCM/AIFF-C）、离线 `LosslessAudioDecoder`、原生重采样或设备不支持某些格式时引入 |
| `:qiny-media` | **可选** Android AAR（无原生库） | `io.github.qiny:qiny-media:0.0.3` | 需要状态栏媒体通知、锁屏/蓝牙/车机控制（MediaSession + 前台服务）时引入 |
| `:qiny-usb` | **可选** Android AAR（含 `libqiny_usb.so`） | `io.github.qiny:qiny-usb:0.0.3` | 需要 USB 独占等时输出（UAC1/UAC2）时引入（依赖 `qiny-native` 取重采样器） |
| `:qiny-analysis` | **可选** 纯 JVM JAR | `io.github.qiny:qiny-analysis:0.0.3` | 需要响度 / ReplayGain / 频谱图分析时引入 |
| `:qiny-tag` | **可选** 纯 JVM JAR | `io.github.qiny:qiny-tag:0.0.3` | 需要读写音频文件内嵌元数据时引入 |
| `:app` | 示例 APK（「轻音 Qiny Demo」） | — | Compose 演示：内置样例、SAF 本地选曲、自动播放；自研无损/平台解码器切换、状态栏媒体通知、USB 独占开关、元数据读写、响度/ReplayGain/频谱分析；发布构建打全 4 ABI |

> **必选与可选**：`qiny-core` 是必选底座；只做播放引 `qiny-player`（传递带入 `qiny-codec`，**默认不带任何 `.so`**，平台解码器开箱即用）即可。`:qiny-native` / `:qiny-media` / `:qiny-usb` / `:qiny-analysis` / `:qiny-tag` 都是独立可选模块，不声明依赖就不会进入 APK。想用自研无损解码、或设备系统缺某格式解码器（比如 APE），再引 `qiny-native` 并把 `LosslessDecoderFactory` 作为插件传入。

> **发布状态说明**：`0.0.3` 为当前正式发布版本（仓库：<https://github.com/Evilgodxu/Qiny>，Release 标签 `v0.0.3`），提供全部 8 个模块（3 个必选 + 5 个可选）的制品（JAR/AAR、`-sources.jar`）、按 Maven 目录结构打包的 `qiny-maven-0.0.3.zip` 及全 4 ABI 示例 APK `qiny-sample-0.0.3-release.apk`；`0.0.1` 为首个正式发布版本。**尚未发布到 Maven Central**（需要 GPG 签名与 Sonatype Central Portal 凭据）；接入方可直接下载 Release 附件（AAR/JAR 放入 `libs/` 并配 `flatDir` 或解压本地 Maven 仓库）、使用 `mavenLocal()`、`includeBuild` 复合构建或直接 project 依赖，发布到 Maven Central 或 GitHub Packages 的步骤见下文「发布」。

## 快速接入

### 0. 配置远程 Maven 仓库（在线版本号引入）

Qiny 托管了公开远程 Maven 仓库（仓库源码/地址：<https://github.com/Evilgodxu/Qiny-maven>，与 Release 同版本制品，坐标 `io.github.qiny:qiny-*`）。在 `settings.gradle.kts` 添加一次仓库地址：

```kotlin
dependencyResolutionManagement {
    repositories {
        maven { url = uri("https://evilgodxu.github.io/Qiny-maven/") }
        google()
        mavenCentral() // Kotlin 协程、androidx.media 等外部传递依赖
    }
}
```

之后在 `gradle/libs.versions.toml` 里只需维护一个版本号：

```toml
[versions]
qiny = "0.0.3"

[libraries]
qiny-player = { module = "io.github.qiny:qiny-player", version.ref = "qiny" }
qiny-native = { module = "io.github.qiny:qiny-native", version.ref = "qiny" }
qiny-media  = { module = "io.github.qiny:qiny-media",  version.ref = "qiny" }
qiny-usb    = { module = "io.github.qiny:qiny-usb",    version.ref = "qiny" }
```

模块脚本里写 `implementation(libs.qiny.player)` 即可；升级时只改 `qiny = "..."`。备选镜像地址：`https://raw.githubusercontent.com/Evilgodxu/Qiny-maven/main`（部分网络较慢）。

### 1. 添加依赖

**完整播放器（推荐）**：

```kotlin
dependencies {
    implementation("io.github.qiny:qiny-player:0.0.3")
}
```

**只离线解码无损音频（不创建 AudioTrack，也不创建播放器）**：

```kotlin
dependencies {
    implementation("io.github.qiny:qiny-native:0.0.3")   // 自研无损解码 + 容器解复用 + 重采样
}
```

**可选增强（按需加）**：

```kotlin
dependencies {
    implementation("io.github.qiny:qiny-media:0.0.3")    // 状态栏通知 + 锁屏/蓝牙控制 + 前台服务
    implementation("io.github.qiny:qiny-usb:0.0.3")      // USB 独占等时输出
    implementation("io.github.qiny:qiny-analysis:0.0.3") // 响度/ReplayGain + 频谱图（纯 JVM）
    implementation("io.github.qiny:qiny-tag:0.0.3")      // 元数据读写（纯 JVM）
}
```

配置上面第 0 步的远程 Maven 仓库后，上述坐标（或版本目录别名）即可直接按版本号引入。离线场景也可从 [GitHub Release v0.0.3](https://github.com/Evilgodxu/Qiny/releases/tag/v0.0.3) 下载 `qiny-maven-0.0.3.zip` 并解压到本地目录作为 Maven 仓库引入（同时声明 `mavenCentral()` 获取 Kotlin 协程等传递依赖），或执行 `./gradlew publishToMavenLocal` 后在消费方使用 `mavenLocal()`；也可直接 `implementation(project(":qiny-player"))` 复合构建引入。尚未发布到 Maven Central。

> **消费方 Kotlin 工具链要求**：Qiny 使用最新稳定版 Kotlin `2.5.0` 编译，类文件 Kotlin 元数据版本为 2.5。消费方请确保编译器为 Kotlin 2.5+（例如在消费方根 `build.gradle.kts` 的 `plugins` 中加入 `alias(libs.plugins.kotlin.jvm) version "2.5.0" apply false` 或 `id("org.jetbrains.kotlin.android") version "2.5.0" apply false`）。仅使用 AGP 内置 Kotlin 而不在构建 classpath 声明 KGP 时，部分 AGP 版本默认使用较低的内置编译器（如 2.2.0），会报元数据版本不兼容。

### 2. 最小播放示例

```kotlin
import android.content.Context
import io.github.qiny.core.engine.CoreEngineState
import io.github.qiny.player.QinyMediaItem
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.QinyPlayerConfig

// 建议在 Activity / ViewModel / Service 中持有并在 onDestroy / onCleared 中 release()
val player = QinyPlayer(context, QinyPlayerConfig(handleAudioFocus = true))

val queue = listOf(
    QinyMediaItem("track-1", "/sdcard/Music/song.flac", title = "第一首"),
    QinyMediaItem("track-2", "content://media/external/audio/media/123", title = "SAF 音频"),
    QinyMediaItem("track-3", "https://example.com/music/stream.m4a", title = "HTTP Range 在线流"),
)

player.setQueue(queue, startIndex = 0, startPositionUs = 0L, playWhenReady = true)
player.play()          // play 默认会请求音频焦点，焦点被拒时不强行抢播
player.pause()
player.seekTo(30_000_000L) // 单位：微秒
player.skipNext()
player.setShuffleEnabled(true)

// 观察状态（Compose 中配合 collectAsStateWithLifecycle）
kotlinx.coroutines.runBlocking {
    player.state.collect { s ->
        println("${s.playbackState} current=${s.currentItem?.title} pos=${s.positionUs}")
    }
}

player.release() // 任意线程调用、同步幂等完成清理
```

### 3. 独立使用自研无损解码器（可选模块 `qiny-native`，离线/自定义用途）

> 自研无损核位于可选模块 `qiny-native`（`io.github.qiny.nativecodec`），不引入则播放器默认只走平台解码器。

```kotlin
import io.github.qiny.nativecodec.LosslessAudioDecoder
import io.github.qiny.core.codec.PcmEncoding
import java.nio.ByteBuffer

val flacBytes: ByteArray = readYourFile()
val decoded = LosslessAudioDecoder.decodeAll(flacBytes)

println("decoder=${decoded.decoderName}, rate=${decoded.sampleRate}, ch=${decoded.channelCount}, encoding=${decoded.encoding}, frames=${decoded.frameCount}")
// decoded.pcm 为已裁掉编码器首尾延迟/填充的交错小端 PCM，解码核为自研无损核
```

也可以按流打开 `ContainerTrackOpener` 逐包处理（纯容器模块不再内置解码器，须显式传 `decoderFactory`）：

```kotlin
import io.github.qiny.codec.ContainerTrackOpener
import io.github.qiny.nativecodec.LosslessDecoderFactory

val opener = ContainerTrackOpener(
    openSource = { entry -> myOpenSource(entry.sourceKey) },
    decoderFactory = LosslessDecoderFactory, // 或任意 AudioDecoderPlugin / DecoderRegistry
)
val track = opener.open(io.github.qiny.core.engine.TimelineEntry("id", "source"))
// track.demuxer.read(packet)、track.decoder.decode(...) / writePcm(...)
track.close()
```

### 4. 接入自定义输出端或参数（ReplayGain / USB DAC / 外接声卡）

`QinyPlayerConfig` 暴露了清晰的扩展点：

- `sink: PcmOutputSink?`：实现自己的 PCM 写出端（例如 USB 独占 DAC 或 AAudio/Oboe 封装）。播放核心只依赖 `configure` / `write(pcm, gain)` / `play` / `pause` / `flush` 等通用方法，写不进时返回 0，引擎会挂起等待写唤醒或短间隔重试。
- `trackOpener: TrackOpener?`：替换容器解复用与解码入口（例如在线解密流或自定义协议源）。
- `outputParametersLoader: OutputParametersLoader`：为每个条目提供首个样本写出前必须落定的线性增益参数（默认 `1f`，可在此实现 ReplayGain 标签读取）。引擎的 `TransitionPlanner` 会提前预取下一项参数并在自然接续时原子提交。
- `decoderPlugins: List<AudioDecoderPlugin>`：解码器插件，排在内置平台解码器之前；默认为空，即只用平台解码器。
- `includeBuiltInDecoders: Boolean`：是否启用内置平台解码器（`PlatformDecoderFactory`：MediaCodec + 纯 Kotlin PCM/AIFF-C），默认 `true`。

更底层的纯 Kotlin 引擎（`CorePlaybackEngine` / `PlaybackCore` / `PlaybackPump`）位于 `:qiny-core`，不依赖 Android 框架，可直接用于自定义音频栈或 JVM 测试。

### 5. 可插拔解码器（默认平台 → 自研无损 → 第三方）

```kotlin
// 默认：只用平台 MediaCodec（+ 纯 Kotlin PCM/AIFF-C），不引入任何原生库
val platformOnly = QinyPlayer(context, QinyPlayerConfig())

// 接入自研无损核（需引入可选模块 qiny-native；它只是链上的一个普通插件）
val withNative = QinyPlayer(
    context,
    QinyPlayerConfig(decoderPlugins = listOf(LosslessDecoderFactory)),
)

// 接入第三方解码器：实现 AudioDecoderPlugin（即 ContainerDecoderFactory + name），不接管的格式返回 null
val plugin = object : AudioDecoderPlugin {
    override val name = "my-decoder"
    override fun create(format: AudioStreamFormat): DecoderAssembly? = myDecoderFor(format)
}
val custom = QinyPlayer(
    context,
    QinyPlayerConfig(
        decoderPlugins = listOf(LosslessDecoderFactory, plugin),
        includeBuiltInDecoders = true,   // false 则内置平台解码器退出，只用 decoderPlugins
    ),
)
```

链的顺序固定为「`decoderPlugins` 顺序 → 内置 `PlatformDecoderFactory`（可选）」，首个返回非空装配的插件生效；`LosslessDecoderFactory` 排在前面时会优先于平台解码器接管 FLAC/ALAC/APE/PCM/AIFF-C。支持 `DecoderRegistry` 的 `register` / `registerFirst` / `unregister` / `clear` 做运行期按名替换；`QinyDecoders.chain / offlineFactory / trackOpener` 供自定义装配复用。
- `includeBuiltInDecoders = false` 且无插件接管时，`ContainerTrackOpener` 会报“没有可用解码器”，不会悄悄回退平台解码。
- 不想用内置解复用与数据源时，仍可传入自定义 `TrackOpener` 完全接管整条解码链。

### 6. 可选模块用法

**USB 独占等时输出**（引入 `qiny-usb`）：

```kotlin
val usb = UsbAudioOutput(context, onStateChanged = { /* Disabled / AwaitingDevice / AwaitingPermission / Active */ })
val player = QinyPlayer(context, QinyPlayerConfig(sink = usb.sink))
usb.bind(player)      // 支持播放中接管、改道并回到原位置
usb.setEnabled(true)  // 申请 USB 权限并接管解码器；未授权时走系统授权框
```

- `UsbAudioOutput` 已把 `UsbExclusiveOutput`（权限/接入/拔出/归还）、`OutputSinkRouter`（共享 AudioTrack ↔ 独占自动回退）、`UsbExclusivePcmSink`（子槽打包、量化抖动、软件增益斜坡、设备档位重采样）接好。
- 需要自定义设备来源或选路时，可单独实现 `UsbExclusiveSession` / `UsbIsoStream` 注入 `UsbExclusivePcmSink`，或用 `OutputSinkRouter` 自行组合。
- `UsbAudioOutput.outputSpec` 与 `onBitPerfectStatusChanged` 给出写出规格与位完美核验结论。
- `qiny-usb` 依赖 `qiny-native` 获取重采样器（`PcmResampler`），因此引入 USB 模块时会同时带入 `libqiny_codec.so`。

**系统状态栏通知 + 锁屏 / 蓝牙控制**（引入 `qiny-media`，无 UI）：

```kotlin
// ① Application.onCreate() 里装一次配置：怎么拿宿主的播放器、通知小图标、点击入口
QinyMediaService.install(
    player = { app.player },
    notificationConfig = { context ->
        QinyNotificationConfig(
            smallIcon = R.drawable.ic_stat_qiny,                  // 状态栏小图标（宿主资源）
            contentIntent = PendingIntent.getActivity(...),       // 点击通知回播放页
            showStopAction = true,
        )
    },
    metadata = { state ->                                        // 可选：补封面/专辑/时长；默认取 title/artist
        state.currentItem?.let { item ->
            QinyMediaMetadata(title = item.title ?: item.mediaId, artist = item.artist)
        }
    },
    releasePlayerOnDestroy = false,
)

// ② 需要播放/控制时启动前台服务（Android 8+ 用 startForegroundService；Android 14+ 需在前台时机调用）
QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)

// ③ 如需直接操作，可 bindService 后用 QinyMediaService.LocalBinder 拿到 player / mediaBridge
```

- `QinyMediaService` 自动维护 `MediaSessionCompat`（播放/暂停/停止/上一首/下一首/拖动/按 mediaId 点播）、`PlaybackStateCompat`、`MediaMetadataCompat` 与 MediaStyle 通知：播放时自动 `startForeground`，暂停/停止时退出前台但保留通知，销毁时释放会话、通知与（按配置）播放器。
- 宿主不需要自己写 `MediaSession`、通知渠道、按钮 `PendingIntent`、前台服务切换；只需提供播放器、通知小图标与点击 `PendingIntent`，并在 Android 13+ 申请 `POST_NOTIFICATIONS` 运行时权限。
- 不用内置服务时，可在宿主自己的 Service 里使用 `QinyMediaBridge`（传入实现 `QinyForegroundHost` 的适配器即可），效果相同。
- `qiny-media` 清单已声明 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`、`POST_NOTIFICATIONS` 权限以及 `QinyMediaService`（`foregroundServiceType="mediaPlayback"`、`exported="false"`）。

**元数据读写**（引入 `qiny-tag`，纯 JVM）：

```kotlin
val snapshot = QinyTags.read(FileTagSource(file))     // fields / lyrics / cover / format
val updated = QinyTags.writeFile(
    file,
    TrackTagFields.build {
        put(TagField.TITLE, "新标题")
        put(TagField.REPLAY_GAIN_TRACK_GAIN, "-6.21 dB")
    },
    cover = jpegBytes,
)
```

- 支持 MP3（ID3v2.3/2.4）、FLAC、MP4/M4A、Ogg、APE、WAV、AIFF；无标签新建、缺项保留、空串清除、封面三态（`CoverUpdate.Keep / Set / Remove` 语义由 `cover` + `removeCover` 表达）。
- 自定义容器：实现 `TagFormatHandler` 注册进 `TagFormatRegistry`，传给 `QinyTags.writeBytes(..., registry = ...)` / `writeFile(..., registry = ...)`。

**响度 / ReplayGain 与频谱**（引入 `qiny-analysis`，纯 JVM）：

```kotlin
val opener = QinyDecoders.trackOpener(androidTrackSourceOpener(context), plugins = emptyList())
val analyzer = QinyAudioAnalyzer(opener)   // 解码器链可换；默认纯 Kotlin FFT 与 BS.1770 响度计
val gain = analyzer.measureLoudness(TimelineEntry("id", path))   // loudnessLufs / gainDb / peak
val spectrogram = analyzer.spectrogram(TimelineEntry("id", path)) { progress -> /* 0f..1f */ }
```

- 可替换点：`SpectrumTransform`（频谱变换核）、`LoudnessAnalyzer`（响度计工厂）、以及作为解码入口的 `TrackOpener`。
- `ReplayGain.kt` 提供 `formatReplayGainDb` / `parseReplayGainDb` / `replayGainLinear` / `replayGainTrackLinear` / `toTagValues()`，配合 `qiny-tag` 或 `outputParametersLoader` 使用。

## 权限与清单合并

`:qiny-player` 的清单声明了：

- `android.permission.INTERNET`：用于内置 `HTTP Range` 在线流随机读。
- `android.permission.WAKE_LOCK`：用于播放期间防止 CPU 休眠（`QinyPlayerConfig.handleWakeLock = false` 可关闭运行时获取）。

如果应用只做纯本地播放且希望精简权限，可在应用 `AndroidManifest.xml` 中移除：

```xml
<uses-permission android:name="android.permission.INTERNET" tools:node="remove" />
<uses-permission android:name="android.permission.WAKE_LOCK" tools:node="remove" />
```

移除 `WAKE_LOCK` 时请同时设置 `handleWakeLock = false`。

引入可选模块 `:qiny-media` 时会合并 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`、`POST_NOTIFICATIONS` 权限并注册前台服务 `QinyMediaService`（`exported="false"`）；不需要通知/前台播放时不要引这个模块即可。引入 `:qiny-usb` 时会合并 `<uses-feature android:name="android.hardware.usb.host" android:required="false" />`。

## 构建、测试与发布

环境要求：JDK 21、Android SDK（`compileSdk 37.2` / `platforms;android-37.2`）、NDK `30.0.36248370`、CMake `4.4.5`。

```bash
# JVM 单元测试（含纯 JVM core / analysis / tag 与 Android 模块 JVM 测试）
./gradlew testDebugUnitTest :qiny-core:test :qiny-analysis:test :qiny-tag:test

# Lint（要求 XML 0 error / 0 warning）
./gradlew lintDebug

# 构建 Release AAR / JAR（默认全 4 ABI）与示例 APK
./gradlew :qiny-codec:assembleRelease :qiny-native:assembleRelease :qiny-player:assembleRelease :qiny-usb:assembleRelease :qiny-media:assembleRelease :qiny-analysis:jar :qiny-tag:jar :app:assembleDebug

# 示例「轻音 Qiny Demo」发布版（全 ABI：armeabi-v7a / arm64-v8a / x86 / x86_64；默认未签名）
./gradlew :app:assembleRelease
# 需要签名时在根目录 local.properties（不入库）配置 KEYSTORE_PATH / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD
# （与忆潮共用同一 keystore，仅启用 v2 签名），产物为 app-release.apk；未配置时产物为 app-release-unsigned.apk

# 只构建部分 ABI（例如宿主只发 arm64-v8a + x86_64）
./gradlew :qiny-native:assembleRelease :qiny-usb:assembleRelease -Pqiny.abis=arm64-v8a,x86_64

# 真机/模拟器仪器测试（自包含合成音频，不需要手工 push 测试文件）
./gradlew :qiny-codec:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest

# 发布到本机 Maven 仓库（~/.m2/repository）
./gradlew publishToMavenLocal
```

测试夹具全部由 `tools/generate_fixtures.py` 通过数学信号合成并用 ffmpeg 编码生成（不依赖商业曲目）；重新生成需要本机安装 `ffmpeg` 并在 `PATH` 中（生成的二进制已随仓库提供，日常构建无需运行脚本）。

### 正式发布 Maven Central 前检查

1. `groupId = "io.github.qiny"` 与 POM 中 `url`/`scm` 已指向实际远程仓库 `https://github.com/Evilgodxu/Qiny`；若后续迁移组织或域名，需同步更新各模块 `build.gradle.kts` 的 POM 与坐标。
2. 在发布构建中加入 `signing`（`signing.keyId` / `signing.password` / `signing.keyFile` 或 in-memory key）与 Sonatype Central Portal 发布配置；当前脚本保持无密钥也能执行 `assembleRelease` 与 `publishToMavenLocal`，GitHub Release 附件由本地 Release 产物与 `publishToMavenLocal` 产物打包上传。

## 解耦来源与许可证

Qiny 的播放引擎骨架、容器解复用与自研无损 C++ 解码核抽取自 **忆潮音乐（EchoTide / YiChaoMusic）**，抽取基线提交为 `a5d24970`（抽离阶段未改动原项目；抽离后已同步在原项目修复 `flacStreamHeader` 位打包缺陷并补回归测试）。详细迁移映射与修复项见 [NOTICE.md](NOTICE.md) 和 [docs/DECOUPLING_AND_VERIFICATION.md](docs/DECOUPLING_AND_VERIFICATION.md)。

本项目以 **MIT License** 开源（完整文本见 [LICENSE](LICENSE)）。Qiny 的代码版权归原作者 Evilgodxu / 江寒 所有：可自由使用、修改、分发与商业使用（包括闭源分发），只需保留版权声明与许可声明。自研有损核与第三方 Fraunhofer FDK AAC 代码未纳入 Qiny，因此不涉及原项目的 FDK 第 7 条附加许可条款；第三方测试数据的来源与许可见 [NOTICE.md](NOTICE.md)。

