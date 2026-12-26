# 轻音 Qiny

> 自研无损解码 + 纯 Kotlin 轻量播放引擎，解耦为可全域复用的通用 Android 音频组件。
> 独立仓库统一维护，面向所有开发者开放。

[English](README_EN.md) · [解耦与验证报告](docs/DECOUPLING_AND_VERIFICATION.md) · [架构说明](docs/ARCHITECTURE.md) · [贡献指南](CONTRIBUTING.md)

![轻音 Qiny 示例在模拟器运行](docs/images/qiny-demo.png)

## 特性一览

- **自研无损解码核（C++23，无第三方 FDK）**：`FLAC`、`ALAC`、`APE`、线性 `PCM`（WAV 8/16/24/32-bit、Float32/64、大小端）、`AIFF` 及 `AIFF-C`（µ-law / A-law / IMA4）。
- **平台解码补齐与回退**：`MP3`、`AAC`、`Opus`、`Vorbis`、`AMR` 等通过系统 `MediaCodec` 解码；自研无损首帧失败可按 `DecoderPriority` 自动回退平台解码器。
- **10 类容器解复用（纯 Kotlin）**：FLAC、WAV、AIFF、APE、MP4/M4A（含分片 MP4）、Ogg（FLAC/Opus/Vorbis）、Matroska（MKV）、MP3、ADTS AAC、AMR。
- **轻量通用播放引擎**：命令串行化循环、不可变时间线（`OFF` / `ALL` / `ONE` 循环）、提前输出参数闸门（每轨独立线性增益 / ReplayGain 扩展位）、首尾编码延迟/填充裁剪、淡入淡出、队列增删改与不打断当前曲目的随机排序。
- **Android 开箱即用能力**：`AudioTrack` 浮点输出、音频焦点（丢失暂停/恢复、瞬态 duck 闪避）、拔出耳机/蓝牙断开自动暂停、CPU `WakeLock`（可关）、`content://` / `file://` / 本地路径 / `HTTP Range` 在线流数据源。
- **双 ABI + 低门槛系统要求**：`arm64-v8a` 与 `x86_64`（支持手机与模拟器），`minSdk = 26`（Android 8.0）。
- **不绑定宿主业务**：不依赖任何曲库模型、`DataStore`、UI 框架、崩溃日志组件或特定输出路由，核心引擎模块为**纯 JVM Kotlin**，可跑纯 JVM 单测。
- **原生友好 R8**：自带 `consumer-rules.pro` 保护 JNI 入口，消费方开启 R8 全模式/混淆可直接构建运行。

## 模块与坐标

| 模块 | 类型 | Maven 坐标 | 适用场景 |
| --- | --- | --- | --- |
| `:qiny-core` | 纯 Kotlin/JVM JAR | `io.github.qiny:qiny-core:0.0.1` | 纯播放状态机、时间线、自定义解码/输出管线的嵌入式集成 |
| `:qiny-codec` | Android AAR（含 `libqiny_codec.so`） | `io.github.qiny:qiny-codec:0.0.1` | 单独使用自研无损解码、解复用、离线转码/波形分析、原生重采样 |
| `:qiny-player` | Android AAR | `io.github.qiny:qiny-player:0.0.1` | 一键接入完整播放器（推荐大多数 App 使用，传递依赖前两个模块） |
| `:app` | 示例 APK | — | Compose 演示，支持内置样例、SAF 本地选曲、自动播放验证 |

> **发布状态说明**：`0.0.1` 为 Qiny 首个正式发布版本（仓库：<https://github.com/Evilgodxu/Qiny>，Release 标签 `v0.0.1`）。Release 页面附三个模块的制品（JAR/AAR、`-sources.jar`）、按 Maven 目录结构打包的 `qiny-maven-0.0.1.zip` 及示例 APK `qiny-sample-0.0.1-debug.apk`。**尚未发布到 Maven Central**（需要 GPG 签名与 Sonatype Central Portal 凭据）；接入方可直接下载 Release 附件（AAR/JAR 放入 `libs/` 并配 `flatDir` 或解压本地 Maven 仓库）、使用 `mavenLocal()`、`includeBuild` 复合构建或直接 project 依赖，发布到 Maven Central 或 GitHub Packages 的步骤见下文「发布」。

## 快速接入

### 1. 添加依赖

**完整播放器（推荐）**：

```kotlin
dependencies {
    implementation("io.github.qiny:qiny-player:0.0.1")
}
```

**只离线解码无损音频（不创建 AudioTrack）**：

```kotlin
dependencies {
    implementation("io.github.qiny:qiny-codec:0.0.1")
}
```

上述坐标在发布到 Maven Central 后可直接使用。当前 `0.0.1` 可从 [GitHub Release v0.0.1](https://github.com/Evilgodxu/Qiny/releases/tag/v0.0.1) 下载 `qiny-maven-0.0.1.zip` 并解压到本地目录作为 Maven 仓库引入（同时声明 `mavenCentral()` 获取 Kotlin 协程等传递依赖），或执行 `./gradlew publishToMavenLocal` 后在消费方使用 `mavenLocal()`；也可直接 `implementation(project(":qiny-player"))` 复合构建引入。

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

### 3. 独立使用自研无损解码器（离线/自定义用途）

```kotlin
import io.github.qiny.codec.LosslessAudioDecoder
import io.github.qiny.core.codec.PcmEncoding
import java.nio.ByteBuffer

val flacBytes: ByteArray = readYourFile()
val decoded = LosslessAudioDecoder.decodeAll(flacBytes)

println("decoder=${decoded.decoderName}, rate=${decoded.sampleRate}, ch=${decoded.channelCount}, encoding=${decoded.encoding}, frames=${decoded.frameCount}")
// decoded.pcm 为已裁掉编码器首尾延迟/填充的交错小端 PCM，解码核为自研无损核
```

也可以按流打开 `ContainerTrackOpener` 逐包处理（适合大文件或分块转码）：

```kotlin
import io.github.qiny.codec.ContainerTrackOpener
import io.github.qiny.codec.LosslessDecoderFactory

val opener = ContainerTrackOpener(openSource = { entry -> myOpenSource(entry.sourceKey) })
val track = opener.open(io.github.qiny.core.engine.TimelineEntry("id", "source"))
// track.demuxer.read(packet)、track.decoder.decode(...) / writePcm(...)
track.close()
```

### 4. 接入自定义输出端或参数（ReplayGain / USB DAC / 外接声卡）

`QinyPlayerConfig` 暴露了清晰的扩展点：

- `sink: PcmOutputSink?`：实现自己的 PCM 写出端（例如 USB 独占 DAC 或 AAudio/Oboe 封装）。播放核心只依赖 `configure` / `write(pcm, gain)` / `play` / `pause` / `flush` 等通用方法，写不进时返回 0，引擎会挂起等待写唤醒或短间隔重试。
- `trackOpener: TrackOpener?`：替换容器解复用与解码入口（例如在线解密流或自定义协议源）。
- `outputParametersLoader: OutputParametersLoader`：为每个条目提供首个样本写出前必须落定的线性增益参数（默认 `1f`，可在此实现 ReplayGain 标签读取）。引擎的 `TransitionPlanner` 会提前预取下一项参数并在自然接续时原子提交。
- `decoderPriority`：`NATIVE_FIRST`（默认，自研无损优先、平台回退）或 `PLATFORM_FIRST`。

更底层的纯 Kotlin 引擎（`CorePlaybackEngine` / `PlaybackCore` / `PlaybackPump`）位于 `:qiny-core`，不依赖 Android 框架，可直接用于自定义音频栈或 JVM 测试。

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

## 构建、测试与发布

环境要求：JDK 21、Android SDK（`compileSdk 37.2` / `platforms;android-37.2`）、NDK `30.0.16248370`、CMake `4.4.5`。

```bash
# JVM 单元测试（含纯 JVM :qiny-core 与 Android 模块 JVM 测试）
./gradlew testDebugUnitTest :qiny-core:test

# Lint（要求 XML 0 error / 0 warning）
./gradlew lintDebug

# 构建 Release AAR（双 ABI）与示例 Debug APK
./gradlew :qiny-codec:assembleRelease :qiny-player:assembleRelease :app:assembleDebug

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

本项目以 **GNU Affero General Public License v3.0（AGPL-3.0）** 开源（源自 AGPL-3.0 项目的衍生代码，完整文本见 [LICENSE](LICENSE)）。自研有损核与第三方 Fraunhofer FDK AAC 代码未纳入 Qiny，因此不需要原项目的 FDK 第 7 条附加许可条款。

> **商业/闭源应用提示**：AGPL-3.0 要求分发（含网络服务交互特定条款）时向接收者提供相同许可证下的完整源码。若希望以闭源方式分发应用，建议先评估自身合规义务，或由原作者在有权处置版权的前提下提供单独的商业授权。
