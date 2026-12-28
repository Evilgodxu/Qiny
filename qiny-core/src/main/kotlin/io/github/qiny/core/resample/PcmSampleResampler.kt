package io.github.qiny.core.resample

import java.io.Closeable
import java.nio.ByteBuffer

/** 重采样核的最小接口，便于写出端在纯 JVM 单测里替换原生依赖 */
interface PcmSampleResampler : Closeable {
    fun process(input: ByteBuffer): ByteBuffer
    fun drain(): ByteBuffer
    fun reset()
}

/**
 * 重采样器工厂：可选原生模块（`qiny-native` 的 `NativePcmResamplerFactory`）实现后经
 * `QinyPlayerConfig.sharedResamplerFactory` 接入共享输出重采样。返回 null 表示放弃对齐、直通。
 */
fun interface PcmResamplerFactory {
    fun create(inputRate: Int, outputRate: Int, channels: Int, inputEncoding: Int): PcmSampleResampler?
}