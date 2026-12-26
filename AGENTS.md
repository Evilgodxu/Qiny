# Qiny（轻音）项目约定

适用于本仓库。Qiny 是独立的通用 Android 音频播放库与无损解码库，不是任何单一音乐 App 的内部模块。

## 模块与边界

- 单仓库包含三个对外库模块和一个示例 App：`rootProject.name = "Qiny"`，坐标 `io.github.qiny:qiny-*:0.0.1`，版本统一在根 `build.gradle.kts` 维护。
- `:qiny-core`：纯 Kotlin/JVM（`java-library` + `org.jetbrains.kotlin.jvm`），包根 `io.github.qiny.core`，只依赖 `kotlinx-coroutines-core`。禁止引入 `android.*` / `androidx.*` 与任何业务模型、DataStore、UI 或日志库。
- `:qiny-codec`：Android 库（namespace `io.github.qiny.codec`），自研无损核（FLAC/ALAC/APE/PCM/AIFF-C）与重采样原生库 `libqiny_codec.so`、10 类容器解复用、离线 `LosslessAudioDecoder`。禁止引入第三方 FDK 或自研有损 MP3/Opus/AAC 核；不得依赖 `:qiny-player`。
- `:qiny-player`：Android 库（namespace `io.github.qiny.player`），`api` 依赖 core 与 codec，提供 `QinyPlayer`、`AudioTrack` 输出、MediaCodec 有损与回退、音频焦点/WakeLock/数据源。
- 包根与目录一致，禁止跨模块同包分裂（split package）。

## 技术栈与构建

- JDK 21、`compileSdk 37` + `compileSdkMinor 2`、`minSdk 26`、`targetSdk 37`、AGP 9.5.3、Kotlin 2.5.0、协程 1.11.0；版本只在 `gradle/libs.versions.toml` 维护。
- 三个库模块 `allWarningsAsErrors = true`，不保留弃用/未消费 `runCatching` 返回值警告（收尾用 `io.github.qiny.core.util.ignoreFailure`）。
- NDK `30.0.16248370`、CMake `4.4.5`、C++23（`CXX_EXTENSIONS OFF`）。原生代码在 `qiny-codec/src/main/cpp/qiny_codec`；`-mno-outline-atomics` 只允许在 `ANDROID_ABI` 以 `arm` 开头时添加（x86_64 不支持）。
- ABI 固定支持 `arm64-v8a` 与 `x86_64`（手机与模拟器通用）。

## JNI、原生库与 R8

- `NativeCodec` 在 `io.github.qiny.codec`，`NativeResampler` 在 `io.github.qiny.codec.resample`；JNI 符号前缀分别为 `Java_io_github_qiny_codec_NativeCodec_` 和 `Java_io_github_qiny_codec_resample_NativeResampler_`，由 `export.map` 白名单导出。改动类/包名或新增 `external fun` 时同步改 `jni_bridge.cpp`、`export.map` 与 Kotlin 声明。
- 任何含 `external` 方法的类必须加入 `qiny-codec/consumer-rules.pro` 的 `-keep` 规则，并定期用 R8 Release 外部消费方验证。
- Kotlin 位运算注意：`shl`/`ushr`/`or` 为同级左结合中缀函数，组合位打包必须逐项加括号（参考 `SystemDecoderSpecs.flacStreamHeader` 与 `FlacStreamHeaderTest`）。

## 测试与交付门禁

- 常用命令：
  - `./gradlew :qiny-core:test testDebugUnitTest`
  - `./gradlew lintDebug`（核对 `build/reports/lint-results-*.xml` 0 error / 0 warning）
  - `./gradlew :qiny-codec:assembleRelease :qiny-player:assembleRelease :app:assembleDebug`
  - `./gradlew :qiny-codec:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest`
  - `./gradlew publishToMavenLocal`
- 测试方法名可用反引号中文，但在 `minSdk 26` 下不能含空格（空格用 `_`），否则 D8 报 `prior to DEX version 040` 错。
- 测试音频用 `tools/generate_fixtures.py` 数学合成（需外部 ffmpeg 生成编码文件，产物入库后日常构建不依赖 ffmpeg）；禁止提交商业曲目及派生音频。
- 外部本地样本缺失用 `Assume.assumeTrue` 显式跳过；仪器测试核对 XML `tests > 0` 且 `failures = errors = 0`。
- 许可证为 `MIT`（版权归原作者 Evilgodxu / 江寒，代码派生自忆潮音乐）；第三方代码与测试数据出处登记在 `NOTICE.md`。未经所有者明确要求不执行 `git commit`、推送或创建远程仓库；严禁提交 `local.properties` 中的签名密码。
