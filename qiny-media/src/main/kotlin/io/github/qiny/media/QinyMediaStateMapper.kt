package io.github.qiny.media

import io.github.qiny.core.engine.CoreEngineState
import io.github.qiny.player.QinyMediaItem
import io.github.qiny.player.QinyPlayerState

/**
 * 播放器状态到系统媒体语义的纯映射（无 Android 依赖，可 JVM 单测）。
 *
 * 状态常量数值与 `android.media.session.PlaybackState.STATE_*` 一致。
 */
internal object QinyMediaStateMapper {

    const val PLATFORM_STATE_NONE = 0
    const val PLATFORM_STATE_STOPPED = 1
    const val PLATFORM_STATE_PAUSED = 2
    const val PLATFORM_STATE_PLAYING = 3
    const val PLATFORM_STATE_BUFFERING = 6

    fun stateOf(state: QinyPlayerState): Int = when (state.playbackState) {
        CoreEngineState.IDLE -> PLATFORM_STATE_NONE
        CoreEngineState.BUFFERING -> PLATFORM_STATE_BUFFERING
        CoreEngineState.READY -> if (state.isPlaying) PLATFORM_STATE_PLAYING else PLATFORM_STATE_PAUSED
        CoreEngineState.ENDED -> PLATFORM_STATE_STOPPED
    }

    /** 是否应处于前台服务状态：有起播意图且不是空闲 */
    fun shouldBeForeground(state: QinyPlayerState): Boolean =
        state.playWhenReady && state.playbackState != CoreEngineState.IDLE

    /** 通知上显示暂停键（否则显示播放键）：正在播放或缓冲中 */
    fun showsPauseAction(state: QinyPlayerState): Boolean =
        state.isPlaying || (state.playWhenReady && state.playbackState == CoreEngineState.BUFFERING)

    /** 通知是否展示（空闲且没有当前项时不展示） */
    fun hasNotification(state: QinyPlayerState): Boolean =
        state.currentItem != null || state.playbackState != CoreEngineState.IDLE

    /** 由队列项给出兜底元数据（宿主未显式提供时） */
    fun fallbackMetadata(item: QinyMediaItem?): QinyMediaMetadata? =
        item?.let { QinyMediaMetadata(title = it.title ?: it.mediaId, artist = it.artist) }
}