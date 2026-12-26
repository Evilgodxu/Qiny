package io.github.qiny.media

import android.app.PendingIntent
import android.graphics.Bitmap

/**
 * 系统状态栏媒体通知的配置（由宿主提供小图标与点击入口）。
 *
 * @param smallIcon 状态栏小图标资源 id（宿主必须提供）
 * @param contentIntent 点击通知/锁屏后回到哪里（通常是宿主播放页的 PendingIntent）
 * @param channelId / channelName Android 8.0+ 通知渠道；已存在时不会覆盖用户设置
 * @param notificationId 通知 id；内置前台服务使用同一 id
 * @param showStopAction 是否在通知里显示“停止”按钮
 * @param showNextPrevious 是否显示上一首/下一首按钮（队列只有一首时也可显示，由宿主决定）
 * @param actionIntentFactory 自定义 Service 场景下把动作映射为 PendingIntent；为 null 时指向内置 [QinyMediaService]
 * @param autoLoadMetadata 为 true 时由库内异步读取内嵌标签（`qiny-tag`，支持本地路径与 `content://`）与内嵌封面，
 *   自动补齐宿主未给出的标题/艺术家/专辑/封面；宿主显式传入的非空字段仍优先
 * @param fallbackArtworkToAppIcon 曲目没有内嵌封面时，是否用应用图标充当通知封面（默认 false：不伪造专辑封面）
 */
class QinyNotificationConfig(
    val smallIcon: Int,
    val contentIntent: PendingIntent? = null,
    val channelId: String = "qiny_playback",
    val channelName: String = "播放控制",
    val notificationId: Int = DEFAULT_NOTIFICATION_ID,
    val showStopAction: Boolean = false,
    val showNextPrevious: Boolean = true,
    val actionIntentFactory: ((action: String) -> PendingIntent)? = null,
    val autoLoadMetadata: Boolean = true,
    val fallbackArtworkToAppIcon: Boolean = false,
) {
    companion object {
        /** 默认通知 id：'QINY' */
        const val DEFAULT_NOTIFICATION_ID: Int = 0x51494E59
    }
}

/** 当前曲目的媒体元数据（供锁屏、状态栏、蓝牙/车机显示）；未填字段可由内嵌标签自动补齐 */
class QinyMediaMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val artwork: Bitmap? = null,
    val durationMs: Long? = null,
)

/** 外部音量通道的档位刻度（下限通常为 0；系统音量面板与音量键按该区间显示与步进） */
data class QinyVolumeScale(
    val minStep: Int,
    val maxStep: Int,
    val currentStep: Int,
)

/**
 * 可选的外部音量接管（例如 USB 独占音量）。
 * [scale] 发出非 null 值时，媒体会话切换为远端音量通道（音量键、蓝牙按键与系统音量面板均回调本接口）；
 * 发出 null 时交还系统本地媒体音量。无需反向依赖 `qiny-usb`。
 */
interface QinyExternalVolume {
    val scale: kotlinx.coroutines.flow.StateFlow<QinyVolumeScale?>

    fun setStep(step: Int)

    fun adjustVolume(direction: Int)
}