package io.github.qiny.core.codec

import io.github.qiny.core.pcm.PcmSampleEncoding

/** 解码核输出的交错 PCM 样本编码（与 native 侧序数一一对应） */
enum class PcmEncoding(
    val bytesPerSample: Int,
) {
    FLOAT(4),
    INT16(2),
    INT24(3),
    INT32(4),
}

/** 解码核输出编码对应的平台 AudioFormat 编码常量（数值与 AudioFormat 相同） */
fun PcmEncoding.pcmEncoding(): Int = when (this) {
    PcmEncoding.FLOAT -> PcmSampleEncoding.PCM_FLOAT
    PcmEncoding.INT16 -> PcmSampleEncoding.PCM_16BIT
    PcmEncoding.INT24 -> PcmSampleEncoding.PCM_24BIT
    PcmEncoding.INT32 -> PcmSampleEncoding.PCM_32BIT
}
