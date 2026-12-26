package io.github.qiny.tag

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

/** 标签所依附的容器类型（按魔数嗅探，不看扩展名） */
enum class TagFormat {
    ID3V2,
    FLAC,
    MP4,
    OGG,
    APE,
    WAV,
    AIFF,
    UNKNOWN,
}

/** 一次读取得到的标签快照；[fields] 不含 LYRICS，歌词单列 */
class TagSnapshot(
    val format: TagFormat,
    val fields: TrackTagFields,
    val lyrics: String?,
    val cover: ByteArray?,
)

/**
 * 可替换的标签格式处理器：按魔数嗅探并产出重写方案。
 * 默认为 MP3 / FLAC / MP4 / Ogg / APE / WAV / AIFF；注册自定义处理器即可扩展或覆盖格式。
 */
interface TagFormatHandler {
    val name: String

    fun matches(head: ByteArray): Boolean

    fun plan(
        source: TagSource,
        fields: TrackTagFields,
        cover: ByteArray?,
        removeCover: Boolean,
    ): RewritePlan?
}

/** 有序标签格式处理器表：首个 `matches` 命中的处理器负责产出重写方案 */
class TagFormatRegistry(handlers: List<TagFormatHandler> = defaultHandlers()) {

    private val handlers = handlers.toMutableList()

    val handlerNames: List<String> get() = handlers.map { it.name }

    /** 追加处理器；同名时原位替换 */
    @Synchronized
    fun register(handler: TagFormatHandler) {
        val index = handlers.indexOfFirst { it.name == handler.name }
        if (index >= 0) handlers[index] = handler else handlers.add(handler)
    }

    /** 插到链首，优先于内置处理器（例如自定义容器与旧格式魔数冲突时） */
    @Synchronized
    fun registerFirst(handler: TagFormatHandler) {
        unregister(handler.name)
        handlers.add(0, handler)
    }

    @Synchronized
    fun unregister(name: String): Boolean = handlers.removeAll { it.name == name }

    internal fun plan(
        source: TagSource,
        fields: TrackTagFields,
        cover: ByteArray?,
        removeCover: Boolean,
    ): RewritePlan? {
        val head = source.readAt(0, SNIFF_WINDOW_BYTES) ?: return null
        val handler = synchronized(this) { handlers.toList() }.firstOrNull { it.matches(head) } ?: return null
        return handler.plan(source, fields, cover, removeCover)
    }

    companion object {
        /** 默认处理器：顺序即嗅探优先级 */
        fun defaultHandlers(): List<TagFormatHandler> = listOf(
            Mp3Handler,
            FlacHandler,
            Mp4Handler,
            OggHandler,
            ApeHandler,
            WavAiffHandler,
        )
    }

    private object Mp3Handler : TagFormatHandler {
        override val name: String = "mp3-id3v2"
        override fun matches(head: ByteArray): Boolean = Mp3TagPlan.matches(head)
        override fun plan(source: TagSource, fields: TrackTagFields, cover: ByteArray?, removeCover: Boolean): RewritePlan? =
            Mp3TagPlan.plan(source, fields, cover, removeCover)
    }

    private object FlacHandler : TagFormatHandler {
        override val name: String = "flac"
        override fun matches(head: ByteArray): Boolean = head.startsWithAscii("fLaC")
        override fun plan(source: TagSource, fields: TrackTagFields, cover: ByteArray?, removeCover: Boolean): RewritePlan? =
            FlacTagPlan.plan(source, fields, cover, removeCover)
    }

    private object Mp4Handler : TagFormatHandler {
        override val name: String = "mp4"
        override fun matches(head: ByteArray): Boolean = QinyTags.isMp4(head)
        override fun plan(source: TagSource, fields: TrackTagFields, cover: ByteArray?, removeCover: Boolean): RewritePlan? =
            Mp4TagPlan.plan(source, fields, cover, removeCover)
    }

    private object OggHandler : TagFormatHandler {
        override val name: String = "ogg"
        override fun matches(head: ByteArray): Boolean = head.startsWithAscii("OggS")
        override fun plan(source: TagSource, fields: TrackTagFields, cover: ByteArray?, removeCover: Boolean): RewritePlan? =
            OggTagPlan.plan(source, fields, cover, removeCover)
    }

    private object ApeHandler : TagFormatHandler {
        override val name: String = "ape"
        override fun matches(head: ByteArray): Boolean = ApeTags.matches(head)
        override fun plan(source: TagSource, fields: TrackTagFields, cover: ByteArray?, removeCover: Boolean): RewritePlan? =
            ApeTags.plan(source, fields, cover, removeCover)
    }

    private object WavAiffHandler : TagFormatHandler {
        override val name: String = "wav-aiff"
        override fun matches(head: ByteArray): Boolean = LosslessContainerTags.matches(head)
        override fun plan(source: TagSource, fields: TrackTagFields, cover: ByteArray?, removeCover: Boolean): RewritePlan? {
            val rewrite = LosslessContainerTags.write(source, fields, cover, removeCover) ?: return null
            return RewritePlan(rewrite.head, rewrite.bodyStart, rewrite.bodyEnd, rewrite.tail)
        }
    }
}

/**
 * Qiny 元数据读写入口（可选模块 `qiny-tag`，纯 JVM，零 Android 依赖）。
 *
 * - 读：[read] 返回容器类型、全量文本字段（含 ReplayGain 标签）、内嵌歌词与封面原图；
 * - 写：[writeBytes] / [writeFile] 按容器重建标签，音频躯干原样搬运；缺项保留原值，空串清除字段；
 * - 替换：[writeBytes] / [writeFile] / [plan] 均可传入自定义 [TagFormatRegistry]，
 *   第三方容器实现 [TagFormatHandler] 注册即可参与读写。
 *
 * 支持：MP3（ID3v2.3/2.4，含 TXXX ReplayGain / USLT 歌词 / APIC 封面）、FLAC（Vorbis Comment + PICTURE）、
 * MP4/M4A（moov/udta/meta/ilst，含 freeform ReplayGain 与 covr）、Ogg（OpusTags / Vorbis Comment，
 * 封面为 METADATA_BLOCK_PICTURE）、APE（APEv2 尾标签）、WAV（LIST/INFO + ID3 块）、AIFF（文本块 + ID3 块）。
 */
object QinyTags {

    private const val CONTAINER_PROBE_BYTES = 16
    private const val ID3_HEADER_BYTES = 10
    private const val MAX_ID3_BYTES = 32L * 1024 * 1024
    private const val MAX_VORBIS_COMMENT_BYTES = 16 * 1024 * 1024
    private const val MAX_PICTURE_BYTES = 16 * 1024 * 1024
    private const val HEADER_CAP = 512 * 1024
    private const val TAIL_CAP = 2 * 1024 * 1024
    private const val OGG_CAP = 32L * 1024 * 1024

    // ---- 读 ----

    /** 读取容器内嵌标签；识别不出容器或无标签时返回空字段快照 */
    fun read(source: TagSource): TagSnapshot {
        val prefix = source.readAt(0, CONTAINER_PROBE_BYTES) ?: return emptySnapshot()
        return when {
            prefix.startsWithAscii("ID3") -> readId3(source)
            prefix.startsWithAscii("fLaC") -> readFlac(source)
            prefix.startsWithAscii("OggS") -> readOgg(source)
            isMp4(prefix) -> readMp4(source)
            ApeTags.matches(prefix) -> readApe(source)
            LosslessContainerTags.isWav(prefix) -> readWavAiff(source, TagFormat.WAV)
            LosslessContainerTags.isAiff(prefix) -> readWavAiff(source, TagFormat.AIFF)
            Mp3TagPlan.matches(prefix) -> TagSnapshot(TagFormat.ID3V2, TrackTagFields.EMPTY, null, null)
            else -> emptySnapshot()
        }
    }

    /** 只读文本字段（不含歌词）的便捷入口 */
    fun readFields(source: TagSource): TrackTagFields = read(source).fields

    /** 只读内嵌封面原图 */
    fun readCover(source: TagSource): ByteArray? = read(source).cover

    private fun emptySnapshot(): TagSnapshot = TagSnapshot(TagFormat.UNKNOWN, TrackTagFields.EMPTY, null, null)

    private fun readId3(source: TagSource): TagSnapshot {
        val header = source.readAt(0, ID3_HEADER_BYTES) ?: return TagSnapshot(TagFormat.ID3V2, TrackTagFields.EMPTY, null, null)
        if (!header.startsWithAscii("ID3") || header.size < ID3_HEADER_BYTES) {
            return TagSnapshot(TagFormat.ID3V2, TrackTagFields.EMPTY, null, null)
        }
        val tagSize = Id3v2Tag.syncsafe(header, 6)
        if (tagSize <= 0) return TagSnapshot(TagFormat.ID3V2, TrackTagFields.EMPTY, null, null)
        val total = (tagSize.toLong() + ID3_HEADER_BYTES).coerceAtMost(MAX_ID3_BYTES).toInt()
        val tag = source.readAt(0, total) ?: return TagSnapshot(TagFormat.ID3V2, TrackTagFields.EMPTY, null, null)
        val raw = Id3v2Tag.readFields(tag, 0)
        val lyrics = raw.get(TagField.LYRICS)?.takeIf { it.isNotBlank() }
        return TagSnapshot(
            format = TagFormat.ID3V2,
            fields = withoutLyrics(raw),
            lyrics = lyrics,
            cover = Id3v2Tag.readApic(tag, 0),
        )
    }

    private fun readFlac(source: TagSource): TagSnapshot {
        var fields = TrackTagFields.EMPTY
        var lyrics: String? = null
        var cover: ByteArray? = null
        var offset = 4L
        var blocks = 0
        while (blocks++ < MAX_FLAC_BLOCKS) {
            val header = source.readAt(offset, 4) ?: break
            if (header.size < 4) break
            val type = header[0].toInt() and 0x7F
            val last = header[0].toInt() and 0x80 != 0
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
            val bodyStart = offset + 4
            if (type == 4 && length in 1..MAX_VORBIS_COMMENT_BYTES) {
                source.readAt(bodyStart, length)?.let { body ->
                    parseVorbisCommentFields(body, 0, body.size)?.let { (f, l) ->
                        fields = f
                        lyrics = l
                    }
                }
            } else if (type == 6 && length in 1..MAX_PICTURE_BYTES) {
                source.readAt(bodyStart, length)?.let { body ->
                    val picture = parsePictureBlock(body, 0, body.size)
                    // 优先保留正面封面（类型 3）
                    val pictureType = if (body.size >= 4) int32(body, 0) else 0
                    if (picture != null && (cover == null || pictureType == 3)) cover = picture
                }
            }
            offset = bodyStart + length
            if (last) break
        }
        return TagSnapshot(TagFormat.FLAC, fields, lyrics, cover)
    }

    private fun readOgg(source: TagSource): TagSnapshot {
        val size = source.size
        if (size == TagSource.UNKNOWN_SIZE) return TagSnapshot(TagFormat.OGG, TrackTagFields.EMPTY, null, null)
        val length = minOf(size, OGG_CAP).toInt()
        val bytes = source.readAt(0, length) ?: return TagSnapshot(TagFormat.OGG, TrackTagFields.EMPTY, null, null)
        val opusAt = bytes.indexOfAscii("OpusTags")
        val vorbisAt = bytes.indexOfAscii("\u0003vorbis")
        val start: Int
        val headerLength: Int
        when {
            opusAt >= 0 -> {
                start = opusAt
                headerLength = "OpusTags".length
            }
            vorbisAt >= 0 -> {
                start = vorbisAt
                headerLength = "\u0003vorbis".length
            }
            else -> return TagSnapshot(TagFormat.OGG, TrackTagFields.EMPTY, null, null)
        }
        val parsed = parseVorbisCommentFields(bytes, start + headerLength, bytes.size) ?: return TagSnapshot(TagFormat.OGG, TrackTagFields.EMPTY, null, null)
        val (fields, lyrics) = parsed
        var cover: ByteArray? = null
        val picture = commentValue(bytes, start + headerLength, bytes.size, "METADATA_BLOCK_PICTURE")
        if (picture != null) {
            try {
                val decoded = Base64.getDecoder().decode(picture)
                cover = parsePictureBlock(decoded, 0, decoded.size)
            } catch (_: IllegalArgumentException) {
                // 非法 base64 视为无封面
            }
        }
        return TagSnapshot(TagFormat.OGG, fields, lyrics, cover)
    }

    private fun readMp4(source: TagSource): TagSnapshot {
        val fileSize = source.size.takeIf { it != TagSource.UNKNOWN_SIZE }
        val reader: (Long, Int) -> ByteArray? = { offset, count -> source.readAt(offset, count) }
        val fields = Mp4TagReader.readFields(fileSize, reader) ?: TrackTagFields.EMPTY
        val lyrics = fields.get(TagField.LYRICS)?.takeIf { it.isNotBlank() }
        return TagSnapshot(
            format = TagFormat.MP4,
            fields = withoutLyrics(fields),
            lyrics = lyrics,
            cover = Mp4TagReader.readCover(fileSize, reader),
        )
    }

    private fun readApe(source: TagSource): TagSnapshot {
        val size = source.size
        if (size == TagSource.UNKNOWN_SIZE || size < 32) return TagSnapshot(TagFormat.APE, TrackTagFields.EMPTY, null, null)
        val tailSize = minOf(size, TAIL_CAP.toLong()).toInt()
        val tail = source.readAt(size - tailSize, tailSize) ?: return TagSnapshot(TagFormat.APE, TrackTagFields.EMPTY, null, null)
        val tag = ApeTags.readTag(tail, size - tailSize) { offset, count -> source.readAt(offset, count) }
            ?: return TagSnapshot(TagFormat.APE, TrackTagFields.EMPTY, null, null)
        val fields = ApeTags.readFields(tag) ?: TrackTagFields.EMPTY
        val lyrics = ApeTags.readLyrics(tag) ?: fields.get(TagField.LYRICS)?.takeIf { it.isNotBlank() }
        return TagSnapshot(TagFormat.APE, withoutLyrics(fields), lyrics, ApeTags.readCover(tag))
    }

    private fun readWavAiff(source: TagSource, format: TagFormat): TagSnapshot {
        val size = source.size
        if (size == TagSource.UNKNOWN_SIZE) return TagSnapshot(format, TrackTagFields.EMPTY, null, null)
        val header = source.readAt(0, minOf(size, HEADER_CAP.toLong()).toInt())
            ?: return TagSnapshot(format, TrackTagFields.EMPTY, null, null)
        val tailSize = minOf(size, TAIL_CAP.toLong()).toInt()
        val tail = source.readAt(size - tailSize, tailSize)
        val tailOffset = size - tailSize
        val readAt: (Long, Int) -> ByteArray? = { offset, count -> source.readAt(offset, count) }
        val raw = LosslessContainerTags.readFields(header, tail, tailOffset, readAt)
        val lyrics = LosslessContainerTags.readLyrics(header, tail, tailOffset, readAt)
            ?: raw.get(TagField.LYRICS)?.takeIf { it.isNotBlank() }
        return TagSnapshot(
            format = format,
            fields = withoutLyrics(raw),
            lyrics = lyrics,
            cover = LosslessContainerTags.readCover(header, tail, tailOffset, readAt),
        )
    }

    private fun withoutLyrics(fields: TrackTagFields): TrackTagFields =
        TrackTagFields.build { fields.entries().forEach { (field, value) -> if (field != TagField.LYRICS) put(field, value) } }

    // ---- 写 ----

    /** 产出重写方案而不落盘；用于自定义落盘方式（如 content URI 回写） */
    fun plan(
        source: TagSource,
        fields: TrackTagFields,
        cover: ByteArray? = null,
        removeCover: Boolean = false,
        registry: TagFormatRegistry = defaultRegistry(),
    ): RewritePlan? = registry.plan(source, fields, cover, removeCover)

    /** 纯字节写入：输入整文件字节，返回重写后的新字节；格式不支持或失败返回 null */
    fun writeBytes(
        bytes: ByteArray,
        fields: TrackTagFields,
        cover: ByteArray? = null,
        removeCover: Boolean = false,
        registry: TagFormatRegistry = defaultRegistry(),
    ): ByteArray? = plan(ByteArrayTagSource(bytes), fields, cover, removeCover, registry)?.materialize(bytes)

    /** 散字段快捷重载：null 保留原值，空串清除字段 */
    fun writeBytes(
        bytes: ByteArray,
        title: String? = null,
        artist: String? = null,
        album: String? = null,
        cover: ByteArray? = null,
        lyrics: String? = null,
        registry: TagFormatRegistry = defaultRegistry(),
    ): ByteArray? = writeBytes(
        bytes,
        TrackTagFields.build {
            put(TagField.TITLE, title)
            put(TagField.ARTIST, artist)
            put(TagField.ALBUM, album)
            put(TagField.LYRICS, lyrics)
        },
        cover = cover,
        removeCover = false,
        registry = registry,
    )

    /**
     * 写本地文件：同目录临时文件 + 原子替换；MP4 优先原位改 moov（不搬运 mdat）。
     * 返回是否成功。
     */
    fun writeFile(
        file: File,
        fields: TrackTagFields,
        cover: ByteArray? = null,
        removeCover: Boolean = false,
        registry: TagFormatRegistry = defaultRegistry(),
    ): Boolean {
        if (!file.isFile) return false
        return try {
            val source = FileTagSource(file)
            val head = source.readAt(0, SNIFF_WINDOW_BYTES) ?: return false
            if (isMp4(head) && Mp4TagPlan.rewriteInPlace(file, source, fields, cover, removeCover)) return true
            val rewrite = plan(source, fields, cover, removeCover, registry) ?: return false
            val temporary = File(file.parentFile, ".${file.name}.${System.nanoTime()}.qiny-tag.tmp")
            try {
                FileOutputStream(temporary).use { output -> writeRewrite(rewrite, source, output) }
                moveReplacing(temporary, file)
            } catch (failure: Throwable) {
                temporary.delete()
                throw failure
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 把重写方案按「头 + 躯干区间 + 尾」写入输出流 */
    fun writeRewrite(rewrite: RewritePlan, source: TagSource, output: java.io.OutputStream) {
        output.write(rewrite.head)
        if (rewrite.bodyEnd > rewrite.bodyStart) source.copyRange(rewrite.bodyStart, rewrite.bodyEnd, output)
        output.write(rewrite.tail)
    }

    private fun moveReplacing(temporary: File, target: File) {
        try {
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private val defaultRegistryInstance = TagFormatRegistry()

    /** 默认处理器表（只读使用；需要自定义时自行创建 [TagFormatRegistry]） */
    fun defaultRegistry(): TagFormatRegistry = defaultRegistryInstance

    // ---- 容器内解析辅助 ----

    private const val MAX_FLAC_BLOCKS = 1024

    internal fun isMp4(bytes: ByteArray): Boolean =
        bytes.size >= 12 && String(bytes, 4, 4, StandardCharsets.US_ASCII) == "ftyp"

    private fun ByteArray.indexOfAscii(value: String): Int {
        if (value.isEmpty() || size < value.length) return -1
        val first = value[0].code
        var index = 0
        val limit = size - value.length
        while (index <= limit) {
            if (this[index].toInt() and 0xFF == first && startsWithAscii(value, index)) return index
            index++
        }
        return -1
    }

    /** 从 Vorbis Comment 区段解析字段与歌词（不含 vendor 之后多余字节） */
    private fun parseVorbisCommentFields(data: ByteArray, offset: Int, end: Int): Pair<TrackTagFields, String?>? {
        val comments = parseComments(data, offset, end) ?: return null
        return vorbisFields(comments)
    }

    private fun parseComments(data: ByteArray, offset: Int, endLimit: Int): List<String>? {
        var p = offset
        val end = minOf(endLimit, data.size)
        if (p + 4 > end) return null
        val vendorLength = intLE(data, p)
        if (vendorLength < 0 || p + 4L + vendorLength > end) return null
        p += 4 + vendorLength
        if (p + 4 > end) return null
        val count = intLE(data, p)
        p += 4
        val fields = mutableListOf<String>()
        val maxCount = count.coerceAtLeast(0).coerceAtMost((end - p).coerceAtLeast(0) / 4)
        repeat(maxCount) {
            if (p + 4 > end) return fields
            val length = intLE(data, p)
            p += 4
            if (length < 0 || p + (length.toLong()) > end) return fields
            fields += String(data, p, length, StandardCharsets.UTF_8)
            p += length
        }
        return fields
    }

    /** 取指定键的原始值（用于 METADATA_BLOCK_PICTURE 等） */
    private fun commentValue(data: ByteArray, offset: Int, end: Int, key: String): String? =
        parseComments(data, offset, end)
            ?.firstOrNull { it.substringBefore('=').equals(key, ignoreCase = true) }
            ?.substringAfter('=', "")
            ?.takeIf { it.isNotBlank() }

    private fun vorbisFields(comments: List<String>): Pair<TrackTagFields, String?> {
        val result = LinkedHashMap<TagField, String>()
        VORBIS_ALIASES.forEach { (field, keys) ->
            if (field == TagField.LYRICS) return@forEach
            valueOf(comments, keys)?.let { result[field] = it }
        }
        val lyrics = valueOf(comments, LYRICS_KEYS)
        return TrackTagFields.build { result.forEach { (field, value) -> put(field, value) } } to lyrics
    }

    private fun valueOf(fields: List<String>, keys: List<String>): String? {
        for (key in keys) {
            val match = fields.firstOrNull { it.substringBefore('=').equals(key, ignoreCase = true) }
            val value = match?.substringAfter('=', "")?.takeIf { it.isNotBlank() }
            if (value != null) return value
        }
        return null
    }

    /** FLAC 图片块 / Vorbis METADATA_BLOCK_PICTURE 同版式：返回图片原始字节 */
    private fun parsePictureBlock(data: ByteArray, offset: Int, length: Int): ByteArray? {
        var p = offset
        val end = minOf(offset + length, data.size)
        if (p + 8 > end) return null
        p += 4 // 图片类型
        val mimeLength = int32(data, p)
        p += 4
        if (mimeLength < 0 || p + (mimeLength.toLong()) > end) return null
        p += mimeLength
        if (p + 4 > end) return null
        val descLength = int32(data, p)
        p += 4
        if (descLength < 0 || p + (descLength.toLong()) > end) return null
        p += descLength
        if (p + 20 > end) return null
        p += 16 // width / height / depth / colors
        val pictureLength = int32(data, p)
        p += 4
        if (pictureLength <= 0 || p + (pictureLength.toLong()) > end) return null
        return data.copyOfRange(p, p + pictureLength)
    }

    // Vorbis 读取候选键，首项为写入端键；含常见别名
    private val VORBIS_ALIASES: Map<TagField, List<String>> = mapOf(
        TagField.TITLE to listOf("TITLE"),
        TagField.ARTIST to listOf("ARTIST"),
        TagField.ALBUM_ARTIST to listOf("ALBUMARTIST", "ALBUM ARTIST"),
        TagField.ALBUM to listOf("ALBUM"),
        TagField.DATE to listOf("DATE", "YEAR"),
        TagField.LANGUAGE to listOf("LANGUAGE"),
        TagField.GENRE to listOf("GENRE"),
        TagField.TRACK_NUMBER to listOf("TRACKNUMBER", "TRACK"),
        TagField.DISC_NUMBER to listOf("DISCNUMBER", "DISC"),
        TagField.LYRICIST to listOf("LYRICIST", "WRITER"),
        TagField.COMPOSER to listOf("COMPOSER"),
        TagField.COPYRIGHT to listOf("COPYRIGHT"),
        TagField.COMMENT to listOf("COMMENT", "DESCRIPTION"),
        TagField.RATING to listOf("RATING"),
        TagField.REPLAY_GAIN_TRACK_GAIN to listOf("REPLAYGAIN_TRACK_GAIN"),
        TagField.REPLAY_GAIN_TRACK_PEAK to listOf("REPLAYGAIN_TRACK_PEAK"),
        TagField.REPLAY_GAIN_ALBUM_GAIN to listOf("REPLAYGAIN_ALBUM_GAIN"),
        TagField.REPLAY_GAIN_ALBUM_PEAK to listOf("REPLAYGAIN_ALBUM_PEAK"),
        TagField.REPLAY_GAIN_REFERENCE_LOUDNESS to listOf("REPLAYGAIN_REFERENCE_LOUDNESS"),
        TagField.LYRICS to listOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS"),
    )

    private val LYRICS_KEYS: List<String> = listOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS")
}