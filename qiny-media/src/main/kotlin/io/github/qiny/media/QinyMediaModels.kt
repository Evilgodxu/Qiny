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
) {
    companion object {
        /** 默认通知 id：'QINY' */
        const val DEFAULT_NOTIFICATION_ID: Int = 0x51494E59
    }
}

/** 当前曲目的媒体元数据（供锁屏、状态栏、蓝牙/车机显示）；不做任何业务查询 */
class QinyMediaMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val artwork: Bitmap? = null,
    val durationMs: Long? = null,
)