package io.github.qiny.tag

// ID3v2 标签头长度
private const val ID3_HEADER_BYTES = 10

/**
 * MP3 的 ID3v2 标签重写：
 * 以既有标签区为底本覆盖字段与封面，重建 ID3 后音频帧整段搬运。
 */
object Mp3TagPlan {

    /** 魔数嗅探：ID3 标签头，或 MPEG 音频帧同步字 */
    fun matches(header: ByteArray): Boolean =
        header.startsWithAscii("ID3") ||
            (header.size >= 2 && header[0].toInt() and 0xFF == 0xFF && header[1].toInt() and 0xE0 == 0xE0)

    fun plan(
        source: TagSource,
        fields: TrackTagFields,
        cover: ByteArray?,
        removeCover: Boolean,
    ): RewritePlan? {
        val head = source.readAt(0, SNIFF_WINDOW_BYTES) ?: return null
        return planFromHead(source, head, fields, cover, removeCover)
    }

    private fun planFromHead(
        source: TagSource,
        head: ByteArray,
        fields: TrackTagFields,
        cover: ByteArray?,
        removeCover: Boolean,
    ): RewritePlan? {
        val hasId3 = head.startsWithAscii("ID3") && head.size >= ID3_HEADER_BYTES
        val tagEnd = if (hasId3) {
            val end = ID3_HEADER_BYTES + Id3v2Tag.syncsafe(head, 6)
            if (end > source.size && source.size != TagSource.UNKNOWN_SIZE) return null
            end
        } else {
            0
        }
        val window = if (hasId3) {
            readParseWindow(source, 0L, tagEnd.toLong()) ?: return null
        } else {
            head
        }
        writable(window, fields, cover, removeCover)?.toPlan(source)?.let { return it }

        // 标签区超出内存上限时放弃
        return null
    }

    /** 用既有 ID3 字节产出一份重写结果；失败返回 null */
    private fun writable(
        source: ByteArray,
        fields: TrackTagFields,
        cover: ByteArray?,
        removeCover: Boolean,
    ): WriteResult? {
        val hasId3 = source.startsWithAscii("ID3") && source.size >= ID3_HEADER_BYTES
        val version = if (hasId3) source[3].toInt() and 0xFF else 4
        val flags = if (hasId3) source[5].toInt() and 0xFF else 0
        if (hasId3 && (version !in 3..4 || flags and 0x1F != 0)) return null
        val tagEnd = if (hasId3) {
            val end = ID3_HEADER_BYTES + Id3v2Tag.syncsafe(source, 6)
            if (end > source.size) return null
            end
        } else {
            0
        }
        val outputVersion = if (hasId3 && version == 3) 3 else 4
        val existing = if (hasId3) source.copyOfRange(0, tagEnd) else null
        // 删除封面时标签仍须落盘，否则 APIC 帧会保留
        val frames = Id3v2Tag.replaceFrames(existing, fields, cover, removeCover, outputVersion)
            ?: if (removeCover) ByteArray(0) else return null
        val tag = Id3v2Tag.buildTag(frames, outputVersion)
        return WriteResult.HeadAndTail(tag, tagEnd.toLong())
    }
}