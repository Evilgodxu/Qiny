package io.github.qiny.media

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.QinyPlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Qiny 内置的媒体前台服务（可选模块 `qiny-media`，纯桥接、不含 UI）。
 *
 * 典型接入只需两步：
 * 1. 在 `Application.onCreate()` 调一次 [install]，告诉服务怎么拿到宿主已有的 [QinyPlayer] 以及通知配置；
 * 2. 需要播放/控制时 `QinyMediaService.start(context, QinyMediaService.ACTION_PLAY)`（或自行
 *    `ContextCompat.startForegroundService(context, QinyMediaService.intent(context, action))`）。
 *
 * 服务自动完成：
 * - MediaSession（锁屏 / 蓝牙耳机 / 车机 / 系统媒体中心的播放控制入口）；
 * - 状态栏 MediaStyle 通知，按钮为上一首、播放/暂停、下一首（可选停止）；
 * - 播放时自动 `startForeground`，暂停/停止时退出前台但保留通知，销毁时清理通知与 MediaSession；
 * - 切曲时自动用 [Provider.metadataFor] 刷新标题、艺术家、封面。
 *
 * 宿主仍需负责（系统要求，库无法代办）：
 * - Android 13+ 在运行时向用户申请 `POST_NOTIFICATIONS` 权限；
 * - Android 14+ 从后台启动前台服务受系统限制，应在用户点击播放等前台时机启动；
 * - 未调用 [install] 时可继承 [QinyMediaService] 重写 `createPlayer()` / `notificationConfig()`，
 *   此时请在 `notificationConfig()` 的 `actionIntentFactory` 里把动作指向子类。
 */
open class QinyMediaService : Service(), QinyForegroundHost {

    /**
     * 服务所需宿主配置。`createPlayer` 每次服务创建时调用一次，返回宿主持有的播放器；
     * 若希望由服务统一负责释放，把 [releasePlayerOnDestroy] 设为 true。
     */
    interface Provider {
        fun createPlayer(): QinyPlayer

        fun notificationConfig(context: Context): QinyNotificationConfig

        /** 宿主额外元数据覆盖（非空字段优先）；默认返回 null，由桥接层自动读内嵌标签并回退队列项字段 */
        fun metadataFor(state: QinyPlayerState): QinyMediaMetadata? = null

        /** 可选外部音量通道（如 USB 独占音量）；null 或发出 null 刻度时走系统本地音量 */
        fun externalVolume(): QinyExternalVolume? = null

        /** 服务销毁时是否调用 `player.release()`；默认 false，播放器仍归宿主管理 */
        val releasePlayerOnDestroy: Boolean
            get() = false
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val binder = LocalBinder()
    private var foregroundActive = false
    private var lastMetadataMediaId: String? = null
    private var metadataInitialized = false
    private var configValue: QinyNotificationConfig? = null

    /** 播放器实例（onCreate 后可用） */
    protected lateinit var player: QinyPlayer
        private set

    /** 媒体会话与通知桥（onCreate 后可用） */
    protected lateinit var bridge: QinyMediaBridge
        private set

    /** 子类可重写以提供不同来源的 [Provider]；默认取 [install] 装入的那个 */
    protected open fun provider(): Provider? = installedProvider

    /** 子类可重写以提供播放器；默认通过 [Provider] 创建 */
    protected open fun createPlayer(): QinyPlayer = provider()?.createPlayer()
        ?: error("QinyMediaService 未配置：请在 Application.onCreate 调用 QinyMediaService.install(...)，或继承并重写 createPlayer()")

    /** 子类可重写以提供通知配置；默认通过 [Provider] 获取 */
    protected open fun notificationConfig(context: Context): QinyNotificationConfig =
        provider()?.notificationConfig(context)
            ?: error("QinyMediaService 未配置通知：请提供 Provider.notificationConfig 或重写 notificationConfig()")

    /** 切曲时取宿主额外元数据覆盖；默认通过 [Provider] 获取（null 表示不覆盖，由桥接层自动补齐） */
    protected open fun metadataFor(state: QinyPlayerState): QinyMediaMetadata? =
        provider()?.metadataFor(state)

    /** 服务销毁时是否释放播放器；默认由 [Provider.releasePlayerOnDestroy] 决定 */
    protected open fun shouldReleasePlayerOnDestroy(): Boolean = provider()?.releasePlayerOnDestroy ?: false

    /** 外部音量接管；默认通过 [Provider] 获取 */
    protected open fun externalVolume(): QinyExternalVolume? = provider()?.externalVolume()

    override fun onCreate() {
        super.onCreate()
        configValue = notificationConfig(this)
        player = createPlayer()
        bridge = QinyMediaBridge(
            context = this,
            player = player,
            config = configValue!!,
            scope = serviceScope,
            foregroundHost = this,
            initialExternalVolume = externalVolume(),
        )
        bridge.start()
        serviceScope.launch {
            player.state.collect { state -> syncMetadata(state) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action != null) {
            when (action) {
                ACTION_PLAY -> player.play()
                ACTION_PAUSE -> player.pause()
                ACTION_TOGGLE -> player.togglePlayPause()
                ACTION_STOP -> {
                    player.stop()
                    stopSelf()
                }
                ACTION_NEXT -> player.skipNext()
                ACTION_PREVIOUS -> player.skipPrevious()
                else -> Unit
            }
            // 通过 startForegroundService 启动时必须在 5 秒内进入前台：
            // 有当前曲目则立刻用现有通知进入前台；没有任何曲目时用占位通知满足契约并立即收尾
            if (!foregroundActive) {
                val notification = bridge.notification
                if (notification != null) {
                    enterForeground(notification)
                } else {
                    enterForeground(bridge.placeholderNotification())
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    foregroundActive = false
                    stopSelf()
                }
            }
        } else if (!foregroundActive && QinyMediaStateMapper.shouldBeForeground(player.state.value)) {
            bridge.republish()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        if (::bridge.isInitialized) bridge.close()
        if (::player.isInitialized && shouldReleasePlayerOnDestroy()) player.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    // ---- QinyForegroundHost ----

    override fun onEnterForeground(notification: Notification) {
        enterForeground(notification)
    }

    override fun onLeaveForeground() {
        if (!foregroundActive) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        foregroundActive = false
    }

    override fun onCancelNotification() {
        configValue?.let { NotificationManagerCompat.from(this).cancel(it.notificationId) }
    }

    // ---- 内部 ----

    private fun enterForeground(notification: Notification) {
        val config = configValue ?: return
        ServiceCompat.startForeground(
            this,
            config.notificationId,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            },
        )
        foregroundActive = true
    }

    private fun syncMetadata(state: QinyPlayerState) {
        val mediaId = state.currentItem?.mediaId
        if (metadataInitialized && mediaId == lastMetadataMediaId) return
        metadataInitialized = true
        lastMetadataMediaId = mediaId
        bridge.updateMetadata(metadataFor(state), mediaId = mediaId)
    }

    /** 本地绑定：`onServiceConnected` 后经 [LocalBinder] 取回服务、播放器与媒体桥 */
    inner class LocalBinder : Binder() {
        val service: QinyMediaService
            get() = this@QinyMediaService

        val player: QinyPlayer
            get() = this@QinyMediaService.player

        val mediaBridge: QinyMediaBridge
            get() = this@QinyMediaService.bridge
    }

    companion object {
        const val ACTION_PLAY = "io.github.qiny.media.action.PLAY"
        const val ACTION_PAUSE = "io.github.qiny.media.action.PAUSE"
        const val ACTION_TOGGLE = "io.github.qiny.media.action.TOGGLE"
        const val ACTION_STOP = "io.github.qiny.media.action.STOP"
        const val ACTION_NEXT = "io.github.qiny.media.action.NEXT"
        const val ACTION_PREVIOUS = "io.github.qiny.media.action.PREVIOUS"

        @Volatile
        private var installedProvider: Provider? = null

        /** 装入宿主配置（一般在 `Application.onCreate()` 调用一次） */
        fun install(provider: Provider) {
            installedProvider = provider
        }

        /** 函数式便捷重载 */
        fun install(
            player: () -> QinyPlayer,
            notificationConfig: (Context) -> QinyNotificationConfig,
            metadata: ((QinyPlayerState) -> QinyMediaMetadata?)? = null,
            releasePlayerOnDestroy: Boolean = false,
            externalVolume: QinyExternalVolume? = null,
        ) {
            installedProvider = object : Provider {
                override fun createPlayer(): QinyPlayer = player()

                override fun notificationConfig(context: Context): QinyNotificationConfig =
                    notificationConfig.invoke(context)

                override fun metadataFor(state: QinyPlayerState): QinyMediaMetadata? =
                    metadata?.invoke(state)

                override fun externalVolume(): QinyExternalVolume? = externalVolume

                override val releasePlayerOnDestroy: Boolean
                    get() = releasePlayerOnDestroy
            }
        }

        /** 指向内置服务的显式 Intent */
        fun intent(context: Context, action: String): Intent =
            Intent(context, QinyMediaService::class.java).setAction(action)

        /**
         * 以 `startForegroundService` 启动服务并执行动作（默认直接播放）。
         * 调用前应已装载队列（播放器由宿主持有）；Android 14+ 需在前台时机调用。
         */
        fun start(context: Context, action: String = ACTION_PLAY) {
            ContextCompat.startForegroundService(context, intent(context, action))
        }
    }
}