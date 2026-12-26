package io.github.qiny.player.codec

import io.github.qiny.core.codec.AudioDecoderPlugin
import io.github.qiny.core.codec.DecoderRegistry
import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding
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

class QinyDecodersTest {

    private val pcm = PcmStreamFormat(PcmSampleFormat.Signed16, 48_000, 2)
    private val mp3 = Mp3StreamFormat(
        sampleRate = 44_100,
        channelCount = 2,
        version = MpegVersion.Mpeg1,
        layer = MpegLayer.Layer3,
        samplesPerFrame = 1152,
    )

    private class FakeDecoder : InProcessDecoder {
        override val channelCount: Int = 2
        override val sampleRate: Int = 48_000
        override val sampleCount: Int = 0

        override fun decode(data: ByteArray, length: Int) = Unit

        override fun frameByteCount(encoding: PcmEncoding): Int = 0

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int = 0
    }

    private class Plugin(
        override val name: String,
        private val accepts: (AudioStreamFormat) -> Boolean,
    ) : AudioDecoderPlugin {
        override fun create(format: AudioStreamFormat): DecoderAssembly? =
            if (accepts(format)) DecoderAssembly(FakeDecoder(), PcmEncoding.INT32) else null
    }

    @Test
    fun `默认链只有平台解码器`() {
        val registry = QinyDecoders.chain(emptyList()) as DecoderRegistry
        assertEquals(listOf(PlatformDecoderFactory.name), registry.pluginNames())
        assertEquals("qiny.platform", PlatformDecoderFactory.name)

        // 线性 PCM 不依赖原生库，平台链用纯 Kotlin 解码器兜底
        val assembly = registry.create(pcm)
        assertNotNull(assembly)
        assertEquals(PcmEncoding.FLOAT, assembly!!.outputEncoding)
    }

    @Test
    fun `第三方插件排在内置平台解码器之前并可覆盖`() {
        val custom = Plugin("third.party") { it === pcm }
        val registry = QinyDecoders.chain(listOf(custom)) as DecoderRegistry
        assertEquals(listOf("third.party", "qiny.platform"), registry.pluginNames())

        val assembly = registry.create(pcm)
        assertEquals(PcmEncoding.INT32, assembly!!.outputEncoding)
    }

    @Test
    fun `关闭内置后只用传入插件`() {
        val custom = Plugin("third.party") { it === pcm }
        val registry = QinyDecoders.chain(listOf(custom), includeBuiltIn = false) as DecoderRegistry
        assertEquals(listOf("third.party"), registry.pluginNames())
        assertNotNull(registry.create(pcm))
        // 没插件接管的格式直接返回 null（JVM 单测里平台编解码器不可用也返回 null）
        assertNull(registry.create(mp3))

        val empty = QinyDecoders.chain(emptyList(), includeBuiltIn = false)
        assertNull(empty.create(pcm))
    }

    @Test
    fun `离线工厂只包含显式传入的插件`() {
        val registry = QinyDecoders.offlineFactory(emptyList()) as DecoderRegistry
        assertTrue(registry.pluginNames().isEmpty())
        assertNull(registry.create(pcm))

        val custom = Plugin("third.party") { it === pcm }
        val withPlugin = QinyDecoders.offlineFactory(listOf(custom))
        assertEquals(PcmEncoding.INT32, withPlugin.create(pcm)!!.outputEncoding)
    }
}