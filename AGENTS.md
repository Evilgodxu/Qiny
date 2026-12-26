# Qiny（轻音）项目约定

适用于本仓库。Qiny 是独立的通用 Android 音频播放库与无损解码库，不是任何单一音乐 App 的内部模块。

## 模块与边界

- 单仓库包含三个必选库模块、五个独立可选模块和一个示例 App：`rootProject.name = "Qiny"`，坐标 `io.github.qiny:qiny-*:<版本>`，版本统一在根 `build.gradle.kts` 维护（勿在子模块写死版本号）。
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

## 版本发布与远程 Maven 仓库同步（强制清单，防忘）

背景：除 GitHub Release 外，外部开发者通过公开远程 Maven 仓库 **`Evilgodxu/Qiny-maven`** 引入依赖，主推荐仓库 URL 为 **`https://evilgodxu.github.io/Qiny-maven/`**（GitHub Pages 承载；`https://raw.githubusercontent.com/Evilgodxu/Qiny-maven/main` 为备用源，国内可能超时）。坐标保持 `io.github.qiny:qiny-*`。**尚未发布到 Maven Central**。若升版本号只推 tag / GitHub Release 而漏掉 `Qiny-maven` 同步，消费方在 `libs.versions.toml` 写新版本号会直接解析失败或继续用旧版本——因此当所有者要求“升版本 / 发新版本”时，以下流程视为同一次授权范围内的完整动作，缺一不可：

1. **版本号与文档同步改全**：
   - 根 `build.gradle.kts` 的 `allprojects.version`；
   - `:app` 的 `versionCode`（严格递增 +1）与 `versionName`（与库版本一致）；
   - `README.md` 与 `README_EN.md` 中所有 `qiny = "..."`、`io.github.qiny:qiny-*:<版本>`、Maven zip 文件名与 GitHub Release URL；
   - `CHANGELOG.md` 顶部新增 `## <版本>（YYYY-MM-DD）` 条目；若新增了/改了公开接口，同步核对 `docs/CONTROL_AND_QUERY.md`。
2. **全量本地门禁（正式验收不要带 `-Pqiny.abis` 裁剪 ABI）**：
   - `./gradlew :qiny-core:test :qiny-analysis:test :qiny-tag:test testDebugUnitTest`（核对 0 failure / 0 error，并记录总数供 Release 说明使用）；
   - `./gradlew lintDebug`，逐个核对 `*/build/reports/lint-results-debug.xml` 的 `Error`/`Warning` 为 0；
   - `./gradlew :qiny-codec:assembleRelease :qiny-native:assembleRelease :qiny-player:assembleRelease :qiny-usb:assembleRelease :qiny-media:assembleRelease :qiny-analysis:jar :qiny-tag:jar :app:assembleDebug :app:assembleRelease publishToMavenLocal`；
   - 有在线模拟器/真机时（或涉及解码链 / 播放器 / USB / 媒体桥接时必须有）跑 `./gradlew :qiny-native:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest` 并解析 `build/outputs/androidTest-results/connected/**/*.xml` 核对 `tests > 0` 且 `failures = errors = 0`；
   - 核对 `app-release.apk` 包含 `lib/armeabi-v7a`、`lib/arm64-v8a`、`lib/x86`、`lib/x86_64` 四组 `.so`，`aapt2 dump badging` 的版本号正确，`apksigner verify --verbose` 为 **v2 = true**（v1/v3 按项目约定为 false）。
3. **提交与推送主仓（严禁把 `tmp/`、`local.properties` 带进去）**：只 `git add <精确文件>` 或 `git add -u` 加显式新文件，禁止无脑 `git add -A` 把 `tmp/` 下的大体积外部样本入库。推送 `main` 后创建并推送附注标签 `git tag -a v<版本> ...`。
4. **同步公开远程 Maven 仓库（防忘核心，不可省）**：先完成步骤 2 的 `publishToMavenLocal`，随后执行：
   - 先试跑确认：`python tools/publish_maven_repo.py`（默认把根 `build.gradle.kts` 的版本同步到 `build/qiny-maven-repo/` 隔离工作副本，校验暂存 POM 原始字节 SHA1）；
   - 确认无误后推送并自动验收：`python tools/publish_maven_repo.py --push`。
   - 脚本职责（如改脚本须保留这些性质）：只新增 `<版本>` 不可变版本目录、**绝不覆盖或修改旧版本目录文件**（避免 Pages CDN 旧缓存污染）；按仓库实际版本目录重建各模块 `maven-metadata.xml`（`latest`/`release` 指向新版本，`<versions>` 含历史版本）；维护 `.gitattributes` 为 `* -text` 并禁用 `core.autocrlf` 暂存，防止 POM 的 CRLF 被转成 LF 造成 SHA1 不一致；推送后轮询 `gh api repos/Evilgodxu/Qiny-maven/pages/builds/latest`，**必须 `status == built` 且 `commit` 等于远端 `main` 最新 HEAD SHA**，再逐个下载远端文件核验 HTTP 200 与 `.sha1` 严格一致。单独验收可用 `python tools/publish_maven_repo.py --verify <版本>`。
5. **创建 GitHub Release（19 个附件）**：非草稿、非 prerelease、`--target main`：
   - 16 个模块制品（`core/codec/player/native/media/usb/analysis/tag` 各自的 AAR 或 JAR + `-sources.jar`）；
   - `qiny-maven-<版本>.zip`（仅打包 `io/github/qiny/<module>/<版本>/...` 下的 AAR/JAR/`-sources.jar`/POM/`.module`，不带 `maven-metadata-local.xml`）；
   - `qiny-sample-<版本>-release.apk`（即全 4 ABI 的 `app-release.apk`）；
   - `SHA256SUMS.txt`（以上 18 个文件的 `<sha256>  <文件名>` 清单，上传前先本地校验通过）；
   - 正文写清亮点、验证数据、远程 Maven 地址与 `libs.versions.toml` 接入示例；传完用 `gh release view v<版本>` 核对 `assetCount == 19` 且全部 `uploaded`。
6. **收尾端到端与 CI 确认**：
   - 用一个独立干净消费者工程（`settings.gradle.kts` 只配 `https://evilgodxu.github.io/Qiny-maven/` + `google()` + `mavenCentral()`，**不配 `mavenLocal()`、不引源码**），`libs.versions.toml` 写 `qiny = "<新版本号>"`，执行 `:lib:assembleRelease` 验证能拉全传递依赖并编译通过；
   - 跟踪本次 `main` 推送触发的 GitHub Actions `CI`（`jvm-tests-and-lint` 与 `device-tests`）跑绿再向所有者汇报“发布完成”；若失败如实报告失败 Job 与日志，不得谎报。
