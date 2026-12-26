package io.github.qiny.analysis

import io.github.qiny.core.engine.OutputParameters
import io.github.qiny.core.engine.OutputParametersLoader
import io.github.qiny.core.engine.TimelineEntry
import java.util.Locale
import kotlin.math.pow

/**
 * ReplayGain 标签值的格式化 / 解析 / 线性增益换算。
 *
 * 口径与 ReplayGain 2.0 一致：增益以 dB 记，峰值是线性峰值（1.0 = 满幅），
 * 参考响度取 [REPLAY_GAIN_REFERENCE_LUFS]（-18 LUFS）。
 */

/** 增益文本，形如 `-6.21 dB`；固定 Locale.US 防小数点变逗号 */
fun formatReplayGainDb(gainDb: Double): String = String.format(Locale.US, "%.2f dB", gainDb)

/** 线性峰值文本，六位小数 */
fun formatReplayGainPeak(peak: Double): String = String.format(Locale.US, "%.6f", peak)

/** 参考响度文本，形如 `-18.00 LUFS`（非 ReplayGain 的 dB 刻度） */
fun formatReplayGainReferenceLoudness(lufs: Double): String =
    String.format(Locale.US, "%.2f LUFS", lufs)

/** 线性增益结果：linear 为音量系数，limited 表示曾按峰值上限限幅 */
data class ReplayGainGain(val linear: Float, val limited: Boolean)

/** 取标签增益 dB；缺失或非数字返回 null，与 0 dB 区分 */
fun parseReplayGainDb(raw: String?): Double? = raw?.numericPrefix()?.toDoubleOrNull()

/** 从标签原文取线性峰值；非正数视同缺失 */
fun parseReplayGainPeak(raw: String?): Double? =
    raw?.trim()?.toDoubleOrNull()?.takeIf { it > 0.0 }

/** dB 转线性系数并按峰值限幅；峰值缺失不限幅 */
fun replayGainLinear(gainDb: Double, peak: Double?): ReplayGainGain {
    val linear = 10.0.pow(gainDb / 20.0)
    if (peak == null) return ReplayGainGain(linear.toFloat(), false)
    val ceiling = 1.0 / peak
    return if (linear > ceiling) {
        ReplayGainGain(ceiling.toFloat(), true)
    } else {
        ReplayGainGain(linear.toFloat(), false)
    }
}

/**
 * 曲目标签折算成输出侧线性增益：缺失增益为 1；
 * 有峰值标签按 1/peak 封顶，抬增益也不会削波；
 * 没有峰值则无从保证余量，只允许衰减。
 */
fun replayGainTrackLinear(gainDbText: String?, peakText: String?): Float {
    val gainDb = parseReplayGainDb(gainDbText) ?: return 1f
    if (!gainDb.isFinite()) return 1f
    val peak = parseReplayGainPeak(peakText)
    val linear = replayGainLinear(gainDb, peak).linear
    if (!linear.isFinite() || linear < 0f) return 1f
    return if (peak == null) linear.coerceAtMost(1f) else linear
}

/** 把一次整曲测量折算成应当写入标签的三元组（增益 / 峰值 / 参考响度） */
data class ReplayGainTagValues(
    val trackGain: String,
    val trackPeak: String,
    val referenceLoudness: String,
)

/** 由响度测量结果生成标准 ReplayGain 2.0 标签文本 */
fun ReplayGainMeasurement.toTagValues(): ReplayGainTagValues = ReplayGainTagValues(
    trackGain = formatReplayGainDb(gainDb),
    trackPeak = formatReplayGainPeak(peak),
    referenceLoudness = formatReplayGainReferenceLoudness(REPLAY_GAIN_REFERENCE_LUFS),
)

private fun String.numericPrefix(): String? {
    val trimmed = trim()
    val end = trimmed.indexOfFirst { it !in "+-.0123456789" }
    val head = (if (end < 0) trimmed else trimmed.take(end)).trimEnd('.')
    return head.takeIf { it.isNotEmpty() && it != "+" && it != "-" && it != "." }
}
/**
 * 把任意来源（内嵌标签、数据库或实时测量）的曲目线性增益接成播放器的 [OutputParametersLoader]：
 * 返回 `QinyPlayerConfig(outputParametersLoader = replayGainOutputParametersLoader { entry -> ... })` 即生效。
 * 增益非法（非有限或为负）时回退 1f，过大时按 [MAX_REPLAY_GAIN] 收口。
 */
fun replayGainOutputParametersLoader(
    linearGainOf: suspend (TimelineEntry) -> Float,
): OutputParametersLoader = OutputParametersLoader { entry ->
    val gain = linearGainOf(entry)
    val linear = if (gain.isFinite() && gain >= 0f) gain.coerceAtMost(MAX_REPLAY_GAIN) else 1f
    OutputParameters(linearGain = linear)
}

/** 线性增益上限 +12dB，防止坏标签一路放大到削波 */
const val MAX_REPLAY_GAIN: Float = 4f
