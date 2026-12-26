# Qiny (轻音)

A reusable Android audio playback library: a lightweight pure-Kotlin playback engine with pluggable decoders, plus optional modules for self-developed native lossless decoding, media notifications, USB exclusive (isochronous) output, metadata tags, and loudness / ReplayGain / spectrogram analysis.

[中文文档](README.md) · [Architecture](docs/ARCHITECTURE.md) · [Changelog](CHANGELOG.md)

## Modules (0.0.3)

| Module | Packaging | Coordinate | When to include |
| --- | --- | --- | --- |
| `qiny-core` | Pure JVM JAR | `io.github.qiny:qiny-core:0.0.3` | **Required base**: playback state machine, timeline, decoder plugin SPI (`AudioDecoderPlugin` / `DecoderRegistry`) |
| `qiny-codec` | Android AAR (no `.so`) | `io.github.qiny:qiny-codec:0.0.3` | **Required with player**: 10 container demuxers, `ContainerTrackOpener` (explicit `decoderFactory` required), PCM utilities, pure-Kotlin PCM / AIFF-C decoders |
| `qiny-player` | Android AAR (no `.so`) | `io.github.qiny:qiny-player:0.0.3` | **Required for playback**: `QinyPlayer`, AudioTrack output, focus / WakeLock / data sources, `PlatformDecoderFactory` (default: MediaCodec + pure-Kotlin PCM/AIFF-C), `QinyDecoders` |
| `qiny-native` | **Optional** Android AAR (`libqiny_codec.so`, 4 ABIs) | `io.github.qiny:qiny-native:0.0.3` | Self-developed lossless decoders (FLAC/ALAC/APE/PCM/AIFF-C), resampler, offline `LosslessAudioDecoder`, `LosslessDecoderFactory` plugin |
| `qiny-media` | **Optional** Android AAR | `io.github.qiny:qiny-media:0.0.3` | `MediaSession` + MediaStyle status-bar notification + media foreground service (`QinyMediaService` / `QinyMediaBridge`); no UI |
| `qiny-usb` | **Optional** Android AAR (`libqiny_usb.so`, 4 ABIs) | `io.github.qiny:qiny-usb:0.0.3` | USB Audio exclusive isochronous output (UAC1/UAC2, bit-perfect verification, `UsbAudioOutput`); depends on `qiny-native` for resampling |
| `qiny-analysis` | **Optional** pure JVM JAR | `io.github.qiny:qiny-analysis:0.0.3` | BS.1770 loudness / ReplayGain / spectrogram; pluggable `TrackOpener`, `SpectrumTransform`, `LoudnessAnalyzer` |
| `qiny-tag` | **Optional** pure JVM JAR | `io.github.qiny:qiny-tag:0.0.3` | Metadata read/write (MP3/ID3v2, FLAC, MP4/M4A, Ogg, APEv2, WAV, AIFF) with pluggable `TagFormatRegistry` |

> Version `0.0.3` is the current release (repository: <https://github.com/Evilgodxu/Qiny>, tag `v0.0.3`). Release assets include every module's JAR/AAR and `-sources.jar`, a Maven-layout bundle `qiny-maven-0.0.3.zip`, and the all-ABI sample APK `qiny-sample-0.0.3-release.apk`. Qiny is **not published to Maven Central yet**; use the online Maven repository `https://evilgodxu.github.io/Qiny-maven/` (or its raw mirror `https://raw.githubusercontent.com/Evilgodxu/Qiny-maven/main`), the Release `qiny-maven` zip bundle, `mavenLocal()`, an `includeBuild` composite build, or project dependencies.
>
> Qiny is compiled with Kotlin `2.5.0` (metadata 2.5). Consumer builds need Kotlin compiler / KGP 2.5+ on the classpath.

## Quick start

Online Maven repository (public, hosted at <https://github.com/Evilgodxu/Qiny-maven>) — add once in `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        maven { url = uri("https://evilgodxu.github.io/Qiny-maven/") }
        google()
        mavenCentral()
    }
}
```

Then manage just the version in `gradle/libs.versions.toml`:

```toml
[versions]
qiny = "0.0.3"

[libraries]
qiny-player = { module = "io.github.qiny:qiny-player", version.ref = "qiny" }
qiny-native = { module = "io.github.qiny:qiny-native", version.ref = "qiny" }
qiny-media  = { module = "io.github.qiny:qiny-media",  version.ref = "qiny" }
```

Or declare versioned coordinates directly in `dependencies`:

```kotlin
dependencies {
    implementation("io.github.qiny:qiny-player:0.0.3")   // platform decoders by default, no native .so
    implementation("io.github.qiny:qiny-native:0.0.3")   // optional: self-developed lossless plugin
    implementation("io.github.qiny:qiny-media:0.0.3")    // optional: media notification + foreground service
}
```

```kotlin
// Default: platform decoders only (MediaCodec + pure-Kotlin PCM/AIFF-C)
val platformOnly = QinyPlayer(context, QinyPlayerConfig())

// With the self-developed lossless plugin (qiny-native) + any third-party AudioDecoderPlugin
val player = QinyPlayer(
    context,
    QinyPlayerConfig(
        decoderPlugins = listOf(LosslessDecoderFactory, myThirdPartyPlugin),
        includeBuiltInDecoders = true, // false = only decoderPlugins
    ),
)

player.setQueue(listOf(QinyMediaItem("1", "/path/to/song.flac", title = "Track 1")), playWhenReady = true)
```

Offline lossless decoding (requires `qiny-native`, package `io.github.qiny.nativecodec`):

```kotlin
val decoded = io.github.qiny.nativecodec.LosslessAudioDecoder.decodeAll(flacFileBytes)
```

Media notification (requires `qiny-media`): call `QinyMediaService.install(...)` in `Application.onCreate()` with a player provider, `QinyNotificationConfig(smallIcon = ..., contentIntent = ...)`, then `QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)` when playback starts. The host still requests the `POST_NOTIFICATIONS` runtime permission on Android 13+.

## ABI

- Native modules (`qiny-native`, `qiny-usb`) build all four ABIs by default: `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`, and package them into the AAR.
- Consumer apps choose what goes into the APK via their own `ndk.abiFilters` or `splits.abi`.
- Composite/source builds can trim the library build with the Gradle property `qiny.abis=arm64-v8a,x86_64` (in the root `gradle.properties` or `-Pqiny.abis=...`).

## Permissions

- `qiny-player` merges `INTERNET` (HTTP Range streaming) and `WAKE_LOCK` (set `handleWakeLock = false` to opt out; remove with `tools:node="remove"` if desired).
- `qiny-media` merges `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS` and declares the non-exported `QinyMediaService` (`foregroundServiceType="mediaPlayback"`).

## Build & test

Requirements: JDK 21, Android SDK Platform 37.2, NDK `30.0.16248370`, CMake `4.4.5`.

```bash
./gradlew :qiny-core:test :qiny-analysis:test :qiny-tag:test testDebugUnitTest
./gradlew lintDebug
./gradlew :qiny-codec:assembleRelease :qiny-native:assembleRelease :qiny-player:assembleRelease :qiny-usb:assembleRelease :qiny-media:assembleRelease :qiny-analysis:jar :qiny-tag:jar :app:assembleDebug
./gradlew :app:assembleRelease   # sample "轻音 Qiny Demo", all 4 ABIs
./gradlew :qiny-native:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest
./gradlew publishToMavenLocal
```

## License

Licensed under the **MIT License** (Copyright (c) 2026 Evilgodxu / 江寒). See [LICENSE](LICENSE). Qiny does **not** bundle Fraunhofer FDK AAC or any third-party lossy codec sources; third-party test data notices are listed in [NOTICE.md](NOTICE.md).