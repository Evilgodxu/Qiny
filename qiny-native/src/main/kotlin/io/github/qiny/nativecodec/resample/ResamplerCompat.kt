package io.github.qiny.nativecodec.resample

import io.github.qiny.core.resample.PcmSampleResampler as CorePcmSampleResampler

/** 重采样核接口与滤波器设计已上移到 `:qiny-core`（供无原生依赖的共享输出重采样使用），这里保留旧名兼容 */
typealias PcmSampleResampler = CorePcmSampleResampler

typealias ResamplerFilter = io.github.qiny.core.resample.ResamplerFilter
