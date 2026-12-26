package io.github.qiny.sample

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream

/**
 * 为内置无标签的合成测试音生成一张内嵌封面（仅用于首次播种演示文件）。
 * 同时演示 `qiny-tag` 的封面写入与通知封面的读取闭环。
 */
internal fun demoSeedCoverBytes(seed: Int): ByteArray {
    val size = 512
    val bitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val palettes = listOf(
        intArrayOf(0xFF0F766E.toInt(), 0xFF14B8A6.toInt(), 0xFFF0FDFA.toInt()),
        intArrayOf(0xFF4338CA.toInt(), 0xFF6366F1.toInt(), 0xFFEEF2FF.toInt()),
        intArrayOf(0xFFB45309.toInt(), 0xFFF59E0B.toInt(), 0xFFFFFBEB.toInt()),
        intArrayOf(0xFFBE185D.toInt(), 0xFFEC4899.toInt(), 0xFFFDF2F8.toInt()),
    )
    val colors = palettes[seed.mod(palettes.size)]
    canvas.drawColor(colors[0])
    val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors[1] }
    canvas.drawCircle(size * 0.72f, size * 0.28f, size * 0.24f, accent)
    accent.color = colors[2]
    val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors[2]
        strokeWidth = 26f
        strokeCap = Paint.Cap.ROUND
    }
    val heights = intArrayOf(90, 170, 250, 150, 290, 210, 120)
    val startX = 96f
    val top = size * 0.56f
    heights.forEachIndexed { index, height ->
        val offset = ((index * 37 + seed * 29) % 50) - 25
        val cx = startX + index * 52f
        canvas.drawLine(cx, top - height - offset, cx, top, barPaint)
    }
    val stream = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream)
    bitmap.recycle()
    return stream.toByteArray()
}
