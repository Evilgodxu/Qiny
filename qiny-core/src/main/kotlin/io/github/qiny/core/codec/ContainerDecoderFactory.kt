package io.github.qiny.core.codec

import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.engine.DecoderAssembly

/**
 * 按容器解析出的流规格装配解码器。
 * 实现方不接管的格式返回 null，由上层（如平台回退或自定义解码器）继续尝试。
 */
fun interface ContainerDecoderFactory {
    fun create(format: AudioStreamFormat): DecoderAssembly?
}
