package io.github.qiny.codec.ogg

import io.github.qiny.core.container.AudioDemuxer
import io.github.qiny.core.container.ContainerOpener
import io.github.qiny.core.container.Id3v2
import io.github.qiny.core.container.RandomAccessSource

/**
 * Ogg 容器探测：跳过前置 ID3v2 后要求起始页为带 BOS 标记的合法 Ogg 页，
 * 并按首页首个包的映射头分派给对应音频流编码。未知编码返回 null 交给后备容器。
 */
object OggContainer : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        val pageStart = Id3v2.skipTags(source)
        if (source.size - pageStart < OggPageHeader.EMPTY_HEADER_BYTES) return null
        val probe = OggPageReader(source)
        if (!probe.loadPageAt(pageStart) || !probe.header.isBos) return null
        val serialNumber = probe.header.serialNumber
        val reader = OggPacketReader(source, serialNumber)
        reader.startAt(probe.header.offset)
        if (!reader.next()) return null
        return when {
            OggOpus.isOpusHead(reader.bytes, reader.length) ->
                OggOpusStream.open(source, reader, serialNumber)

            OggVorbis.isHeader(reader.bytes, reader.length, VORBIS_IDENTIFICATION_HEADER) ->
                OggVorbisStream.open(source, reader, serialNumber)

            OggFlac.isMappingHeader(reader.bytes, reader.length) ->
                OggFlacStream.open(source, reader, serialNumber)

            else -> null
        }
    }

    private const val VORBIS_IDENTIFICATION_HEADER = 0x01
}
