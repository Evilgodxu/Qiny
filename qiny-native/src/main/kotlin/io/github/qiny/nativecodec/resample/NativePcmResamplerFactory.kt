package io.github.qiny.nativecodec.resample

import io.github.qiny.core.resample.PcmResamplerFactory
import io.github.qiny.core.resample.PcmSampleResampler

/** 自研原生重采样器工厂：接入共享输出重采样时传给 `QinyPlayerConfig.sharedResamplerFactory` */
object NativePcmResamplerFactory : PcmResamplerFactory {
    override fun create(inputRate: Int, outputRate: Int, channels: Int, inputEncoding: Int): PcmSampleResampler =
        PcmResampler(inputRate, outputRate, channels, inputEncoding)
}
