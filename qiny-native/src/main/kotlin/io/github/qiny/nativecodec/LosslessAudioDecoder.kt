package io.github.qiny.nativecodec

import io.github.qiny.codec.ContainerTrackOpener
import io.github.qiny.core.codec.ContainerDecoderFactory
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.AudioStreamInfo
import io.github.qiny.core.container.PacketBuffer
import io.github.qiny.core.container.DemuxRead
import io.github.qiny.core.container.RandomAccessSource
import io.github.qiny.core.container.packetCapacityOf
import io.github.qiny.core.engine.TimelineEntry
import io.github.qiny.core.pcm.PcmTrimmer
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一次性离线解码结果；[pcm] 已按容器元数据裁掉编码器首尾延迟/填充 */
class DecodedAudio(
    val info: AudioStreamInfo,
    val sampleRate: Int,
    val channelCount: Int,
    val encoding: PcmEncoding,
    val pcm: ByteArray,
    val decoderName: String,
) {
    val frameCount: Int get() = pcm.size / (encoding.bytesPerSample * channelCount)
}

/**
 * 独立的无损离线解码入口：不需要创建 `AudioTrack` 或播放器实例，
 * 适合音频编辑、波形提取、转码预处理或校验场景。
 *
 * 大文件请自行分包流式读取，本方法把整个文件解码结果放在内存中返回。
 */
object LosslessAudioDecoder {

    suspend fun decodeAll(
        source: RandomAccessSource,
        decoderFactory: ContainerDecoderFactory = LosslessDecoderFactory,
    ): DecodedAudio = withContext(Dispatchers.Default) {
        val opener = ContainerTrackOpener(
            openSource = { source },
            decoderFactory = decoderFactory,
        )
        val track = opener.open(TimelineEntry(mediaId = "offline", sourceKey = "offline"))
        try {
            val decoder = track.decoder
            val encoding = track.outputEncoding
            val info = track.demuxer.info
            val packet = PacketBuffer(ByteBuffer.allocate(packetCapacityOf(info.format)))
            val trimmer = PcmTrimmer(
                encoding.bytesPerSample * decoder.channelCount,
                info.encoderDelaySamples,
                info.encoderPaddingSamples,
            )
            val out = java.io.ByteArrayOutputStream()
            var scratch = ByteBuffer.allocateDirect(256 * 1024)

            while (true) {
                when (track.demuxer.read(packet)) {
                    DemuxRead.EndOfStream -> {
                        val tail = trimmer.onEndOfStream()
                        if (tail != null && tail.hasRemaining()) {
                            val bytes = ByteArray(tail.remaining())
                            tail.get(bytes)
                            out.write(bytes)
                        }
                        break
                    }

                    DemuxRead.Packet -> {
                        val payload = packet.payload
                        val length = payload.remaining()
                        if (length <= 0) continue
                        val bytes = ByteArray(length)
                        payload.get(bytes)
                        decoder.decode(bytes, length)
                        val byteCount = decoder.frameByteCount(encoding)
                        if (byteCount <= 0) continue
                        if (scratch.capacity() < byteCount) {
                            scratch = ByteBuffer.allocateDirect(byteCount * 2)
                        } else {
                            scratch.clear()
                        }
                        val written = decoder.writePcm(scratch, encoding)
                        if (written <= 0) continue
                        scratch.position(0)
                        scratch.limit(written)
                        val trimmed = trimmer.trim(scratch)
                        if (trimmed.hasRemaining()) {
                            val chunk = ByteArray(trimmed.remaining())
                            trimmed.get(chunk)
                            out.write(chunk)
                        }
                    }
                }
            }

            DecodedAudio(
                info = info,
                sampleRate = decoder.outputSampleRate,
                channelCount = decoder.channelCount,
                encoding = encoding,
                pcm = out.toByteArray(),
                decoderName = decoder.decoderName,
            )
        } finally {
            track.close()
        }
    }

    suspend fun decodeAll(
        bytes: ByteArray,
        decoderFactory: ContainerDecoderFactory = LosslessDecoderFactory,
    ): DecodedAudio = decodeAll(ByteArrayRandomAccessSource(bytes), decoderFactory)
}

private class ByteArrayRandomAccessSource(
    private val bytes: ByteArray,
) : RandomAccessSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        if (offset >= bytes.size || length <= 0 || target.remaining() <= 0) return 0
        val count = minOf(length.toLong(), bytes.size - offset, target.remaining().toLong()).toInt()
        target.put(bytes, offset.toInt(), count)
        return count
    }
}
