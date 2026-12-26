package io.github.qiny.core.engine

import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding

/** 一条已打开条目的解码器及其期望写出编码 */
class DecoderAssembly(
    val decoder: InProcessDecoder,
    val outputEncoding: PcmEncoding,
)