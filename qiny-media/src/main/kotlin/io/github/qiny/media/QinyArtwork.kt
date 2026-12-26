package io.github.qiny.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 封面解码与裁切工具：通知 largeIcon 与 MediaSession ART 共用 */
internal object QinyArtwork {

    /** 把内嵌图片字节解码并按 sizePx 居中裁成方形；字节为空或解码失败返回 null */
    fun decodeCover(bytes: ByteArray?, sizePx: Int): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        val targetSize = sizePx.coerceAtLeast(1)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        var sample = 1
        while (max(options.outWidth, options.outHeight) / (sample * 2) >= targetSize) sample *= 2
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions) }.getOrNull() ?: return null
        return fitSquare(decoded, targetSize)
    }

    /** 可选兜底图：宿主应用图标裁成正方形（仅配置开启时作为通知图标） */
    fun appIcon(context: Context, sizePx: Int): Bitmap? {
        val icon = runCatching { context.applicationInfo.loadIcon(context.packageManager) }.getOrNull() ?: return null
        val bitmap = drawableToBitmap(icon, sizePx) ?: return null
        return fitSquare(bitmap, sizePx)
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap? {
        if (drawable is BitmapDrawable) {
            val source = drawable.bitmap ?: return null
            if (source.width > 0 && source.height > 0) return source
        }
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: sizePx
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: sizePx
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun fitSquare(source: Bitmap, sizePx: Int): Bitmap {
        val software = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        } else {
            source
        }
        val side = min(software.width, software.height).coerceAtLeast(1)
        val left = (software.width - side) / 2
        val top = (software.height - side) / 2
        val target = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(target)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            software,
            Rect(left, top, left + side, top + side),
            Rect(0, 0, sizePx, sizePx),
            paint,
        )
        return target
    }

    /** 按 64dp 展示档位换算像素尺寸（与系统通知图标同尺） */
    fun coverSizePx(context: Context): Int =
        (COVER_SIZE_DP * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    private const val COVER_SIZE_DP = 64f
}
