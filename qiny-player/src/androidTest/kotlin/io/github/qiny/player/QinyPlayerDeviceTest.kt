package io.github.qiny.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.qiny.core.engine.CoreEngineState
import io.github.qiny.core.engine.TimelineRepeatMode
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * QinyPlayer 在真实 Android AudioTrack 上的端到端验收。
 * 使用确定性合成音频资产，不依赖外部推送文件，不驱动 UI 截图。
 */
@RunWith(AndroidJUnit4::class)
class QinyPlayerDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun prepareFile(name: String): File {
        val dir = File(instrumentation.targetContext.cacheDir, "qiny_device_assets").apply { mkdirs() }
        val out = File(dir, name)
        instrumentation.context.assets.open("audio/$name").use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        }
        return out
    }

    private fun item(name: String): QinyMediaItem {
        val file = prepareFile(name)
        return QinyMediaItem(mediaId = name, sourceKey = file.absolutePath, title = name)
    }

    @Test
    fun `FLAC_到_ALAC_到_MP3_队列播放控制与焦点全链路`() = runBlocking {
        val player = QinyPlayer(
            instrumentation.targetContext,
            QinyPlayerConfig(
                handleAudioFocus = true,
                fadeEnabled = false,
                handleWakeLock = true,
                decoderPlugins = listOf(io.github.qiny.nativecodec.LosslessDecoderFactory),
            ),
        )
        val queue = listOf(item("chime_16.flac"), item("chime_alac16.m4a"), item("chime_mp3.mp3"))
        try {
            player.setRepeatMode(TimelineRepeatMode.OFF)
            player.setQueue(queue, startIndex = 0, playWhenReady = true)
            withTimeout(20_000) {
                player.state.first { it.isPlaying && it.playbackState == CoreEngineState.READY }
            }
            assertEquals("qiny.flac.decoder", player.audioInfo.value?.decoderName)

            val p0 = player.currentPositionUs()
            delay(1_100)
            val p1 = player.currentPositionUs()
            assertTrue("FLAC 播放位置应随时间推进：$p0 -> $p1", p1 > p0 + 400_000L)
            assertTrue("播放中 WakeLock 状态应与 playWhenReady 一致", player.state.value.playWhenReady)

            // 暂停后位置应稳定
            player.pause()
            withTimeout(10_000) { player.state.first { !it.playWhenReady } }
            delay(250)
            val pausedPos = player.currentPositionUs()
            delay(400)
            val pausedPos2 = player.currentPositionUs()
            assertTrue("暂停后进度应保持稳定：$pausedPos -> $pausedPos2", abs(pausedPos2 - pausedPos) < 200_000L)

            // 暂停态定位再恢复
            player.seekTo(1_200_000L)
            delay(500)
            player.play()
            withTimeout(10_000) { player.state.first { it.isPlaying } }
            delay(600)
            val resumedPos = player.currentPositionUs()
            assertTrue("定位后恢复播放进度应大于 1.2s：$resumedPos", resumedPos > 1_250_000L)

            // 切到 ALAC
            player.skipNext()
            withTimeout(20_000) {
                player.audioInfo.first { info -> info?.decoderName == "qiny.alac.decoder" }
            }
            withTimeout(20_000) {
                player.state.first { it.currentIndex == 1 && it.isPlaying }
            }
            assertEquals("qiny.alac.decoder", player.audioInfo.value?.decoderName)

            // 队列增删与随机开关
            player.addToQueue(item("chime_16.wav"), index = 3)
            withTimeout(10_000) { player.state.first { it.queue.size == 4 } }
            player.removeFromQueue(3)
            withTimeout(10_000) { player.state.first { it.queue.size == 3 } }
            val playingId = player.state.value.currentItem?.mediaId
            player.setShuffleEnabled(true)
            withTimeout(5_000) { player.state.first { it.shuffleEnabled } }
            assertEquals("随机开关切换不得打断当前曲目", playingId, player.state.value.currentItem?.mediaId)
            player.setShuffleEnabled(false)
            withTimeout(5_000) { player.state.first { !it.shuffleEnabled } }

            // MP3 走平台 MediaCodec：等 MP3 轨道的音频信息真正发布后再断言
            player.selectItem(2)
            val mp3Info = withTimeout(20_000) {
                player.audioInfo.first { info -> info?.formatLabel == "Mp3StreamFormat" }
            }
            assertTrue("MP3 应由平台 MediaCodec 解码：${mp3Info?.decoderName}", mp3Info != null && !mp3Info.decoderName.startsWith("qiny."))
            withTimeout(20_000) { player.state.first { it.currentIndex == 2 && it.isPlaying } }
            val mp3Pos0 = player.currentPositionUs()
            delay(700)
            assertTrue("MP3 播放位置应推进", player.currentPositionUs() > mp3Pos0)

            player.release()
            assertEquals(0L, player.currentPositionUs())
        } finally {
            player.release()
        }
        Unit
    }

    @Test
    fun `单曲自然播完经输出排空后进入_ENDED`() = runBlocking {
        val player = QinyPlayer(
            instrumentation.targetContext,
            QinyPlayerConfig(handleAudioFocus = false, fadeEnabled = false, handleWakeLock = false),
        )
        try {
            val single = item("chime_16.wav")
            player.setQueue(listOf(single), startIndex = 0, startPositionUs = 2_500_000L, playWhenReady = true)
            val ended = withTimeout(15_000) {
                player.state.first { it.playbackState == CoreEngineState.ENDED }
            }
            assertFalse(ended.playWhenReady)
            assertEquals(TimelineRepeatMode.OFF, ended.repeatMode)
        } finally {
            player.release()
        }
        Unit
    }
}
