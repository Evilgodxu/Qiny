package io.github.qiny.player.codec

import io.github.qiny.core.container.FlacStreamFormat
import org.junit.Assert.assertEquals
import org.junit.Test

class FlacStreamHeaderTest {

    @Test
    fun `csd-0 头为 42 字节且采样率声道位深与样本总数逐位正确`() {
        val cases = listOf(
            Triple(48_000, 2, 16) to 144_000L,
            Triple(44_100, 2, 16) to 1_234_567L,
            Triple(96_000, 1, 24) to 9_876_543L,
            Triple(192_000, 8, 32) to 987_654_321L,
        )
        for ((params, totalSamples) in cases) {
            val (sr, ch, bps) = params
            val format = FlacStreamFormat(
                sampleRate = sr,
                channelCount = ch,
                bitsPerSample = bps,
                minBlockSize = 4096,
                maxBlockSize = 8192,
                minFrameSize = 100,
                maxFrameSize = 9999,
                totalSamples = totalSamples,
            )
            val header = flacStreamHeader(format)
            assertEquals(42, header.size)
            assertEquals("fLaC", String(header, 0, 4, Charsets.US_ASCII))

            val packed = (0 until 8).fold(0L) { acc, i ->
                (acc shl 8) or (header[18 + i].toLong() and 0xFF)
            }
            assertEquals(sr.toLong(), packed ushr 44)
            assertEquals(ch - 1, ((packed ushr 41) and 0x7).toInt())
            assertEquals(bps - 1, ((packed ushr 36) and 0x1F).toInt())
            assertEquals(totalSamples, packed and 0xFFFFFFFFFL)
        }
    }
}
