package io.github.qiny.core.codec

import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.container.Mp3StreamFormat
import io.github.qiny.core.container.MpegLayer
import io.github.qiny.core.container.MpegVersion
import io.github.qiny.core.container.PcmSampleFormat
import io.github.qiny.core.container.PcmStreamFormat
import io.github.qiny.core.engine.DecoderAssembly
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderRegistryTest {

    private val mp3 = Mp3StreamFormat(
        sampleRate = 44_100,
        channelCount = 2,
        version = MpegVersion.Mpeg1,
        layer = MpegLayer.Layer3,
        samplesPerFrame = 1152,
    )
    private val pcm = PcmStreamFormat(PcmSampleFormat.Signed16, 48_000, 2)

    private class FakeDecoder : InProcessDecoder {
        override val channelCount: Int = 2
        override val sampleRate: Int = 44_100
        override val sampleCount: Int = 0

        override fun decode(data: ByteArray, length: Int) = Unit

        override fun frameByteCount(encoding: PcmEncoding): Int = 0

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int = 0
    }

    private class Plugin(
        override val name: String,
        private val accepts: (AudioStreamFormat) -> Boolean,
        private val explode: Boolean = false,
    ) : AudioDecoderPlugin {
        var calls = 0

        override fun create(format: AudioStreamFormat): DecoderAssembly? {
            calls++
            if (explode) throw IllegalStateException("boom")
            return if (accepts(format)) DecoderAssembly(FakeDecoder(), PcmEncoding.INT16) else null
        }
    }

    @Test
    fun `链按注册顺序询问且不接管的插件被跳过`() {
        val first = Plugin("first", accepts = { false })
        val second = Plugin("second", accepts = { it === mp3 })
        val registry = DecoderRegistry(listOf(first, second))

        val assembly = registry.create(mp3)

        assertNotNull(assembly)
        assertEquals(PcmEncoding.INT16, assembly!!.outputEncoding)
        assertEquals(1, first.calls)
        assertEquals(1, second.calls)
        assertNull(registry.create(pcm))
    }

    @Test
    fun `插件抛异常不影响后续插件`() {
        val broken = Plugin("broken", accepts = { true }, explode = true)
        val fallback = Plugin("fallback", accepts = { it === pcm })
        val registry = DecoderRegistry(listOf(broken, fallback))

        val assembly = registry.create(pcm)

        assertNotNull(assembly)
        assertEquals(1, broken.calls)
        assertEquals(1, fallback.calls)
    }

    @Test
    fun `同名注册替换原位且可插到链首`() {
        val old = Plugin("decoder", accepts = { it === mp3 })
        val replacement = Plugin("decoder", accepts = { it === pcm })
        val registry = DecoderRegistry(listOf(old, Plugin("other", accepts = { false })))
        registry.register(replacement)
        assertEquals(listOf("decoder", "other"), registry.pluginNames())
        assertNull(registry.create(mp3))
        assertNotNull(registry.create(pcm))

        val priority = Plugin("priority", accepts = { it === mp3 })
        registry.registerFirst(priority)
        assertEquals(listOf("priority", "decoder", "other"), registry.pluginNames())
        assertNotNull(registry.create(mp3))
        assertTrue(registry.unregister("priority"))
        assertNull(registry.create(mp3))
    }

    @Test
    fun `空链不接管任何格式`() {
        val registry = DecoderRegistry()
        assertNull(registry.create(mp3))
        assertEquals(0, registry.size)
        registry.clear()
        assertEquals(emptyList<String>(), registry.pluginNames())
    }
}