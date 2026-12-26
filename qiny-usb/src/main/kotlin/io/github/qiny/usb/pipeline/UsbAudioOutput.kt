package io.github.qiny.usb.pipeline

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import io.github.qiny.core.engine.ReroutableOutputSink
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.output.AndroidPcmTrackOpener
import io.github.qiny.player.output.AudioStreamSpec
import io.github.qiny.player.output.AudioTrackPcmSink
import io.github.qiny.usb.BitPerfectStatus
import io.github.qiny.usb.UsbExclusiveDac
import io.github.qiny.usb.UsbExclusiveOutput
import io.github.qiny.usb.UsbExclusiveState
import io.github.qiny.usb.setUsbAttachEntryEnabled
import java.io.Closeable

/**
 * Qiny USB 独占等时输出的一站式装配（可选模块 `qiny-usb` 的推荐入口）。
 *
 * 把三件东西接成一条线并交给 [QinyPlayer]：
 * - [UsbExclusiveOutput]：USB 权限、接入/拔出、接口接管与归还；
 * - [OutputSinkRouter]：共享 AudioTrack 与 USB 独占等时写出之间的选路，独占失败自动退回共享；
 * - [UsbExclusivePcmSink]：设备子槽排布、位深量化、软件增益与重采样直送，并给出位完美核验结论。
 *
 * 用法：
 * ```
 * val usb = UsbAudioOutput(context, onStateChanged = { ... })
 * val player = QinyPlayer(context, QinyPlayerConfig(sink = usb.sink, handleAudioFocus = true))
 * usb.bind(player)
 * usb.setEnabled(true)
 * ```
 * 若不用内置 AudioTrack 共享端，可直接使用 `UsbExclusivePcmSink` / `OutputSinkRouter` 自行拼装。
 */
class UsbAudioOutput(
    context: Context,
    private val appVolume: () -> Float? = { 1f },
    private val hardwareVolumeControlled: () -> Boolean = { false },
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
) : Closeable {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var enabled = false

    /** 关闭独占开关时：路由离开独占端并拆流后再放手设备，期间先视为会话不可用 */
    @Volatile
    private var releasePending = false

    /** 绑定后的播放器，仅主线程读写；未绑定则独占接管直接执行 */
    @Volatile
    private var boundPlayer: QinyPlayer? = null

    private val sharedSink = AudioTrackPcmSink(
        opener = AndroidPcmTrackOpener(
            audioAttributes = audioAttributes,
            audioSessionId = 0,
            preferLowLatency = true,
        ),
        onOutputStreamChanged = onOutputStreamChanged,
    )

    private val exclusiveSink = UsbExclusivePcmSink(
        session = { usbOutput.currentSession() },
        appVolume = appVolume,
        hardwareVolumeControlled = hardwareVolumeControlled,
        softwareGainActive = softwareGainActive,
        onOutputStreamChanged = onOutputStreamChanged,
        onBitPerfectStatusChanged = onBitPerfectStatusChanged,
    )

    private val router: OutputSinkRouter = OutputSinkRouter(
        shared = sharedSink,
        exclusive = exclusiveSink,
        exclusiveReady = { !releasePending && enabled && usbOutput.currentSession() != null },
        onRouteChanged = { route -> mainHandler.post { onRouteChanged(route) } },
        onExclusiveFailed = { failure ->
            // 与忆潮一致：独占写出失败先归还设备，余量已由路由改走共享
            mainHandler.post {
                usbOutput.onStreamFailed()
                onExclusiveFailed(failure)
            }
        },
        onExclusiveUnsupported = { failure ->
            // 设备接不下当前曲目：让出设备，让共享输出重新被系统看见
            mainHandler.post {
                usbOutput.yieldForUnsupportedTrack()
                onExclusiveUnsupported(failure)
            }
        },
        onExclusiveStopped = {
            // 路由离开独占端并拆流后立刻归还设备（赶在平台输出建立之前）
            usbOutput.releaseForFocusLoss()
        },
    )

    private val usbOutput: UsbExclusiveOutput = UsbExclusiveOutput(
        context = appContext,
        onStateChanged = { state ->
            // 回调可能来自引擎线程：统一回主线程再刷新路由，避免在 USB 接收锁内重入
            mainHandler.post {
                onStateChanged(state)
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

    /** 交给 [QinyPlayerConfig.sink] 的输出端；已透传 `ReroutableOutputSink` 能力 */
    val sink: ReroutableOutputSink
        get() = router

    /** 当前选路：共享 AudioTrack 或 USB 独占 */
    val currentRoute: OutputRoute
        get() = router.currentRoute

    /** USB 独占写出规格（未走独占时为 null） */
    val outputSpec: AudioStreamSpec?
        get() = exclusiveSink.outputSpec

    /** 绑定播放器以启用播放中接管 / 改道；应在创建后立即调用 */
    fun bind(player: QinyPlayer) {
        boundPlayer = player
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
            this.enabled = true
            usbOutput.setEnabled(true)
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
            }
        }
    }

    /** 失焦让出设备：归还接口但保留开关与授权，重获焦点可收回 */
    fun releaseForFocusLoss() = usbOutput.releaseForFocusLoss()

    /** 重获焦点后收回此前让出的设备 */
    fun reclaimAfterFocusLoss() = usbOutput.reclaimAfterFocusLoss()

    /** 本曲设备接不下（声道/位深不匹配等），让出设备让共享输出可用 */
    fun yieldForUnsupportedTrack() = usbOutput.yieldForUnsupportedTrack()

    /** 独占链路失效时调用：归还设备并回到等待接入 */
    fun onStreamFailed() = usbOutput.onStreamFailed()

    override fun close() {
        boundPlayer = null
        releasePending = false
        enabled = false
        setUsbAttachEntryEnabled(appContext, false)
        usbOutput.close()
        router.close()
    }
}