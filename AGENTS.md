# Qiny（轻音）项目约定

适用于本仓库。Qiny 是独立的通用 Android 音频播放库与无损解码库，不是任何单一音乐 App 的内部模块。

## 模块与边界

- 单仓库包含三个必选库模块、五个独立可选模块和一个示例 App：`rootProject.name = "Qiny"`，坐标 `io.github.qiny:qiny-*:0.0.1`，版本统一在根 `build.gradle.kts` 维护。
- `:qiny-core`：纯 Kotlin/JVM（`java-library` + `org.jetbrains.kotlin.jvm`），包根 `io.github.qiny.core`，只依赖 `kotlinx-coroutines-core`。禁止引入 `android.*` / `androidx.*` 与任何业务模型、DataStore、UI 或日志库。含解码器插件 SPI（`AudioDecoderPlugin` / `DecoderRegistry`）。
- `:qiny-codec`：Android 库（namespace `io.github.qiny.codec`），**纯 Kotlin，无任何原生库与自研解码核**：10 类容器解复用、`ContainerTrackOpener`（`decoderFactory` 必填，不设默认解码器）、PCM 转换工具、纯 Kotlin PCM / AIFF-C 回退解码器、各容器 specific config。不得依赖 `:qiny-player` / `:qiny-native`。
- `:qiny-native`（可选）：Android 库（namespace `io.github.qiny.nativecodec`），`api` 依赖 core 与 codec；自研无损解码核（FLAC/ALAC/APE/PCM/AIFF-C）与重采样原生库 `libqiny_codec.so`、`LosslessAudioDecoder` 离线入口、`LosslessDecoderFactory`（`AudioDecoderPlugin`，name=`qiny.native-lossless`）。原生代码在 `qiny-native/src/main/cpp/qiny_codec`。
- `:qiny-player`：Android 库（namespace `io.github.qiny.player`），`api` 依赖 core 与 codec（**不依赖 `:qiny-native`，默认产物无 `.so`**），提供 `QinyPlayer`、`AudioTrack` 输出、音频焦点/WakeLock/数据源、`PlatformDecoderFactory`（默认内置平台解码器：MediaCodec + 纯 Kotlin PCM/AIFF-C）、`QinyDecoders`（插件链装配）与 `refreshOutputRoute` / `takeoverExclusive` 可换路接口。默认 `decoderPlugins` 为空 = 仅平台解码；自研核与第三方解码器都通过 `AudioDecoderPlugin` 接入。
- `:qiny-media`（可选）：Android 库（namespace `io.github.qiny.media`），`api` 依赖 `:qiny-player` + `androidx.media:media`；`QinyMediaService`（前台服务，清单已声明 `mediaPlayback` 类型与 `FOREGROUND_SERVICE*`/`POST_NOTIFICATIONS` 权限）、`QinyMediaBridge`（MediaSessionCompat + MediaMetadataCompat + PlaybackStateCompat + MediaStyle 通知）、`QinyNotificationConfig` / `QinyMediaMetadata`、`QinyMediaStateMapper`（纯映射）。不做 UI；通知小图标与 contentIntent 由宿主提供。
- `:qiny-usb`（可选）：Android 库（namespace `io.github.qiny.usb`），`api` 依赖 core/native/player（经 native 传递 codec）；USB Audio 独占等时输出（UAC1/UAC2、`libqiny_usb.so` 等时核、`UsbAudioOutput` 一站式装配）。原生代码在 `qiny-usb/src/main/cpp/qiny_usb`。不得被 core/codec/native/player/media 反向依赖。
- `:qiny-analysis`（可选）：纯 JVM（`java-library` + `org.jetbrains.kotlin.jvm`），包根 `io.github.qiny.analysis`，只依赖 core 与协程；纯 Kotlin 的 BS.1770 响度 / ReplayGain 与频谱图，解码走 `TrackOpener`，`SpectrumTransform` / `LoudnessAnalyzer` 为可替换接口。禁止引入 Android 依赖。
- `:qiny-tag`（可选）：纯 JVM（`java-library` + `org.jetbrains.kotlin.jvm`），包根 `io.github.qiny.tag`，零第三方依赖；MP3/ID3v2、FLAC、MP4/M4A、Ogg、APE、WAV、AIFF 标签读写与 `TagFormatRegistry` 可替换处理器。禁止引入 Android 依赖。
- 包根与目录一致，禁止跨模块同包分裂（split package）。

## 技术栈与构建

- JDK 21、`compileSdk 37` + `compileSdkMinor 2`、`minSdk 26`、`targetSdk 37`、AGP 9.5.3、Kotlin 2.5.0、协程 1.11.0；版本只在 `gradle/libs.versions.toml` 维护。
- 四个带 Kotlin 源码的库模块与 `:qiny-tag` 均开启 `allWarningsAsErrors = true`，不保留弃用/未消费 `runCatching` 返回值警告（收尾用 `io.github.qiny.core.util.ignoreFailure`）。
- NDK `30.0.16248370`、CMake `4.4.5`、C++23（`CXX_EXTENSIONS OFF`）。原生代码分别在 `qiny-native/src/main/cpp/qiny_codec` 与 `qiny-usb/src/main/cpp/qiny_usb`；`-mno-outline-atomics` 只允许在 `ANDROID_ABI` 以 `arm` 开头时添加（x86_64 不支持）。
- ABI：原生模块（`:qiny-native` / `:qiny-usb`）默认构建 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64` 全 4 个 ABI 并打入 AAR，消费方 App 用自己的 `ndk.abiFilters` / `splits.abi` 决定进 APK 的 ABI；从源码/复合构建时用 Gradle 属性 `qiny.abis`（逗号分隔，默认全 4 个）裁剪本库构建，模块内统一通过 `qinyAbis()` 读取，禁止再写死两个 ABI。`:app` 发布构建显式指定全 4 ABI。`-mno-outline-atomics` 只允许在 `ANDROID_ABI` 以 `arm` 开头时添加（x86_64 不支持，已在 CMake 里按 ABI 判断）。

## JNI、原生库与 R8

- `NativeCodec` 在 `io.github.qiny.nativecodec`，`NativeResampler` 在 `io.github.qiny.nativecodec.resample`（模块 `:qiny-native`）；JNI 符号前缀分别为 `Java_io_github_qiny_nativecodec_NativeCodec_` 和 `Java_io_github_qiny_nativecodec_resample_NativeResampler_`，由 `qiny-native/src/main/cpp/qiny_codec/export.map` 白名单导出。改动类/包名或新增 `external fun` 时同步改 `jni_bridge.cpp`、`export.map` 与 Kotlin 声明。
- `UsbIsoNative` 在 `io.github.qiny.usb`（模块 `:qiny-usb`）；JNI 符号前缀 `Java_io_github_qiny_usb_UsbIsoNative_`，由 `qiny-usb/src/main/cpp/qiny_usb/export.map` 导出。
- 任何含 `external` 方法的类必须加入对应模块 `consumer-rules.pro` 的 `-keep` 规则（`qiny-native` 保护上述两个类，`qiny-usb` 保护 `UsbIsoNative`），并定期用 R8 Release 外部消费方验证。
- Kotlin 位运算注意：`shl`/`ushr`/`or` 为同级左结合中缀函数，组合位打包必须逐项加括号（参考 `SystemDecoderSpecs.flacStreamHeader` 与 `FlacStreamHeaderTest`）。

## 测试与交付门禁

- 常用命令：
  - `./gradlew :qiny-core:test :qiny-analysis:test :qiny-tag:test testDebugUnitTest`
  - `./gradlew lintDebug`（核对 `build/reports/lint-results-*.xml` 0 error / 0 warning）
  - `./gradlew :qiny-codec:assembleRelease :qiny-native:assembleRelease :qiny-player:assembleRelease :qiny-usb:assembleRelease :qiny-media:assembleRelease :qiny-analysis:jar :qiny-tag:jar :app:assembleDebug`
  - `./gradlew :qiny-native:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest`
  - `./gradlew publishToMavenLocal`
- 测试方法名可用反引号中文，但在 `minSdk 26` 下不能含空格（空格用 `_`），否则 D8 报 `prior to DEX version 040` 错。
- 测试音频用 `tools/generate_fixtures.py` 数学合成（需外部 ffmpeg 生成编码文件，产物入库后日常构建不依赖 ffmpeg）；禁止提交商业曲目及派生音频。
- 外部本地样本缺失用 `Assume.assumeTrue` 显式跳过；仪器测试核对 XML `tests > 0` 且 `failures = errors = 0`。
- 发布签名：`app` 的 release 从根目录 `local.properties`（已忽略、严禁提交）读取 `KEYSTORE_PATH` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，与忆潮共用 `jh.keystore`（仅 v2 签名）；缺省时 release 不签名以保证 CI 可构建；签名后产物是 `app-release.apk`，未签名为 `app-release-unsigned.apk`，发布附件使用签名产物。
- 许可证为 `MIT`（版权归原作者 Evilgodxu / 江寒，代码派生自忆潮音乐）；第三方代码与测试数据出处登记在 `NOTICE.md`。未经所有者明确要求不执行 `git commit`、推送或创建远程仓库；严禁提交 `local.properties` 中的签名密码。
