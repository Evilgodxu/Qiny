package io.github.qiny.usb

import io.github.qiny.usb.model.HardwareVolumeRange
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 独占音量：数字默认 -30dB、硬件默认区间 25%、步进跟随设备、回退策略结论互斥与最小/最大/当前刻度一致 */
class ExclusiveVolumeTest {

    private val tolerance = 0.0005f
    private val dacRange = HardwareVolumeRange(min = -12800, max = 0, res = 128)

    @Test
    fun `默认数字音量为负三十分贝且提供最小最大当前刻度`() {
        val volume = ExclusiveVolume()
        val scale = volume.scale()

        assertFalse(volume.isHardwareControlled)
        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals(EXCLUSIVE_VOLUME_MIN_UNITS, scale.minUnits)
        assertEquals(0, scale.maxUnits)
        assertEquals(160, volume.currentMaxStep)
        assertEquals(0, volume.currentMinStep)
        assertEquals(100, volume.currentStep)
        assertEquals(10f.pow(-30f / 20f), volume.softwareGain()!!, tolerance)
        assertNull(volume.hardwareValue())
        assertEquals(ExclusiveVolumePolicy.DIGITAL_NO_SESSION, scale.policy)
        assertEquals("-30 dB", scale.label)
        assertEquals("-80 dB", scale.minLabel)
        assertEquals("0 dB", scale.maxLabel)
    }

    @Test
    fun `硬件接管默认区间四分之一并旁路软件增益`() {
        val volume = ExclusiveVolume()

        volume.setHardwareRange(dacRange)
        val scale = volume.scale()

        assertTrue(volume.isHardwareControlled)
        assertEquals(-9600, volume.hardwareValue())
        assertEquals(-9600, volume.currentVolumeUnits)
        assertEquals(-12800, scale.minUnits)
        assertEquals(0, scale.maxUnits)
        assertEquals(25, scale.currentStep)
        assertEquals(100, scale.maxStep)
        assertEquals(ExclusiveVolumePolicy.HARDWARE, scale.policy)
        assertNull(volume.softwareGain())
        assertEquals(1f, volume.gain(), tolerance)

        // 归还后数字音量保持独立设定不变
        volume.setHardwareRange(null)
        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals(ExclusiveVolumePolicy.DIGITAL_NO_SESSION, volume.scale().policy)
    }

    @Test
    fun `硬件回退数字音量时保留数字原设定并暴露策略原因`() {
        val volume = ExclusiveVolume()
        volume.setStep(40) // 数字 -60dB
        assertEquals(-60 * 256, volume.digitalVolumeUnits)

        // 模拟读不到硬件区间或写设备失败：硬件区间未启用，直接回落数字音量
        volume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_HARDWARE_WRITE_FAILED)
        assertFalse(volume.isHardwareControlled)
        assertEquals(-60 * 256, volume.currentVolumeUnits)
        assertEquals(ExclusiveVolumePolicy.DIGITAL_HARDWARE_WRITE_FAILED, volume.scale().policy)
        assertEquals(10f.pow(-60f / 20f), volume.softwareGain()!!, tolerance)

        // 恢复硬件时优先沿用用户设置过的硬件偏好
        volume.setHardwareRange(dacRange)
        volume.setStep(volume.currentMaxStep)
        volume.setHardwareRange(null)
        volume.setHardwareRange(dacRange)
        assertEquals(0, volume.hardwareValue())
    }

    @Test
    fun `数字音量档位钳制与栅格对齐`() {
        val volume = ExclusiveVolume()
        assertTrue(volume.setStep(0))
        assertEquals(EXCLUSIVE_VOLUME_MIN_UNITS, volume.currentVolumeUnits)
        assertEquals(1e-4f, volume.gain(), tolerance)
        assertFalse(volume.setStep(0))
        volume.setStep(999)
        assertEquals(0, volume.currentVolumeUnits)
        volume.setStep(-999)
        assertEquals(EXCLUSIVE_VOLUME_MIN_UNITS, volume.currentVolumeUnits)

        assertTrue(volume.restoreDigitalVolume(-7681))
        assertEquals(-7680, volume.digitalVolumeUnits)
    }

    @Test
    fun `设备步进与连续区间自适应分档`() {
        val fine = ExclusiveVolume()
        fine.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 51))
        assertEquals(51, fine.scale().stepUnits)
        assertEquals(210, fine.currentMaxStep)

        val continuous = ExclusiveVolume()
        continuous.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 0))
        assertEquals(108, continuous.scale().stepUnits)
        assertEquals(99, continuous.currentMaxStep)

        val boosted = ExclusiveVolume()
        boosted.setHardwareRange(HardwareVolumeRange(min = -2560, max = 512, res = 128))
        boosted.setStep(boosted.currentMaxStep)
        assertEquals("高于 0dB 的设备档位收口到 0dB", 0, boosted.hardwareValue())
    }

    @Test
    fun `预演不改动当前状态且分贝格式化准确`() {
        val volume = ExclusiveVolume()
        val range = HardwareVolumeRange(min = -10000, max = 0, res = 256)
        val preview = volume.previewHardwareValue(range)
        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertFalse(volume.isHardwareControlled)

        volume.setHardwareRange(range)
        assertEquals(preview, volume.hardwareValue())

        assertEquals("0.5 dB", formatVolumeDb(128))
        assertEquals("-0.5 dB", formatVolumeDb(-128))
        assertEquals("12.3 dB", formatVolumeDb(12 * 256 + 76))
        assertEquals("-12.3 dB", formatVolumeDb(-12 * 256 - 76))
    }
}
