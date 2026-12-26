package io.github.qiny.player.output

import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.engine.ReroutableOutputSink
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

/** 独占路由接管音量期间外层播放器音量不再叠乘，离开独占路由恢复应用音量 */
class VolumePcmSinkTest {

    private class RecordingReroutableSink : ReroutableOutputSink {
        var lastGain: Float? = null
        var externalVolume = false
        var externalRoute = false

        override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) = Unit

        override fun write(pcm: ByteBuffer, gain: Float): Int {
            lastGain = gain
            return pcm.remaining()
        }

        override fun play() = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun close() = Unit
        override fun refreshRoute(): Boolean = false
        override fun isExternalRouteActive(): Boolean = externalRoute
        override fun isExternalVolumeControlActive(): Boolean = externalVolume
    }

    @Test
    fun `普通可换路输出仍叠乘播放器音量`() {
        val target = RecordingReroutableSink()
        val sink = ReroutableVolumePcmSink(target) { 0.25f }

        sink.write(ByteBuffer.allocateDirect(16), 0.8f)
        assertEquals(0.2f, target.lastGain!!, 1e-6f)
        assertEquals(false, sink.isExternalVolumeControlActive())
    }

    @Test
    fun `独占音量接管时不再叠乘外层音量`() {
        val target = RecordingReroutableSink()
        target.externalVolume = true
        val sink = ReroutableVolumePcmSink(target) { 0.25f }

        sink.write(ByteBuffer.allocateDirect(16), 0.8f)
        assertEquals(0.8f, target.lastGain!!, 1e-6f)
        assertEquals(true, sink.isExternalVolumeControlActive())
    }
}
