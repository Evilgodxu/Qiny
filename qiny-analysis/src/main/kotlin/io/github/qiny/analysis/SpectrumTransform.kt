package io.github.qiny.analysis

/**
 * 可替换的频谱变换核：一窗单声道浮点样本 → 各频带平均功率。
 *
 * 默认实现 [KotlinSpectrumTransform] 是纯 Kotlin 基 2 FFT，无原生依赖、可在任意 JVM 运行；
 * 需要原生加速或自定义频带划分时，实现本接口并注入 [QinyAudioAnalyzer] 即可。
 * 实现须线程安全或由调用方保证串行调用。
 */
interface SpectrumTransform {

    /** 输入窗样本数（如 2048） */
    val frameSize: Int

    /** 输出频带数（如 512） */
    val rows: Int

    /**
     * 变换一窗 [samples]（长度至少 [frameSize]，原始未加窗样本），
     * 把 [rows] 个频带的平均功率写入 [out]。
     */
    fun analyse(samples: FloatArray, out: FloatArray)
}

/**
 * 默认频谱变换：2048 点实信号 Hann 窗 + 基 2 FFT（1025 个半谱桶）→ 512 个等宽频带平均功率。
 *
 * 与 YiChaoMusic 原生核的频带折叠公式保持一致；未做 1/N 归一化（强度最终按整曲峰值相对归一）。
 */
class KotlinSpectrumTransform(
    override val frameSize: Int = 2048,
    override val rows: Int = 512,
) : SpectrumTransform {

    init {
        require(frameSize > 0 && frameSize and (frameSize - 1) == 0) { "frameSize 须为 2 的幂：$frameSize" }
        require(rows > 0) { "rows 必须为正：$rows" }
    }

    private val window = Fft.hannWindow(frameSize)
    private val windowed = FloatArray(frameSize)
    private val re = FloatArray(frameSize)
    private val im = FloatArray(frameSize)
    private val bins = frameSize / 2 + 1
    private val power = FloatArray(bins)

    override fun analyse(samples: FloatArray, out: FloatArray) {
        require(samples.size >= frameSize) { "输入样本不足一窗：需要 $frameSize，实际 ${samples.size}" }
        require(out.size >= rows) { "输出频带缓冲不足：需要 $rows，实际 ${out.size}" }
        for (i in 0 until frameSize) {
            windowed[i] = samples[i] * window[i]
            re[i] = windowed[i]
            im[i] = 0f
        }
        Fft.transform(re, im)
        for (k in 0 until bins) {
            power[k] = re[k] * re[k] + im[k] * im[k]
        }
        var bin = 0
        for (row in 0 until rows) {
            // 行末桶号向上取整：与忆潮原生核 foldBands 同序
            val end = ((row + 1L) * bins + rows - 1) / rows
            var acc = 0f
            var count = 0
            while (bin < end && bin < bins) {
                acc += power[bin]
                bin++
                count++
            }
            out[row] = if (count > 0) acc / count else 0f
        }
    }
}