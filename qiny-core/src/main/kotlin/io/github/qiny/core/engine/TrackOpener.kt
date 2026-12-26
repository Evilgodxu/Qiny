package io.github.qiny.core.engine

import io.github.qiny.core.codec.InProcessDecoder
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.container.AudioDemuxer
import io.github.qiny.core.container.AudioStreamInfo
import io.github.qiny.core.container.AudioStreamFormat
import io.github.qiny.core.container.DemuxException
import io.github.qiny.core.util.ignoreFailure

/**
 * 一条已打开的条目：容器解复用器配好对应格式的解码器。
 * [decoderFactory] 供 seek 后重建解码器；未装配工厂的实现视为解码器无状态，直接沿用。
 */
class OpenedTrack(
    val demuxer: AudioDemuxer,
    decoder: InProcessDecoder,
    outputEncoding: PcmEncoding,
    val packetCapacity: Int,
    private val decoderFactory: (() -> DecoderAssembly?)? = null,
) : AutoCloseable {

    var decoder: InProcessDecoder = decoder
        private set

    var outputEncoding: PcmEncoding = outputEncoding
        private set

    /** 重建解码器以清空定位后的解码状态；新解码器装配失败抛容器不支持 */
    fun reopenDecoder() {
        val factory = decoderFactory ?: return
        val assembly = factory()
            ?: throw DemuxException.UnsupportedContainer("定位后无法重建解码器")
        val previous = decoder
        decoder = assembly.decoder
        outputEncoding = assembly.outputEncoding
        ignoreFailure { previous.close() }
    }

    override fun close() {
        try {
            decoder.close()
        } finally {
            demuxer.close()
        }
    }
}

/** 适配层按条目打开容器与解码器；打不开或结构损坏直接抛异常 */
fun interface TrackOpener {
    suspend fun open(entry: TimelineEntry): OpenedTrack
}

/** 当前打开条目的解码与流规格快照：位置映射、信息面板与界面时长都从此取数 */
data class OpenedTrackSnapshot(
    val entryKey: String,
    val info: AudioStreamInfo,
    val outputSampleRate: Int,
    val channelCount: Int,
    val outputEncoding: PcmEncoding,
    val decoderName: String,
) {
    val format: AudioStreamFormat get() = info.format
}

