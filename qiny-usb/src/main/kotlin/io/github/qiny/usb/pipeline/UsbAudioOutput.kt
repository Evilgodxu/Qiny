package io.github.qiny.usb.pipeline

import android.content.Context
import android.media.AudioManager
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.engine.ReroutableOutputSink
import io.github.qiny.core.engine.SharedResamplingSink
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.output.AndroidPcmTrackOpener
import io.github.qiny.player.output.AudioStreamSpec
import io.github.qiny.nativecodec.resample.NativePcmResamplerFactory
import io.github.qiny.player.output.AudioTrackPcmSink
import io.github.qiny.player.output.PrimaryOutputSampleRate
import io.github.qiny.usb.BitPerfectStatus
import io.github.qiny.usb.ExclusiveVolume
import io.github.qiny.usb.ExclusiveVolumePolicy
import io.github.qiny.usb.ExclusiveVolumeScale
import io.github.qiny.usb.EXCLUSIVE_VOLUME_DEFAULT_UNITS
import io.github.qiny.usb.UsbAudioChainSnapshot
import io.github.qiny.usb.UsbChainDecodedInfo
import io.github.qiny.usb.UsbChainOutputInfo
import io.github.qiny.usb.UsbChainSourceInfo
import io.github.qiny.usb.UsbExclusiveDac
import io.github.qiny.usb.UsbExclusiveOutput
import io.github.qiny.usb.UsbExclusiveState
import io.github.qiny.usb.forRoute
import io.github.qiny.usb.model.HardwareVolumeRange
import io.github.qiny.usb.model.UsbExclusiveDeviceInfo
import io.github.qiny.usb.setUsbAttachEntryEnabled
import java.io.Closeable
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Qiny USB 独占等时输出的一站式装配（可选模块 `qiny-usb` 的推荐入口）。
 *
 * 宿主只需 `创建 → 交给 QinyPlayerConfig(sink = usb.sink) → bind(player) → setEnabled(true)`，
 * 以下能力全部内建、无需宿主再写胶水逻辑：
 *
 * - 自动选路、权限与接管归还、独占失败/设备接不下时的共享 AudioTrack 回退（[OutputSinkRouter]）；
 * - 多级音量自回退策略（[ExclusiveVolume]）：DAC 硬件音量优先（设备步进或连续区间自适应分档、默认区间 25%、
 *   先写设备再切硬件让位）→ 读不到区间或写硬件失败立即回退独占数字音量（-80..0dB、0.5dB 步长、默认 -30dB）→
 *   会话失效/让出/路由退回共享时交还本地输出；音量记忆默认由本类持久化；
 * - 音量接口直达：最小/最大/当前音量（分贝与档位步数）、[setVolumeStep] / [adjustVolume] / [setVolumeFraction]，
 *   以及 [volumeScaleState] 状态流与策略结论 [ExclusiveVolumeScale.policy]；
 * - 全链路查询：[chainSnapshot] 状态流与 [queryAudioChain] 同步快照，一次给齐原始格式、解码器与解码 PCM、
 *   输出请求/设备实际规格与平台混音速率、路由/接管设备/声明能力、位完美结论与音量策略。
 *
 * 若高级调用方仍想完全自管音量，可显式传入 [appVolume] / [hardwareVolumeControlled] 覆盖内建策略对应的一侧。
 */
class UsbAudioOutput(
    context: Context,
    appVolume: (() -> Float?)? = null,
    hardwareVolumeControlled: (() -> Boolean)? = null,
    private val softwareGainActive: () -> Boolean = { false },
    audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build(),
    private val onStateChanged: (UsbExclusiveState) -> Unit = {},
    private val onRouteChanged: (OutputRoute) -> Unit = {},
    private val onExclusiveFailed: (Throwable) -> Unit = {},
    private val onExclusiveUnsupported: (Throwable) -> Unit = onExclusiveFailed,
    private val onBitPerfectStatusChanged: (BitPerfectStatus) -> Unit = {},
    private val onOutputStreamChanged: (AudioStreamSpec) -> Unit = {},
    /** 初始是否优先尝试 DAC 硬件音量（默认 true，对齐忆潮）；运行期可经 [setHardwareVolumePreferred] 调整 */
    preferHardwareVolume: Boolean = true,
    /** 是否自动持久化数字/硬件音量记忆（默认 true，存于库私有 SharedPreferences） */
    private val persistVolume: Boolean = true,
    /** 音量刻度或生效策略变化回调（主线程），与 [volumeScaleState] 同步 */
    private val onVolumeScaleChanged: (ExclusiveVolumeScale) -> Unit = {},
) : Closeable {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val volumeMutex = Mutex()

    private val customAppVolume: (() -> Float?)? = appVolume
    private val customHardwareVolumeControlled: (() -> Boolean)? = hardwareVolumeControlled

    @Volatile
    private var hardwareVolumePreferred: Boolean = preferHardwareVolume

    private val volumePrefs = if (persistVolume) {
        appContext.getSharedPreferences(VOLUME_PREFS_NAME, Context.MODE_PRIVATE)
    } else {
        null
    }

    private val exclusiveVolume = ExclusiveVolume().apply {
        volumePrefs?.let { prefs ->
            restoreDigitalVolume(prefs.getInt(KEY_DIGITAL_UNITS, EXCLUSIVE_VOLUME_DEFAULT_UNITS))
            if (prefs.contains(KEY_HARDWARE_UNITS)) {
                restoreHardwareVolumeSetting(prefs.getInt(KEY_HARDWARE_UNITS, 0))
            }
        }
    }

    private val _volumeScale = MutableStateFlow(exclusiveVolume.scale())

    /** 独占音量刻度（最小/最大/当前分贝与档位步长、是否硬件接管、回退策略原因）的只读状态流 */
    val volumeScaleState: StateFlow<ExclusiveVolumeScale> = _volumeScale.asStateFlow()

    @Volatile
    private var enabled = false

    @Volatile
    private var closedFlag = false

    @Volatile
    private var latestExclusiveState: UsbExclusiveState = UsbExclusiveState.Disabled

    /** 关闭独占开关时：路由离开独占端并拆流后再放手设备，期间先视为会话不可用 */
    @Volatile
    private var releasePending = false

    /** 绑定后的播放器；换绑或关闭时取消旧订阅 */
    @Volatile
    private var boundPlayer: QinyPlayer? = null

    private var playerCollectJob: Job? = null

    private val audioManager: AudioManager? by lazy { appContext.getSystemService(AudioManager::class.java) }

    @Volatile
    private var lastBitPerfectStatus: BitPerfectStatus = BitPerfectStatus.INACTIVE

    @Volatile
    private var deviceInfoCache: UsbExclusiveDeviceInfo? = null
    private var deviceInfoForSession: UsbExclusiveDac? = null

    @Volatile
    private var lastFailureMessage: String? = null

    private val sharedTrackSink = AudioTrackPcmSink(
        opener = AndroidPcmTrackOpener(
            audioAttributes = audioAttributes,
            audioSessionId = 0,
            preferLowLatency = true,
        ),
        onOutputStreamChanged = { spec ->
            runOnMain {
                updateChainSnapshot()
                onOutputStreamChanged(spec)
            }
        },
    )

    /** 共享分支对齐主输出混音采样率（qiny-usb 已依赖 qiny-native，直接用自研重采样器）；独占分支不经此装饰 */
    private val sharedSink = SharedResamplingSink(
        inner = sharedTrackSink,
        targetSampleRate = PrimaryOutputSampleRate(appContext),
        resamplerFactory = NativePcmResamplerFactory,
    )

    private val exclusiveSink = UsbExclusivePcmSink(
        session = { usbOutput.currentSession() },
        appVolume = {
            customAppVolume?.invoke() ?: exclusiveVolume.softwareGain()
        },
        hardwareVolumeControlled = {
            customHardwareVolumeControlled?.invoke() ?: exclusiveVolume.isHardwareControlled
        },
        softwareGainActive = softwareGainActive,
        onOutputStreamChanged = { _ ->
            runOnMain { updateChainSnapshot() }
        },
        onBitPerfectStatusChanged = { status ->
            lastBitPerfectStatus = status
            runOnMain {
                onBitPerfectStatusChanged(status)
                updateChainSnapshot()
            }
        },
    )

    private val router: OutputSinkRouter = OutputSinkRouter(
        shared = sharedSink,
        exclusive = exclusiveSink,
        exclusiveReady = { !releasePending && enabled && usbOutput.currentSession() != null },
        onRouteChanged = { route ->
            runOnMain {
                onRouteChanged(route)
                updateChainSnapshot()
            }
        },
        onExclusiveFailed = { failure ->
            lastFailureMessage = failure.message ?: failure.javaClass.simpleName
            // 独占写出失败先归还设备，余量已由路由改走共享；会话丢失回调会同步切回数字音量
            runOnMain {
                usbOutput.onStreamFailed()
                updateChainSnapshot()
                onExclusiveFailed(failure)
            }
        },
        onExclusiveUnsupported = { failure ->
            lastFailureMessage = failure.message ?: failure.javaClass.simpleName
            runOnMain {
                usbOutput.yieldForUnsupportedTrack()
                updateChainSnapshot()
                onExclusiveUnsupported(failure)
            }
        },
        onExclusiveStopped = {
            // 路由离开独占端并拆流后立刻交还设备（赶在平台输出建立之前）
            usbOutput.releaseSuspendedClaim()
        },
    )

    private val usbOutput: UsbExclusiveOutput = UsbExclusiveOutput(
        context = appContext,
        onStateChanged = { state ->
            latestExclusiveState = state
            // 无会话立即由软件接回衰减（易变字段线程安全），不等主线程排队，避免硬件旧档叠加裸 PCM 窗口
            if (state !is UsbExclusiveState.Active) {
                exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_NO_SESSION)
                _volumeScale.value = exclusiveVolume.scale()
            }
            // 回调可能来自引擎线程：统一回主线程再刷新路由与音量同步，避免在 USB 接收锁内重入
            mainHandler.post {
                if (state is UsbExclusiveState.Active) lastFailureMessage = null
                onStateChanged(state)
                if (state is UsbExclusiveState.Active) {
                    syncExclusiveVolumeHardware(usbOutput.currentSession())
                } else {
                    publishVolumeState()
                    updateChainSnapshot()
                }
                boundPlayer?.refreshOutputRoute(reseek = true)
            }
        },
        beforeClaim = { claim ->
            val player = boundPlayer
            if (player == null) {
                claim()
            } else {
                // 取设备会解绑内核驱动：要求在引擎线程先停平台输出、再接管、再改道
                player.takeoverExclusive(claim, reseek = true)
            }
        },
    )

    private val _chainSnapshot = MutableStateFlow(buildChainSnapshot())

    /** 原始 → 解码 → 输出 → 路由/设备 → 位完美 → 音量策略的全链路实时快照流 */
    val chainSnapshot: StateFlow<UsbAudioChainSnapshot> = _chainSnapshot.asStateFlow()

    /** 交给 [io.github.qiny.player.QinyPlayerConfig.sink] 的输出端；已透传 `ReroutableOutputSink` 能力 */
    val sink: ReroutableOutputSink
        get() = router

    /** 当前选路：共享 AudioTrack 或 USB 独占 */
    val currentRoute: OutputRoute
        get() = router.currentRoute

    /** USB 独占写出规格（未走独占时为 null） */
    val outputSpec: AudioStreamSpec?
        get() = exclusiveSink.outputSpec

    /** 硬件音量优先是否开启（只表示偏好，不代表当前已接管成功，实际生效看 [ExclusiveVolumeScale.isHardwareControlled]） */
    val isHardwareVolumePreferred: Boolean
        get() = hardwareVolumePreferred

    // ---- 便捷音量查询与调节（无需宿主自己换算区间/步长）----

    /** 当前生效刻度（最小/最大/当前 1/256 dB、步进、档位与策略结论） */
    fun volumeScale(): ExclusiveVolumeScale = exclusiveVolume.scale()

    val minVolumeUnits: Int get() = exclusiveVolume.scale().minUnits
    val maxVolumeUnits: Int get() = exclusiveVolume.scale().maxUnits
    val currentVolumeUnits: Int get() = exclusiveVolume.currentVolumeUnits
    val minVolumeStep: Int get() = exclusiveVolume.currentMinStep
    val maxVolumeStep: Int get() = exclusiveVolume.currentMaxStep
    val currentVolumeStep: Int get() = exclusiveVolume.currentStep

    /** 按当前生效模式的档位序号调音量（数字模式 0..160 对应 -80..0dB；硬件模式 0..设备自适应档数） */
    fun setVolumeStep(step: Int): Boolean {
        val changed = exclusiveVolume.setStep(step)
        persistActiveVolume()
        publishVolumeState()
        if (changed) pushHardwareVolume()
        return changed
    }

    /** 按归一化进度 0..1 调节当前音量 */
    fun setVolumeFraction(fraction: Float): Boolean {
        val scale = exclusiveVolume.scale()
        val span = (scale.maxStep - scale.minStep).coerceAtLeast(0)
        val target = scale.minStep + (fraction.coerceIn(0f, 1f) * span).roundToInt()
        return setVolumeStep(target)
    }

    /** 相对步进调节（正数加档、负数减档），可直接接 MediaSession / 音量键方向回调 */
    fun adjustVolume(direction: Int): Boolean = setVolumeStep(exclusiveVolume.currentStep + direction)

    /** 开关硬件音量优先：关闭立即切回自持数字音量；开启立即对当前 DAC 重新执行「读区间→写设备→接管」 */
    fun setHardwareVolumePreferred(preferred: Boolean) {
        if (hardwareVolumePreferred == preferred) return
        hardwareVolumePreferred = preferred
        if (!preferred) {
            exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_HARDWARE_DISABLED)
            publishVolumeState()
        }
        syncExclusiveVolumeHardware(usbOutput.currentSession())
    }

    /** 手动触发一次当前 DAC 的硬件音量区间重读与接管（例如热插拔恢复或系统音量被外部改动后） */
    fun refreshExclusiveVolumePolicy() {
        syncExclusiveVolumeHardware(usbOutput.currentSession())
    }

    /** 绑定播放器以启用播放中接管 / 改道与链路信息收集；创建后调用，重复绑定会替换旧播放器订阅 */
    fun bind(player: QinyPlayer) {
        if (boundPlayer === player && playerCollectJob != null) return
        boundPlayer = player
        playerCollectJob?.cancel()
        playerCollectJob = workerScope.launch {
            launch {
                player.audioInfo.collect { runOnMain { updateChainSnapshot() } }
            }
            launch {
                player.state.collect { runOnMain { updateChainSnapshot() } }
            }
        }
        updateChainSnapshot()
    }

    /** 当前独占会话，null 表示未接管 */
    fun currentSession(): UsbExclusiveDac? = usbOutput.currentSession()

    /**
     * 打开或关闭 USB 独占开关。
     * 打开会尝试接管已授权解码器（未授权时发起系统授权请求）；关闭先拆等时流并归还接口。
     */
    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        // 接入入口随独占开关启停：开启后插入 DAC 会拉起宿主并补发系统授权框
        setUsbAttachEntryEnabled(appContext, enabled)
        if (enabled) {
            lastFailureMessage = null
            this.enabled = true
            usbOutput.setEnabled(true)
            updateChainSnapshot()
            return
        }
        this.enabled = false
        val player = boundPlayer
        if (player == null) {
            usbOutput.setEnabled(false)
        } else {
            releasePending = true
            player.refreshOutputRoute(reseek = true) {
                releasePending = false
                usbOutput.setEnabled(false)
                updateChainSnapshot()
            }
        }
        updateChainSnapshot()
    }

    /** 暂挂当前会话并交还设备：归还接口但保留开关与授权，下次起播可收回 */
    fun releaseSuspendedClaim() = usbOutput.releaseSuspendedClaim()

    /** 收回此前暂挂交出的设备 */
    fun reclaimSuspendedClaim() = usbOutput.reclaimSuspendedClaim()

    /** 本曲设备接不下（声道/位深不匹配等），让出设备让共享输出可用 */
    fun yieldForUnsupportedTrack() = usbOutput.yieldForUnsupportedTrack()

    /** 独占链路失效时调用：归还设备并回到等待接入 */
    fun onStreamFailed() = usbOutput.onStreamFailed()

    /** 立即计算一份最新全链路快照（同时刷新平台混音采样率），不依赖 StateFlow 的更新时机 */
    fun queryAudioChain(): UsbAudioChainSnapshot {
        val fresh = buildChainSnapshot()
        _chainSnapshot.value = fresh
        return fresh
    }

    override fun close() {
        closedFlag = true
        boundPlayer = null
        playerCollectJob?.cancel()
        playerCollectJob = null
        releasePending = false
        enabled = false
        exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_NO_SESSION)
        setUsbAttachEntryEnabled(appContext, false)
        usbOutput.close()
        router.close()
        workerScope.cancel()
    }

    // ---- 内部：多级音量策略与硬件串行写入 ----

    /**
     * 接管时：读区间 → 预演默认/记忆值 → 先写设备 → 成功才让软件让位；任一步失败落数字音量并注明原因。
     * 控制传输在 IO 线程串行执行，并核对执行前后会话未变，防止拔插或快速开关后把旧设备的策略套到新设备。
     */
    private fun syncExclusiveVolumeHardware(session: UsbExclusiveDac?) {
        if (session == null) {
            exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_NO_SESSION)
            publishVolumeState()
            return
        }
        if (!hardwareVolumePreferred) {
            exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_HARDWARE_DISABLED)
            publishVolumeState()
            return
        }
        workerScope.launch(Dispatchers.IO) {
            volumeMutex.withLock {
                val current = usbOutput.currentSession()
                if (current !== session || !enabled) {
                    if (current == null) {
                        exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_NO_SESSION)
                        publishVolumeState()
                    }
                    return@launch
                }
                if (!hardwareVolumePreferred) {
                    exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_HARDWARE_DISABLED)
                    publishVolumeState()
                    return@launch
                }
                val range: HardwareVolumeRange? = runCatching { session.hardwareVolumeRange() }.getOrNull()
                if (range == null) {
                    exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_NO_HARDWARE_RANGE)
                    publishVolumeState()
                    return@launch
                }
                val target = exclusiveVolume.previewHardwareValue(range)
                val written = runCatching { session.setHardwareVolume(target) }.getOrDefault(false)
                exclusiveVolume.setHardwareRange(
                    if (written) range else null,
                    if (written) ExclusiveVolumePolicy.HARDWARE else ExclusiveVolumePolicy.DIGITAL_HARDWARE_WRITE_FAILED,
                )
            }
            val info = runCatching { session.declaredCapabilities() }.getOrNull()
            if (usbOutput.currentSession() === session) {
                if (info != null) {
                    deviceInfoCache = info
                    deviceInfoForSession = session
                }
                publishVolumeState()
            }
        }
    }

    /** 硬件档位变化写入设备；写失败立即回退数字衰减（宁可多衰减也不能停在旧高音量上），并上报原因 */
    private fun pushHardwareVolume() {
        if (!exclusiveVolume.isHardwareControlled) return
        workerScope.launch(Dispatchers.IO) {
            val writeFailed = volumeMutex.withLock {
                val dac = usbOutput.currentSession()
                val value = exclusiveVolume.hardwareValue()
                if (dac == null || value == null || !exclusiveVolume.isHardwareControlled) {
                    false
                } else if (runCatching { dac.setHardwareVolume(value) }.getOrDefault(false)) {
                    false
                } else {
                    // 若期间用户又改了档且与上次值不同，重读最新值再试一次；仍失败则回退数字音量
                    val latest = exclusiveVolume.hardwareValue()
                    val retryOk = latest != null && latest != value &&
                        runCatching { dac.setHardwareVolume(latest) }.getOrDefault(false)
                    if (!retryOk && exclusiveVolume.isHardwareControlled) {
                        exclusiveVolume.setHardwareRange(null, ExclusiveVolumePolicy.DIGITAL_HARDWARE_WRITE_FAILED)
                        true
                    } else {
                        false
                    }
                }
            }
            if (writeFailed) publishVolumeState() else runOnMain { updateChainSnapshot() }
        }
    }

    private fun persistActiveVolume() {
        val prefs = volumePrefs ?: return
        if (exclusiveVolume.isHardwareControlled) {
            exclusiveVolume.hardwareValue()?.let { units ->
                prefs.edit { putInt(KEY_HARDWARE_UNITS, units) }
            }
        } else {
            prefs.edit { putInt(KEY_DIGITAL_UNITS, exclusiveVolume.digitalVolumeUnits) }
        }
    }

    private fun publishVolumeState() {
        val snapshot = exclusiveVolume.scale()
        _volumeScale.value = snapshot
        runOnMain {
            onVolumeScaleChanged(snapshot)
            updateChainSnapshot()
        }
    }

    // ---- 内部：链路快照 ----

    private fun buildChainSnapshot(): UsbAudioChainSnapshot {
        val player = boundPlayer
        val audioInfo = player?.audioInfo?.value
        val playerState = player?.state?.value
        val session = usbOutput.currentSession()
        val route = router.currentRoute
        val exclusiveRoute = route == OutputRoute.USB_EXCLUSIVE
        val decodedRate = audioInfo?.outputSampleRate?.takeIf { it > 0 }

        val trackSpec = if (exclusiveRoute) exclusiveSink.outputSpec else sharedTrackSink.outputSpec
        val platformRate = readPlatformMixRate()
        val deviceSpec = trackSpec?.let { spec ->
            if (exclusiveRoute) spec else spec.copy(sampleRate = platformMixRateOr(trackSpec.sampleRate, platformRate))
        }
        val effectiveRate = deviceSpec?.sampleRate
        val resampled = decodedRate != null && effectiveRate != null && decodedRate != effectiveRate

        val outputEncoding = if (exclusiveRoute) encodingOf(trackSpec) else PcmEncoding.FLOAT
        val cachedInfo = deviceInfoCache?.takeIf { session != null && deviceInfoForSession === session }
        return UsbAudioChainSnapshot(
            source = UsbChainSourceInfo(
                mediaId = playerState?.currentItem?.mediaId,
                sourceKey = playerState?.currentItem?.sourceKey,
                formatLabel = audioInfo?.formatLabel,
                sampleRate = audioInfo?.sourceSampleRate,
                bitDepth = audioInfo?.sourceBitDepth,
                channels = audioInfo?.channelCount,
                durationUs = playerState?.durationUs,
            ),
            decoded = if (audioInfo == null) null else UsbChainDecodedInfo(
                decoderName = audioInfo.decoderName,
                sampleRate = audioInfo.outputSampleRate,
                bitDepth = audioInfo.outputBitDepth,
                encoding = audioInfo.outputEncoding,
                channels = audioInfo.channelCount,
            ),
            output = UsbChainOutputInfo(
                trackSpec = trackSpec,
                deviceSpec = deviceSpec,
                platformMixSampleRate = platformRate,
                encoding = outputEncoding,
                resampled = resampled,
            ),
            route = route,
            usbEnabled = enabled,
            usbState = if (session != null) UsbExclusiveState.Active(session.deviceName) else latestExclusiveState,
            usbClaimed = session != null,
            deviceName = session?.deviceName,
            deviceInfo = cachedInfo,
            bitPerfect = lastBitPerfectStatus.forRoute(exclusiveRoute),
            volume = exclusiveVolume.scale(),
            lastExclusiveFailure = lastFailureMessage,
        )
    }

    private fun platformMixRateOr(trackRate: Int?, mixRate: Int?): Int? = mixRate ?: trackRate

    private fun encodingOf(spec: AudioStreamSpec?): PcmEncoding? = spec?.let {
        when {
            it.isFloat -> PcmEncoding.FLOAT
            it.bitWidth == 16 -> PcmEncoding.INT16
            it.bitWidth == 24 -> PcmEncoding.INT24
            it.bitWidth == 32 -> PcmEncoding.INT32
            else -> null
        }
    }

    private fun readPlatformMixRate(): Int? =
        runCatching { audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() }
            .getOrNull()
            ?.takeIf { it > 0 }

    private fun updateChainSnapshot() {
        if (closedFlag) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { if (!closedFlag) updateChainSnapshot() }
            return
        }
        _chainSnapshot.value = buildChainSnapshot()
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private companion object {
        const val VOLUME_PREFS_NAME = "qiny_usb_exclusive_volume"
        const val KEY_DIGITAL_UNITS = "digital_units"
        const val KEY_HARDWARE_UNITS = "hardware_units"
    }
}
