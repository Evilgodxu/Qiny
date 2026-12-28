package io.github.qiny.core.resample

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 重采样滤波器的设计：抽头数、截止频率与多相系数表。
 *
 * 窗函数加权 sinc 的经典做法——通带保住 20 kHz，过渡带铺到下限奈奎斯特，
 * 阻带按 145 dB 定 Kaiser 窗形，长度按过渡带宽度估算。
 * 系数逐相位归一化到直流增益 1，避免相位间的周期性电平起伏。
 */
object ResamplerFilter {

    /** 抽头数，按过渡带宽度自适应 */
    fun tapCount(inputRate: Int, outputRate: Int): Int {
        val nyquist = lowerNyquist(inputRate, outputRate)
        val transition = (nyquist - passbandEdge(inputRate, nyquist)).coerceAtLeast(nyquist * MIN_TRANSITION)
        val length = ((STOPBAND_DB - 8.0) / (2.285 * 2.0 * PI * transition)).toInt()
        return (length.coerceIn(MIN_TAPS, MAX_TAPS) + 1) / 2 * 2
    }

    /** 滤波器截止频率，取通带边与下限奈奎斯特的中点，过渡带对称铺在两侧 */
    fun cutoff(inputRate: Int, outputRate: Int): Double {
        val nyquist = lowerNyquist(inputRate, outputRate)
        return (passbandEdge(inputRate, nyquist) + nyquist) / 2.0
    }

    /** 按下限奈奎斯特归一化的截止频率 */
    fun lowerNyquist(inputRate: Int, outputRate: Int): Double =
        0.5 * min(1.0, outputRate.toDouble() / inputRate)

    /** 通带边：保住 20 kHz 的完整听感，取样率本身不够时留出 91.3% 的奈奎斯特 */
    fun passbandEdge(inputRate: Int, nyquist: Double): Double =
        min(PASSBAND_TARGET_HZ / inputRate, PASSBAND_ROLLOFF * nyquist)

    /** 生成 [phases] 行 × [taps] 列的系数表，每行和为 1 */
    fun coefficients(phases: Int, taps: Int, cutoff: Double): DoubleArray {
        val half = taps / 2
        val beta = 0.1102 * (STOPBAND_DB - 8.7)
        val windowNormal = besselI0(beta)
        val table = DoubleArray(phases * taps)
        for (phase in 0 until phases) {
            val fraction = phase.toDouble() / phases
            var sum = 0.0
            val row = phase * taps
            for (tap in 0 until taps) {
                // 输出点在源帧 floor(t)+fraction，抽头 tap 对应相对位移
                val offset = fraction + (half - 1) - tap
                // 窗必须按到输出点的距离取值：按抽头序号取会让窗心随相位偏离 sinc 峰，
                // 输入奈奎斯特以上的成像抑制会从 145 dB 退到五六十 dB
                val distance = offset / half
                val window = if (abs(distance) >= 1.0) {
                    0.0
                } else {
                    besselI0(beta * sqrt(1.0 - distance * distance)) / windowNormal
                }
                val argument = 2.0 * cutoff * offset
                val sinc = if (abs(argument) < 1e-12) 1.0 else sin(PI * argument) / (PI * argument)
                val value = 2.0 * cutoff * sinc * window
                table[row + tap] = value
                sum += value
            }
            if (sum != 0.0) {
                for (tap in 0 until taps) table[row + tap] /= sum
            }
        }
        return table
    }

    /** 零阶第一类贝塞尔函数，级数到收敛为止 */
    fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        val quarter = x * x / 4.0
        var index = 1
        while (index < 64) {
            term *= quarter / (index * index)
            sum += term
            if (term < 1e-15) break
            index++
        }
        return sum
    }

    /** 阻带衰减目标：145 dB 时数值误差已低于 24 位 LSB 的一半 */
    private const val STOPBAND_DB = 145.0

    /** 通带占到下限奈奎斯特的比例：取样率本身撑不满 20 kHz 时的兜底 */
    private const val PASSBAND_ROLLOFF = 0.913

    /** 听感上限，过渡带从这里铺到下限奈奎斯特 */
    private const val PASSBAND_TARGET_HZ = 20_000.0

    /** 过渡带相对奈奎斯特的下限，防止极端取样比算出畸长的滤波器 */
    private const val MIN_TRANSITION = 0.01

    /** 抽头上下限：下限保住基本形状，上限守住实时性 */
    private const val MIN_TAPS = 64
    private const val MAX_TAPS = 768
}