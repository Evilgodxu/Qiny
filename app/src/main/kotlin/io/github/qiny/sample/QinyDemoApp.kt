package io.github.qiny.sample

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.qiny.media.QinyExternalVolume
import io.github.qiny.media.QinyMediaService
import io.github.qiny.media.QinyNotificationConfig
import io.github.qiny.media.QinyVolumeScale
import io.github.qiny.nativecodec.LosslessDecoderFactory
import io.github.qiny.nativecodec.resample.NativePcmResamplerFactory
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.QinyPlayerConfig
import io.github.qiny.usb.UsbExclusiveState
import io.github.qiny.usb.pipeline.OutputRoute
import io.github.qiny.usb.pipeline.UsbAudioOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * 演示应用进程级入口：
 * - 播放器归 Application 持有，Activity 重建不中断播放，媒体前台服务也能始终取到同一个实例；
 * - 在此装入 `qiny-media` 的播放器 / 通知配置（宿主只需提供小图标与点击入口）；标题、艺术家、专辑、
 *   封面全部由库内自动读取内嵌标签补齐，不在这里手写假元数据；同时把 USB 独占音量接成媒体会话远端音量，
 *   让音量键与系统音量面板在独占接管期间直接调独占音量；
 * - 预创建 `qiny-usb` 的 UsbAudioOutput 并作为默认输出端交给播放器（未接 USB 时自动走共享 AudioTrack），
 *   独占音量的硬件优先 / 数字自回退与记忆由库内部完成。
 */
class QinyDemoApp : Application() {

    private val playerHolder = mutableStateOf<QinyPlayer?>(null)
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val player: QinyPlayer
        get() = requireNotNull(playerHolder.value) { "播放器尚未初始化" }

    /** 当前是否在平台解码器之前挂载了自研无损插件（qiny-native 的 LosslessDecoderFactory） */
    var nativeDecoderEnabled by mutableStateOf(true)
        private set

    lateinit var usbOutput: UsbAudioOutput
        private set
    var usbEnabled by mutableStateOf(false)
        private set
    var usbState by mutableStateOf<UsbExclusiveState>(UsbExclusiveState.Disabled)
        private set
    var usbRoute by mutableStateOf(OutputRoute.SHARED)
        private set
    var usbMessage by mutableStateOf<String?>(null)

    private val usbClaimedFlow = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        usbOutput = UsbAudioOutput(
            context = this,
            onStateChanged = { state ->
                usbState = state
                usbClaimedFlow.value = state is UsbExclusiveState.Active
            },
            onRouteChanged = { usbRoute = it },
            onExclusiveFailed = { usbMessage = "USB 独占失败（已回退共享）：${it.message ?: it.javaClass.simpleName}" },
            onExclusiveUnsupported = { usbMessage = "当前曲目不被 USB 设备支持（已让出并回退）：${it.message ?: it.javaClass.simpleName}" },
        )
        playerHolder.value = createPlayer(useNative = true)

        val externalVolume = object : QinyExternalVolume {
            override val scale = combine(usbClaimedFlow, usbOutput.volumeScaleState) { claimed, volume ->
                if (claimed) QinyVolumeScale(volume.minStep, volume.maxStep, volume.currentStep) else null
            }.stateIn(appScope, SharingStarted.Eagerly, null)

            override fun setStep(step: Int) {
                usbOutput.setVolumeStep(step)
            }

            override fun adjustVolume(direction: Int) {
                usbOutput.adjustVolume(direction)
            }
        }

        QinyMediaService.install(
            player = { player },
            notificationConfig = { context ->
                QinyNotificationConfig(
                    smallIcon = R.drawable.ic_notification_transparent,
                    contentIntent = PendingIntent.getActivity(
                        context,
                        0,
                        Intent(context, MainActivity::class.java).addFlags(
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                        ),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                    showStopAction = true,
                    autoLoadMetadata = true,
                )
            },
            // 不传硬编码 metadata：库内自动用 qiny-tag 读真实标题/艺术家/专辑/封面并合并队列兜底项
            metadata = null,
            externalVolume = externalVolume,
        )
    }

    private fun createPlayer(useNative: Boolean): QinyPlayer {
        val created = QinyPlayer(
            this,
            QinyPlayerConfig(
                sink = usbOutput.sink,
                decoderPlugins = if (useNative) listOf(LosslessDecoderFactory) else emptyList(),
                // 接入自研无损核时一并启用共享输出按主输出采样率对齐；仅平台解码链时不引原生重采样
                sharedResamplerFactory = if (useNative) NativePcmResamplerFactory else null,
            ),
        )
        usbOutput.bind(created)
        return created
    }

    /**
     * 切换解码器链需要重建播放器：记录队列与位置，释放旧实例后按新插件链接入，
     * 若此前在播放则等旧媒体服务销毁完成后重新拉起前台服务并恢复播放。
     */
    fun switchNativeDecoder(useNative: Boolean): QinyPlayer? {
        if (nativeDecoderEnabled == useNative) return null
        val old = playerHolder.value ?: return null
        val oldState = old.state.value
        val positionUs = old.currentPositionUs()
        val wasActive = oldState.playWhenReady || oldState.isPlaying
        if (wasActive) stopService(Intent(this, QinyMediaService::class.java))
        old.release()
        val next = createPlayer(useNative)
        playerHolder.value = next
        nativeDecoderEnabled = useNative
        if (oldState.queue.isNotEmpty()) {
            next.setQueue(
                items = oldState.queue,
                startIndex = oldState.currentIndex,
                startPositionUs = positionUs,
                playWhenReady = wasActive,
            )
        }
        if (wasActive) {
            Handler(Looper.getMainLooper()).postDelayed({
                if (playerHolder.value === next) QinyMediaService.start(this, QinyMediaService.ACTION_PLAY)
            }, 300L)
        }
        return next
    }

    fun toggleUsbExclusive() {
        val next = !usbEnabled
        usbEnabled = next
        usbOutput.setEnabled(next)
    }
}
