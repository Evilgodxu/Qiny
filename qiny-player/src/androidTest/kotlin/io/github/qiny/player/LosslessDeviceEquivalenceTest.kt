package io.github.qiny.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.qiny.codec.LosslessAudioDecoder
import io.github.qiny.player.codec.DecoderPriority
import io.github.qiny.player.codec.InProcessDecoderFactory
import io.github.qiny.player.source.FileRandomAccessSource
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 模拟器/真机上的无损解码验收：自研 FLAC、ALAC、PCM 解码器直接解出的 PCM
 * 必须与同一合成源 WAV 解码结果逐字节一致，且不借用平台 MediaCodec。
 */
@RunWith(AndroidJUnit4::class)
class LosslessDeviceEquivalenceTest {

    private fun readAsset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name").use { it.readBytes() }

    private suspend fun decodeAsset(name: String, priority: DecoderPriority? = null) =
        if (priority == null) {
            LosslessAudioDecoder.decodeAll(readAsset(name))
        } else {
            val source = object : io.github.qiny.core.container.RandomAccessSource {
                private val bytes = readAsset(name)
                override val size: Long get() = bytes.size.toLong()
                override fun read(offset: Long, target: java.nio.ByteBuffer, length: Int): Int {
                    if (offset >= bytes.size) return 0
                    val n = minOf(length, bytes.size - offset.toInt(), target.remaining())
                    target.put(bytes, offset.toInt(), n)
                    return n
                }
            }
            LosslessAudioDecoder.decodeAll(
                source,
                decoderFactory = { format -> InProcessDecoderFactory.create(format, priority) },
            )
        }

    @Test
    fun `FLAC_自研核与_WAV_参考_PCM_逐字节一致`() = runBlocking {
        val wav = decodeAsset("chime_16.wav")
        val flac = decodeAsset("chime_16.flac")

        assertEquals("qiny.pcm.decoder", wav.decoderName)
        assertEquals("qiny.flac.decoder", flac.decoderName)
        assertEquals(48_000, flac.sampleRate)
        assertEquals(2, flac.channelCount)
        assertTrue("FLAC 解出数据非空", flac.pcm.isNotEmpty())
        assertArrayEquals("FLAC 解码 PCM 必须与源 WAV 完全一致", wav.pcm, flac.pcm)
        Unit
    }

    @Test
    fun `ALAC_自研核与_WAV_参考_PCM_逐字节一致`() = runBlocking {
        val wav = decodeAsset("chime_16.wav")
        val alac = decodeAsset("chime_alac16.m4a")

        assertEquals("qiny.alac.decoder", alac.decoderName)
        assertEquals(48_000, alac.sampleRate)
        assertEquals(2, alac.channelCount)
        assertEquals("ALAC 裁剪首尾后的样本帧数应与源 WAV 一致", wav.frameCount, alac.frameCount)
        assertArrayEquals("ALAC 解码 PCM 必须与源 WAV 逐字节一致", wav.pcm, alac.pcm)
        Unit
    }

    @Test
    fun `文件随机读源与_PLATFORM_FIRST_优先级均可用`() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "qiny-offline-test.flac").apply {
            writeBytes(readAsset("chime_16.flac"))
        }
        try {
            val nativeDecoded = LosslessAudioDecoder.decodeAll(FileRandomAccessSource(file))
            assertEquals("qiny.flac.decoder", nativeDecoded.decoderName)

            val platformDecoded = decodeAsset("chime_16.flac", DecoderPriority.PLATFORM_FIRST)
            assertTrue(
                "PLATFORM_FIRST 应走平台解码器，实际 ${platformDecoded.decoderName}",
                !platformDecoded.decoderName.startsWith("qiny."),
            )
            assertEquals(nativeDecoded.sampleRate, platformDecoded.sampleRate)
            assertEquals(nativeDecoded.frameCount, platformDecoded.frameCount)
            assertArrayEquals(
                "平台解码转回 16 位整型后应与自研无损核逐样本一致",
                toInt16Samples(nativeDecoded),
                toInt16Samples(platformDecoded),
            )
        } finally {
            file.delete()
        }
        Unit
    }

    private fun toInt16Samples(audio: io.github.qiny.codec.DecodedAudio): ShortArray {
        val count = audio.pcm.size / audio.encoding.bytesPerSample
        val out = ShortArray(count)
        val view = java.nio.ByteBuffer.wrap(audio.pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            out[i] = when (audio.encoding) {
                io.github.qiny.core.codec.PcmEncoding.INT16 -> view.getShort(i * 2)
                io.github.qiny.core.codec.PcmEncoding.FLOAT -> (view.getFloat(i * 4) * 32768f).let {
                    kotlin.math.round(it).toInt().coerceIn(-32768, 32767).toShort()
                }

                io.github.qiny.core.codec.PcmEncoding.INT24 -> {
                    val p = i * 3
                    val v = ((audio.pcm[p].toInt() and 0xFF) or
                        ((audio.pcm[p + 1].toInt() and 0xFF) shl 8) or
                        (audio.pcm[p + 2].toInt() shl 16) or
                        (audio.pcm[p + 2].toInt() shl 24)).let {
                        if (it and 0x800000 != 0) it or -0x1000000 else it
                    } shr 8
                    v.coerceIn(-32768, 32767).toShort()
                }

                io.github.qiny.core.codec.PcmEncoding.INT32 -> (view.getInt(i * 4) shr 16).toShort()
            }
        }
        return out
    }
}
