package io.github.qiny.core.engine

import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.DemuxRead
import io.github.qiny.core.container.PacketBuffer
import io.github.qiny.core.pcm.PcmTrimmer
import io.github.qiny.core.util.ignoreFailure
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope

/** 一次拉取的进展 */
enum class PumpResult {
    /** 写出了一块或部分 PCM，可继续拉取 */
    PROGRESS,

    /** 输出端此刻写不进，保留余量待重试 */
    WOULD_BLOCK,

    /** 队列已播完，没有下一项 */
    ENDED,

    /** 曲末暂停：当前条目播完但不推进，等待外部指令 */
    HELD_AT_ITEM_END,
}

/**
 * 核心输出拉取循环（纯 Kotlin）：解复用器 → 解码器 → 裁首尾 → 带增益写出。
 *
 * - 每次出块前都过 [PlaybackCore.outputGate]：闸门关闭时只等 [PlaybackCore.awaitOutput] 落定，
 *   绝不沿用上一项参数或满幅 1f 先出块；
 * - 条目播完时经 [PlaybackCore.advanceNaturally] 推进并重开下一条目；
 * - 定位经 [seekTo]：冲刷写出端、定位解复用器、重建解码器并重置裁剪，落点前多余的包读后丢弃；
 * - 每帧走 [InProcessDecoder.decodeSkippingCorrupt]，FLAC 坏帧由解码核重同步或补静音续播。
 */
class PlaybackPump(
    private val core: PlaybackCore,
    private val opener: TrackOpener,
    private val sink: PcmOutputSink,
    private val scope: CoroutineScope,
    /** 条目打开/关闭时回报当前解码与流规格，关闭回报 null */
    private val onTrackOpened: (OpenedTrackSnapshot?) -> Unit = {},
    /** 新曲起播前的淡入时长（毫秒），0 表示关闭 */
    private val fadeInDurationMs: () -> Int = { 0 },
) : AutoCloseable {

    private var lane: Lane? = null
    private var renderedEntryKey: String? = null

    /** 写出端当前生效的解码输出规格，解码器重建后据此决定是否重配 */
    private var sinkSpec: SinkSpec? = null

    /** 曲末暂停开关：打开时当前条目播完只关闭条目并返回 [PumpResult.HELD_AT_ITEM_END]，不推进时间线 */
    var holdAtItemEnd: Boolean = false

    suspend fun pump(): PumpResult {
        while (true) {
            val entry = core.current ?: return PumpResult.ENDED
            val parameters = awaitParameters() ?: return PumpResult.ENDED

            if (renderedEntryKey != entry.entryKey) {
                finishTrack()
                openEntry(entry)
            }
            val currentLane = lane ?: return PumpResult.ENDED
            val pending = currentLane.pendingPcm
            if (pending != null && pending.hasRemaining()) {
                val accepted = sink.write(pending, parameters.linearGain)
                if (accepted <= 0) return PumpResult.WOULD_BLOCK
                if (!pending.hasRemaining()) currentLane.pendingPcm = null
                return PumpResult.PROGRESS
            }
            currentLane.pendingPcm = null

            when (fillLaneOnce(currentLane)) {
                LaneStep.DATA, LaneStep.SKIP -> Unit
                LaneStep.EOF -> {
                    finishTrack()
                    if (holdAtItemEnd) return PumpResult.HELD_AT_ITEM_END
                    if (core.advanceNaturally(scope) != null) continue
                    return PumpResult.ENDED
                }
            }
        }
    }

    /**
     * 定位到 [positionUs]（微秒）。冲刷写出端、解复用器定位、重建解码器并重置裁剪；
     * 落点前多余的包在后续拉取时丢弃。没有当前条目或参数无法落定时返回 false。
     */
    suspend fun seekTo(positionUs: Long): Boolean {
        val entry = core.current ?: return false
        awaitParameters() ?: return false
        if (renderedEntryKey != entry.entryKey) openEntry(entry)
        val currentLane = lane ?: return false
        val target = positionUs.coerceAtLeast(0L)
        sink.flush()
        seekLane(currentLane, target)
        val after = sinkSpecOf(currentLane)
        if (after != sinkSpec) {
            sink.configure(after.sampleRate, after.channelCount, after.encoding)
        }
        sinkSpec = after
        return true
    }

    override fun close() {
        finishTrack()
    }

    private fun finishTrack() {
        val hadTrack = renderedEntryKey != null
        lane?.let { current -> ignoreFailure { current.track.close() } }
        if (hadTrack) onTrackOpened(null)
        lane = null
        renderedEntryKey = null
        sinkSpec = null
    }

    private suspend fun awaitParameters(): OutputParameters? = when (val gate = core.outputGate()) {
        is OutputGate.Ready -> gate.parameters
        OutputGate.NotPrepared -> core.awaitOutput(scope)
    }

    private suspend fun openEntry(entry: TimelineEntry) {
        finishTrack()
        val track = opener.open(entry)
        try {
            val decoder = track.decoder
            val encoding = track.outputEncoding
            sink.configure(decoder.outputSampleRate, decoder.channelCount, encoding)
            val fadeMs = fadeInDurationMs()
            if (fadeMs > 0) sink.armFadeIn(fadeMs)
            val newLane = Lane(
                track = track,
                entryKey = entry.entryKey,
                pcmEncoding = encoding,
                packetBuffer = PacketBuffer(ByteBuffer.allocate(track.packetCapacity)),
                trimmer = trimmerFor(track, encoding),
            )
            lane = newLane
            sinkSpec = sinkSpecOf(newLane)
            renderedEntryKey = entry.entryKey
            onTrackOpened(snapshotOf(newLane))
        } catch (failure: Throwable) {
            ignoreFailure { track.close() }
            throw failure
        }
    }

    private fun seekLane(targetLane: Lane, targetUs: Long) {
        targetLane.track.demuxer.seek(targetUs.coerceAtLeast(0L))
        targetLane.track.reopenDecoder()
        targetLane.trimmer = trimmerFor(targetLane.track, targetLane.pcmEncoding)
        targetLane.pendingPcm = null
        targetLane.skipUntilUs = targetUs.coerceAtLeast(0L)
    }

    private fun trimmerFor(track: OpenedTrack, pcmEncoding: PcmEncoding): PcmTrimmer {
        val info = track.demuxer.info
        return PcmTrimmer(
            pcmEncoding.bytesPerSample * track.decoder.channelCount,
            info.encoderDelaySamples,
            info.encoderPaddingSamples,
        )
    }

    private fun sinkSpecOf(targetLane: Lane): SinkSpec = SinkSpec(
        sampleRate = targetLane.track.decoder.outputSampleRate,
        channelCount = targetLane.track.decoder.channelCount,
        encoding = targetLane.pcmEncoding,
    )

    private fun snapshotOf(targetLane: Lane): OpenedTrackSnapshot = OpenedTrackSnapshot(
        entryKey = targetLane.entryKey,
        info = targetLane.track.demuxer.info,
        outputSampleRate = targetLane.track.decoder.outputSampleRate,
        channelCount = targetLane.track.decoder.channelCount,
        outputEncoding = targetLane.pcmEncoding,
        decoderName = targetLane.track.decoder.decoderName,
    )

    private fun fillLaneOnce(targetLane: Lane): LaneStep {
        return when (targetLane.track.demuxer.read(targetLane.packetBuffer)) {
            DemuxRead.EndOfStream -> {
                val tail = targetLane.trimmer.onEndOfStream()
                if (tail != null && tail.hasRemaining()) {
                    targetLane.pendingPcm = tail
                    LaneStep.DATA
                } else {
                    LaneStep.EOF
                }
            }

            DemuxRead.Packet -> {
                val packet = targetLane.packetBuffer
                val packetTimeUs = packet.timeUs
                val skipUntil = targetLane.skipUntilUs
                if (skipUntil != null) {
                    if (packetTimeUs + packet.durationUs <= skipUntil) return LaneStep.SKIP
                    targetLane.skipUntilUs = null
                }
                val track = targetLane.track
                val encoding = targetLane.pcmEncoding
                val payload = packet.payload
                val length = payload.remaining()
                if (length <= 0) return LaneStep.SKIP
                if (targetLane.packetBytes.size < length) targetLane.packetBytes = ByteArray(length)
                payload.get(targetLane.packetBytes, 0, length)
                val decoder = track.decoder
                // 单帧损坏交给解码器就地容错（重同步下一个帧头或按上一帧块长补静音），
                // 不因一个坏帧中断整条播放；确实解不出的格式仍按解码失败抛出
                decoder.decodeSkippingCorrupt(targetLane.packetBytes, length)
                val byteCount = decoder.frameByteCount(encoding)
                if (byteCount <= 0) return LaneStep.SKIP
                val target = targetLane.pcmScratch.let { current ->
                    if (current.capacity() >= byteCount) {
                        current.clear()
                        current
                    } else {
                        ByteBuffer.allocateDirect(byteCount).also { targetLane.pcmScratch = it }
                    }
                }
                val written = decoder.writePcm(target, encoding)
                if (written <= 0) return LaneStep.SKIP
                target.position(0)
                target.limit(written)
                val trimmed = targetLane.trimmer.trim(target)
                if (!trimmed.hasRemaining()) return LaneStep.SKIP

                targetLane.pendingPcm = trimmed
                LaneStep.DATA
            }
        }
    }

    private class Lane(
        val track: OpenedTrack,
        val entryKey: String,
        val pcmEncoding: PcmEncoding,
        val packetBuffer: PacketBuffer,
        var trimmer: PcmTrimmer,
        var packetBytes: ByteArray = ByteArray(0),
        var pcmScratch: ByteBuffer = ByteBuffer.allocateDirect(0),
        var pendingPcm: ByteBuffer? = null,
        var skipUntilUs: Long? = null,
    )

    private enum class LaneStep { DATA, SKIP, EOF }

    private data class SinkSpec(
        val sampleRate: Int,
        val channelCount: Int,
        val encoding: PcmEncoding,
    )
}
