package io.github.qiny.usb

import io.github.qiny.usb.model.HardwareVolumeRange
import io.github.qiny.usb.model.defaultHardwareVolume
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 数字音量无硬件接管时的档数：-80dB 到 0dB，每档 0.5dB（共 160 档步长）。
 * 硬件接管后档数与步长都由设备决定。
 */
const val EXCLUSIVE_VOLUME_STEPS: Int = 160

/** 数字音量基准步长与未读到硬件刻度时的兜底步长，单位 1/256 dB：0.5dB × 256 */
const val EXCLUSIVE_VOLUME_STEP_UNITS: Int = 128

/** 软件衰减下限 -80dB，单位 1/256 dB */
const val EXCLUSIVE_VOLUME_MIN_UNITS: Int = -80 * 256

/** 数字音量默认 -30dB，单位 1/256 dB */
const val EXCLUSIVE_VOLUME_DEFAULT_UNITS: Int = -30 * 256

private const val CONTINUOUS_HARDWARE_TARGET_STEPS = 100

/** 1/256 dB 刻度转为最多一位小数的分贝文本，整数省略小数位 */
fun formatVolumeDb(units: Int): String {
    val tenths = (units * 10.0 / 256).roundToInt()
    val sign = if (tenths < 0) "-" else ""
    val absTenths = kotlin.math.abs(tenths)
    val whole = absTenths / 10
    val frac = absTenths % 10
    val number = if (frac == 0) whole.toString() else "$whole.$frac"
    return "$sign$number dB"
}

/**
 * 独占音量策略结论（每次回退的原因可直接展示，方便宿主与开发者排查）：
 * - [HARDWARE]：DAC 硬件音量接管，软件不再叠乘音量，设备完成硬件缩放；
 * - [DIGITAL_HARDWARE_DISABLED]：调用方关闭硬件音量优先，主动使用独占自持数字音量；
 * - [DIGITAL_NO_SESSION]：当前无接管中的 DAC 会话（未接入、已归还或正在让出），由数字音量承接；
 * - [DIGITAL_NO_HARDWARE_RANGE]：DAC 未声明可写音量单元或读不到区间，自动回退数字音量；
 * - [DIGITAL_HARDWARE_WRITE_FAILED]：硬件音量首次或后续写入失败，为保证不炸耳立即回退数字音量。
 */
enum class ExclusiveVolumePolicy {
    HARDWARE,
    DIGITAL_HARDWARE_DISABLED,
    DIGITAL_NO_SESSION,
    DIGITAL_NO_HARDWARE_RANGE,
    DIGITAL_HARDWARE_WRITE_FAILED,
}

/**
 * 独占音量当前生效刻度与策略快照。
 * 单位均为 1/256 dB；[currentStep] / [minStep] / [maxStep] 可直接驱动离散档位 Slider。
 */
data class ExclusiveVolumeScale(
    val currentUnits: Int,
    val minUnits: Int,
    val maxUnits: Int,
    val stepUnits: Int,
    val currentStep: Int,
    val minStep: Int,
    val maxStep: Int,
    val isHardwareControlled: Boolean,
    val policy: ExclusiveVolumePolicy,
) {
    /** 归一化进度 0..1，可直接给 Slider */
    val fraction: Float
        get() = if (maxStep <= minStep) 0f else (currentStep - minStep).toFloat() / (maxStep - minStep)

    /** 当前生效音量的分贝文本（如 "-30 dB"） */
    val label: String get() = formatVolumeDb(currentUnits)

    val minLabel: String get() = formatVolumeDb(minUnits)
    val maxLabel: String get() = formatVolumeDb(maxUnits)

    fun labelForStep(step: Int): String = formatVolumeDb(minUnits + step * stepUnits)
}

/**
 * 独占自持音量：数字音量与硬件音量互斥，任一时刻只生效一种（对齐忆潮）。
 *
 * - 数字音量默认 -30dB，档位 -80..0dB、每档 0.5dB；仅在硬件音量未接管时生效；
 * - 硬件音量区间生效时接管响度，默认取设备区间自下而上的 25%（有历史设置用历史设置），
 *   步长跟随设备声明的最小步进；设备未声明步进（连续音量）时按区间宽度自适应约 100 档；
 * - 启用前先写设备、写成功才 [setHardwareRange] 让软件让位；归还时软件先接回数字衰减；
 * - 区间两端收口到 [-80dB, 0dB]，上限向内对齐到步长栅格，写入永不越过设备声明；
 * - 全部状态按 volatile 跨线程读写，播放线程每块 PCM 只读一次 [softwareGain]。
 */
class ExclusiveVolume(initialDigitalUnits: Int = EXCLUSIVE_VOLUME_DEFAULT_UNITS) {

    @Volatile
    private var digitalUnits = initialDigitalUnits.coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0)

    @Volatile
    private var digitalGain = gainOf(digitalUnits)

    @Volatile
    private var hardware: HardwareVolumeRange? = null

    @Volatile
    private var hardwareUnits = 0

    /** 用户设置过的硬件音量偏好，1/256 dB；null 表示用区间 25% 默认值 */
    @Volatile
    private var hardwareSettingUnits: Int? = null

    @Volatile
    private var minUnits = EXCLUSIVE_VOLUME_MIN_UNITS

    @Volatile
    private var maxUnits = 0

    @Volatile
    private var stepUnits = EXCLUSIVE_VOLUME_STEP_UNITS

    @Volatile
    private var lastPolicy: ExclusiveVolumePolicy = ExclusiveVolumePolicy.DIGITAL_NO_SESSION

    /** 当前是否由硬件音量控制输出；此时数字音量不生效 */
    val isHardwareControlled: Boolean get() = hardware != null

    /** 当前生效的音量：硬件接管时为硬件值，否则为数字值，单位 1/256 dB */
    val currentVolumeUnits: Int get() = if (hardware != null) hardwareUnits else digitalUnits

    /** 当前数字音量设定值（不受硬件接管影响的独立记忆值） */
    val digitalVolumeUnits: Int get() = digitalUnits

    /** 当前生效策略结论 */
    val policy: ExclusiveVolumePolicy get() = lastPolicy

    fun scale(): ExclusiveVolumeScale = ExclusiveVolumeScale(
        currentUnits = currentVolumeUnits,
        minUnits = minUnits,
        maxUnits = maxUnits,
        stepUnits = stepUnits,
        currentStep = currentStep,
        minStep = currentMinStep,
        maxStep = currentMaxStep,
        isHardwareControlled = isHardwareControlled,
        policy = lastPolicy,
    )

    /** 当前档位序号，下限档位为 [currentMinStep] */
    val currentStep: Int
        get() {
            val step = stepUnits.coerceAtLeast(1)
            return ((currentVolumeUnits - minUnits) / step).coerceIn(0, currentMaxStep)
        }

    val currentMinStep: Int get() = 0

    val currentMaxStep: Int get() = ((maxUnits - minUnits) / stepUnits.coerceAtLeast(1)).coerceAtLeast(0)

    /**
     * 启用或归还硬件音量。
     * 调用方须先按 [previewHardwareValue] 把值写进设备再启用；归还（range=null）时软件立刻接回衰减。
     */
    fun setHardwareRange(
        range: HardwareVolumeRange?,
        policy: ExclusiveVolumePolicy = if (range != null) ExclusiveVolumePolicy.HARDWARE else ExclusiveVolumePolicy.DIGITAL_NO_SESSION,
    ): Boolean {
        val previous = currentVolumeUnits
        if (range == null) {
            hardware = null
            minUnits = EXCLUSIVE_VOLUME_MIN_UNITS
            maxUnits = 0
            stepUnits = EXCLUSIVE_VOLUME_STEP_UNITS
        } else {
            val grid = gridOf(range)
            val target = resolveHardwareTarget(range, grid)
            hardwareUnits = target
            minUnits = grid.min
            maxUnits = grid.max
            stepUnits = grid.step
            hardware = range
        }
        lastPolicy = policy
        return currentVolumeUnits != previous
    }

    /** 接管前预演：该区间下应写进设备的值，不改动任何状态 */
    fun previewHardwareValue(range: HardwareVolumeRange): Int =
        resolveHardwareTarget(range, gridOf(range))

    /** 当前音量在设备侧应写的值；数字音量生效时为 null */
    fun hardwareValue(): Int? = hardware?.let { hardwareUnits }

    /** 当前应施加的线性增益，取值 0..1 */
    fun gain(): Float = softwareGain() ?: 1f

    /** 独占写出端仍需施加的数字音量；null 表示硬件音量已生效，软件不再计算或相乘 */
    fun softwareGain(): Float? {
        if (hardware != null) return null
        return digitalGain
    }

    /** 写入当前生效模式的档位序号，返回是否变化；越界按区间两端收口 */
    fun setStep(value: Int): Boolean {
        if (hardware != null) {
            val next = minUnits + value.coerceIn(0, currentMaxStep) * stepUnits
            if (next == hardwareUnits) return false
            hardwareUnits = next
            hardwareSettingUnits = next
            return true
        }
        val next = (EXCLUSIVE_VOLUME_MIN_UNITS + value.coerceIn(0, EXCLUSIVE_VOLUME_STEPS) * EXCLUSIVE_VOLUME_STEP_UNITS)
            .coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0)
        if (next == digitalUnits) return false
        digitalUnits = next
        digitalGain = gainOf(next)
        return true
    }

    /** 恢复持久化的数字音量，单位 1/256 dB；落不上数字栅格时取最近档 */
    fun restoreDigitalVolume(units: Int): Boolean {
        val next = snapToGrid(units.coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0), EXCLUSIVE_VOLUME_MIN_UNITS, EXCLUSIVE_VOLUME_STEP_UNITS)
            .coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0)
        if (next == digitalUnits) return false
        digitalUnits = next
        digitalGain = gainOf(next)
        return true
    }

    /** 恢复持久化的硬件音量设置，单位 1/256 dB；硬件区间生效时立即对齐重算 */
    fun restoreHardwareVolumeSetting(units: Int): Boolean {
        hardwareSettingUnits = units
        val range = hardware ?: return false
        val grid = gridOf(range)
        val next = resolveHardwareTarget(range, grid)
        if (next == hardwareUnits) return false
        hardwareUnits = next
        return true
    }

    private fun resolveHardwareTarget(range: HardwareVolumeRange, grid: VolumeGrid): Int {
        val target = hardwareSettingUnits ?: defaultHardwareVolume(range)
        return snapToGrid(target, grid.min, grid.step).coerceIn(grid.min, grid.max)
    }

    private fun snapToGrid(units: Int, min: Int, step: Int): Int {
        val offset = units - min
        return min + Math.round(offset.toDouble() / step).toInt() * step
    }

    private fun gridOf(range: HardwareVolumeRange): VolumeGrid {
        val min = range.min.coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0)
        val step = stepUnitsFor(range, min)
        val max = min + (range.max.coerceIn(min, 0) - min) / step * step
        return VolumeGrid(min, max, step)
    }

    private class VolumeGrid(val min: Int, val max: Int, val step: Int)

    private fun stepUnitsFor(range: HardwareVolumeRange, min: Int): Int {
        if (range.res > 0) return range.res
        val span = (range.max.coerceIn(min, 0) - min).coerceAtLeast(1)
        return ceilDiv(span, CONTINUOUS_HARDWARE_TARGET_STEPS).coerceAtLeast(1)
    }

    private companion object {
        fun gainOf(units: Int): Float = 10f.pow(units / 256f / 20f)
    }
}

/** 向上取整的整数除法，除数为正 */
private fun ceilDiv(value: Int, divisor: Int): Int = -Math.floorDiv(-value, divisor)
