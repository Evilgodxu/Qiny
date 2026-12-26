package io.github.qiny.media

import io.github.qiny.core.engine.CoreEngineState
import io.github.qiny.player.QinyMediaItem
import io.github.qiny.player.QinyPlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QinyMediaStateMapperTest {

    private fun state(
        engine: CoreEngineState = CoreEngineState.IDLE,
        playWhenReady: Boolean = false,
        isPlaying: Boolean = false,
        item: QinyMediaItem? = null,
    ) = QinyPlayerState(
        playbackState = engine,
        playWhenReady = playWhenReady,
        isPlaying = isPlaying,
        currentItem = item,
    )

    @Test
    fun `引擎状态映射到系统播放状态`() {
        assertEquals(0, QinyMediaStateMapper.stateOf(state(CoreEngineState.IDLE)))
        assertEquals(6, QinyMediaStateMapper.stateOf(state(CoreEngineState.BUFFERING, playWhenReady = true)))
        assertEquals(3, QinyMediaStateMapper.stateOf(state(CoreEngineState.READY, playWhenReady = true, isPlaying = true)))
        assertEquals(2, QinyMediaStateMapper.stateOf(state(CoreEngineState.READY, playWhenReady = false)))
        assertEquals(1, QinyMediaStateMapper.stateOf(state(CoreEngineState.ENDED)))
    }

    @Test
    fun `起播意图且非空闲才进入前台`() {
        assertFalse(QinyMediaStateMapper.shouldBeForeground(state()))
        assertFalse(QinyMediaStateMapper.shouldBeForeground(state(CoreEngineState.READY, playWhenReady = false)))
        assertTrue(QinyMediaStateMapper.shouldBeForeground(state(CoreEngineState.BUFFERING, playWhenReady = true)))
        assertTrue(QinyMediaStateMapper.shouldBeForeground(state(CoreEngineState.READY, playWhenReady = true)))
        assertFalse(QinyMediaStateMapper.shouldBeForeground(state(CoreEngineState.IDLE, playWhenReady = true)))
    }

    @Test
    fun `播放或缓冲中通知显示暂停键其余显示播放键`() {
        assertFalse(QinyMediaStateMapper.showsPauseAction(state(CoreEngineState.READY, playWhenReady = true)))
        assertTrue(QinyMediaStateMapper.showsPauseAction(state(CoreEngineState.BUFFERING, playWhenReady = true)))
        assertTrue(QinyMediaStateMapper.showsPauseAction(state(CoreEngineState.READY, playWhenReady = true, isPlaying = true)))
        assertFalse(QinyMediaStateMapper.showsPauseAction(state(CoreEngineState.READY, playWhenReady = false)))
    }

    @Test
    fun `空闲且无当前项不展示通知`() {
        assertFalse(QinyMediaStateMapper.hasNotification(state()))
        val item = QinyMediaItem("id", "/tmp/a.flac", title = "曲名", artist = "歌手")
        assertTrue(QinyMediaStateMapper.hasNotification(state(item = item)))
        assertTrue(QinyMediaStateMapper.hasNotification(state(CoreEngineState.ENDED)))
    }

    @Test
    fun `宿主未提供元数据时回退到队列项的标题与艺术家`() {
        val item = QinyMediaItem("media-1", "/tmp/a.flac", title = "夜航", artist = "轻音")
        val metadata = QinyMediaStateMapper.fallbackMetadata(item)
        assertEquals("夜航", metadata?.title)
        assertEquals("轻音", metadata?.artist)
        assertNull(QinyMediaStateMapper.fallbackMetadata(null))
        // 没有标题时退回 mediaId，保证通知和锁屏总有可显示的标题
        assertEquals("media-2", QinyMediaStateMapper.fallbackMetadata(QinyMediaItem("media-2", "/tmp/b.flac"))?.title)
    }
}