package io.github.qiny.core.codec

import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.engine.DecoderAssembly
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 可独立发布、可插拔的解码器插件。
 *
 * 播放器与离线解码都只面向这个接口装配解码器：内置自研无损核、平台 MediaCodec 适配与第三方解码器
 * 地位相同。返回 null 表示本插件不接管该格式，由解码器链中的后续插件继续处理。
 */
interface AudioDecoderPlugin : ContainerDecoderFactory {

    /** 插件标识，用于在链中替换或摘除 */
    val name: String

    /** 为给定流规格装配解码器；不接管的格式返回 null */
    override fun create(format: AudioStreamFormat): DecoderAssembly?
}

/**
 * 有序解码器链：依次询问已注册的插件，首个返回非空装配的插件生效。
 *
 * 播放器默认把用户插件放在内置链之前；内置无损核与平台解码器本身也只是链上的普通插件，
 * 通过 `QinyPlayerConfig.includeBuiltInDecoders = false` 可整体退出。
 * 注册操作线程安全，可在播放期增减；已打开的轨道不受影响。
 */
class DecoderRegistry(plugins: List<AudioDecoderPlugin> = emptyList()) : ContainerDecoderFactory {

    private val plugins = CopyOnWriteArrayList<AudioDecoderPlugin>().apply { addAll(plugins) }

    /** 当前链上的插件名，按询问顺序 */
    fun pluginNames(): List<String> = plugins.map { it.name }

    val size: Int get() = plugins.size

    /** 追加到链尾；同名插件已存在时替换原位置 */
    @Synchronized
    fun register(plugin: AudioDecoderPlugin) {
        val index = plugins.indexOfFirst { it.name == plugin.name }
        if (index >= 0) plugins[index] = plugin else plugins.add(plugin)
    }

    /** 插到链首，优先于已有插件 */
    @Synchronized
    fun registerFirst(plugin: AudioDecoderPlugin) {
        unregister(plugin.name)
        plugins.add(0, plugin)
    }

    /** 按名字摘除，返回是否摘到了插件 */
    @Synchronized
    fun unregister(name: String): Boolean = plugins.removeAll { it.name == name }

    /** 清空整条链 */
    fun clear() {
        plugins.clear()
    }

    override fun create(format: AudioStreamFormat): DecoderAssembly? {
        for (plugin in plugins) {
            val assembly = try {
                plugin.create(format)
            } catch (_: RuntimeException) {
                // 单个第三方插件装配失败不应拖垮整条链，交给后续插件
                null
            }
            if (assembly != null) return assembly
        }
        return null
    }
}