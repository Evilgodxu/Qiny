package io.github.qiny.player.codec

import io.github.qiny.codec.LosslessDecoderFactory
import io.github.qiny.codec.aiff.AiffCompressedDecoder
import io.github.qiny.codec.pcm.PcmPacketDecoder
import io.github.qiny.core.codec.ContainerDecoderFactory
import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.AiffCompressedStreamFormat
import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.container.PcmStreamFormat
import io.github.qiny.core.engine.DecoderAssembly
import io.github.qiny.core.util.ignoreFailure

/** 解码器优先级：自研无损核优先，或平台 MediaCodec 优先 */
enum class DecoderPriority {
    NATIVE_FIRST,
    PLATFORM_FIRST,
}

/**
 * 播放器的完整解码装配：自研无损解码器优先，平台 MediaCodec 负责有损格式与失败回退。
 *
 * - 线性 PCM 优先自研进程内转换，失败可退回纯 Kotlin [PcmPacketDecoder]；
 * - FLAC / ALAC / APE / AIFF-C 在 [DecoderPriority.NATIVE_FIRST] 下优先用自研核，
 *   首帧或后续帧失败时切到平台解码器续解当前包；[DecoderPriority.PLATFORM_FIRST] 反之；
 * - MP3 / AAC / Opus / Vorbis / AMR 等有损格式由系统 MediaCodec 解码，输出浮点 PCM。
 */
object InProcessDecoderFactory : ContainerDecoderFactory {

    override fun create(format: AudioStreamFormat): DecoderAssembly? =
        create(format, DecoderPriority.NATIVE_FIRST)

    fun create(format: AudioStreamFormat, priority: DecoderPriority): DecoderAssembly? {
        if (format is PcmStreamFormat) {
            val native = LosslessDecoderFactory.create(format)
            if (native != null) return native
            return DecoderAssembly(PcmPacketDecoder(format), PcmEncoding.FLOAT)
        }
        return when (priority) {
            DecoderPriority.NATIVE_FIRST -> nativeFirstAssembly(format)
            DecoderPriority.PLATFORM_FIRST -> platformFirstAssembly(format)
        }
    }

    private fun nativeFirstAssembly(format: AudioStreamFormat): DecoderAssembly? {
        val native = LosslessDecoderFactory.create(format)
        if (native != null) {
            val canFallback = systemDecoderSpecFor(format) != null ||
                format is AiffCompressedStreamFormat || format is PcmStreamFormat
            val decoder = if (canFallback) {
                FallbackInProcessDecoder(native.decoder) {
                    createPlatform(format) ?: createPureFallback(format)
                }
            } else {
                native.decoder
            }
            return DecoderAssembly(decoder, native.outputEncoding)
        }
        val platform = createPlatform(format) ?: createPureFallback(format) ?: return null
        val outputEncoding = if (format is AiffCompressedStreamFormat) PcmEncoding.INT16 else PcmEncoding.FLOAT
        return DecoderAssembly(platform, outputEncoding)
    }

    private fun platformFirstAssembly(format: AudioStreamFormat): DecoderAssembly? {
        val platform = createPlatform(format)
        val nativeFactory: () -> InProcessDecoder? = { LosslessDecoderFactory.createNative(format) }
        if (platform != null) {
            val decoder = if (hasLosslessNative(format)) {
                FallbackInProcessDecoder(platform, nativeFactory)
            } else {
                platform
            }
            return DecoderAssembly(decoder, PcmEncoding.FLOAT)
        }
        val native = LosslessDecoderFactory.create(format) ?: return null
        return DecoderAssembly(native.decoder, native.outputEncoding)
    }

    private fun hasLosslessNative(format: AudioStreamFormat): Boolean = when (format) {
        is PcmStreamFormat, is AiffCompressedStreamFormat -> true
        is io.github.qiny.core.container.FlacStreamFormat,
        is io.github.qiny.core.container.AlacStreamFormat,
        is io.github.qiny.core.container.ApeStreamFormat,
        -> true

        else -> false
    }

    private fun createPureFallback(format: AudioStreamFormat): InProcessDecoder? = when (format) {
        is PcmStreamFormat -> PcmPacketDecoder(format)
        is AiffCompressedStreamFormat -> AiffCompressedDecoder(format)
        else -> null
    }

    private fun createPlatform(format: AudioStreamFormat): InProcessDecoder? {
        val spec = systemDecoderSpecFor(format) ?: return null
        return try {
            MediaCodecInProcessDecoder(spec)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * 带回退的进程内解码器：首选解码器抛错时关闭首选并切换到备用解码器重解当前包，后续持续使用备用。
 * 写出编码由外部传入，备用解码器负责按需转码。
 */
class FallbackInProcessDecoder(
    primary: InProcessDecoder,
    private val fallbackFactory: () -> InProcessDecoder?,
) : InProcessDecoder {

    private var active: InProcessDecoder = primary
    private var fallback: InProcessDecoder? = null

    override val decoderName: String get() = active.decoderName
    override val channelCount: Int get() = active.channelCount
    override val sampleRate: Int get() = active.sampleRate
    override val outputSampleRate: Int get() = active.outputSampleRate
    override val sampleCount: Int get() = active.sampleCount

    override fun decode(data: ByteArray, length: Int) {
        try {
            active.decode(data, length)
        } catch (failure: RuntimeException) {
            if (!switchToFallback()) throw failure
            active.decode(data, length)
        }
    }

    override fun decodeSkippingCorrupt(data: ByteArray, length: Int) {
        try {
            active.decodeSkippingCorrupt(data, length)
        } catch (failure: RuntimeException) {
            if (!switchToFallback()) throw failure
            active.decodeSkippingCorrupt(data, length)
        }
    }

    override fun frameByteCount(encoding: PcmEncoding): Int = active.frameByteCount(encoding)

    override fun writePcm(out: java.nio.ByteBuffer, encoding: PcmEncoding): Int =
        active.writePcm(out, encoding)

    override fun close() {
        ignoreFailure { active.close() }
        fallback?.let { if (it !== active) ignoreFailure { it.close() } }
    }

    private fun switchToFallback(): Boolean {
        val next = try {
            fallbackFactory()
        } catch (_: RuntimeException) {
            null
        } ?: return false
        ignoreFailure { active.close() }
        fallback = next
        active = next
        return true
    }
}
