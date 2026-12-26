package io.github.qiny.sample

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.qiny.media.QinyMediaMetadata
import io.github.qiny.media.QinyMediaService
import io.github.qiny.media.QinyNotificationConfig
import io.github.qiny.nativecodec.LosslessDecoderFactory
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.QinyPlayerConfig
import io.github.qiny.usb.UsbExclusiveState
import io.github.qiny.usb.pipeline.OutputRoute
import io.github.qiny.usb.pipeline.UsbAudioOutput

/**
 * 演示应用进程级入口：
 * - 播放器归 Application 持有，Activity 重建不中断播放，媒体前台服务也能始终取到同一个实例；
 * - 在此装入 `qiny-media` 的播放器 / 通知配置（宿主只需提供小图标与点击入口）；
 * - 预创建 `qiny-usb` 的 UsbAudioOutput 并作为默认输出端交给播放器（未接 USB 时自动走共享 AudioTrack）；
 * - 解码器插件链可在「平台 + 自研无损」与「仅平台」之间切换（演示默认可选插件机制）。
 */
class QinyDemoApp : Application() {

    private val playerHolder = mutableStateOf<QinyPlayer?>(null)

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

    override fun onCreate() {
        super.onCreate()
        usbOutput = UsbAudioOutput(
            context = this,
            onStateChanged = { usbState = it },
            onRouteChanged = { usbRoute = it },
            onExclusiveFailed = { usbMessage = "USB 独占失败：${it.message ?: it.javaClass.simpleName}" },
            onExclusiveUnsupported = { usbMessage = "当前曲目不被 USB 设备支持：${it.message ?: it.javaClass.simpleName}" },
        )
        playerHolder.value = createPlayer(useNative = true)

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
                )
            },
            metadata = { state ->
                state.currentItem?.let { item ->
                    QinyMediaMetadata(title = item.title ?: item.mediaId, artist = "轻音 Qiny Demo")
                }
            },
        )
    }

    private fun createPlayer(useNative: Boolean): QinyPlayer {
        val created = QinyPlayer(
            this,
            QinyPlayerConfig(
                sink = usbOutput.sink,
                decoderPlugins = if (useNative) listOf(LosslessDecoderFactory) else emptyList(),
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