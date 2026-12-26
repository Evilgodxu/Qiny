package io.github.qiny.sample

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.qiny.analysis.QinyAudioAnalyzer
import io.github.qiny.analysis.ReplayGainMeasurement
import io.github.qiny.analysis.Spectrogram
import io.github.qiny.analysis.toTagValues
import io.github.qiny.core.engine.TimelineEntry
import io.github.qiny.core.engine.TimelineRepeatMode
import io.github.qiny.media.QinyMediaService
import io.github.qiny.nativecodec.LosslessDecoderFactory
import io.github.qiny.player.QinyMediaItem
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.codec.QinyDecoders
import io.github.qiny.player.source.androidTrackSourceOpener
import io.github.qiny.tag.FileTagSource
import io.github.qiny.tag.QinyTags
import io.github.qiny.tag.TagField
import io.github.qiny.tag.TrackTagFields
import io.github.qiny.usb.UsbExclusiveState
import io.github.qiny.usb.pipeline.OutputRoute
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DemoTrack(
    val title: String,
    val detail: String,
    val assetName: String,
)

private val DEMO_TRACKS = listOf(
    DemoTrack("FLAC 16-bit 48kHz（自研无损 / 平台回退）", "chime_16.flac", "chime_16.flac"),
    DemoTrack("ALAC 16-bit 48kHz（自研无损 + MP4）", "chime_alac16.m4a", "chime_alac16.m4a"),
    DemoTrack("WAV PCM 24-bit 48kHz（自研 PCM 核）", "chime_24.wav", "chime_24.wav"),
    DemoTrack("MP3 192kbps（平台 MediaCodec 路径）", "chime_mp3.mp3", "chime_mp3.mp3"),
)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as QinyDemoApp
        val demoDir = File(filesDir, "demo_audio").apply { mkdirs() }
        DEMO_TRACKS.forEach { track ->
            val target = File(demoDir, track.assetName)
            if (!target.isFile) {
                runCatching {
                    assets.open("audio/${track.assetName}").use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                }.onFailure { Log.e("QinyDemo", "复制示例音频失败 ${track.assetName}", it) }
            }
        }

        val items = DEMO_TRACKS.map { track ->
            QinyMediaItem(
                mediaId = track.assetName,
                sourceKey = File(demoDir, track.assetName).absolutePath,
                title = track.title,
            )
        }

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    QinyDemoScreen(app, items, autoPlay = intent.getBooleanExtra("autoplay", false))
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun QinyDemoScreen(app: QinyDemoApp, initialItems: List<QinyMediaItem>, autoPlay: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player: QinyPlayer = app.player
    val state by player.state.collectAsStateWithLifecycle()
    val audioInfo by player.audioInfo.collectAsStateWithLifecycle()
    var items by remember { mutableStateOf(initialItems) }
    var seekValue by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    val events = remember { mutableStateListOf<String>() }

    var tagSummary by remember { mutableStateOf<String?>(null) }
    var loudnessText by remember { mutableStateOf<String?>(null) }
    var spectrumText by remember { mutableStateOf<String?>(null) }
    var spectrogram by remember { mutableStateOf<Spectrogram?>(null) }
    var measuring by remember { mutableStateOf(false) }
    var lastMeasurement by remember { mutableStateOf<ReplayGainMeasurement?>(null) }

    val currentFile = state.currentItem?.sourceKey?.let(::File)?.takeIf { it.isFile }

    fun playWithMediaService() {
        player.play()
        if (state.queue.isNotEmpty()) QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)
    }

    fun analysisPlugins() = if (app.nativeDecoderEnabled) listOf(LosslessDecoderFactory) else emptyList()

    fun refreshTags(file: File?) {
        if (file == null) {
            tagSummary = null
            return
        }
        scope.launch {
            tagSummary = withContext(Dispatchers.IO) { readTagSummary(file) }
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        events.add(0, if (granted) "已授予通知权限，状态栏媒体通知可用" else "未授予通知权限：状态栏通知会被系统隐藏")
    }

    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val picked = QinyMediaItem(
                mediaId = uri.toString(),
                sourceKey = uri.toString(),
                title = "本地所选文件 (${uri.lastPathSegment})",
            )
            val next = items + picked
            items = next
            player.setQueue(next, startIndex = next.lastIndex, playWhenReady = true)
            QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)
            events.add(0, "已添加本地文件：${uri.scheme}")
        }
    }

    LaunchedEffect(Unit) {
        events.add(0, "QinyPlayer 已初始化，内置 ${initialItems.size} 个合成样例")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (autoPlay) {
            player.setQueue(initialItems, startIndex = 0, playWhenReady = true)
            QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)
        }
    }

    LaunchedEffect(state.isPlaying, state.positionUs, state.currentIndex, dragging) {
        while (true) {
            if (!dragging) seekValue = player.currentPositionUs()
            if (state.isPlaying) delay(200L) else break
        }
    }

    LaunchedEffect(state.currentItem?.mediaId) {
        loudnessText = null
        spectrumText = null
        spectrogram = null
        lastMeasurement = null
        refreshTags(currentFile)
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("轻音 Qiny Demo", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(
                "纯 Kotlin 播放引擎 + 可选模块（自研无损 / 媒体通知 / USB 独占 / 元数据 / 分析）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = state.currentItem?.title ?: "未选择曲目",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "状态 ${state.playbackState} · isPlaying=${state.isPlaying} · 队列 ${state.currentIndex + 1}/${state.queue.size.coerceAtLeast(1)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val info = audioInfo
                    if (info != null) {
                        Text(
                            text = "解码器 ${info.decoderName}\n" +
                                "源 ${info.sourceSampleRate}Hz / ${info.sourceBitDepth ?: "?"}bit · " +
                                "解码 PCM ${info.outputSampleRate}Hz / ${info.outputBitDepth}bit (${info.outputEncoding}) / ${info.channelCount}ch",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    val dur = state.durationUs ?: 0L
                    Slider(
                        value = if (dur > 0) (seekValue.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                        onValueChange = {
                            dragging = true
                            seekValue = (it * dur).toLong()
                        },
                        onValueChangeFinished = {
                            dragging = false
                            player.seekTo(seekValue)
                        },
                    )
                    Text(
                        "${formatUs(seekValue)} / ${if (dur > 0) formatUs(dur) else "--:--"}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = { player.skipPrevious() }) { Text("上一首") }
                Button(
                    onClick = {
                        if (state.isPlaying || state.playWhenReady) player.pause() else playWithMediaService()
                    },
                ) {
                    Text(if (state.isPlaying || state.playWhenReady) "暂停" else "播放")
                }
                FilledTonalButton(onClick = { player.skipNext() }) { Text("下一首") }
                OutlinedButton(onClick = { player.stop() }) { Text("停止") }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlinedButton(onClick = { player.setShuffleEnabled(!state.shuffleEnabled) }) {
                    Text(if (state.shuffleEnabled) "随机: 开" else "随机: 关")
                }
                OutlinedButton(
                    onClick = {
                        val next = when (state.repeatMode) {
                            TimelineRepeatMode.OFF -> TimelineRepeatMode.ALL
                            TimelineRepeatMode.ALL -> TimelineRepeatMode.ONE
                            TimelineRepeatMode.ONE -> TimelineRepeatMode.OFF
                        }
                        player.setRepeatMode(next)
                    },
                ) {
                    Text("循环: ${state.repeatMode}")
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("音量 ${(state.volume * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = state.volume.coerceIn(0f, 1f),
                    onValueChange = { player.setVolume(it) },
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
            }

            // ---- 可选模块：解码器插件 / 媒体通知 / USB 独占 ----
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val target = !app.nativeDecoderEnabled
                        val wasActive = state.playWhenReady || state.isPlaying
                        app.switchNativeDecoder(target)
                        events.add(
                            0,
                            if (target) "解码器链：自研无损插件（qiny-native）+ 平台解码器" else "解码器链：仅平台解码器（MediaCodec + 纯 Kotlin PCM）",
                        )
                        if (wasActive) events.add(0, "已重建播放器并恢复播放")
                    },
                ) {
                    Text(if (app.nativeDecoderEnabled) "解码器: 平台+自研" else "解码器: 仅平台")
                }
                OutlinedButton(
                    onClick = {
                        app.toggleUsbExclusive()
                        events.add(0, if (app.usbEnabled) "USB 独占：开（等待设备/授权）" else "USB 独占：关")
                    },
                ) {
                    Text(if (app.usbEnabled) "USB 独占: 开" else "USB 独占: 关")
                }
            }
            Text(
                text = "USB 状态：${usbStateText(app.usbState)} · 输出路由：${if (app.usbRoute == OutputRoute.USB_EXCLUSIVE) "USB 独占" else "共享 AudioTrack"}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            app.usbMessage?.let { message ->
                Text(message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }

            // ---- 可选模块：元数据读写（qiny-tag）----
            tagSummary?.let {
                Text("元数据（qiny-tag）：$it", style = MaterialTheme.typography.labelSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val file = currentFile
                        if (file == null) {
                            events.add(0, "当前曲目不是本地文件，跳过标签写入")
                            return@OutlinedButton
                        }
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                QinyTags.writeFile(
                                    file,
                                    TrackTagFields.build {
                                        put(TagField.TITLE, state.currentItem?.title ?: file.nameWithoutExtension)
                                        put(TagField.ARTIST, "轻音 Qiny Demo")
                                        put(TagField.COMMENT, "由 Qiny Demo 写入")
                                    },
                                )
                            }
                            events.add(0, if (ok) "已写入元数据标签：${file.name}" else "写入标签失败：${file.name}")
                            refreshTags(file)
                        }
                    },
                ) { Text("写入当前曲目标签") }
                OutlinedButton(onClick = { filePicker.launch(arrayOf("audio/*")) }) { Text("选择本地音频") }
            }

            // ---- 可选模块：响度 / ReplayGain 与频谱（qiny-analysis）----
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !measuring && state.currentItem != null,
                    onClick = {
                        val item = state.currentItem ?: return@OutlinedButton
                        measuring = true
                        loudnessText = "响度测量中…"
                        scope.launch {
                            val analyzer = QinyAudioAnalyzer(
                                QinyDecoders.trackOpener(androidTrackSourceOpener(context), analysisPlugins()),
                            )
                            val result = runCatching {
                                analyzer.measureLoudness(TimelineEntry(item.mediaId, item.sourceKey))
                            }.getOrNull()
                            lastMeasurement = result
                            loudnessText = if (result == null) {
                                "响度测量失败或该文件无有效音频"
                            } else {
                                String.format(
                                    Locale.US,
                                    "响度 %.2f LUFS · 建议增益 %+.2f dB · 真峰值 %.4f",
                                    result.loudnessLufs,
                                    result.gainDb,
                                    result.peak,
                                )
                            }
                            measuring = false
                            events.add(0, "响度分析完成")
                        }
                    },
                ) { Text(if (measuring) "测量中…" else "测量响度/ReplayGain") }
                OutlinedButton(
                    enabled = !measuring && state.currentItem != null,
                    onClick = {
                        val item = state.currentItem ?: return@OutlinedButton
                        scope.launch {
                            spectrumText = "频谱生成中…"
                            val result = runCatching {
                                QinyAudioAnalyzer(
                                    QinyDecoders.trackOpener(androidTrackSourceOpener(context), analysisPlugins()),
                                ).spectrogram(TimelineEntry(item.mediaId, item.sourceKey))
                            }.getOrNull()
                            spectrogram = result
                            spectrumText = if (result == null) {
                                "频谱生成失败"
                            } else {
                                "频谱图 ${result.columns} 列 × ${result.rows} 频带 @ ${result.sampleRate}Hz（左右滑动预览）"
                            }
                        }
                    },
                ) { Text("生成频谱图") }
            }
            loudnessText?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            spectrumText?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            spectrogram?.let { SpectrogramPreview(it, Modifier.fillMaxWidth()) }
            lastMeasurement?.let { measurement ->
                OutlinedButton(
                    onClick = {
                        val file = currentFile
                        if (file == null) {
                            events.add(0, "当前曲目不是本地文件，无法写入 ReplayGain 标签")
                            return@OutlinedButton
                        }
                        val values = measurement.toTagValues()
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                QinyTags.writeFile(
                                    file,
                                    TrackTagFields.build {
                                        put(TagField.REPLAY_GAIN_TRACK_GAIN, values.trackGain)
                                        put(TagField.REPLAY_GAIN_TRACK_PEAK, values.trackPeak)
                                        put(TagField.REPLAY_GAIN_REFERENCE_LOUDNESS, values.referenceLoudness)
                                    },
                                )
                            }
                            events.add(0, if (ok) "已写入 ReplayGain 标签：${values.trackGain} / peak ${values.trackPeak}" else "写入 ReplayGain 标签失败")
                            refreshTags(file)
                        }
                    },
                ) { Text("把 ReplayGain 写入标签") }
            }

            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEachIndexed { index, item ->
                    val active = item.mediaId == state.currentItem?.mediaId
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            player.setQueue(items, startIndex = index, playWhenReady = true)
                            QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)
                        },
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                (if (active) "▶ " else "") + (item.title ?: item.mediaId),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            )
                            Text(item.sourceKey, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }

            state.lastError?.let { error ->
                Text("最近错误：${error.javaClass.simpleName}: ${error.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }
            events.take(2).forEach { event ->
                Text("· $event", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun readTagSummary(file: File): String = runCatching {
    val snapshot = QinyTags.read(FileTagSource(file))
    "格式 ${snapshot.format} · 标题=${snapshot.fields[TagField.TITLE] ?: "—"} · 歌手=${snapshot.fields[TagField.ARTIST] ?: "—"} · ReplayGain=${snapshot.fields[TagField.REPLAY_GAIN_TRACK_GAIN] ?: "—"}"
}.getOrElse { "读取失败：${it.message}" }

private fun usbStateText(state: UsbExclusiveState): String = when (state) {
    UsbExclusiveState.Disabled -> "已关闭"
    UsbExclusiveState.AwaitingDevice -> "等待 USB 解码器接入"
    UsbExclusiveState.AwaitingPermission -> "等待 USB 授权"
    is UsbExclusiveState.Active -> "已接管 ${state.deviceName}"
}

private fun formatUs(us: Long): String {
    val totalSec = (us / 1_000_000L).coerceAtLeast(0L)
    return "%02d:%02d".format(totalSec / 60, totalSec % 60)
}