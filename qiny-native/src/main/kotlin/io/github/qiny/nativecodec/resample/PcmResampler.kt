package io.github.qiny.nativecodec.resample

import io.github.qiny.codec.pcm.PcmConversion
import io.github.qiny.core.pcm.PcmSampleEncoding
import io.github.qiny.core.resample.PcmSampleResampler
import io.github.qiny.core.resample.ResamplerFilter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 交错 PCM 的有理比重采样，输出小端双精度浮点。
 *
 * 独占写出侧在设备接不下源采样率时用它把信号搬到设备声明的档位，链路仍是直送。
 *
 * 算法是窗函数加权的多相 sinc，也就是理想带限插值的直接近似：卷积核与历史管理在 native，
 * 系数由 [ResamplerFilter] 在 Kotlin 侧按 Kaiser 窗设计后整表传入。全程双精度，
 * 系数逐相位归一化到直流增益 1，相位用整数累加推演，长曲不漂移。
 * 阻带按 145 dB 设计、通带保留到 20 kHz，误差远低于 24 位 LSB 的一半。
 */
class PcmResampler(
    inputRate: Int,
    outputRate: Int,
    private val channels: Int,
    private val inputEncoding: Int,
) : PcmSampleResampler {

    /** 输出一帧对应的源帧前进量，与 [phases] 构成最简整数比 */
    private val sourceStep: Int
    private val phases: Int
    private val taps: Int

    private val handle: Long

    private var output = allocateOutput(0)
    private val empty = allocateOutput(0)
    private var closed = false

    init {
        require(inputRate > 0 && outputRate > 0) { "采样率必须为正：$inputRate -> $outputRate" }
        require(inputRate != outputRate) { "采样率相同不该重采样：$inputRate" }
        require(channels > 0) { "声道数必须为正：$channels" }
        require(inputEncoding in SUPPORTED_ENCODINGS) { "不支持的输入编码：$inputEncoding" }
        val divisor = gcd(inputRate, outputRate)
        sourceStep = inputRate / divisor
        phases = outputRate / divisor
        taps = ResamplerFilter.tapCount(inputRate, outputRate)
        handle = NativeResampler.create(
            coefficients = ResamplerFilter.coefficients(phases, taps, ResamplerFilter.cutoff(inputRate, outputRate)),
            phases = phases,
            taps = taps,
            sourceStep = sourceStep,
            channels = channels,
        )
        check(handle != 0L) { "重采样核建立失败：$inputRate -> $outputRate，$channels 声道" }
    }

    /**
     * 重采样一块输入，返回可直接打包送出的小端双精度缓冲。
     * 输入须整帧，末尾不足一帧的字节忽略并消费掉。
     */
    override fun process(input: ByteBuffer): ByteBuffer {
        val frames = input.remaining() / (PcmConversion.byteDepth(inputEncoding) * channels)
        val offset = input.position()
        input.position(input.limit())
        if (frames <= 0) return emptyOutput()
        // 每块输出至多 ceil(输入帧 × 输出/输入) 帧，多留八帧防边界取整
        val maxFrames = (frames.toLong() * phases / sourceStep).toInt() + EXTRA_FRAMES
        ensureOutput(maxFrames)
        val written = NativeResampler.process(handle, input, offset, frames, inputEncoding, output, maxFrames)
        check(written >= 0) { "重采样失败：$written" }
        return slicedExport(written)
    }

    /**
     * 曲末吐尽滤波器尾部：补零后再推一遍。
     * 只在曲末生效一次，之后返回空。
     */
    override fun drain(): ByteBuffer {
        val maxFrames = (taps.toLong() * phases / sourceStep).toInt() + EXTRA_FRAMES
        ensureOutput(maxFrames)
        val written = NativeResampler.drain(handle, output, maxFrames)
        check(written >= 0) { "重采样收尾失败：$written" }
        return slicedExport(written)
    }

    /** 冲刷：丢掉历史与相位，回到刚建立时的状态 */
    override fun reset() {
        if (!closed) NativeResampler.reset(handle)
    }

    override fun close() {
        if (closed) return
        closed = true
        NativeResampler.destroy(handle)
    }

    private fun slicedExport(frames: Int): ByteBuffer {
        output.position(0)
        output.limit(frames * channels * DOUBLE_BYTES)
        return output
    }

    private fun emptyOutput(): ByteBuffer {
        empty.clear()
        return empty
    }

    private fun ensureOutput(frames: Int) {
        if (output.capacity() >= frames * channels * DOUBLE_BYTES) return
        output = allocateOutput(frames)
    }

    private fun allocateOutput(frames: Int): ByteBuffer =
        ByteBuffer.allocateDirect(frames * channels * DOUBLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)

    private companion object {

        const val DOUBLE_BYTES = 8

        /** 输出帧数估算的安全余量 */
        const val EXTRA_FRAMES = 8

        /** native 侧支持的输入编码：解码器实际交出的那几种 */
        val SUPPORTED_ENCODINGS = setOf(
            PcmSampleEncoding.PCM_8BIT,
            PcmSampleEncoding.PCM_16BIT,
            PcmSampleEncoding.PCM_24BIT,
            PcmSampleEncoding.PCM_32BIT,
            PcmSampleEncoding.PCM_FLOAT,
        )

        fun gcd(a: Int, b: Int): Int {
            var x = a
            var y = b
            while (y != 0) {
                val remainder = x % y
                x = y
                y = remainder
            }
            return x
        }
    }
}
