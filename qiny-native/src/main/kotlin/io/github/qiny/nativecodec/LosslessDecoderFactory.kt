package io.github.qiny.nativecodec

import io.github.qiny.nativecodec.alac.AlacNativeDecoder
import io.github.qiny.codec.alac.AlacSpecificConfig
import io.github.qiny.nativecodec.ape.ApeNativeDecoder
import io.github.qiny.nativecodec.flac.FlacNativeDecoder
import io.github.qiny.codec.flac.FlacSpecificConfig
import io.github.qiny.nativecodec.pcm.PcmNativeDecoder
import io.github.qiny.core.codec.AudioDecoderPlugin
import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.AiffCompressedStreamFormat
import io.github.qiny.core.container.AlacStreamFormat
import io.github.qiny.core.container.ApeStreamFormat
import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.container.FlacStreamFormat
import io.github.qiny.core.container.PcmSampleFormat
import io.github.qiny.core.container.PcmStreamFormat
import io.github.qiny.core.engine.DecoderAssembly

/**
 * 自研无损解码器装配（纯进程内解码，不依赖平台 MediaCodec，也不加载任何有损自研核）。
 *
 * - 支持 FLAC、ALAC、APE、线性 PCM（WAV / 裸 PCM / AIFF 线性 PCM）与 AIFF-C（µ-law / A-law / IMA4）；
 * - 整数无损保留源位深（16 → INT16，17..24 → INT24，>24 → INT32），浮点 PCM 输出 FLOAT；
 * - 其他压缩格式返回 null，调用方可自行叠加平台 MediaCodec 或自定义解码器。
 */
object LosslessDecoderFactory : AudioDecoderPlugin {

    override val name: String = "qiny.native-lossless"

    override fun create(format: AudioStreamFormat): DecoderAssembly? {
        val decoder = createNative(format) ?: return null
        return DecoderAssembly(decoder, outputEncodingFor(format))
    }

    /** 仅创建自研原生解码器实例；格式不属于无损范围或参数不支持时返回 null */
    fun createNative(format: AudioStreamFormat): InProcessDecoder? = try {
        when (format) {
            is PcmStreamFormat -> PcmNativeDecoder.forLinear(format)
            is AiffCompressedStreamFormat -> PcmNativeDecoder.forCompressed(format)
            is ApeStreamFormat -> ApeNativeDecoder(format)
            is FlacStreamFormat -> FlacNativeDecoder(
                FlacSpecificConfig(
                    sampleRate = format.sampleRate,
                    channelCount = format.channelCount,
                    bitsPerSample = format.bitsPerSample,
                    minBlockSize = format.minBlockSize,
                    maxBlockSize = format.maxBlockSize,
                    totalSamples = format.totalSamples,
                ),
            )

            is AlacStreamFormat -> AlacNativeDecoder(
                AlacSpecificConfig(
                    frameLength = format.frameLength,
                    bitDepth = format.bitDepth,
                    pb = format.pb,
                    mb = format.mb,
                    kb = format.kb,
                    channelCount = format.channelCount,
                    maxFrameBytes = format.maxFrameBytes,
                    sampleRate = format.sampleRate,
                ),
            )

            else -> null
        }
    } catch (_: RuntimeException) {
        null
    }

    /** 该流规格使用自研无损解码器时的推荐输出编码 */
    fun outputEncodingFor(format: AudioStreamFormat): PcmEncoding = when (format) {
        is PcmStreamFormat -> when (format.sampleFormat) {
            PcmSampleFormat.Unsigned8, PcmSampleFormat.Signed8, PcmSampleFormat.Signed16 -> PcmEncoding.INT16
            PcmSampleFormat.Signed24 -> PcmEncoding.INT24
            PcmSampleFormat.Signed32 -> PcmEncoding.INT32
            PcmSampleFormat.Float32, PcmSampleFormat.Float64 -> PcmEncoding.FLOAT
        }

        is AiffCompressedStreamFormat -> PcmEncoding.INT16
        is FlacStreamFormat -> integerOutputEncoding(format.bitsPerSample)
        is ApeStreamFormat -> integerOutputEncoding(format.bitsPerSample)
        is AlacStreamFormat -> when (format.bitDepth) {
            32 -> PcmEncoding.INT32
            24, 20 -> PcmEncoding.INT24
            else -> PcmEncoding.INT16
        }

        else -> PcmEncoding.FLOAT
    }

    private fun integerOutputEncoding(bitsPerSample: Int): PcmEncoding = when {
        bitsPerSample > 24 -> PcmEncoding.INT32
        bitsPerSample > 16 -> PcmEncoding.INT24
        else -> PcmEncoding.INT16
    }
}
