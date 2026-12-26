# 来源与第三方声明（NOTICE）

## 代码来源

Qiny（轻音）的部分代码派生自开源项目 **忆潮音乐 / EchoTide（YiChaoMusic）**：

- 上游仓库：`https://github.com/Evilgodxu/EchoTide-Music`（抽取时本地仓库提交 `a5d24970`）
- 原作者：Evilgodxu / 江寒 及上游贡献者
- 上游许可证：GNU AGPL v3（原仓库另附针对 Fraunhofer FDK AAC 链接组合的 AGPL 第 7 条附加许可）

本次抽取经过作者（项目所有者）要求，新建独立仓库 Qiny 统一维护。Qiny 的代码版权归原作者 Evilgodxu / 江寒 所有，以 **MIT License** 发布（见 [LICENSE](LICENSE)）；上游仓库 EchoTide-Music 仍按其 AGPL-3.0 许可发布。Qiny **未打包** Fraunhofer FDK AAC 源码，也未打包 MP3 / Opus / AAC 自研有损核，因此原仓库的 FDK 第 7 条附加许可及 FDK NOTICE 不再适用。

## 测试夹具来源

1. **自包含合成夹具**（`chime_*.flac`、`chime_*.m4a`、`chime_*.wav`、`chime_*.mp3`）：由 `tools/generate_fixtures.py` 以正弦和弦数学信号生成 PCM 后通过 FFmpeg 编码，无商业音频素材。
2. **FLAC 测试夹具与 Oracle 对照数据**（`qiny-codec/src/test/resources` 与 `qiny-codec/src/androidTest/assets`）：
   - `flac-*.flac` / `flac-*.pcm`：上游手工合成的位流子帧夹具及其参考 PCM（由项目版权人生成）。
   - `conformance-*.flac`：来自 `ietf-wg-cellar/flac-test-files` 官方一致性测试集（版权归 IETF / Xiph 原贡献者所有，仅作测试用途，原许可与说明见上游仓库）。
   - `alac-frames-prefix.bin`、`alac-frame-partial.bin` 及 SHA-256 期望值：上游通过独立解码器（FFmpeg）导出。
   - `src/test/resources/oracle/*.oracle` 与 `sample.*` 等容器一致性测试资源：上游基于 FFmpeg 等参考解复用器固化的测试对照快照，作为测试数据沿用。
