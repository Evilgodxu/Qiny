package io.github.qiny.sample

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.qiny.core.engine.CoreEngineState
import io.github.qiny.core.engine.TimelineRepeatMode
import io.github.qiny.player.QinyMediaItem
import io.github.qiny.player.QinyPlayer
import kotlinx.coroutines.delay
import java.io.File

private data class DemoTrack(
    val title: String,
    val detail: String,
    val assetName: String,
)

private val DEMO_TRACKS = listOf(
    DemoTrack("FLAC 16-bit 48kHz（自研无损）", "chime_16.flac", "chime_16.flac"),
    DemoTrack("ALAC 16-bit 48kHz（自研无损 + MP4）", "chime_alac16.m4a", "chime_alac16.m4a"),
    DemoTrack("WAV PCM 24-bit 48kHz（自研 PCM 核）", "chime_24.wav", "chime_24.wav"),
    DemoTrack("MP3 192kbps（平台 MediaCodec 路径）", "chime_mp3.mp3", "chime_mp3.mp3"),
)

class MainActivity : ComponentActivity() {

    private var player: QinyPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        val qiny = QinyPlayer(applicationContext)
        player = qiny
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
                    QinyDemoScreen(qiny, items, autoPlay = intent.getBooleanExtra("autoplay", false))
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }
}

@Suppress("DEPRECATION")
@Composable
private fun QinyDemoScreen(player: QinyPlayer, initialItems: List<QinyMediaItem>, autoPlay: Boolean) {
    val state by player.state.collectAsStateWithLifecycle()
    val audioInfo by player.audioInfo.collectAsStateWithLifecycle()
    var items by remember { mutableStateOf(initialItems) }
    var seekValue by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    val events = remember { mutableStateListOf<String>() }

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
            events.add(0, "已添加本地文件：${uri.scheme}")
        }
    }

    LaunchedEffect(Unit) {
        events.add(0, "QinyPlayer 已初始化，内置 ${initialItems.size} 个合成样例")
        if (autoPlay) {
            player.setQueue(initialItems, startIndex = 0, playWhenReady = true)
        }
    }

    LaunchedEffect(state.isPlaying, state.positionUs, dragging) {
        while (true) {
            if (!dragging) seekValue = player.currentPositionUs()
            if (state.isPlaying) delay(200L) else break
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("轻音 Qiny", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(
                "自研无损解码 + 轻量纯 Kotlin 播放引擎 · 通用组件示例",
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
                Button(onClick = { player.togglePlayPause() }) {
                    Text(if (state.isPlaying) "暂停" else "播放")
                }
                FilledTonalButton(onClick = { player.skipNext() }) { Text("下一首") }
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

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { filePicker.launch(arrayOf("audio/*")) }) { Text("选择本地音频") }
            }

            HorizontalDivider()
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(items) { index, item ->
                    val active = item.mediaId == state.currentItem?.mediaId
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            player.setQueue(items, startIndex = index, playWhenReady = true)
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
            Text("就绪可点播 · 支持焦点闪避/暂停、拔出耳机暂停", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun formatUs(us: Long): String {
    val totalSec = (us / 1_000_000L).coerceAtLeast(0L)
    return "%02d:%02d".format(totalSec / 60, totalSec % 60)
}
