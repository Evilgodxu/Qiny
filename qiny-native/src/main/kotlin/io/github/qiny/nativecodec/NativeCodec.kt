package io.github.qiny.nativecodec

import java.nio.ByteBuffer

/**
 * 自研无损解码库（`libqiny_codec.so`）的统一 JNI 入口。
 *
 * 只包含自研无损核与重采样核：FLAC、ALAC、APE、线性 PCM / AIFF-C（µ-law / A-law / IMA4），
 * 不包含第三方 FDK，也不包含自研 MP3 / Opus / AAC 有损核；有损格式由 `:qiny-player` 走系统 MediaCodec。
 *
 * 句柄由调用方持有，[destroyAlac] 等销毁接口调用之后不得再使用该句柄。
 */
object NativeCodec {

    init {
        System.loadLibrary("qiny_codec")
    }

    /** 建 ALAC 解码核；返回句柄，0 表示失败 */
    external fun createAlac(
        frameLength: Int,
        bitDepth: Int,
        pb: Int,
        mb: Int,
        kb: Int,
        channelCount: Int,
    ): Long

    /** 解一帧；返回本帧样本数，负值为失败状态码 */
    external fun decodeAlac(handle: Long, data: ByteArray, length: Int): Int

    /** 把刚解出的一帧写成交错 PCM 到直接缓冲 out，返回字节数；负值为失败状态码 */
    external fun writePcmAlac(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyAlac(handle: Long)

    /** 建 FLAC 解码核；返回句柄 */
    external fun createFlac(
        sampleRate: Int,
        channelCount: Int,
        bitsPerSample: Int,
        maxBlockSize: Int,
    ): Long

    /** 解一帧；返回本帧每声道样本数，负值为失败状态码 */
    external fun decodeFlac(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    /** 容错解一帧：坏帧跳到下一个帧头再解 */
    external fun decodeFlacResynced(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    external fun flacSkippedBytes(handle: Long): Int

    external fun flacPrepareSilence(handle: Long): Int

    external fun flacConsumedBytes(handle: Long): Int

    external fun writePcmFlac(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyFlac(handle: Long)

    /** 建 APE 解码核；配置不受支持时返回 0 */
    external fun createApe(
        fileVersion: Int,
        programVersion: Int,
        compressionLevel: Int,
        formatFlags: Int,
        sampleRate: Int,
        channelCount: Int,
        bitsPerSample: Int,
        maxBlockSize: Int,
    ): Long

    external fun decodeApe(
        handle: Long,
        data: ByteArray,
        offset: Int,
        length: Int,
        skipBytes: Int,
        frameBlocks: Int,
    ): Int

    external fun writePcmApe(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyApe(handle: Long)

    /** 建线性 PCM / AIFF-C 解码核；sourceFormat 见 `PcmNativeDecoder` */
    external fun createPcmCore(sourceFormat: Int, channelCount: Int): Long

    external fun decodePcmCore(handle: Long, data: ByteArray, length: Int): Int

    external fun writePcmCore(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyPcmCore(handle: Long)

    /** 负返回码的说明，与 native 侧 Status 一一对应 */
    fun describe(status: Int): String = when (status) {
        STATUS_EMPTY_FRAME -> "空样本"
        STATUS_STREAM_TRUNCATED -> "位流在解出预期内容之前结束"
        STATUS_UNSUPPORTED_ELEMENT -> "不支持的语法元素"
        STATUS_HEADER_OUT_OF_RANGE -> "帧头字段越界"
        STATUS_OUTPUT_TOO_SMALL -> "输出缓冲不足以容纳本帧"
        STATUS_STATE_MISMATCH -> "解码器状态与流不匹配"
        STATUS_INVALID_HANDLE -> "解码器句柄无效"
        STATUS_FRAME_SYNC_LOST -> "区间内找不到可解的帧"
        STATUS_FRAME_CORRUPT -> "帧内容校验失败"
        else -> "解码失败（$status）"
    }

    private const val STATUS_EMPTY_FRAME = -1
    private const val STATUS_STREAM_TRUNCATED = -2
    private const val STATUS_UNSUPPORTED_ELEMENT = -3
    private const val STATUS_HEADER_OUT_OF_RANGE = -4
    private const val STATUS_OUTPUT_TOO_SMALL = -5
    private const val STATUS_STATE_MISMATCH = -6
    private const val STATUS_INVALID_HANDLE = -7
    private const val STATUS_FRAME_SYNC_LOST = -8
    private const val STATUS_FRAME_CORRUPT = -9
}
