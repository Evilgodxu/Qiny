# Qiny (轻音)

A reusable Android audio playback component combining self-developed lossless decoders (C++23, zero FDK dependency) with a lightweight pure-Kotlin playback engine.

[中文文档](README.md) · [Architecture](docs/ARCHITECTURE.md) · [Extraction & Verification Report](docs/DECOUPLING_AND_VERIFICATION.md)

## Why Qiny?

Qiny extracts and decouples the playback engine and self-developed lossless decoders from **EchoTide / YiChaoMusic** into an independent, business-agnostic library:

- **Native lossless cores**: FLAC, ALAC, APE, linear PCM (8/16/24/32-bit, Float32/64, endian-aware), AIFF, AIFF-C (µ-law, A-law, IMA4 ADPCM).
- **Demuxers (pure Kotlin)**: FLAC, WAV, AIFF, APE, MP4 (incl. fragmented MP4), Ogg, Matroska, MP3, ADTS AAC, AMR.
- **Lossy via platform**: MP3, AAC, Opus, Vorbis and AMR use system `MediaCodec`, with automatic fallback policies (`NATIVE_FIRST` / `PLATFORM_FIRST`).
- **Engine**: serialized command loop, immutable timeline (`OFF`/`ALL`/`ONE`), per-track linear gain gate (`OutputParametersLoader` for ReplayGain), encoder delay/padding trimming, fade in/out, gapless natural advance, queue editing and non-interrupting shuffle.
- **Android ready**: float `AudioTrack` output, audio focus handling (pause/resume/duck), becoming-noisy auto-pause, CPU `WakeLock` (toggleable), file / `content://` / HTTP Range data sources.
- **Targets**: `minSdk 26` (Android 8.0), ABIs `arm64-v8a` and `x86_64`. Ships `consumer-rules.pro` for R8 JNI safety.

## Modules

| Module | Packaging | Coordinate | Use case |
| --- | --- | --- | --- |
| `qiny-core` | JVM JAR | `io.github.qiny:qiny-core:0.0.1` | Pure Kotlin engine, timeline, codec/sink SPIs |
| `qiny-codec` | Android AAR (`libqiny_codec.so`) | `io.github.qiny:qiny-codec:0.0.1` | Standalone lossless decoding, demuxing, native resampling |
| `qiny-player` | Android AAR | `io.github.qiny:qiny-player:0.0.1` | Drop-in `QinyPlayer` (transitively includes the two above) |

> Version `0.0.1` is the first public release (repository: <https://github.com/Evilgodxu/Qiny>, tag `v0.0.1`). The Release page provides module JAR/AAR artifacts, `-sources.jar` files, a Maven-layout bundle `qiny-maven-0.0.1.zip`, and the sample APK `qiny-sample-0.0.1-debug.apk`. It is **not yet published to Maven Central** (which requires GPG signing and Sonatype Central Portal credentials); consume it by downloading the Release artifacts (or extracting `qiny-maven-0.0.1.zip` into a local Maven directory and adding it to `repositories`), using `mavenLocal()`, an `includeBuild` composite build, or a direct project dependency.
>
> Consumer toolchain requirement: Qiny is compiled with Kotlin `2.5.0` (metadata 2.5). Ensure your consumer build has KGP / Kotlin compiler 2.5+ on the build classpath (e.g. `id("org.jetbrains.kotlin.android") version "2.5.0" apply false` or `alias(libs.plugins.kotlin.jvm) version "2.5.0" apply false` in the root `build.gradle.kts`). AGP built-in Kotlin alone may default to an older compiler (e.g. 2.2.0) and reject 2.5 metadata.

## Quick start

```kotlin
// build.gradle.kts
implementation("io.github.qiny:qiny-player:0.0.1") // or unpack qiny-maven-0.0.1.zip into a local Maven repo / use mavenLocal() or composite build
```

```kotlin
val player = QinyPlayer(context, QinyPlayerConfig(handleAudioFocus = true))

player.setQueue(
    listOf(
        QinyMediaItem("1", "/path/to/song.flac", title = "Track 1"),
        QinyMediaItem("2", "content://media/.../2", title = "Track 2"),
        QinyMediaItem("3", "https://host/stream.m4a", title = "Stream"),
    ),
    startIndex = 0,
    playWhenReady = true,
)

// Observe player.state (StateFlow<QinyPlayerState>) and player.audioInfo (StateFlow<QinyAudioInfo?>)
player.seekTo(10_000_000L)
player.pause()
player.play()
player.release() // synchronous and idempotent from any thread
```

Decode lossless files offline without an `AudioTrack`:

```kotlin
val decoded = io.github.qiny.codec.LosslessAudioDecoder.decodeAll(flacFileBytes)
// decoded.pcm is interleaved little-endian PCM in decoded.encoding (trimmed to exact source frames)
```

## Permissions

The player manifest merges `INTERNET` (for HTTP Range streaming) and `WAKE_LOCK`. For local-only apps you can strip them with `tools:node="remove"` (set `handleWakeLock = false` if removing `WAKE_LOCK`).

## Build & test

Requirements: JDK 21, Android SDK Platform 37.2, NDK `30.0.16248370`, CMake `4.4.5`.

```bash
./gradlew testDebugUnitTest :qiny-core:test lintDebug
./gradlew :qiny-codec:assembleRelease :qiny-player:assembleRelease :app:assembleDebug
./gradlew :qiny-codec:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest
./gradlew publishToMavenLocal
```

## License

Licensed under the **MIT License** (Copyright (c) 2026 Evilgodxu). Qiny is an independent release of code owned by its author: you may use, modify, distribute and sell it freely — including in closed-source commercial apps — provided the copyright notice and this permission notice are retained. Does **not** bundle Fraunhofer FDK AAC or any third-party lossy codec sources; third-party test data notices are listed in [NOTICE.md](NOTICE.md). See [LICENSE](LICENSE).
