package io.github.qiny.sample

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import io.github.qiny.core.util.ignoreFailure
import io.github.qiny.media.QinyMediaMetadata
import io.github.qiny.media.QinyMediaService
import io.github.qiny.media.QinyTrackMetadataLoader
import io.github.qiny.nativecodec.LosslessDecoderFactory
import io.github.qiny.player.QinyMediaItem
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.codec.QinyDecoders
import io.github.qiny.player.source.androidTrackSourceOpener
import io.github.qiny.tag.FileTagSource
import io.github.qiny.tag.QinyTags
import io.github.qiny.tag.TagField
import io.github.qiny.tag.TrackTagFields
import io.github.qiny.usb.ExclusiveVolumePolicy
import io.github.qiny.usb.UsbExclusiveState
import io.github.qiny.usb.pipeline.OutputRoute
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DemoSeed(
    val assetName: String,
    val listLabel: String,
    val tagTitle: String,
    val tagArtist: String,
    val tagAlbum: String,
)

private val DEMO_SEEDS = listOf(
    DemoSeed("chime_16.flac", "FLAC 16-bit 48kHz（自研无损 / 平台回退）", "Chime in F (16-bit)", "Qiny Ensemble", "轻音试听室 · 合成样片"),
    DemoSeed("chime_alac16.m4a", "ALAC 16-bit 48kHz（自研无损 + MP4）", "Chime in A (ALAC)", "Qiny Ensemble", "轻音试听室 · 合成样片"),
    DemoSeed("chime_24.wav", "WAV PCM 24-bit 48kHz（自研 PCM 核）", "Chime 24-bit Studio", "Qiny Studio", "轻音试听室 · 合成样片"),
    DemoSeed("chime_mp3.mp3", "MP3 192kbps（平台 MediaCodec 路径）", "Chime MP3 Cut", "Qiny Demo Band", "轻音试听室 · 合成样片"),
)

private const val EXTERNAL_SAMPLE_NAME = "DEMON'S_SHOT.wav"

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val demoDir = File(filesDir, "demo_audio").apply { mkdirs() }
        val initialItems = buildInitialItems(demoDir)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    QinyDemoScreen(app = application as QinyDemoApp, initialItems = initialItems, autoPlay = intent.getBooleanExtra("autoplay", false))
                }
            }
        }
    }

    private fun buildInitialItems(demoDir: File): List<QinyMediaItem> {
        val base = DEMO_SEEDS.map { seed ->
            QinyMediaItem(
                mediaId = seed.assetName,
                sourceKey = File(demoDir, seed.assetName).absolutePath,
                title = seed.listLabel,
            )
        }
        val external = mutableListOf<QinyMediaItem>()
        // 启动参数优先：--es audio_path /data/.../x.wav 或 --es audio_uri content://...
        intent.getStringExtra("audio_uri")?.takeIf { it.isNotBlank() }?.let { uriString ->
            external += QinyMediaItem(mediaId = uriString, sourceKey = uriString, title = null)
        }
        intent.getStringExtra("audio_path")?.takeIf { it.isNotBlank() }?.let { path ->
            val file = File(path)
            if (file.isFile) external += QinyMediaItem(mediaId = path, sourceKey = path, title = file.nameWithoutExtension)
        }
        // 若推送到应用专属外部目录（adb push ... Android/data/io.github.qiny.sample/files/），自动出现在队列里
        val autoSample = File(getExternalFilesDir(null), EXTERNAL_SAMPLE_NAME)
        if (autoSample.isFile) {
            val path = autoSample.absolutePath
            if (base.none { it.sourceKey == path } && external.none { it.sourceKey == path }) {
                external += QinyMediaItem(mediaId = path, sourceKey = path, title = null)
            }
        }
        return base + external
    }
}

@Suppress("DEPRECATION")
@Composable
private fun QinyDemoScreen(app: QinyDemoApp, initialItems: List<QinyMediaItem>, autoPlay: Boolean) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val player: QinyPlayer = app.player
    val state by player.state.collectAsStateWithLifecycle()
    val audioInfo by player.audioInfo.collectAsStateWithLifecycle()
    val usbVolumeScale by app.usbOutput.volumeScaleState.collectAsStateWithLifecycle()
    val usbChain by app.usbOutput.chainSnapshot.collectAsStateWithLifecycle()

    var items by remember { mutableStateOf(initialItems) }
    var metadataMap by remember { mutableStateOf<Map<String, QinyMediaMetadata>>(emptyMap()) }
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

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ignoreFailure {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val sourceKey = uri.toString()
            val pickedName = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()
            val initialTitle = pickedName?.substringBeforeLast('.', missingDelimiterValue = pickedName)?.takeIf { it.isNotBlank() }
            val picked = QinyMediaItem(
                mediaId = sourceKey,
                sourceKey = sourceKey,
                title = initialTitle,
            )
            val next = items + picked
            items = next
            player.setQueue(next, startIndex = next.lastIndex, playWhenReady = true)
            QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)
            events.add(0, "已添加本地文件（自动读取内嵌标签与封面）：${uri.scheme}")
        }
    }

    // 首次播种：复制内置音频 → 无标签的写入示例标签与封面（演示 qiny-tag 写读闭环）→ 读真实元数据填队列与 UI
    LaunchedEffect(Unit) {
        val prepared = withContext(Dispatchers.IO) {
            val seededItems = mutableListOf<QinyMediaItem>()
            DEMO_SEEDS.forEachIndexed { index, seed ->
                val target = File(File(context.filesDir, "demo_audio"), seed.assetName)
                if (!target.isFile) {
                    runCatching {
                        context.assets.open("audio/${seed.assetName}").use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                    }.onFailure { Log.e("QinyDemo", "复制示例音频失败 ${seed.assetName}", it) }
                }
                if (target.isFile) {
                    ignoreFailure {
                        val existing = QinyTags.read(FileTagSource(target))
                        if (existing.fields[TagField.TITLE].isNullOrBlank()) {
                            QinyTags.writeFile(
                                target,
                                TrackTagFields.build {
                                    put(TagField.TITLE, seed.tagTitle)
                                    put(TagField.ARTIST, seed.tagArtist)
                                    put(TagField.ALBUM, seed.tagAlbum)
                                },
                                cover = demoSeedCoverBytes(index),
                            )
                        }
                    }
                }
                seededItems += QinyMediaItem(
                    mediaId = seed.assetName,
                    sourceKey = target.absolutePath,
                    title = seed.tagTitle,
                    artist = seed.tagArtist,
                )
            }
            val externalItems = initialItems.filter { initial ->
                initial.sourceKey !in DEMO_SEEDS.map { File(File(context.filesDir, "demo_audio"), it.assetName).absolutePath }
            }
            val all = seededItems + externalItems
            val meta = all.associate { item -> item.mediaId to QinyTrackMetadataLoader.load(context, item) }
            all.map { item ->
                val m = meta[item.mediaId]
                item.copy(
                    title = m?.title ?: item.title,
                    artist = m?.artist ?: item.artist,
                )
            } to meta
        }
        val (enrichedItems, initialMeta) = prepared
        items = enrichedItems
        metadataMap = metadataMap + initialMeta
        if (player.state.value.queue.isEmpty()) {
            player.setQueue(enrichedItems, startIndex = 0, playWhenReady = false)
        }
        events.add(0, "已就绪：内置合成样片已写入演示标签与封面，通知自动读取真实元数据")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (autoPlay) {
            player.setQueue(enrichedItems, startIndex = 0, playWhenReady = true)
            QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)
        }
    }

    LaunchedEffect(state.isPlaying, state.positionUs, state.currentIndex, dragging) {
        while (true) {
            if (!dragging) seekValue = player.currentPositionUs()
            if (state.isPlaying) delay(200L) else break
        }
    }

    val currentItem = state.currentItem
    LaunchedEffect(currentItem?.mediaId, currentItem?.sourceKey) {
        loudnessText = null
        spectrumText = null
        spectrogram = null
        lastMeasurement = null
        refreshTags(currentFile)
        if (currentItem != null) {
            val meta = QinyTrackMetadataLoader.load(
                context = context,
                item = currentItem,
                artworkSizePx = with(density) { 112.dp.roundToPx() },
            )
            metadataMap = metadataMap + (currentItem.mediaId to meta)
        }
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
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val meta = currentItem?.let { metadataMap[it.mediaId] }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        meta?.artwork?.let { cover ->
                            Image(
                                bitmap = cover.asImageBitmap(),
                                contentDescription = "专辑封面",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = meta?.title ?: currentItem?.title ?: "未选择曲目",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "艺术家：${meta?.artist ?: "—"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "专辑：${meta?.album ?: "—"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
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

            if (usbChain.usbClaimed) {
                // 独占接管后音量直接调库内独占音量（硬件或回退数字），并展示策略结论
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "独占音量 ${usbVolumeScale.label} (${if (usbVolumeScale.isHardwareControlled) "硬件" else "数字"})",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = usbVolumeScale.currentStep.toFloat(),
                        onValueChange = { app.usbOutput.setVolumeStep(it.roundToInt()) },
                        valueRange = usbVolumeScale.minStep.toFloat()..usbVolumeScale.maxStep.toFloat().coerceAtLeast(1f),
                        modifier = Modifier.weight(1f).padding(start = 12.dp),
                    )
                }
                Text(
                    "档位 ${usbVolumeScale.currentStep}（${usbVolumeScale.minStep}~${usbVolumeScale.maxStep}）· ${usbVolumeScale.minLabel} ~ ${usbVolumeScale.maxLabel}",
                    style = MaterialTheme.typography.labelSmall,
                )
                Text("音量策略：${volumePolicyText(usbVolumeScale.policy)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("音量 ${(state.volume * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = state.volume.coerceIn(0f, 1f),
                        onValueChange = { player.setVolume(it) },
                        modifier = Modifier.weight(1f).padding(start = 12.dp),
                    )
                }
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
                text = "USB 状态：${usbStateText(app.usbState)} · 输出路由：${if (app.usbRoute == OutputRoute.USB_EXCLUSIVE) "USB 独占" else "共享 AudioTrack"} · 硬件优先：${if (app.usbOutput.isHardwareVolumePreferred) "开" else "关"}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            app.usbMessage?.let { message ->
                Text(message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }

            // ---- 全链路查询接口展示（UsbAudioOutput.chainSnapshot / queryAudioChain）----
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("全链路查询（chainSnapshot）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        OutlinedButton(
                            onClick = {
                                val fresh = app.usbOutput.queryAudioChain()
                                events.add(0, "主动查询链路：路由=${fresh.route} 音量策略=${fresh.volume.policy}")
                            },
                        ) { Text("主动查询", style = MaterialTheme.typography.labelSmall) }
                    }
                    Text(
                        "原始：${usbChain.source.formatLabel ?: "—"} · ${usbChain.source.sampleRate ?: "?"}Hz / ${usbChain.source.bitDepth ?: "?"}bit / ${usbChain.source.channels ?: "?"}ch",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        "解码：${usbChain.decoded?.decoderName ?: "—"} · ${usbChain.decoded?.sampleRate ?: "?"}Hz / ${usbChain.decoded?.bitDepth ?: "?"}bit / ${usbChain.decoded?.encoding ?: "?"}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        "输出：路由=${if (usbChain.route == OutputRoute.USB_EXCLUSIVE) "USB 独占" else "共享"} · 轨道规格=${usbChain.output.trackSpec?.sampleRate ?: "?"}Hz/${usbChain.output.trackSpec?.bitWidth ?: "?"}bit · 设备规格=${usbChain.output.deviceSpec?.sampleRate ?: "?"}Hz · 平台混音=${usbChain.output.platformMixSampleRate ?: "?"}Hz · 重采样=${usbChain.output.resampled}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        "独占成色：接管=${usbChain.usbClaimed} 设备=${usbChain.deviceName ?: "—"} · 位完美=${usbChain.bitPerfect.verified} (${usbChain.bitPerfect.reason})",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    usbChain.deviceInfo?.let { info ->
                        Text(
                            "设备能力：UAC${info.uacVersion ?: "?"} · 支持采样率 ${info.supportedSampleRates.take(6)}（共 ${info.supportedSampleRates.size}）· 编码 ${info.supportedEncodings}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    usbChain.lastExclusiveFailure?.let {
                        Text("最近独占异常：$it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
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
                        val mediaItem = currentItem
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                QinyTags.writeFile(
                                    file,
                                    TrackTagFields.build {
                                        put(TagField.TITLE, mediaItem?.let { metadataMap[it.mediaId]?.title } ?: mediaItem?.title ?: file.nameWithoutExtension)
                                        put(TagField.ARTIST, mediaItem?.let { metadataMap[it.mediaId]?.artist } ?: "轻音 Qiny Demo")
                                        mediaItem?.let { metadataMap[it.mediaId]?.album }?.let { put(TagField.ALBUM, it) }
                                        put(TagField.COMMENT, "由 Qiny Demo 写入")
                                    },
                                )
                            }
                            events.add(0, if (ok) "已写入元数据标签：${file.name}" else "写入标签失败：${file.name}")
                            refreshTags(file)
                            mediaItem?.let {
                                val meta = QinyTrackMetadataLoader.load(context, it)
                                metadataMap = metadataMap + (it.mediaId to meta)
                            }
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
                    val meta = metadataMap[item.mediaId]
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            player.setQueue(items, startIndex = index, playWhenReady = true)
                            QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)
                        },
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            meta?.artwork?.let { cover ->
                                Image(
                                    bitmap = cover.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    (if (active) "▶ " else "") + (meta?.title ?: item.title ?: item.sourceKey.substringAfterLast('/')),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                )
                                Text(
                                    listOfNotNull(meta?.artist, meta?.album).joinToString(" · ").ifBlank { item.sourceKey },
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                )
                            }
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
    "格式 ${snapshot.format} · 标题=${snapshot.fields[TagField.TITLE] ?: "—"} · 歌手=${snapshot.fields[TagField.ARTIST] ?: "—"} · 专辑=${snapshot.fields[TagField.ALBUM] ?: "—"} · ReplayGain=${snapshot.fields[TagField.REPLAY_GAIN_TRACK_GAIN] ?: "—"}"
}.getOrElse { "读取失败：${it.message}" }

private fun usbStateText(state: UsbExclusiveState): String = when (state) {
    UsbExclusiveState.Disabled -> "已关闭"
    UsbExclusiveState.AwaitingDevice -> "等待 USB 解码器接入"
    UsbExclusiveState.AwaitingPermission -> "等待 USB 授权"
    is UsbExclusiveState.Active -> "已接管 ${state.deviceName}"
}

private fun volumePolicyText(policy: ExclusiveVolumePolicy): String = when (policy) {
    ExclusiveVolumePolicy.HARDWARE -> "DAC 硬件音量接管（软件增益旁路）"
    ExclusiveVolumePolicy.DIGITAL_HARDWARE_DISABLED -> "手动指定纯数字音量（硬件音量优先已关）"
    ExclusiveVolumePolicy.DIGITAL_NO_SESSION -> "无接管会话，数字音量承接"
    ExclusiveVolumePolicy.DIGITAL_NO_HARDWARE_RANGE -> "设备无可读硬件音量区间，自回退数字音量"
    ExclusiveVolumePolicy.DIGITAL_HARDWARE_WRITE_FAILED -> "硬件音量写入失败，自回退数字音量防满幅"
}

private fun formatUs(us: Long): String {
    val totalSec = (us / 1_000_000L).coerceAtLeast(0L)
    return "%02d:%02d".format(totalSec / 60, totalSec % 60)
}
