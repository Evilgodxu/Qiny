package io.github.qiny.media

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media.app.NotificationCompat as MediaNotificationCompat
import androidx.core.content.ContextCompat
import io.github.qiny.player.QinyPlayer
import io.github.qiny.player.QinyPlayerState
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 前台服务借用的回调：由 [QinyMediaService] 或宿主自己的 Service 实现。
 * 桥接层只负责决定“何时该进/出前台”，真正调用 `startForeground` / `stopForeground` 由宿主完成。
 */
interface QinyForegroundHost {
    /** 进入前台或刷新前台通知（同一通知 id 重复调用是允许的） */
    fun onEnterForeground(notification: Notification)

    /** 离开前台但保留通知（如暂停时降为普通通知） */
    fun onLeaveForeground()

    /** 取消通知（停止/销毁时） */
    fun onCancelNotification()
}

/**
 * 把 [QinyPlayer] 状态桥接到系统媒体控制与状态栏通知，**纯逻辑、无任何 UI**：
 *
 * - `MediaSession`：锁屏 / 蓝牙耳机 / 车机 / 系统媒体中心的播放控制入口；
 * - `PlaybackState`：按 [QinyPlayerState] 映射状态、位置、倍速与可用动作（播放、暂停、停止、上一首、下一首、拖动）；
 * - `MediaMetadata`：标题、艺术家、专辑、封面与时长（宿主通过 [updateMetadata] 提供；未提供时用队列项字段兜底）；
 * - MediaStyle 通知：播放/暂停、上一首/下一首、可选停止；由 [QinyForegroundHost] 决定是否进入前台。
 *
 * 两种用法：
 * 1. 直接用内置 [QinyMediaService]（推荐，App 只需继承并提供播放器与通知小图标）；
 * 2. 宿主已有自己的 Service：创建本类，传入 `foregroundHost = 自己的 Service 适配器`，并调用 [start]。
 *
 * Android 13+ 的通知运行时权限 `POST_NOTIFICATIONS` 仍需宿主 App 向用户申请（系统要求，库无法代申请）。
 */
class QinyMediaBridge(
    context: Context,
    val player: QinyPlayer,
    private val config: QinyNotificationConfig,
    scope: CoroutineScope? = null,
    private val foregroundHost: QinyForegroundHost? = null,
) : Closeable {

    private val appContext = context.applicationContext
    private val ownsScope: Boolean = scope == null
    private val scope: CoroutineScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val session: MediaSessionCompat = MediaSessionCompat(appContext, MEDIA_SESSION_TAG).apply {
        setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = player.play()

            override fun onPause() = player.pause()

            override fun onStop() = player.stop()

            override fun onSkipToNext() = player.skipNext()

            override fun onSkipToPrevious() = player.skipPrevious()

            override fun onSeekTo(pos: Long) = player.seekTo(pos.coerceAtLeast(0L))

            override fun onPlayFromMediaId(mediaId: String?, extras: android.os.Bundle?) {
                val id = mediaId ?: return
                val index = player.state.value.queue.indexOfFirst { it.mediaId == id }
                if (index >= 0) {
                    player.selectItem(index)
                    player.play()
                }
            }
        })
    }

    /** 系统媒体会话；需要自行扩展（如 MediaBrowser）时可直接取用 */
    val mediaSession: MediaSessionCompat
        get() = session

    /** 通知 id（与前台服务共用） */
    val notificationId: Int
        get() = config.notificationId

    @Volatile
    private var started = false

    @Volatile
    private var closed = false

    @Volatile
    private var foregroundActive = false

    @Volatile
    private var explicitMetadata: QinyMediaMetadata? = null

    /** 显式元数据所属的 mediaId；null 表示对所有条目生效 */
    @Volatile
    private var explicitMediaId: String? = null

    @Volatile
    private var latestNotification: Notification? = null

    private var stateJob: Job? = null
    private var infoJob: Job? = null
    private var artworkJob: Job? = null

    /** 内嵌封面缓存（mediaId → 已裁方形位图；无封面缓存 null） */
    private val artworkLock = Any()
    private val artworkCache = LinkedHashMap<String, Bitmap?>(8, 0.75f, true)

    @Volatile
    private var artworkRequestedKey: String? = null

    @Volatile
    private var artworkReadyKey: String? = null

    @Volatile
    private var artworkBitmap: Bitmap? = null

    private val artworkSizePx: Int by lazy { QinyArtwork.coverSizePx(appContext) }

    /** 无内嵌封面时的兜底图标（宿主应用图标），保证通知始终有图标可显示 */
    private val fallbackArtwork: Bitmap? by lazy { QinyArtwork.appIcon(appContext, artworkSizePx) }

    /** 最近一次构建的通知；未发布过时按当前状态即时构建 */
    @Suppress("DEPRECATION")
    val notification: Notification?
        get() = latestNotification ?: run {
            val state = player.state.value
            buildNotification(state, effectiveMetadata(state), resolveArtwork(state))
        }

    /**
     * 设置当前曲目的元数据（标题/艺术家/专辑/封面/时长）。
     * [mediaId] 缺省时绑定到当前曲目；传 null 表示对以后所有曲目生效（全局元数据）。
     * 切曲后若显式元数据与当前曲目不一致，自动回退到队列项的 title/artist。
     */
    fun updateMetadata(metadata: QinyMediaMetadata?, mediaId: String? = player.state.value.currentItem?.mediaId) {
        if (closed) return
        explicitMetadata = metadata
        explicitMediaId = mediaId
        if (started) publish(player.state.value)
    }

    /** 开始收集播放器状态并发布到 MediaSession 与通知；可重复调用 */
    fun start() {
        if (closed || started) return
        started = true
        ensureChannel()
        session.isActive = true
        stateJob = scope.launch {
            player.state.collect { state -> publish(state) }
        }
        infoJob = scope.launch {
            player.audioInfo.collect { publish(player.state.value) }
        }
    }

    /** 强制按当前状态重新发布一次（供 Service 启动后立即同步前台状态） */
    fun republish() {
        if (started && !closed) publish(player.state.value)
    }

    /** 空闲且没有当前项时的占位通知，仅用于满足 startForegroundService 的 5 秒契约 */
    fun placeholderNotification(): Notification = NotificationCompat.Builder(appContext, config.channelId)
        .setSmallIcon(config.smallIcon)
        .setContentTitle(config.channelName)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .apply { config.contentIntent?.let { setContentIntent(it) } }
        .build()

    override fun close() {
        if (closed) return
        closed = true
        started = false
        stateJob?.cancel()
        infoJob?.cancel()
        artworkJob?.cancel()
        artworkJob = null
        if (foregroundActive) {
            foregroundActive = false
            foregroundHost?.onLeaveForeground()
        }
        cancelNotification()
        session.isActive = false
        session.release()
        if (ownsScope) scope.cancel()
    }

    // ---- 内部实现 ----

    @Suppress("DEPRECATION")
    @Synchronized
    private fun publish(state: QinyPlayerState) {
        if (closed) return
        ensureArtwork(state)
        val metadata = effectiveMetadata(state)
        val artwork = resolveArtwork(state)
        publishSession(metadata, state, artwork)
        val notification = buildNotification(state, metadata, artwork)
        latestNotification = notification
        val shouldForeground = QinyMediaStateMapper.shouldBeForeground(state)
        if (shouldForeground && notification != null) {
            val host = foregroundHost
            if (host != null) {
                foregroundActive = true
                // 进入前台或刷新前台通知（同一 id 重复调用安全）
                host.onEnterForeground(notification)
            } else {
                foregroundActive = true
                postNotification(notification)
            }
        } else {
            if (foregroundActive) {
                foregroundActive = false
                foregroundHost?.onLeaveForeground()
            }
            if (notification != null && QinyMediaStateMapper.hasNotification(state)) {
                postNotification(notification)
            } else {
                cancelNotification()
            }
        }
    }

    private fun effectiveMetadata(state: QinyPlayerState): QinyMediaMetadata? {
        val explicit = explicitMetadata
        val item = state.currentItem
        if (explicit != null && (explicitMediaId == null || explicitMediaId == item?.mediaId)) return explicit
        return QinyMediaStateMapper.fallbackMetadata(item)
    }

    /** 宿主未提供封面时，按当前曲目异步加载内嵌封面（同曲只取一次，缓存最近 8 首） */
    private fun ensureArtwork(state: QinyPlayerState) {
        val item = state.currentItem
        val key = item?.mediaId ?: return
        val explicit = explicitMetadata
        if (explicit?.artwork != null && (explicitMediaId == null || explicitMediaId == key)) return
        if (key == artworkRequestedKey || key == artworkReadyKey) return
        artworkRequestedKey = key
        artworkJob?.cancel()
        artworkJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val cached = synchronized(artworkLock) {
                    if (artworkCache.containsKey(key)) Triple(true, artworkCache[key], null)
                    else Triple(false, null, null)
                }
                if (cached.first) {
                    cached.second
                } else {
                    val bitmap = QinyArtwork.load(appContext, item.sourceKey, artworkSizePx)
                    synchronized(artworkLock) {
                        artworkCache[key] = bitmap
                        while (artworkCache.size > ARTWORK_CACHE_SIZE) {
                            val eldest = artworkCache.keys.firstOrNull() ?: break
                            artworkCache.remove(eldest)
                        }
                    }
                    bitmap
                }
            }
            if (closed || player.state.value.currentItem?.mediaId != key) return@launch
            artworkBitmap = loaded
            artworkReadyKey = key
            publish(player.state.value)
        }
    }

    /** 本次发布使用的封面：宿主显式封面 → 当前曲目内嵌封面 → 宿主应用图标兜底 */
    private fun resolveArtwork(state: QinyPlayerState): Bitmap? {
        val explicit = explicitMetadata
        val key = state.currentItem?.mediaId
        if (explicit?.artwork != null && (explicitMediaId == null || explicitMediaId == key)) return explicit.artwork
        if (key != null && key == artworkReadyKey) artworkBitmap?.let { return it }
        return fallbackArtwork
    }

    private fun publishSession(metadata: QinyMediaMetadata?, state: QinyPlayerState, artwork: Bitmap?) {
        val metadataBuilder = MediaMetadataCompat.Builder()
        metadata?.title?.let { metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_TITLE, it) }
        metadata?.artist?.let { metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, it) }
        metadata?.album?.let { metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM, it) }
        (metadata?.artwork ?: artwork)?.let { metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, it) }
        val durationMs = metadata?.durationMs ?: state.durationUs?.let { it / 1000L }
        if (durationMs != null && durationMs > 0L) {
            metadataBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
        }
        if (metadata != null) session.setMetadata(metadataBuilder.build())

        val playbackState = PlaybackStateCompat.Builder()
            .setActions(transportActions())
            .setState(
                QinyMediaStateMapper.stateOf(state),
                state.positionUs.coerceAtLeast(0L),
                if (state.isPlaying) 1f else 0f,
            )
            .build()
        session.setPlaybackState(playbackState)
    }

    private fun transportActions(): Long =
        PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO

    private fun buildNotification(state: QinyPlayerState, metadata: QinyMediaMetadata?, artwork: Bitmap?): Notification? {
        if (!QinyMediaStateMapper.hasNotification(state)) return null
        val item = state.currentItem
        val title = metadata?.title ?: item?.title ?: item?.mediaId ?: config.channelName
        val text = metadata?.artist ?: item?.artist ?: ""
        val actions = ArrayList<NotificationCompat.Action>(4)
        if (config.showNextPrevious) {
            actions += NotificationCompat.Action(
                R.drawable.qiny_notification_previous,
                ACTION_LABEL_PREVIOUS,
                actionIntent(QinyMediaService.ACTION_PREVIOUS),
            )
        }
        if (QinyMediaStateMapper.showsPauseAction(state)) {
            actions += NotificationCompat.Action(
                R.drawable.qiny_notification_pause,
                ACTION_LABEL_PAUSE,
                actionIntent(QinyMediaService.ACTION_PAUSE),
            )
        } else {
            actions += NotificationCompat.Action(
                R.drawable.qiny_notification_play,
                ACTION_LABEL_PLAY,
                actionIntent(QinyMediaService.ACTION_PLAY),
            )
        }
        if (config.showNextPrevious) {
            actions += NotificationCompat.Action(
                R.drawable.qiny_notification_next,
                ACTION_LABEL_NEXT,
                actionIntent(QinyMediaService.ACTION_NEXT),
            )
        }
        if (config.showStopAction) {
            actions += NotificationCompat.Action(
                R.drawable.qiny_notification_stop,
                ACTION_LABEL_STOP,
                actionIntent(QinyMediaService.ACTION_STOP),
            )
        }

        val compactIndices = actions.indices.take(3).toList().toIntArray()
        val builder = NotificationCompat.Builder(appContext, config.channelId)
            .setSmallIcon(config.smallIcon)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_NONE)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setShowWhen(state.isPlaying)
            .setWhen(if (state.isPlaying) System.currentTimeMillis() - state.positionUs / 1000L else 0L)
            .setUsesChronometer(state.isPlaying)
            .setOngoing(state.isPlaying || state.playWhenReady)
            .setStyle(
                MediaNotificationCompat.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(*compactIndices),
            )
        config.contentIntent?.let { builder.setContentIntent(it) }
        (metadata?.artwork ?: artwork)?.let { builder.setLargeIcon(it) }
        actions.forEach { builder.addAction(it) }
        return builder.build()
    }

    private fun actionIntent(action: String): PendingIntent =
        config.actionIntentFactory?.invoke(action)
            ?: PendingIntent.getService(
                appContext,
                action.hashCode(),
                QinyMediaService.intent(appContext, action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

    private fun ensureChannel() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(config.channelId) != null) return
        val channel = NotificationChannel(
            config.channelId,
            config.channelName,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission")
    private fun postNotification(notification: Notification) {
        // 权限已在上层检查；Android 13+ 未授权时直接跳过（系统本也会忽略）
        if (!canPostNotifications()) return
        NotificationManagerCompat.from(appContext).notify(config.notificationId, notification)
    }

    private fun cancelNotification() {
        NotificationManagerCompat.from(appContext).cancel(config.notificationId)
    }

    private fun canPostNotifications(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private companion object {
        const val MEDIA_SESSION_TAG = "QinyMediaSession"
        const val ARTWORK_CACHE_SIZE = 8
        const val ACTION_LABEL_PLAY = "播放"
        const val ACTION_LABEL_PAUSE = "暂停"
        const val ACTION_LABEL_PREVIOUS = "上一首"
        const val ACTION_LABEL_NEXT = "下一首"
        const val ACTION_LABEL_STOP = "停止"
    }
}