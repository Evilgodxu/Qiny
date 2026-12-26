package io.github.qiny.codec

import io.github.qiny.core.codec.ContainerDecoderFactory

import io.github.qiny.codec.aac.AdtsContainer
import io.github.qiny.codec.aiff.AiffContainer
import io.github.qiny.codec.amr.AmrContainer
import io.github.qiny.codec.ape.ApeContainer
import io.github.qiny.core.container.AudioDemuxer
import io.github.qiny.core.container.ContainerOpener
import io.github.qiny.core.container.DemuxException
import io.github.qiny.core.container.RandomAccessSource
import io.github.qiny.core.container.packetCapacityOf
import io.github.qiny.core.engine.OpenedTrack
import io.github.qiny.core.engine.TimelineEntry
import io.github.qiny.core.engine.TrackOpener
import io.github.qiny.codec.flac.FlacContainer
import io.github.qiny.codec.mkv.MkvContainer
import io.github.qiny.codec.mp3.Mp3Container
import io.github.qiny.codec.mp4.Mp4Container
import io.github.qiny.codec.ogg.OggContainer
import io.github.qiny.codec.wav.WavContainer
import io.github.qiny.core.util.ignoreFailure

/**
 * 播放核心适配层：把时间线条目打开成「容器解复用器 + 解码器」的 [OpenedTrack]。
 *
 * 数据源由 [openSource] 按条目建出（本地文件、内容 URI 或在线随机读源），
 * 容器按 [containers] 顺序逐个尝试，首个返回解复用器的接管数据源；
 * 解复用器规格交 [decoderFactory] 配解码器。任一步失败都会关闭已打开的资源再把异常抛给引擎。
 *
 * 解码器由调用方显式提供：平台 MediaCodec 链（播放器默认）、自研无损插件（`qiny-native` 的
 * `LosslessDecoderFactory`）或第三方 `AudioDecoderPlugin` 均可，本模块不内置任何解码核。
 */
class ContainerTrackOpener(
    private val openSource: (TimelineEntry) -> RandomAccessSource,
    private val decoderFactory: ContainerDecoderFactory,
    private val containers: List<ContainerOpener> = DEFAULT_CONTAINERS,
) : TrackOpener {

    override suspend fun open(entry: TimelineEntry): OpenedTrack {
        val source = openSource(entry)
        var demuxer: AudioDemuxer? = null
        try {
            val opened = openDemuxer(source)
            demuxer = opened
            val info = opened.info
            val assembly = decoderFactory.create(info.format)
                ?: throw DemuxException.UnsupportedContainer("没有可用解码器：${info.format::class.simpleName}")
            return OpenedTrack(
                demuxer = opened,
                decoder = assembly.decoder,
                outputEncoding = assembly.outputEncoding,
                packetCapacity = packetCapacityOf(info.format),
                decoderFactory = { decoderFactory.create(info.format) },
            )
        } catch (failure: Throwable) {
            if (demuxer != null) {
                ignoreFailure { demuxer.close() }
            } else {
                ignoreFailure { source.close() }
            }
            throw failure
        }
    }

    private fun openDemuxer(source: RandomAccessSource): AudioDemuxer {
        for (container in containers) {
            val demuxer = container.open(source) ?: continue
            return demuxer
        }
        throw DemuxException.UnsupportedContainer("没有容器接管该来源")
    }

    companion object {
        /** 与 Media3 提取器工厂的嗅探优先级保持一致 */
        val DEFAULT_CONTAINERS: List<ContainerOpener> = listOf(
            AdtsContainer,
            AmrContainer,
            ApeContainer,
            FlacContainer,
            MkvContainer,
            Mp3Container,
            Mp4Container,
            OggContainer,
            WavContainer,
            AiffContainer,
        )
    }
}