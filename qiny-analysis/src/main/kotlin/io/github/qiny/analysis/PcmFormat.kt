package io.github.qiny.analysis

import java.nio.ByteBuffer

/**
 * 分析侧对交错 PCM 字节的解释：编码常量与 Android `AudioFormat` / [io.github.qiny.core.pcm.PcmSampleEncoding] 一致。
 * 读取依赖缓冲视图的字节序，调用方须给出小端视图（PCM 一律小端）。
 */
object PcmFormat {

    const val ENCODING_16BIT = 2
    const val ENCODING_8BIT = 3
    const val ENCODING_FLOAT = 4
    const val ENCODING_24BIT_PACKED = 21
    const val ENCODING_32BIT = 22

    /** 单样本字节宽，未知回退 16 位 */
    fun bytesPerSample(encoding: Int): Int = when (encoding) {
        ENCODING_8BIT -> 1
        ENCODING_24BIT_PACKED -> 3
        ENCODING_FLOAT, ENCODING_32BIT -> 4
        else -> 2
    }

    /** 读单样本为 [-1,1)，24bit 为小端 */
    fun read(view: ByteBuffer, offset: Int, encoding: Int): Float = when (encoding) {
        ENCODING_FLOAT -> view.getFloat(offset)
        ENCODING_32BIT -> view.getInt(offset) / 2147483648f
        ENCODING_24BIT_PACKED -> {
            val b0 = view.get(offset).toInt() and 0xFF
            val b1 = view.get(offset + 1).toInt() and 0xFF
            val b2 = view.get(offset + 2).toInt() and 0xFF
            val value = (b2 shl 16) or (b1 shl 8) or b0
            (if (value and 0x800000 != 0) value - 0x1000000 else value) / 8388608f
        }
        ENCODING_8BIT -> ((view.get(offset).toInt() and 0xFF) - 128) / 128f
        else -> view.getShort(offset).toFloat() / 32768f
    }
}