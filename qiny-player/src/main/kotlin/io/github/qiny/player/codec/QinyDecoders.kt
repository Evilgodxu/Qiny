package io.github.qiny.player.codec

import io.github.qiny.codec.ContainerTrackOpener
import io.github.qiny.core.codec.AudioDecoderPlugin
import io.github.qiny.core.codec.ContainerDecoderFactory
import io.github.qiny.core.codec.DecoderRegistry
import io.github.qiny.core.container.RandomAccessSource
import io.github.qiny.core.engine.TimelineEntry

/**
 * 解码器装配的公开入口：把第三方插件、可选的自研无损插件与平台默认解码器编成一条有序链。
 *
 * - 用户插件排在前面，可覆盖任意内置解码器；
 * - `includeBuiltIn = true`（默认）时链尾挂 [PlatformDecoderFactory]（平台 MediaCodec + 纯 Kotlin PCM/AIFF-C）；
 * - `includeBuiltIn = false` 时只用传入的插件；
 * - 自研原生无损核位于可选模块 `qiny-native`，通过 `decoderPlugins = listOf(LosslessDecoderFactory)` 接入；
 * - 离线 `LosslessAudioDecoder.decodeAll(..., decoderFactory = ...)` 同样接受任意
 *   [AudioDecoderPlugin] 或 `QinyDecoders.offlineFactory(plugins)`。
 */
object QinyDecoders {

    /** 播放器默认解码器链：用户插件 → 平台内置（可选） */
    fun chain(
        plugins: List<AudioDecoderPlugin>,
        includeBuiltIn: Boolean = true,
    ): ContainerDecoderFactory {
        val registry = DecoderRegistry(plugins)
        if (includeBuiltIn) registry.register(PlatformDecoderFactory)
        return registry
    }

    /** 离线解码链：只包含调用方显式传入的插件（自研/第三方），不隐式挂任何内置解码器 */
    fun offlineFactory(plugins: List<AudioDecoderPlugin>): ContainerDecoderFactory =
        DecoderRegistry(plugins)

    /** 用给定解码器链装配一个不依赖 Android 上下文的容器打开器（离线/自定义数据源） */
    fun trackOpener(
        openSource: (TimelineEntry) -> RandomAccessSource,
        plugins: List<AudioDecoderPlugin>,
        includeBuiltIn: Boolean = true,
    ): ContainerTrackOpener = ContainerTrackOpener(
        openSource = openSource,
        decoderFactory = chain(plugins, includeBuiltIn),
    )
}