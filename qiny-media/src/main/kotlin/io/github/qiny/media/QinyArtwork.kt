package io.github.qiny.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import io.github.qiny.core.util.ignoreFailure
import io.github.qiny.tag.FileTagSource
import io.github.qiny.tag.QinyTags
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 通知/锁屏封面取图，行为对齐忆潮：优先读曲目内嵌封面（本地文件先走 `qiny-tag` 的容器解析，
 * 覆盖 FLAC / MP3 / MP4 / Ogg / APE / WAV / AIFF；再退回 `MediaMetadataRetriever`），
 * 无封面时用宿主应用图标兜底，保证通知始终有图可显示；取回的图统一居中裁成正方形。
 */
internal object QinyArtwork {

    /** 读取并裁出内嵌封面；没有封面或解码失败返回 null */
    fun load(context: Context, sourceKey: String?, sizePx: Int): Bitmap? {
        val raw = readEmbeddedCover(context, sourceKey) ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        var sample = 1
        while (max(options.outWidth, options.outHeight) / (sample * 2) >= sizePx) sample *= 2
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching { BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOptions) }.getOrNull() ?: return null
        return fitSquare(decoded, sizePx)
    }

    /** 无内嵌封面时的兜底图：宿主应用图标裁成正方形 */
    fun appIcon(context: Context, sizePx: Int): Bitmap? {
        val icon = runCatching { context.applicationInfo.loadIcon(context.packageManager) }.getOrNull() ?: return null
        val bitmap = drawableToBitmap(icon, sizePx) ?: return null
        return fitSquare(bitmap, sizePx)
    }

    private fun readEmbeddedCover(context: Context, sourceKey: String?): ByteArray? {
        if (sourceKey.isNullOrBlank()) return null
        val file = localFileOf(sourceKey)
        if (file != null && file.isFile) {
            val fromTags = runCatching { QinyTags.readCover(FileTagSource(file)) }.getOrNull()
            if (fromTags != null && fromTags.isNotEmpty()) return fromTags
        }
        val retriever = MediaMetadataRetriever()
        return try {
            if (file != null && file.isFile) {
                retriever.setDataSource(file.absolutePath)
            } else if (sourceKey.startsWith("content://") || sourceKey.startsWith("android.resource://")) {
                retriever.setDataSource(context, sourceKey.toUri())
            } else {
                return null
            }
            retriever.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            ignoreFailure { retriever.release() }
        }
    }

    private fun localFileOf(sourceKey: String): File? = when {
        sourceKey.startsWith("/") -> File(sourceKey)
        sourceKey.startsWith("file://") -> runCatching { sourceKey.toUri().path }.getOrNull()?.let(::File)
        else -> null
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