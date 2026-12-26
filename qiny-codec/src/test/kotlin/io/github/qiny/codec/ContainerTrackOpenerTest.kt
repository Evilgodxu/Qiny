package io.github.qiny.codec

import io.github.qiny.core.codec.ContainerDecoderFactory

import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.AacStreamFormat
import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.container.ContainerOpener
import io.github.qiny.core.container.DemuxException
import io.github.qiny.core.container.DemuxRead
import io.github.qiny.core.container.FlacStreamFormat
import io.github.qiny.core.container.Mp3StreamFormat
import io.github.qiny.core.container.OpusStreamFormat
import io.github.qiny.core.container.PacketBuffer
import io.github.qiny.core.container.PcmStreamFormat
import io.github.qiny.core.container.RandomAccessSource
import io.github.qiny.core.container.VorbisStreamFormat
import io.github.qiny.core.container.packetCapacityOf
import io.github.qiny.core.engine.DecoderAssembly
import io.github.qiny.core.engine.TimelineEntry
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 适配层：按条目开容器、装配解码器与失败清理 */
class ContainerTrackOpenerTest {

    private val entry = TimelineEntry(mediaId = "1", sourceKey = "file:///music/1")

    private class TrackingBytesSource(bytes: ByteArray) : RandomAccessSource {
        private val data = bytes.copyOf()
        override val size: Long = data.size.toLong()
        var closed = false

        override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
            if (closed) throw IllegalStateException("源已关闭")
            if (offset >= size) return 0
            val count = minOf(length.toLong(), size - offset, target.remaining().toLong()).toInt()
            if (count <= 0) return 0
            target.put(data, offset.toInt(), count)
            return count
        }

        override fun close() {
            closed = true
        }
    }

    private class StubDecoder : InProcessDecoder {
        var closed = false
        override val channelCount: Int = 2
        override val sampleRate: Int = 44_100
        override val sampleCount: Int = 0
        override fun decode(data: ByteArray, length: Int) = Unit
        override fun frameByteCount(encoding: PcmEncoding): Int = 0
        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int = 0
        override fun close() {
            closed = true
        }
    }

    private class RecordingFactory : ContainerDecoderFactory {
        val formats = mutableListOf<AudioStreamFormat>()
        val decoder = StubDecoder()

        override fun create(format: AudioStreamFormat): DecoderAssembly? {
            formats += format
            return DecoderAssembly(decoder, PcmEncoding.INT16)
        }
    }

    private fun fixture(name: String): ByteArray = File("src/test/resources/audio/$name").readBytes()

    private fun openFixture(name: String, factory: ContainerDecoderFactory): Pair<TrackingBytesSource, io.github.qiny.core.engine.OpenedTrack> {
        val source = TrackingBytesSource(fixture(name))
        val opener = ContainerTrackOpener(openSource = { source }, decoderFactory = factory)
        return source to runBlocking { opener.open(entry) }
    }

    @Test
    fun `本地_FLAC_夹具识别为_FLAC_并按源规格装配解码器`() {
        val factory = RecordingFactory()
        val (source, track) = openFixture("sample.flac", factory)
        val format = track.demuxer.info.format
        assertTrue(format is FlacStreamFormat)
        assertTrue(factory.formats.single() === format)
        assertSame(factory.decoder, track.decoder)
        assertEquals(PcmEncoding.INT16, track.outputEncoding)
        assertEquals(packetCapacityOf(format), track.packetCapacity)
        assertFalse(source.closed)

        val packet = PacketBuffer(ByteBuffer.allocate(track.packetCapacity))
        assertEquals(DemuxRead.Packet, track.demuxer.read(packet))
        assertTrue(packet.payload.remaining() > 0)

        track.close()
        assertTrue(factory.decoder.closed)
        assertTrue(source.closed)
    }

    @Test
    fun `MP4_M4A_夹具识别为_AAC_规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.m4a", factory)
        assertTrue(track.demuxer.info.format is AacStreamFormat)
        track.close()
    }

    @Test
    fun `OGG_Opus_夹具识别为_Opus_规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.opus", factory)
        assertTrue(track.demuxer.info.format is OpusStreamFormat)
        track.close()
    }

    @Test
    fun `OGG_Vorbis_夹具识别为_Vorbis_规格并交工厂决定是否接管`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.ogg", factory)
        assertTrue(track.demuxer.info.format is VorbisStreamFormat)
        track.close()
    }

    @Test
    fun `WAV_夹具识别为_PCM_规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.wav", factory)
        assertTrue(track.demuxer.info.format is PcmStreamFormat)
        track.close()
    }

    @Test
    fun `MP3_夹具识别为_MP3_规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("mp3-m1-44100-joint-cbr128.mp3", factory)
        assertTrue(track.demuxer.info.format is Mp3StreamFormat)
        track.close()
    }

    @Test
    fun `没有容器接管时抛不支持并关闭数据源`() {
        val source = TrackingBytesSource(ByteArray(4096) { 0x5A })
        val opener = ContainerTrackOpener(openSource = { source }, decoderFactory = RecordingFactory())
        try {
            runBlocking { opener.open(entry) }
            fail("应抛出不支持异常")
        } catch (expected: DemuxException.UnsupportedContainer) {
            assertTrue(expected.message.orEmpty().isNotEmpty())
        }
        assertTrue(source.closed)
    }

    @Test
    fun `解码器工厂不接管时关闭已打开的条目并抛不支持`() {
        val source = TrackingBytesSource(fixture("sample.flac"))
        val opener = ContainerTrackOpener(
            openSource = { source },
            decoderFactory = ContainerDecoderFactory { null },
        )
        try {
            runBlocking { opener.open(entry) }
            fail("应抛出不支持异常")
        } catch (expected: DemuxException.UnsupportedContainer) {
            assertTrue(expected.message.orEmpty().contains("解码器"))
        }
        assertTrue(source.closed)
    }

    @Test
    fun `容器判定畸形时关闭数据源并透传异常`() {
        val source = TrackingBytesSource(fixture("sample.m4a"))
        val opener = ContainerTrackOpener(
            openSource = { source },
            decoderFactory = RecordingFactory(),
            containers = listOf(ContainerOpener { throw DemuxException.MalformedContainer("容器头损坏") }),
        )
        try {
            runBlocking { opener.open(entry) }
            fail("应透传畸形异常")
        } catch (expected: DemuxException.MalformedContainer) {
            assertEquals("容器头损坏", expected.message)
        }
        assertTrue(source.closed)
    }

    @Test
    fun `前一个容器不接管时继续尝试后续容器`() {
        val source = TrackingBytesSource(fixture("sample.wav"))
        val factory = RecordingFactory()
        val attempts = mutableListOf<String>()
        val opener = ContainerTrackOpener(
            openSource = { source },
            decoderFactory = factory,
            containers = listOf(
                ContainerOpener { attempts += "first"; null },
                ContainerOpener { attempts += "second"; io.github.qiny.codec.wav.WavContainer.open(it) },
            ),
        )
        val track = runBlocking { opener.open(entry) }
        assertEquals(listOf("first", "second"), attempts)
        assertTrue(track.demuxer.info.format is PcmStreamFormat)
        assertFalse(source.closed)
        track.close()
        assertTrue(source.closed)
    }
}