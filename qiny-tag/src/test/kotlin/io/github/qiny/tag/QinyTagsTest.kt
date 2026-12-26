package io.github.qiny.tag

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QinyTagsTest {

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

    private val fields = TrackTagFields.build {
        put(TagField.TITLE, "夜航")
        put(TagField.ARTIST, "轻音")
        put(TagField.ALBUM, "合集")
        put(TagField.REPLAY_GAIN_TRACK_GAIN, "-6.21 dB")
        put(TagField.REPLAY_GAIN_TRACK_PEAK, "0.912345")
        put(TagField.LYRICS, "第一行\n第二行")
    }

    @Test
    fun `FLAC 写入后可读回字段歌词封面与 ReplayGain`() {
        val original = flac()
        val rewritten = QinyTags.writeBytes(original, fields, cover = jpeg)
        assertNotNull(rewritten)
        assertTrue(rewritten!!.size > original.size)

        val snapshot = QinyTags.read(ByteArrayTagSource(rewritten))
        assertEquals(TagFormat.FLAC, snapshot.format)
        assertEquals("夜航", snapshot.fields.get(TagField.TITLE))
        assertEquals("轻音", snapshot.fields.get(TagField.ARTIST))
        assertEquals("合集", snapshot.fields.get(TagField.ALBUM))
        assertEquals("-6.21 dB", snapshot.fields.get(TagField.REPLAY_GAIN_TRACK_GAIN))
        assertEquals("0.912345", snapshot.fields.get(TagField.REPLAY_GAIN_TRACK_PEAK))
        assertEquals("第一行\n第二行", snapshot.lyrics)
        assertArrayEquals(jpeg, snapshot.cover)
    }

    @Test
    fun `FLAC 再次写入保留未参与的原字段并清除空串`() {
        val once = QinyTags.writeBytes(flac(), fields, cover = jpeg)!!
        val patch = TrackTagFields.build {
            put(TagField.TITLE, "新标题")
            put(TagField.ALBUM, "")
        }
        val twice = QinyTags.writeBytes(once, patch)!!
        val snapshot = QinyTags.read(ByteArrayTagSource(twice))
        assertEquals("新标题", snapshot.fields.get(TagField.TITLE))
        assertEquals("轻音", snapshot.fields.get(TagField.ARTIST))
        assertNull(snapshot.fields.get(TagField.ALBUM))
        assertEquals("-6.21 dB", snapshot.fields.get(TagField.REPLAY_GAIN_TRACK_GAIN))
        assertArrayEquals(jpeg, snapshot.cover)
    }

    @Test
    fun `MP3 无标签时新建 ID3v2 并保留音频帧`() {
        val audio = ByteArray(64) { (it and 0xFF).toByte() }
        val original = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) + audio
        val rewritten = QinyTags.writeBytes(original, fields, cover = jpeg)!!
        val snapshot = QinyTags.read(ByteArrayTagSource(rewritten))
        assertEquals(TagFormat.ID3V2, snapshot.format)
        assertEquals("夜航", snapshot.fields.get(TagField.TITLE))
        assertEquals("-6.21 dB", snapshot.fields.get(TagField.REPLAY_GAIN_TRACK_GAIN))
        assertEquals("第一行\n第二行", snapshot.lyrics)
        assertArrayEquals(jpeg, snapshot.cover)
        // 原音频字节完整保留在末尾
        assertArrayEquals(original, rewritten.copyOfRange(rewritten.size - original.size, rewritten.size))
    }

    @Test
    fun `WAV 写入 LIST INFO 与 ID3 后可读回`() {
        val original = wav()
        val rewritten = QinyTags.writeBytes(original, fields, cover = jpeg)!!
        val snapshot = QinyTags.read(ByteArrayTagSource(rewritten))
        assertEquals(TagFormat.WAV, snapshot.format)
        assertEquals("夜航", snapshot.fields.get(TagField.TITLE))
        assertEquals("轻音", snapshot.fields.get(TagField.ARTIST))
        assertEquals("-6.21 dB", snapshot.fields.get(TagField.REPLAY_GAIN_TRACK_GAIN))
        assertArrayEquals(jpeg, snapshot.cover)
    }

    @Test
    fun `APE 尾标签可写可读`() {
        val original = "MAC ".toByteArray(StandardCharsets.US_ASCII) + ByteArray(128)
        val rewritten = QinyTags.writeBytes(original, fields, cover = jpeg)!!
        val snapshot = QinyTags.read(ByteArrayTagSource(rewritten))
        assertEquals(TagFormat.APE, snapshot.format)
        assertEquals("夜航", snapshot.fields.get(TagField.TITLE))
        assertArrayEquals(jpeg, snapshot.cover)
        assertTrue(snapshot.lyrics?.isNotBlank() == true)
    }

    @Test
    fun `未知格式不写且不破坏原字节`() {
        val original = "NOTAUDIO".toByteArray()
        assertNull(QinyTags.writeBytes(original, fields))
        val snapshot = QinyTags.read(ByteArrayTagSource(original))
        assertEquals(TagFormat.UNKNOWN, snapshot.format)
        assertTrue(snapshot.fields.entries().isEmpty())
    }

    @Test
    fun `标签格式处理器可替换可注册`() {
        val registry = TagFormatRegistry()
        val original = "MYFMT".toByteArray(StandardCharsets.US_ASCII) + ByteArray(32) { 7 }
        assertNull(QinyTags.writeBytes(original, fields, registry = registry))
        val custom = object : TagFormatHandler {
            override val name: String = "my-format"
            override fun matches(head: ByteArray): Boolean = head.startsWithAscii("MYFMT")
            override fun plan(source: TagSource, fields: TrackTagFields, cover: ByteArray?, removeCover: Boolean): RewritePlan =
                RewritePlan("MYFMT2".toByteArray(StandardCharsets.US_ASCII), 5L, source.size, ByteArray(0))
        }
        registry.registerFirst(custom)
        assertTrue(registry.handlerNames.first() == "my-format")
        val rewritten = QinyTags.writeBytes(original, fields, registry = registry)!!
        assertEquals("MYFMT2", String(rewritten, 0, 6, StandardCharsets.US_ASCII))
        assertArrayEquals(original.copyOfRange(5, original.size), rewritten.copyOfRange(6, rewritten.size))
        assertTrue(registry.unregister("my-format"))
        assertNull(QinyTags.writeBytes(original, fields, registry = registry))
    }

    // ---- 合成最小容器 ----

    private fun flac(): ByteArray {
        // 4 字节 "fLaC" + STREAMINFO(34B, 非末块) + VORBIS_COMMENT(空, 末块) + 伪音频帧
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))
        out.write(byteArrayOf(0x00, 0x00, 0x00, 34))
        out.write(ByteArray(34))
        val vendor = "qiny-test".toByteArray(StandardCharsets.UTF_8)
        val body = ByteArrayOutputStream()
        body.write(intBytesLE(vendor.size))
        body.write(vendor)
        body.write(intBytesLE(0))
        val comment = body.toByteArray()
        out.write(0x84)
        out.write(byteArrayOf((comment.size shr 16).toByte(), (comment.size shr 8).toByte(), comment.size.toByte()))
        out.write(comment)
        out.write(ByteArray(256) { (it * 7).toByte() })
        return out.toByteArray()
    }

    private fun wav(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(StandardCharsets.US_ASCII))
        out.write(byteArrayOf(0, 0, 0, 0))
        out.write("WAVE".toByteArray(StandardCharsets.US_ASCII))
        // fmt 块
        out.write("fmt ".toByteArray(StandardCharsets.US_ASCII))
        out.write(intBytesLE(16))
        out.write(ByteArray(16))
        // data 块（4 字节伪 PCM）
        out.write("data".toByteArray(StandardCharsets.US_ASCII))
        out.write(intBytesLE(4))
        out.write(byteArrayOf(1, 2, 3, 4))
        val bytes = out.toByteArray()
        // 回填 RIFF 长度 = 总长 - 8
        intBytesLE(bytes.size - 8).copyInto(bytes, 4)
        return bytes
    }
}