package io.github.qiny.player

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import io.github.qiny.codec.ContainerTrackOpener
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.engine.CoreEngineListener
import io.github.qiny.core.engine.CoreEngineState
import io.github.qiny.core.engine.CorePlaybackEngine
import io.github.qiny.core.engine.EntryChangeReason
import io.github.qiny.core.engine.OpenedTrackSnapshot
import io.github.qiny.core.engine.PlayWhenReadyReason
import io.github.qiny.core.engine.PlaybackCore
import io.github.qiny.core.engine.ReroutableOutputSink
import io.github.qiny.core.engine.QueueOperations
import io.github.qiny.core.engine.TimelineEntry
import io.github.qiny.core.engine.TimelineRepeatMode
import io.github.qiny.core.engine.TransitionPlanner
import io.github.qiny.core.util.ignoreFailure
import io.github.qiny.player.codec.QinyDecoders
import io.github.qiny.player.output.AudioStreamSpec
import io.github.qiny.player.output.AudioTrackPcmSink
import io.github.qiny.player.output.PcmTrackSpec
import io.github.qiny.player.output.ReroutableVolumePcmSink
import io.github.qiny.player.output.VolumePcmSink
import io.github.qiny.player.output.AndroidPcmTrackOpener
import io.github.qiny.player.runtime.PlaybackCoreRuntime
import io.github.qiny.player.source.androidTrackSourceOpener
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 主线程回调的播放器事件监听；全部方法均有默认空实现 */
interface QinyPlayerListener {
    fun onStateChanged(state: QinyPlayerState) {}
    fun onAudioInfoChanged(info: QinyAudioInfo?) {}
    fun onError(error: Throwable) {}
    fun onAudioFocusDenied() {}
}

/**
 * Qiny（轻音）通用播放器门面。
 *
 * 装配自研纯 Kotlin 播放引擎、自研无损解码器（FLAC/ALAC/APE/PCM/AIFF-C）、系统 MediaCodec 有损回退
 * 与 `AudioTrack` 输出，并补齐 Android 应用常用的音频焦点、闪避、耳机拔出暂停与 CPU WakeLock。
 *
 * - 所有公开方法可从任意线程调用，内部统一调度到主线程与引擎专用线程串行执行；
 * - 状态通过 [state] 与 [audioInfo] 两个不可变 StateFlow 暴露，另提供 [addListener] 事件回调；
 * - 不依赖任何业务数据库、DataStore、UI 或特定曲目模型，可直接用于音乐 App、播放器 SDK 或测试工具。
 */
class QinyPlayer(
    context: Context,
    private val config: QinyPlayerConfig = QinyPlayerConfig(),
) : AutoCloseable {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val listeners = CopyOnWriteArrayList<QinyPlayerListener>()
    private val wakeTarget = AtomicReference<(() -> Unit)?>(null)
    private val releaseMonitor = Any()

    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val wakeLock = if (config.handleWakeLock) {
        appContext.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Qiny:Player")
            ?.apply { setReferenceCounted(false) }
    } else {
        null
    }

    @Volatile
    private var released = false

    @Volatile
    private var appVolume = config.initialVolume.coerceAtLeast(0f)

    @Volatile
    private var duckFactor = 1f

    @Volatile
    private var focusHeld = true

    private var resumeAfterFocusLoss = false
    private var wakeLockHeld = false

    // 镜像队列仅由主线程读写（公开方法统一 post/run 到主线程）
    private var mirrorItems: List<QinyMediaItem> = emptyList()
    private var mirrorIndex: Int = 0
    private var unshuffledOrder: List<QinyMediaItem>? = null

    private val audioTrackSink = AudioTrackPcmSink(
        opener = AndroidPcmTrackOpener(
            audioAttributes = config.audioAttributes,
            audioSessionId = config.audioSessionId,
            preferLowLatency = config.preferLowLatency,
        ),
        onOutputStreamChanged = { _: AudioStreamSpec -> },
        onWritable = { wakeTarget.get()?.invoke() },
    )

    private val volumeProvider: () -> Float = { appVolume * duckFactor }

    /** 自定义 sink 可换路时保留 ReroutableOutputSink 能力，供 refreshOutputRoute / takeoverExclusive 使用 */
    private val volumeSink: io.github.qiny.core.engine.PcmOutputSink = when (val custom = config.sink) {
        is ReroutableOutputSink -> ReroutableVolumePcmSink(custom, volumeProvider)
        null -> VolumePcmSink(audioTrackSink, volumeProvider)
        else -> VolumePcmSink(custom, volumeProvider)
    }

    private val planner = TransitionPlanner(config.outputParametersLoader)
    private val core = PlaybackCore(planner)
    private val defaultOpener = ContainerTrackOpener(
        openSource = androidTrackSourceOpener(appContext),
        decoderFactory = QinyDecoders.chain(
            plugins = config.decoderPlugins,
            includeBuiltIn = config.includeBuiltInDecoders,
        ),
    )
    private val runtime = PlaybackCoreRuntime(
        core = core,
        opener = config.trackOpener ?: defaultOpener,
        sink = volumeSink,
        onTrackOpened = ::onTrackOpenedOnEngineThread,
        fadeEnabled = { config.fadeEnabled },
    ).also { wakeTarget.set(it.wake) }

    private val engine: CorePlaybackEngine get() = runtime.engine

    private val _state = MutableStateFlow(QinyPlayerState(volume = appVolume))
    val state: StateFlow<QinyPlayerState> = _state.asStateFlow()

    private val _audioInfo = MutableStateFlow<QinyAudioInfo?>(null)
    val audioInfo: StateFlow<QinyAudioInfo?> = _audioInfo.asStateFlow()

    /** 当前活跃的平台 AudioTrack 欠载次数（自定义 sink 或未建轨时为 0） */
    val underrunCount: Int get() = audioTrackSink.underrunCount

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && !released) {
                // USB 独占设备拔出由换路逻辑自动退回共享输出续播，不当作耳机拔出暂停
                val switchable = config.sink as? ReroutableOutputSink
                if (switchable?.isExternalRouteActive() == true) return@onReceive
                pause()
            }
        }
    }

    private var noisyReceiverRegistered = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        runOnMain { handleFocusChange(change) }
    }

    private var focusRequest: android.media.AudioFocusRequest? = null

    private val positionTicker = object : Runnable {
        override fun run() {
            if (released) return
            publishEngineSnapshot()
            if (engine.isPlayWhenReady) mainHandler.postDelayed(this, POSITION_TICK_MS)
        }
    }

    init {
        engine.addListener(object : CoreEngineListener {
            override fun onStateChanged(state: CoreEngineState) {
                runOnMain { publishEngineSnapshot() }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: PlayWhenReadyReason) {
                runOnMain {
                    updateWakeLock(playWhenReady)
                    publishEngineSnapshot()
                    scheduleTicker()
                }
            }

            override fun onCurrentEntryChanged(index: Int, entry: TimelineEntry, reason: EntryChangeReason) {
                runOnMain {
                    mirrorIndex = if (index in mirrorItems.indices) index else mirrorIndex
                    publishEngineSnapshot()
                }
            }

            override fun onError(error: Throwable) {
                runOnMain {
                    _state.update { it.copy(lastError = error) }
                    notifyState()
                    listeners.forEach { it.onError(error) }
                }
            }
        })
        if (config.pauseOnBecomingNoisy) {
            ignoreFailure {
                ContextCompat.registerReceiver(
                    appContext,
                    noisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                noisyReceiverRegistered = true
            }
        }
    }

    // ---- 队列装载与编辑 ----

    fun setQueue(
        items: List<QinyMediaItem>,
        startIndex: Int = 0,
        startPositionUs: Long = 0L,
        playWhenReady: Boolean = true,
    ) = runOnMain {
        if (released) return@runOnMain
        val safeStart = if (items.isEmpty()) 0 else startIndex.coerceIn(0, items.lastIndex)
        unshuffledOrder = items
        val expanded = if (_state.value.shuffleEnabled && items.isNotEmpty()) {
            QueueOperations.shuffleOthers(items, safeStart)
        } else {
            items
        }
        val entries = expanded.map { TimelineEntry(it.mediaId, it.sourceKey) }
        mirrorItems = expanded
        mirrorIndex = safeStart
        publishQueueState()
        mainScope.launch {
            val ok = engine.load(entries, safeStart, engine.repeatMode)
            if (ok) {
                if (startPositionUs > 0L) engine.seekTo(startPositionUs)
                if (playWhenReady) engine.play() else engine.pause()
            }
            publishEngineSnapshot()
        }
    }

    /** 替换队列但尽量保持当前曲目不打断（按 mediaId 跟随） */
    fun replaceQueue(items: List<QinyMediaItem>) = runOnMain {
        if (released) return@runOnMain
        unshuffledOrder = items
        val nextItems = if (_state.value.shuffleEnabled && items.isNotEmpty()) {
            val currentId = mirrorItems.getOrNull(mirrorIndex)?.mediaId
            val currentPos = items.indexOfFirst { it.mediaId == currentId }.let { if (it >= 0) it else 0 }
            QueueOperations.shuffleOthers(items, currentPos)
        } else {
            items
        }
        applyQueueItems(nextItems)
    }

    fun addToQueue(item: QinyMediaItem, index: Int = mirrorItems.size) = runOnMain {
        if (released) return@runOnMain
        val base = unshuffledOrder ?: mirrorItems
        val insertionIndex = index.coerceIn(0, base.size)
        val nextBase = base.toMutableList().apply { add(insertionIndex, item) }
        replaceQueue(nextBase)
    }

    fun removeFromQueue(index: Int) = runOnMain {
        if (released || index !in mirrorItems.indices) return@runOnMain
        val next = mirrorItems.toMutableList().apply { removeAt(index) }
        unshuffledOrder = next
        applyQueueItems(next)
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) = runOnMain {
        if (released || fromIndex !in mirrorItems.indices || toIndex !in mirrorItems.indices) return@runOnMain
        val next = mirrorItems.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        unshuffledOrder = next
        applyQueueItems(next)
    }

    private fun applyQueueItems(nextItems: List<QinyMediaItem>) {
        val entries = nextItems.map { TimelineEntry(it.mediaId, it.sourceKey) }
        mirrorItems = nextItems
        publishQueueState()
        mainScope.launch {
            engine.replaceEntries(entries)
            mirrorIndex = engine.currentIndex.coerceIn(0, (mirrorItems.size - 1).coerceAtLeast(0))
            publishEngineSnapshot()
        }
    }

    fun setShuffleEnabled(enabled: Boolean) = runOnMain {
        if (released || _state.value.shuffleEnabled == enabled) return@runOnMain
        _state.update { it.copy(shuffleEnabled = enabled) }
        if (enabled) {
            if (unshuffledOrder == null) unshuffledOrder = mirrorItems
            val currentIdx = mirrorIndex.coerceIn(0, (mirrorItems.size - 1).coerceAtLeast(0))
            mirrorItems = QueueOperations.shuffleOthers(mirrorItems, currentIdx)
        } else {
            val original = unshuffledOrder
            if (original != null) {
                val currentId = mirrorItems.getOrNull(mirrorIndex)?.mediaId
                mirrorItems = original
                mirrorIndex = original.indexOfFirst { it.mediaId == currentId }.let { if (it >= 0) it else 0 }
            }
        }
        val entries = mirrorItems.map { TimelineEntry(it.mediaId, it.sourceKey) }
        mainScope.launch {
            engine.replaceEntries(entries)
            publishEngineSnapshot()
        }
    }

    // ---- 传输控制 ----

    fun play() = runOnMain {
        if (released) return@runOnMain
        if (config.handleAudioFocus && !requestAudioFocus()) {
            _state.update { it.copy(hasAudioFocus = false) }
            notifyState()
            listeners.forEach { it.onAudioFocusDenied() }
            return@runOnMain
        }
        focusHeld = true
        _state.update { it.copy(hasAudioFocus = true) }
        mainScope.launch {
            engine.play()
            publishEngineSnapshot()
        }
    }

    fun pause() = runOnMain {
        if (released) return@runOnMain
        mainScope.launch {
            engine.pause()
            publishEngineSnapshot()
        }
    }

    fun togglePlayPause() {
        if (engine.isPlayWhenReady) pause() else play()
    }

    fun stop() = runOnMain {
        if (released) return@runOnMain
        mainScope.launch {
            engine.stop()
            publishEngineSnapshot()
        }
    }

    fun seekTo(positionUs: Long) = runOnMain {
        if (released) return@runOnMain
        mainScope.launch {
            engine.seekTo(positionUs.coerceAtLeast(0L))
            publishEngineSnapshot()
        }
    }

    fun selectItem(index: Int) = runOnMain {
        if (released || index !in mirrorItems.indices) return@runOnMain
        mainScope.launch {
            engine.select(index)
            publishEngineSnapshot()
        }
    }

    fun skipNext() = runOnMain {
        if (released) return@runOnMain
        mainScope.launch {
            engine.skipNext()
            publishEngineSnapshot()
        }
    }

    fun skipPrevious() = runOnMain {
        if (released) return@runOnMain
        mainScope.launch {
            engine.skipPrevious()
            publishEngineSnapshot()
        }
    }

    /**
     * 重算输出路由：仅当 [config] 的 sink 实现 [ReroutableOutputSink] 时生效（如 USB 独占与共享输出选路）。
     * 结果经 [onResult] 回到主线程；未实现可换路 sink 时直接报告 false。
     */
    fun refreshOutputRoute(reseek: Boolean = true, onResult: (Boolean) -> Unit = {}) = runOnMain {
        if (released) {
            onResult(false)
            return@runOnMain
        }
        mainScope.launch {
            val switched = engine.refreshOutputRoute(reseek)
            publishEngineSnapshot()
            onResult(switched)
        }
    }

    /**
     * 在引擎线程一并完成「停住当前输出 → 执行 [claim] 取外部设备 → 改道」。
     * 用于 USB 独占接管：取设备会解绑内核驱动，必须先停平台输出再接管。
     */
    fun takeoverExclusive(claim: () -> Unit, reseek: Boolean = true, onResult: (Boolean) -> Unit = {}) = runOnMain {
        if (released) {
            onResult(false)
            return@runOnMain
        }
        mainScope.launch {
            val switched = engine.takeoverExclusive(claim, reseek)
            publishEngineSnapshot()
            onResult(switched)
        }
    }
    fun setRepeatMode(mode: TimelineRepeatMode) = runOnMain {
        if (released) return@runOnMain
        engine.setRepeatMode(mode)
        publishEngineSnapshot()
    }

    fun setVolume(volume: Float) = runOnMain {
        if (released) return@runOnMain
        appVolume = volume.coerceIn(0f, 4f)
        _state.update { it.copy(volume = appVolume) }
        notifyState()
    }

    /** 当前播放位置（微秒），任意线程可读 */
    fun currentPositionUs(): Long = if (released) 0L else engine.positionUs()

    fun currentDurationUs(): Long? = if (released) null else engine.durationUs()

    fun currentItem(): QinyMediaItem? = mirrorItems.getOrNull(_state.value.currentIndex)

    fun addListener(listener: QinyPlayerListener) {
        listeners += listener
    }

    fun removeListener(listener: QinyPlayerListener) {
        listeners -= listener
    }

    override fun close() = release()

    fun release() {
        synchronized(releaseMonitor) {
            if (released) return
            released = true
        }
        mainHandler.removeCallbacks(positionTicker)
        updateWakeLock(false)
        abandonAudioFocus()
        if (noisyReceiverRegistered) {
            ignoreFailure { appContext.unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        ignoreFailure { runtime.close() }
        mainScope.cancel()
        listeners.clear()
    }

    // ---- 内部实现 ----

    private fun handleFocusChange(change: Int) {
        if (released || !config.handleAudioFocus) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusHeld = true
                duckFactor = 1f
                _state.update { it.copy(hasAudioFocus = true) }
                val shouldResume = config.resumeOnFocusGain && resumeAfterFocusLoss
                resumeAfterFocusLoss = false
                if (shouldResume) play()
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                focusHeld = false
                resumeAfterFocusLoss = false
                duckFactor = 1f
                _state.update { it.copy(hasAudioFocus = false) }
                pause()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusHeld = false
                resumeAfterFocusLoss = engine.isPlayWhenReady || resumeAfterFocusLoss
                duckFactor = 1f
                _state.update { it.copy(hasAudioFocus = false) }
                pause()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!focusHeld) return
                duckFactor = config.duckVolumeFactor
            }
        }
    }

    @SuppressLint("NewApi")
    private fun requestAudioFocus(): Boolean {
        val manager = audioManager ?: return true
        val request = focusRequest ?: android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(config.audioAttributes)
            .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
            .build()
            .also { focusRequest = it }
        return manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        val manager = audioManager ?: return
        focusRequest?.let { request -> ignoreFailure { manager.abandonAudioFocusRequest(request) } }
        focusRequest = null
    }

    private fun onTrackOpenedOnEngineThread(snapshot: OpenedTrackSnapshot?) {
        runOnMain {
            if (snapshot == null) {
                _audioInfo.value = null
            } else {
                val format = snapshot.format
                val sourceBits = when (format) {
                    is io.github.qiny.core.container.FlacStreamFormat -> format.bitsPerSample
                    is io.github.qiny.core.container.AlacStreamFormat -> format.bitDepth
                    is io.github.qiny.core.container.ApeStreamFormat -> format.bitsPerSample
                    is io.github.qiny.core.container.PcmStreamFormat -> format.sampleFormat.bytesPerSample * 8
                    else -> null
                }
                _audioInfo.value = QinyAudioInfo(
                    decoderName = snapshot.decoderName,
                    sourceSampleRate = snapshot.info.format.sampleRate,
                    outputSampleRate = snapshot.outputSampleRate,
                    channelCount = snapshot.channelCount,
                    sourceBitDepth = sourceBits,
                    outputBitDepth = snapshot.outputEncoding.bytesPerSample * 8,
                    outputEncoding = snapshot.outputEncoding,
                    formatLabel = format::class.simpleName ?: "Audio",
                )
                _state.update { it.copy(durationUs = snapshot.info.durationUs) }
            }
            publishEngineSnapshot()
        }
    }

    private fun publishQueueState() {
        val current = mirrorItems.getOrNull(mirrorIndex)
        _state.update {
            it.copy(
                queue = mirrorItems,
                currentIndex = mirrorIndex,
                currentItem = current,
            )
        }
        notifyState()
    }

    private fun publishEngineSnapshot() {
        if (released) return
        val idx = engine.currentIndex
        if (idx in mirrorItems.indices) mirrorIndex = idx
        _state.update { current ->
            current.copy(
                playbackState = engine.currentState,
                playWhenReady = engine.isPlayWhenReady,
                isPlaying = engine.isPlaying,
                queue = mirrorItems,
                currentIndex = mirrorIndex,
                currentItem = mirrorItems.getOrNull(mirrorIndex),
                positionUs = engine.positionUs().coerceAtLeast(0L),
                durationUs = engine.durationUs() ?: current.durationUs,
                repeatMode = engine.repeatMode,
            )
        }
        notifyState()
    }

    private fun notifyState() {
        val snapshot = _state.value
        listeners.forEach { it.onStateChanged(snapshot) }
    }

    private fun scheduleTicker() {
        mainHandler.removeCallbacks(positionTicker)
        if (engine.isPlayWhenReady) mainHandler.postDelayed(positionTicker, POSITION_TICK_MS)
    }

    // 唤醒锁跨方法持有：在 playWhenReady 变真时获取、暂停/释放/销毁时释放，单方法 try/finally 会立即放锁
    @SuppressLint("Wakelock", "WakelockTimeout")
    private fun updateWakeLock(active: Boolean) {
        val lockObj = wakeLock ?: return
        if (active == wakeLockHeld) return
        if (active) {
            try {
                lockObj.acquire()
                wakeLockHeld = true
            } catch (_: RuntimeException) {
                wakeLockHeld = false
            }
        } else {
            try {
                if (lockObj.isHeld) lockObj.release()
            } catch (_: RuntimeException) {
                // 系统已回收或状态不同步时无需中断释放流程
            }
            wakeLockHeld = false
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private companion object {
        const val POSITION_TICK_MS = 250L
    }
}
