package io.github.qiny.analysis

import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.AudioDemuxer
import io.github.qiny.core.container.AudioStreamInfo
import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.container.DemuxRead
import io.github.qiny.core.container.PacketBuffer
import io.github.qiny.core.container.PcmSampleFormat
import io.github.qiny.core.container.PcmStreamFormat
import io.github.qiny.core.container.SeekIndex
import io.github.qiny.core.container.SeekTarget
import io.github.qiny.core.container.UnseekableIndex
import io.github.qiny.core.engine.OpenedTrack
import io.github.qiny.core.engine.TimelineEntry
import io.github.qiny.core.engine.TrackOpener
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QinyAudioAnalyzerTest {

    private val entry = TimelineEntry("id", "fake")

    @Test
    fun `整曲响度与增益符合 BS1770 口径`() = runTest {
        // 48kHz 单声道 1kHz 正弦，幅度 0.5（-6.02dBFS），2 秒
        val frames = 96_000
        val signal = FloatArray(frames) { i -> 0.5f * sin(2.0 * PI * 1000.0 * i / 48_000.0).toFloat() }
        val opener = fakeOpener(signal, sampleRate = 48_000)

        val measurement = QinyAudioAnalyzer(opener).measureLoudness(entry)

        assertNotNull(measurement)
        // 满幅单声道 1kHz 正弦约 -3.01 LUFS，幅度 0.5 再低 6.02dB
        assertEquals(-9.03, measurement!!.loudnessLufs, 0.4)
        assertEquals(REPLAY_GAIN_REFERENCE_LUFS - measurement.loudnessLufs, measurement.gainDb, 1e-9)
        assertEquals(0.5, measurement.peak, 0.02)
        val tags = measurement.toTagValues()
        assertTrue(tags.trackGain.endsWith(" dB"))
        assertTrue(tags.referenceLoudness.endsWith(" LUFS"))
    }

    @Test
    fun `静音整曲无过门限块返回 null`() = runTest {
        val opener = fakeOpener(FloatArray(96_000), sampleRate = 48_000)
        assertNull(QinyAudioAnalyzer(opener).measureLoudness(entry))
    }

    @Test
    fun `频谱图输出 512 行且包含有效强度`() = runTest {
        val frames = 48_000
        val signal = FloatArray(frames) { i -> 0.5f * sin(2.0 * PI * 1000.0 * i / 48_000.0).toFloat() }
        val opener = fakeOpener(signal, sampleRate = 48_000)
        var lastProgress = -1f

        val spectrogram = QinyAudioAnalyzer(opener).spectrogram(entry) { lastProgress = it }

        assertNotNull(spectrogram)
        spectrogram!!
        assertEquals(512, spectrogram.rows)
        assertEquals(48_000, spectrogram.sampleRate)
        assertTrue(spectrogram.columns > 0)
        assertEquals(spectrogram.columns * spectrogram.rows, spectrogram.values.size)
        assertEquals(1f, lastProgress)
        // 峰值列应存在满强度档
        val max = spectrogram.values.maxOf { it.toInt() and 0xFF }
        assertEquals(255, max)
    }

    @Test
    fun `频谱变换核可替换`() = runTest {
        val frames = 8192
        val signal = FloatArray(frames) { i -> sin(2.0 * PI * 440.0 * i / 48_000.0).toFloat() }
        val opener = fakeOpener(signal, sampleRate = 48_000)
        val delegate = KotlinSpectrumTransform()
        var analysed = 0
        val custom = object : SpectrumTransform {
            override val frameSize: Int = delegate.frameSize
            override val rows: Int = delegate.rows
            override fun analyse(samples: FloatArray, out: FloatArray) {
                analysed++
                delegate.analyse(samples, out)
            }
        }

        val spectrogram = QinyAudioAnalyzer(opener, spectrumTransform = custom).spectrogram(entry)

        assertNotNull(spectrogram)
        assertTrue("自定义变换核未被调用", analysed > 0)
    }

    @Test
    fun `打不开的条目返回 null 且不抛异常`() = runTest {
        val broken = TrackOpener { throw IllegalStateException("bad") }
        val analyzer = QinyAudioAnalyzer(broken)
        assertNull(analyzer.measureLoudness(entry))
        assertNull(analyzer.spectrogram(entry))
    }

    // ---- 假链路：一首固定 PCM 拆成多包 ----

    private fun fakeOpener(signal: FloatArray, sampleRate: Int): TrackOpener {
        val format = PcmStreamFormat(PcmSampleFormat.Float32, sampleRate, 1)
        return TrackOpener { _ ->
            OpenedTrack(
                demuxer = FakeDemuxer(format, signal.size.toLong() * 1_000_000L / sampleRate, (signal.size + 1023) / 1024),
                decoder = FloatPcmDecoder(signal),
                outputEncoding = PcmEncoding.FLOAT,
                packetCapacity = 16,
            )
        }
    }

    private class FakeDemuxer(
        private val format: AudioStreamFormat,
        durationUs: Long,
        packets: Int,
    ) : AudioDemuxer {
        private var remainingPackets = packets

        override val info = AudioStreamInfo(
            format = format,
            dataStartOffset = 0L,
            dataLengthBytes = 0L,
            durationUs = durationUs,
        )
        override val seekIndex: SeekIndex = UnseekableIndex(0L)

        override fun seek(timeUs: Long): SeekTarget = SeekTarget(0L, 0L, true)

        override fun read(packet: PacketBuffer): DemuxRead {
            if (remainingPackets-- <= 0) return DemuxRead.EndOfStream
            packet.payload.clear()
            packet.payload.put(byteArrayOf(1, 2, 3, 4))
            packet.payload.flip()
            packet.timeUs = 0L
            return DemuxRead.Packet
        }
    }

    private class FloatPcmDecoder(private val signal: FloatArray) : InProcessDecoder {
        private var cursor = 0
        private var produced = 0

        override val channelCount: Int = 1
        override val sampleRate: Int = 48_000
        override val sampleCount: Int get() = produced

        override fun decode(data: ByteArray, length: Int) {
            // 每包 1024 帧（单声道 float）
            val frames = minOf(1024, signal.size - cursor)
            produced = if (frames > 0) frames else 0
        }

        override fun frameByteCount(encoding: PcmEncoding): Int = produced * encoding.bytesPerSample

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
            if (produced == 0) return 0
            if (out.order() != ByteOrder.LITTLE_ENDIAN) out.order(ByteOrder.LITTLE_ENDIAN)
            val start = cursor
            for (i in 0 until produced) out.putFloat(signal[start + i])
            cursor += produced
            return produced * 4
        }
    }
}