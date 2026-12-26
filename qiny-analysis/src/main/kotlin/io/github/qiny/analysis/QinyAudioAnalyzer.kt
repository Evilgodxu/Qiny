package io.github.qiny.analysis

import io.github.qiny.core.container.DemuxRead
import io.github.qiny.core.container.PacketBuffer
import io.github.qiny.core.engine.TimelineEntry
import io.github.qiny.core.engine.TrackOpener
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 可替换的响度计：逐块吃交错浮点 PCM，结束时给出响度 / 增益 / 真峰值 */
interface LoudnessAnalyzer {
    fun accept(interleaved: FloatArray, frames: Int)
    fun result(): ReplayGainMeasurement?
}

/**
 * Qiny 音频分析入口（可选模块 `qiny-analysis`）：整曲响度 / ReplayGain 与频谱图。
 *
 * 解码完全走 [TrackOpener] —— 传什么解码器链就用什么解码器：Qiny 默认链、第三方插件链或测试假链路均可。
 * 频谱变换核与响度计都是可替换接口，默认是纯 Kotlin 实现，零原生依赖、可在普通 JVM 运行。
 *
 * 用法（Android，用 Qiny 默认解复用 + 解码器）：
 * ```
 * val opener = QinyDecoders.trackOpener(androidTrackSourceOpener(context), plugins = emptyList())
 * val analyzer = QinyAudioAnalyzer(opener)
 * val gain = analyzer.measureLoudness(TimelineEntry("id", "/sdcard/Music/song.flac"))
 * val spectrogram = analyzer.spectrogram(TimelineEntry("id", "/sdcard/Music/song.flac"))
 * ```
 */
class QinyAudioAnalyzer(
    private val trackOpener: TrackOpener,
    private val spectrumTransform: SpectrumTransform = KotlinSpectrumTransform(),
    private val loudnessFactory: (sampleRate: Int, channels: Int, weights: DoubleArray) -> LoudnessAnalyzer =
        { sampleRate, channels, weights -> LoudnessMeter(sampleRate, channels, weights) },
) {

    /**
     * 整曲响度测量（BS.1770-5 集成响度 + 4 倍过采样真峰值），并按 ReplayGain 2.0 给出增益。
     * 无有效音频、解不开或全静音（无过门限块）返回 null。
     */
    suspend fun measureLoudness(entry: TimelineEntry): ReplayGainMeasurement? = withContext(Dispatchers.Default) {
        var loudness: LoudnessAnalyzer? = null
        var samples = FloatArray(0)
        var failed = false
        decode(entry) { buffer, channels, encoding, sampleRate ->
            val bytesPerSample = PcmFormat.bytesPerSample(encoding)
            val frames = buffer.remaining() / (bytesPerSample * channels)
            if (frames <= 0) return@decode
            val meter = loudness ?: run {
                val channelWeights = LoudnessChannels.weights(channels, 0)
                loudnessFactory(sampleRate, channels, channelWeights).also { loudness = it }
            }
            if (samples.size < frames * channels) samples = FloatArray(frames * channels)
            var cursor = 0
            var index = 0
            for (frame in 0 until frames) {
                for (channel in 0 until channels) {
                    samples[index++] = PcmFormat.read(buffer, cursor, encoding)
                    cursor += bytesPerSample
                }
            }
            meter.accept(samples, frames)
        }
        if (failed) null else loudness?.result()
    }

    /**
     * 全曲时频图：单声道降混后按 [spectrumTransform] 的窗长 / 频带数逐窗变换，
     * 半窗跳步（50% 重叠），列数上限 2048（触顶时相邻两列等权归并、跨度翻倍）。
     * 无有效帧或解码失败返回 null。
     */
    suspend fun spectrogram(
        entry: TimelineEntry,
        onProgress: (Float) -> Unit = {},
    ): Spectrogram? = withContext(Dispatchers.Default) {
        val transform = spectrumTransform
        val frameSize = transform.frameSize
        val rows = transform.rows
        val hop = frameSize / 2
        val collector = FrameCollector(transform)
        val pending = FloatArray(frameSize)
        var filled = 0
        var sampleRate = 0
        var totalFrames = 0L
        var durationUs = 0L
        var lastStep = -1

        decode(entry, onOpened = { track ->
            sampleRate = track.decoder.outputSampleRate
            durationUs = track.demuxer.info.durationUs ?: 0L
        }) { buffer, channels, encoding, rate ->
            if (rate > 0) sampleRate = rate
            val bytesPerSample = PcmFormat.bytesPerSample(encoding)
            val frameBytes = bytesPerSample * channels
            val frames = buffer.remaining() / frameBytes
            if (frames <= 0) return@decode
            var cursor = 0
            for (frame in 0 until frames) {
                var acc = 0f
                for (c in 0 until channels) {
                    acc += PcmFormat.read(buffer, cursor, encoding)
                    cursor += bytesPerSample
                }
                pending[filled++] = acc / channels
                if (filled == frameSize) {
                    val row = FloatArray(rows)
                    transform.analyse(pending, row)
                    collector.store(row)
                    // 半窗跳步：保留后一半作为下一窗开头
                    System.arraycopy(pending, hop, pending, 0, frameSize - hop)
                    filled = frameSize - hop
                }
            }
            totalFrames += frames
            if (durationUs > 0L && sampleRate > 0) {
                val total = durationUs * sampleRate / 1_000_000.0
                val progress = (totalFrames / total).coerceIn(0.0, 1.0).toFloat()
                val step = (progress * PROGRESS_STEPS).toInt()
                if (step != lastStep) {
                    lastStep = step
                    onProgress(progress)
                }
            }
        }
        val result = if (sampleRate > 0) collector.build(sampleRate) else null
        if (result != null) onProgress(1f)
        result
    }

    /**
     * 通用整曲解码：用 [trackOpener] 打开条目，逐帧解码为 PCM，按小端口径把每帧交给 [onPcm]。
     * [onPcm] 收到的缓冲区已 flip（position=0、limit=本帧字节数），只在本回调内有效。
     */
    suspend fun decode(
        entry: TimelineEntry,
        onOpened: (io.github.qiny.core.engine.OpenedTrack) -> Unit = {},
        onPcm: suspend (buffer: ByteBuffer, channels: Int, encoding: Int, sampleRate: Int) -> Unit,
    ): Boolean {
        val track = try {
            trackOpener.open(entry)
        } catch (_: Throwable) {
            return false
        }
        try {
            onOpened(track)
            val pcmEncoding = track.outputEncoding
            val encoding = pcmEncoding.pcmEncodingCode()
            val channels = track.decoder.channelCount
            var scratch: ByteBuffer? = null
            val packet = PacketBuffer(ByteBuffer.allocate(track.packetCapacity))
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = track.demuxer.read(packet)
                if (read == DemuxRead.EndOfStream) break
                val payload = packet.payload
                val length = payload.remaining()
                if (length <= 0) continue
                val bytes = ByteArray(length)
                payload.get(bytes)
                try {
                    track.decoder.decode(bytes, length)
                } catch (_: RuntimeException) {
                    return false
                }
                val byteCount = track.decoder.frameByteCount(pcmEncoding)
                if (byteCount <= 0) continue
                val current = scratch
                val buffer = if (current != null && current.capacity() >= byteCount) {
                    current.clear()
                    current
                } else {
                    ByteBuffer.allocateDirect(maxOf(byteCount, 256 * 1024))
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .also { scratch = it }
                }
                val written = track.decoder.writePcm(buffer, pcmEncoding)
                if (written <= 0) continue
                buffer.position(0)
                buffer.limit(written)
                onPcm(buffer, channels, encoding, track.decoder.outputSampleRate)
            }
            return true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return false
        } finally {
            try {
                track.close()
            } catch (_: Throwable) {
                // 收尾失败不影响分析结果
            }
        }
    }

    /**
     * 逐列累积与归一化：每列覆盖 blockFrames 个窗，列数触顶时相邻两列等权归并。
     * 与 YiChaoMusic 频谱收集口径一致。
     */
    private class FrameCollector(private val transform: SpectrumTransform) {
        private val rows = transform.rows
        private var columns = FloatArray(0)
        private var columnCount = 0
        private val pending = FloatArray(rows)
        private var pendingFrames = 0
        private var blockFrames = 1

        fun store(frame: FloatArray) {
            val scale = 1f / (pendingFrames + 1)
            for (i in 0 until rows) pending[i] += (frame[i] - pending[i]) * scale
            pendingFrames++
            if (pendingFrames < blockFrames) return
            appendPendingColumn()
            pending.fill(0f)
            pendingFrames = 0
            if (columnCount >= MAX_COLUMNS) compact()
        }

        private fun appendPendingColumn() {
            val needed = (columnCount + 1) * rows
            if (columns.size < needed) {
                var next = if (columns.isEmpty()) rows * 64 else columns.size * 2
                if (next < needed) next = needed
                columns = columns.copyOf(next)
            }
            pending.copyInto(columns, columnCount * rows)
            columnCount++
        }

        private fun compact() {
            var write = 0
            var read = 0
            while (read + 1 < columnCount) {
                val dst = write * rows
                val a = read * rows
                val b = (read + 1) * rows
                for (row in 0 until rows) {
                    columns[dst + row] = (columns[a + row] + columns[b + row]) * 0.5f
                }
                write++
                read += 2
            }
            if (read < columnCount) {
                if (write != read) {
                    columns.copyInto(columns, write * rows, read * rows, (read + 1) * rows)
                }
                write++
            }
            columnCount = write
            blockFrames *= 2
        }

        fun build(sampleRate: Int): Spectrogram? {
            if (pendingFrames > 0) appendPendingColumn()
            if (columnCount == 0) return null
            var peak = 0f
            for (index in 0 until columnCount * rows) {
                val power = columns[index]
                if (power > peak) peak = power
            }
            if (peak <= 0f) return null
            val values = ByteArray(columnCount * rows)
            for (index in 0 until values.size) {
                values[index] = DecibelTable.level(columns[index] / peak).toByte()
            }
            return Spectrogram(values, columnCount, rows, sampleRate)
        }
    }

    private companion object {
        const val PROGRESS_STEPS = 50
        const val MAX_COLUMNS = 2048
    }
}

/** [io.github.qiny.core.codec.PcmEncoding] 转分析侧编码常量（数值与 AudioFormat / PcmSampleEncoding 一致） */
private fun io.github.qiny.core.codec.PcmEncoding.pcmEncodingCode(): Int = when (this) {
    io.github.qiny.core.codec.PcmEncoding.FLOAT -> PcmFormat.ENCODING_FLOAT
    io.github.qiny.core.codec.PcmEncoding.INT16 -> PcmFormat.ENCODING_16BIT
    io.github.qiny.core.codec.PcmEncoding.INT24 -> PcmFormat.ENCODING_24BIT_PACKED
    io.github.qiny.core.codec.PcmEncoding.INT32 -> PcmFormat.ENCODING_32BIT
}