package io.github.qiny.player.output

import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.engine.PcmOutputSink
import io.github.qiny.core.engine.ReroutableOutputSink
import java.nio.ByteBuffer

/**
 * 音量缩放输出装饰器：在写出端每次写块时把应用音量乘到引擎给出的线性增益上。
 *
 * 相比使引擎输出参数失效再重算，这里只改写出块系数，立即对下一 PCM 块生效，
 * 且不会关闭输出参数闸门造成暂停/缓冲抖动。适合实现软件音量与焦点闪避（duck）。
 */
class VolumePcmSink(
    private val delegate: PcmOutputSink,
    private val volumeProvider: () -> Float,
) : PcmOutputSink {

    override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) =
        delegate.configure(sampleRate, channelCount, encoding)

    override fun write(pcm: ByteBuffer, gain: Float): Int =
        delegate.write(pcm, gain * volumeProvider().coerceIn(0f, 4f))

    override fun play() = delegate.play()

    override fun pause() = delegate.pause()

    override fun flush() = delegate.flush()

    override fun beginFadeOut(durationMs: Int): Int = delegate.beginFadeOut(durationMs)

    override fun armFadeIn(durationMs: Int) = delegate.armFadeIn(durationMs)

    override fun clearFade() = delegate.clearFade()

    override fun positionUs(): Long = delegate.positionUs()

    override fun bufferedFrames(): Long = delegate.bufferedFrames()

    override fun markEndOfStream() = delegate.markEndOfStream()

    override fun hasPendingData(): Boolean = delegate.hasPendingData()

    override fun close() = delegate.close()
}

/**
 * [ReroutableOutputSink] 版本的音量装饰器：把 [refreshRoute] / [takeover] 透传给被装饰的可换路输出端，
 * 让播放中切换共享 / USB 独占等路线时音量与闪避仍由本层统一施加。
 */
class ReroutableVolumePcmSink(
    private val delegate: ReroutableOutputSink,
    private val volumeProvider: () -> Float,
) : ReroutableOutputSink {

    override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) =
        delegate.configure(sampleRate, channelCount, encoding)

    override fun write(pcm: ByteBuffer, gain: Float): Int {
        val factor = if (delegate.isExternalVolumeControlActive()) 1f else volumeProvider().coerceIn(0f, 4f)
        return delegate.write(pcm, gain * factor)
    }

    override fun play() = delegate.play()

    override fun pause() = delegate.pause()

    override fun flush() = delegate.flush()

    override fun beginFadeOut(durationMs: Int): Int = delegate.beginFadeOut(durationMs)

    override fun armFadeIn(durationMs: Int) = delegate.armFadeIn(durationMs)

    override fun clearFade() = delegate.clearFade()

    override fun positionUs(): Long = delegate.positionUs()

    override fun bufferedFrames(): Long = delegate.bufferedFrames()

    override fun markEndOfStream() = delegate.markEndOfStream()

    override fun hasPendingData(): Boolean = delegate.hasPendingData()

    override fun refreshRoute(): Boolean = delegate.refreshRoute()

    override fun takeover(claim: () -> Unit): Boolean = delegate.takeover(claim)

    override fun isExternalRouteActive(): Boolean = delegate.isExternalRouteActive()

    override fun isExternalVolumeControlActive(): Boolean = delegate.isExternalVolumeControlActive()

    override fun close() = delegate.close()
}