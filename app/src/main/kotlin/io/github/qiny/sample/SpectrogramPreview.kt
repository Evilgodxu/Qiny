package io.github.qiny.sample

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.qiny.analysis.Spectrogram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// 强度色板：深蓝到红（与忆潮频谱图同一套配色）
private val SPECTRUM_COLOR_STOPS = intArrayOf(
    0xFF060621.toInt(),
    0xFF14275E.toInt(),
    0xFF1B62B5.toInt(),
    0xFF17A0C4.toInt(),
    0xFF1FB86A.toInt(),
    0xFF8BC72A.toInt(),
    0xFFF0C020.toInt(),
    0xFFF07A18.toInt(),
    0xFFE02818.toInt(),
)

private const val LUT_SIZE = 256

private val COLOR_LUT = IntArray(LUT_SIZE) { index ->
    val position = index.toFloat() / (LUT_SIZE - 1) * (SPECTRUM_COLOR_STOPS.size - 1)
    val segment = position.toInt().coerceAtMost(SPECTRUM_COLOR_STOPS.size - 2)
    blendColor(
        SPECTRUM_COLOR_STOPS[segment],
        SPECTRUM_COLOR_STOPS[segment + 1],
        position - segment,
    )
}

private fun spectrumColor(intensity: Float): Int =
    COLOR_LUT[(intensity * (LUT_SIZE - 1)).toInt().coerceIn(0, LUT_SIZE - 1)]

private fun blendColor(from: Int, to: Int, fraction: Float): Int {
    val red = channelOf(from, 16) + ((channelOf(to, 16) - channelOf(from, 16)) * fraction).toInt()
    val green = channelOf(from, 8) + ((channelOf(to, 8) - channelOf(from, 8)) * fraction).toInt()
    val blue = channelOf(from, 0) + ((channelOf(to, 0) - channelOf(from, 0)) * fraction).toInt()
    return (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
}

private fun channelOf(color: Int, shift: Int): Int = color shr shift and 0xFF

/** 把时频矩阵渲染成位图：时间向右、频率向上（与忆潮一致） */
private fun renderSpectrogramBitmap(spectrogram: Spectrogram): Bitmap {
    val columns = spectrogram.columns
    val rows = spectrogram.rows
    val values = spectrogram.values
    val pixels = IntArray(columns * rows)
    for (x in 0 until columns) {
        val base = x * rows
        for (row in 0 until rows) {
            val intensity = (values[base + row].toInt() and 0xFF) / Spectrogram.INTENSITY_MAX
            // 末行为最低频：画面上方是高频
            pixels[(rows - 1 - row) * columns + x] = spectrumColor(intensity)
        }
    }
    return Bitmap.createBitmap(pixels, columns, rows, Bitmap.Config.ARGB_8888)
}

/**
 * 频谱图预览：按原始列数铺开宽度并支持左右滑动查看全曲时频图，
 * 频率轴纵向铺满预览区高度。
 */
@Composable
fun SpectrogramPreview(spectrogram: Spectrogram, modifier: Modifier = Modifier) {
    val image by produceState<ImageBitmap?>(initialValue = null, spectrogram) {
        value = withContext(Dispatchers.Default) {
            renderSpectrogramBitmap(spectrogram).asImageBitmap()
        }
    }
    val scrollState = rememberScrollState()
    LaunchedEffect(spectrogram) { scrollState.scrollTo(0) }
    val previewHeight = 220.dp
    // 每列固定 4dp 保证可读：即使短曲也超出一屏宽，可以左右滑动逐段查看；长曲列数触顶 2048，宽度足够
    val contentWidth = (spectrogram.columns * 4f).coerceAtLeast(320f).dp
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(previewHeight)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .horizontalScroll(scrollState),
    ) {
        val rendered = image
        if (rendered == null) {
            Box(Modifier.width(contentWidth).height(previewHeight).fillMaxSize())
        } else {
            Canvas(modifier = Modifier.width(contentWidth).height(previewHeight)) {
                drawImage(
                    image = rendered,
                    dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                    filterQuality = FilterQuality.Low,
                )
            }
        }
    }
}