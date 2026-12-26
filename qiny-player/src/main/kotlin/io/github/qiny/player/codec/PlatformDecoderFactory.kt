package io.github.qiny.player.codec

import io.github.qiny.codec.aiff.AiffCompressedDecoder
import io.github.qiny.codec.pcm.PcmPacketDecoder
import io.github.qiny.core.codec.AudioDecoderPlugin
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.AiffCompressedStreamFormat
import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.container.PcmStreamFormat
import io.github.qiny.core.engine.DecoderAssembly

/**
 * Qiny 播放器的内置解码器插件，**默认即平台解码器**：
 *
 * - FLAC / ALAC / MP3 / AAC / Opus / Vorbis / AMR：走系统 `MediaCodec`（由设备系统提供解码器）；
 * - 线性 PCM 与 AIFF-C 压缩码流：系统没有对应 `MediaCodec`，由纯 Kotlin 的
 *   [PcmPacketDecoder] / [AiffCompressedDecoder] 在进程内处理（不依赖任何原生库）；
 * - 不包含自研原生无损核：自研无损核在可选模块 `qiny-native` 中，以
 *   `LosslessDecoderFactory` 这一普通 [AudioDecoderPlugin] 形式接入，放在 `decoderPlugins` 里即可；
 * - 不包含任何 APE 平台解码路径（系统无 APE 解码器）：需要 APE 时请接入自研或第三方插件。
 */
object PlatformDecoderFactory : AudioDecoderPlugin {

    override val name: String = "qiny.platform"

    override fun create(format: AudioStreamFormat): DecoderAssembly? = when (format) {
        is PcmStreamFormat -> DecoderAssembly(PcmPacketDecoder(format), PcmEncoding.FLOAT)
        is AiffCompressedStreamFormat -> try {
            DecoderAssembly(AiffCompressedDecoder(format), PcmEncoding.INT16)
        } catch (_: RuntimeException) {
            null
        }

        else -> {
            val spec = systemDecoderSpecFor(format)
            if (spec == null) {
                null
            } else {
                try {
                    DecoderAssembly(MediaCodecInProcessDecoder(spec), PcmEncoding.FLOAT)
                } catch (_: Exception) {
                    // 设备系统不含该格式解码器时视为不接管，由后续插件处理
                    null
                }
            }
        }
    }
}