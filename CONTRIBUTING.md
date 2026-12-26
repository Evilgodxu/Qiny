# 贡献指南（CONTRIBUTING）

欢迎向 Qiny 提交 Issue 与 Pull Request！为了维持库的可复用性与轻量化，请遵守以下约定。

## 基本原则

1. **零业务耦合**：库模块（`qiny-core` / `qiny-codec` / `qiny-player`）禁止引入特定应用的数据库、`DataStore`、曲目实体模型、UI 组件或崩溃收集组件。平台能力通过构造参数接口或 lambda 注入。
2. **纯 JVM 核心纯净**：`:qiny-core` 是 `java-library`（纯 Kotlin/JVM），禁止 import `android.*` / `androidx.*`，只依赖 `kotlinx-coroutines-core`。所有时间线/队列/引擎状态机改动必须在 `:qiny-core` 单测中覆盖。
3. **包与模块边界**：
   - 模块 `namespace` 与根包一致；禁止跨模块拆包（split package）。
   - `:qiny-codec` 根包为 `io.github.qiny.codec`（子包 `flac`、`alac`、`ape`、`pcm`、`resample` 等均位于其下），不依赖 `:qiny-player`。
   - `:qiny-player` 根包为 `io.github.qiny.player`，单向依赖前两者。
4. **解码器分层**：自研无损核只放在 `libqiny_codec.so`（FLAC / ALAC / APE / PCM / AIFF-C），不引入第三方有损编码库。MP3/AAC/Opus/Vorbis/AMR 等有损格式默认走平台 `MediaCodec`。
5. **JNI 与 R8**：
   - 新增 `external fun` 时，同步在 `jni_bridge.cpp` 与 `qiny_codec/export.map` 中登记导出符号（若新类/新包）。
   - 若新增含 `external` 方法的类，必须同步更新 `:qiny-codec/consumer-rules.pro` 的 `-keep` 规则，防止消费方 R8 混淆破坏 JNI 绑定。
   - JNI 句柄在 `destroy*` 后立即失效；调用侧负责 `close()`。

## 代码风格与编译门禁

- Kotlin `2.5.x`、Java `21`、C++ `cxx_std_23`（`CXX_EXTENSIONS OFF`）。三个库模块均开启 `allWarningsAsErrors = true`。
- 注意 Kotlin `runCatching { ... }` 返回值未消费会触发编译器警告并阻断构建；清理动作统一使用 `io.github.qiny.core.util.ignoreFailure { ... }`。
- 注意 Kotlin 中缀运算符 `shl` / `shr` / `or` 同级且左结合：位移拼装必须逐项加括号（本项目曾在 FLAC `csd-0` 位打包中踩过这个坑，有专门回归测试 `FlacStreamHeaderTest`）。
- Lint 要求所有模块 `build/reports/lint-results-*.xml` 0 error / 0 warning。误报需定向处理并写理由，不整体关闭检查。

## 测试规范

- 纯逻辑用 JVM 单测（`src/test/kotlin`），`Dispatchers.setMain(StandardTestDispatcher())` + `runTest` + `advanceTimeBy` / `runCurrent`，禁止 `Thread.sleep`。
- 方法名推荐反引号中文，但在 `minSdk < 30` 下**不要带空格**（空格替换为 `_`），否则 D8 报 `Space characters ... are not allowed prior to DEX version 040`。
- 原生 `.so`、MediaCodec、`AudioTrack` 与音频焦点链路放 `src/androidTest`，断言对外状态、解码字节流或位置变化，不依赖 UI 截图驱动测试；测试夹具自包含在 assets 或测试代码内生成。
- 外部本地样本缺失必须用 `Assume.assumeTrue` 显式跳过，禁止 `println` 后直接 `return` 假 PASS。

## 提交前自检命令

```bash
./gradlew testDebugUnitTest :qiny-core:test
./gradlew lintDebug
./gradlew :qiny-codec:assembleRelease :qiny-player:assembleRelease :app:assembleDebug
# 有设备/模拟器时：
./gradlew :qiny-codec:connectedDebugAndroidTest :qiny-player:connectedDebugAndroidTest
```

提交信息建议遵循 `type(scope): 中文描述`（`feat` / `fix` / `perf` / `refactor` / `build` / `docs`）。修改行为请补测试，修复缺陷请先写复现测试。未经维护者同意请勿提交构建产物目录（`build/`、`.cxx/`）或任何密钥/签名文件。

## 许可证

向本项目提交代码即表示你同意你的贡献以 **AGPL-3.0** 许可证授权。请确保提交代码的来源许可与 AGPL-3.0 兼容，并在 `NOTICE.md` 中登记第三方代码来源。
