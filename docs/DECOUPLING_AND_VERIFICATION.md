# 抽离解耦与原仓库保护说明

## 原仓库保护承诺

- 原仓库路径：`C:\Android\YiChaoMusic`，整个抽离与测试过程对其只做**只读复制**，未写入、移动或删除任何源码、构建脚本或配置。
- 抽取起点 HEAD：`a5d24970 fix(update): 移除更新安装后的自动清理`。
- 交付前再次核验 `git -C C:\Android\YiChaoMusic status --short` 为空（工作区与抽取前一致）、HEAD 不变。原仓库 `local.properties` 中任何本机签名口令均未被读取或复制进 Qiny（Qiny 的 `local.properties` 仅含 `sdk.dir` 且已 gitignore）。

## 抽离与解耦对照

| 上游组件 | Qiny 去向 | 解耦/改造内容 |
| --- | --- | --- |
| `CorePlaybackEngine` | `:qiny-core` `io.github.qiny.core.engine` | 移除 `AutoMixSupport` 与混音预览位置接口；保留命令 Channel 串行化、排空收尾、路由重挂接口 |
| `PlaybackCore` / `PlaybackTimeline` / `TransitionPlanner` / `TransitionCoordinator` | `:qiny-core` | 原样保留纯 Kotlin 状态机与输出参数硬闸门 |
| `PlaybackPump` | `:qiny-core` | 拆出独立接口文件 `PcmOutputSink.kt` 与 `TrackOpener.kt`；去掉 Automix 双路混音代码和 `OutputSinkRouter` 具体类强转，定位/换曲统一走通用 `sink.flush()` |
| `PlaybackCoreRuntime` | `:qiny-player` `io.github.qiny.player.runtime` | 移入 Android 侧以调用 `Process.setThreadPriority`；线程名改为 `Qiny:PlaybackCore` |
| 容器层 7 个基础文件 | `:qiny-core` `io.github.qiny.core.container` | 清理无用的 `stream.bitDepth` 导入；零 Android 依赖 |
| 10 类格式容器/解复用器 | `:qiny-codec` `io.github.qiny.codec.<format>` | 全部包名迁移到 `io.github.qiny.*`；不包含 `Mp3NativeDecoder` / `AacNativeDecoder` / `OpusNativeDecoder` |
| 自研无损 C++ 核 + Resampler | `:qiny-codec/src/main/cpp/qiny_codec` | 生成 `libqiny_codec.so`；namespace `echotide` 改为 `qiny`；C++ CMake 去掉 FDK/MP3/Opus/AAC 与 USB/Spectrum 库；去掉对 x86_64 不兼容的 `-mno-outline-atomics`（仅 ARM ABI 添加） |
| `NativeCodec` JNI | `:qiny-codec` `io.github.qiny.codec.NativeCodec` | 精简为 20 个无损 JNI 入口（ALAC 4 + FLAC 8 + APE 4 + PCM 4）+ 5 个重采样 JNI 入口；`System.loadLibrary("qiny_codec")`；`PcmEncoding` 下沉到 `core.codec` 以便核心纯 JVM 使用 |
| `InProcessDecoderFactory` | `:qiny-player` `io.github.qiny.player.codec` | 重写为自研无损 + 平台 `MediaCodec` 回退（含 AIFF-C 纯 Kotlin 备用解码器），`ContainerDecoderFactory` SPI 下沉到 `core.codec` |
| `AudioTrackPcmSink` / `AudioTrackOutput` | `:qiny-player` `io.github.qiny.player.output` | `CrashLogManager` 替换为 `android.util.Log` / `ignoreFailure`；`setStartThresholdInFrames` 加 API 31 守卫以支持 `minSdk 26` |
| `AndroidTrackSources` / `HttpRandomAccessSource` / `LocalTrackSources` | `:qiny-player` `io.github.qiny.player.source` | 原样迁移，支持文件、`file://`、`content://` 与 HTTP Range 随机读 |
| 应用侧 `NativePlaybackEngine`（原 `core:data`） | 重构为 `:qiny-player` 的 `QinyPlayer` | 不再依赖 `MusicTrack`、`PlaybackQueueItem`、标签仓库、独占 USB 会话与 MediaSession 业务类；改为 `QinyMediaItem` + `StateFlow` + `OutputParametersLoader` 注入；补齐内置音频焦点、duck、耳机拔出暂停；`release()` 改为同步幂等 |

## 抽取过程中发现并修复的上游潜在缺陷

### FLAC `csd-0` 位打包的中缀运算符优先级问题

上游 `SystemDecoderSpecs.flacStreamHeader` 中：

```kotlin
val packed = (format.sampleRate.toLong() and 0xFFFFF) shl 44 or
    ((format.channelCount - 1).toLong() and 0x7) shl 41 or ...
```

Kotlin 中缀函数 `shl` 与 `or` 优先级相同且从左向右结合，实际等价于把 `(sampleRate shl 44) or channel` 再 `shl 41`，再 `shl 36`，采样率被左移累计 85 位溢出归零、声道号也被移位丢失，最终生成的头解码出来为 `sr=0, ch=1`。上游默认自研 FLAC 核优先，平台 FLAC 路径很少被触发；一旦切到 `PLATFORM_FIRST` 或回退平台解码器，平台 C2 解码器会报 `decoder configuration : 0 Hz, 1 channels` 并解码失败（Qiny 模拟器测试实测复现 `decodeOneFrame returns error -1007`）。

Qiny 已为每个移位项加上括号，并新增 JVM 防回归测试 `FlacStreamHeaderTest`。修复后 `PLATFORM_FIRST` 在 MuMu 上真正使用 `c2.android.flac.decoder` 解码，输出采样点与自研无损核完全一致。

## 环境适配说明

- **MuMu 模拟器标识**：`emulator-5558` 为网易 MuMu（NEMUX，`MuMu6.0` 6.8.23，Android 12 / API 32），`ro.product.cpu.abi = x86_64` 且内置 `libhoudini.so` ARM64 二进制翻译桥，同时支持 `arm64-v8a` 与 `x86_64` 包运行。Qiny 两种 ABI 的 `.so` 均已构建并打入 AAR。
- **MuMu 的 `MediaExtractor` 对 FLAC 非标准**：实测 MuMu 的 `MediaExtractor` 将标准 FLAC 识别为 `mime=audio/raw` 且无 `csd-0`，导致上游依赖 `MediaExtractor` 找 `audio/flac` 轨道的平台对照测试报「没有 FLAC 轨道」。Qiny 的测试改为直接通过 `MediaCodec`（`audio/flac`）+ `FlacContainer` 帧流做平台交叉验证，不依赖非标准的容器提取器行为；MP3 等平台路径验证正常。
- **ABI 支持面**：上游只编 `arm64-v8a`，Qiny 默认编 `arm64-v8a` + `x86_64`。


---

## 实测验证报告（已在本机与 MuMu 模拟器完成）

### 1. JVM 单元测试

运行命令：`./gradlew :qiny-core:test testDebugUnitTest`
统计口径：各模块 `build/test-results/**/TEST-*.xml` 汇总（非只看 Gradle 退出码）。

| 模块 | tests | failures | errors | skipped |
| --- | --- | --- | --- | --- |
| `qiny-core` | 84 | 0 | 0 | 0 |
| `qiny-codec` | 165 | 0 | 0 | 0 |
| `qiny-player` | 63 | 0 | 0 | 0 |

**合计 312 条 JVM 单测，0 失败、0 错误、0 跳过。** 覆盖引擎状态机、时间线循环/选曲、过渡参数闸门、解码泵与首尾裁剪、队列增删移动与随机排序、10 类容器解析与一致性 Oracle、PCM 转换/打包、HTTP Range 数据源、AudioTrack 写出端与 FLAC `csd-0` 头打包回归。

### 2. 模拟器仪器测试（原生核 + AudioTrack + 焦点）

设备：网易 MuMu（`emulator-5558`，`ro.product.cpu.abi = x86_64`、带 arm64 native bridge、Android 12 / API 32）。
运行命令：`./gradlew :qiny-codec:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest`（测试音频自包含在 APK assets 中）。
统计口径：`build/outputs/androidTest-results/**/TEST-*.xml`，各模块 `tests` 均非零且 `failures` / `errors` 为 0。

| 模块 | tests | failures | errors | skipped |
| --- | --- | --- | --- | --- |
| `qiny-codec` | 21 | 0 | 0 | 0 |
| `qiny-player` | 5 | 0 | 0 | 0 |

**合计 26 条设备测试全部通过（26/26）。** 具体覆盖：
- 自研 FLAC：全部参考 `.pcm` 夹具逐字节一致、官方 IETF 一致性文件 STREAMINFO MD5 一致、与平台 `MediaCodec`（`audio/flac`）解码输出逐字节一致、损坏帧容错拒收/重对齐等 9 个维度。
- 自研 ALAC：多帧前缀逐帧 SHA-256 与参考解码器一致、不完整尾帧按实际样本数解码、输出位深转换。
- 自研重采样核（`NativeResampler` JNI）：升降采样比例、分块与整块逐位一致、阻带抑制、直流透传、浮点精度等。
- 独立离线解码 `LosslessAudioDecoder`：FLAC、ALAC 与源 WAV 解码结果**逐字节相等**（ALAC 编码器首尾延迟/填充裁剪精确）；文件随机读源与 `PLATFORM_FIRST`（平台 FLAC 与自研核逐样本一致）验证通过。
- `QinyPlayer` 真实 `AudioTrack` 端到端：FLAC → ALAC → MP3 队列自动选曲播放、位置实时推进、暂停位置稳定、暂停态定位恢复、切曲、队列增删、随机开关切换不更换当前曲目、MP3 走平台解码器且进度推进，以及单曲尾部自然播完经缓冲排空后进入 `ENDED`。测试结束后通过 `dumpsys audio` 复核播放器与音频焦点释放记录。

### 3. Lint 与产物体积

`./gradlew lintDebug` 全模块通过，核对 XML：

| 模块 | Error | Warning |
| --- | --- | --- |
| `qiny-codec` | 0 | 0 |
| `qiny-player` | 0 | 0 |
| `app` | 0 | 0 |

Release AAR（含 `arm64-v8a` + `x86_64` 双 ABI）与本地发布：

- `qiny-codec-release.aar` 约 462 KB（压缩包体积）；其中 `arm64-v8a/libqiny_codec.so` 约 63,176 字节、`x86_64/libqiny_codec.so` 约 70,304 字节，不含任何第三方 FDK 或有损自研核。
- `qiny-player-release.aar` 约 146 KB；`qiny-core` JAR 约 234 KB。
- `publishToMavenLocal` 成功生成 JAR/AAR、`-sources.jar`、`.pom`（含 license/developer/scm 与依赖声明）及 `.module` 元数据。

### 4. 外部消费方 Maven + R8 混淆实测

在一个独立目录创建全新工程（非 Qiny 子模块），通过 `mavenLocal()` + `implementation("io.github.qiny:qiny-player:0.0.1")` 消费，并配置：
- 根构建脚本引入 KGP `2.5.0`（见 README 工具链要求）；
- Release `isMinifyEnabled = true`（R8 全模式混淆）、`isShrinkResources = true`。

结果：
- `:app:assembleRelease` 构建成功，最终 Release APK 约 **1,023,940 字节（约 1.0 MB）**。
- 安装到同一台 MuMu 运行后 logcat 输出：
  - `DECODE_OK decoder=qiny.flac.decoder frames=144000 sha256=ad437dac7482b12a0526f9fc08deffcdb83daa0bf7b7d109ad5ef3e553756d04`，与宿主机 Python 读取参考 WAV `data` PCM 算出的 SHA-256 **完全一致**（证明 `consumer-rules.pro` 保护了 JNI 且原生解码未被混淆破坏）。
  - `PLAY_OK pos0=0 pos1=1152000 playing=true`（播放正常）。
  - 消费方合并清单中自动包含 `INTERNET` 与 `WAKE_LOCK` 权限。
- 验证完成后该临时消费 App 已从模拟器卸载。

### 5. 示例应用实测

- 示例包 `io.github.qiny.sample`（应用名「轻音 Qiny Demo」）已安装到 MuMu 并保留在模拟器中。
- 以 `adb shell am start -n io.github.qiny.sample/.MainActivity --ez autoplay true` 启动自动播放：`dumpsys audio` 显示对应 `AudioTrack` `state:started`；界面实时显示 `qiny.flac.decoder`、`READY · isPlaying=true`、源与解码 PCM 规格及递增进度（见 `docs/images/qiny-demo.png`）。

### 6. 已覆盖范围与边界说明（诚实声明）

- **APE 解码**：`ApeContainer` 单测通过、APE C++ 核已编入双 ABI 的 `.so` 且 JNI 入口齐全；但 FFmpeg 不提供 APE 编码器、非开源 `MAC.exe` 不随仓库分发，因此当前仓库尚无 `.ape` 音频样本在模拟器上做端到端解码比对。后续如有公开许可的 APE 夹具可直接放入 `LosslessAudioDecoder` 测试复用现有断言。
- **有意不纳入的功能**：自研 MP3/Opus/AAC 有损核（由平台 MediaCodec 覆盖）、USB 独占 DAC 实现、频谱/响度分析与 Automix 未打包进通用播放库（有损回退与播放核心已足够独立，自定义 USB/外接输出可通过 `PcmOutputSink` 接入）。若后续需要 USB 独占模块，建议另立可选模块 `qiny-usb` 而非混入核心库。
- **GitHub 发布与远程仓库**：已推送到公开仓库 <https://github.com/Evilgodxu/Qiny>（`main` 分支，含发布后补齐的 CI 修复提交 `4d93473`、`c7c6223`、`5c6c104`）、打标签 `v0.0.1` 并在 GitHub Release 上传三模块制品（JAR/AAR、`-sources.jar`）、`qiny-maven-0.0.1.zip` 与示例 APK `qiny-sample-0.0.1-debug.apk`。`.github/workflows/ci.yml` 已在 GitHub Actions 实际运行并通过：`jvm-tests-and-lint`（JVM 单测、`lintDebug`、Release AAR 与示例 APK 构建）与 `device-tests`（API 34 x86_64 模拟器执行 `:qiny-codec:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest`）均成功，运行记录见 <https://github.com/Evilgodxu/Qiny/actions>。Maven Central 发布仍待配置 GPG 签名与 Sonatype Central Portal 凭据。
- **上游同步修复**：抽离完成后，已在原项目 `C:\Android\YiChaoMusic` 的 `core/audio` 修复同源 `flacStreamHeader` 位打包缺陷（`SystemDecoderSpecs.kt` 为每个移位项加括号），并在 `SystemDecoderSpecsTest.kt` 新增 `flacStreamHeader 逐位打包采样率声道位深与总样本数` 回归用例；`:core:audio:testDebugUnitTest --tests "...SystemDecoderSpecsTest"` 实测 9 条全过（失败 0、错误 0、跳过 0）。
