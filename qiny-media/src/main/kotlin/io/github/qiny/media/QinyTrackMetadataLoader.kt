package io.github.qiny.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.net.toUri
import io.github.qiny.core.util.ignoreFailure
import io.github.qiny.player.QinyMediaItem
import io.github.qiny.tag.FileTagSource
import io.github.qiny.tag.QinyTags
import io.github.qiny.tag.TagField
import io.github.qiny.tag.TagSnapshot
import io.github.qiny.tag.TagSource
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 库内建的真实曲目元数据加载器（`qiny-tag` + 平台 `MediaMetadataRetriever` 兜底），无需宿主自己拼装：
 *
 * - 文本字段：优先容器内嵌标签（标题 / 艺术家 / 专辑），缺失项再用 `MediaMetadataRetriever` 补齐，
 *   最后才退回队列项的 [QinyMediaItem.title] / [QinyMediaItem.artist] 或文件名；
 * - 封面：优先 `qiny-tag` 读出的内嵌封面（WAV 尾部 `ID3 ` 块、FLAC PICTURE、MP4 covr、ID3 APIC 等），
 *   解不出或没有时再退 `MediaMetadataRetriever.embeddedPicture`，统一解码居中裁成方形；
 * - 来源：本地绝对路径、`file://` 与 `content://` 都会走 `qiny-tag`（`content://` 经 ContentResolver
 *   文件通道随机读，不要求宿主先复制成本地文件）；无法定位随机读的流式 URI 退回平台读取器。
 *
 * 本类方法均在 `Dispatchers.IO` 执行耗时读写，可在界面预览或通知桥接里直接调用。
 */
object QinyTrackMetadataLoader {

    /** 默认通知封面边长（像素，64dp 对应值） */
    fun defaultArtworkSizePx(context: Context): Int = QinyArtwork.coverSizePx(context)

    /** 读取一个播放队列项的真实标题、艺术家、专辑、封面与时长 */
    suspend fun load(
        context: Context,
        item: QinyMediaItem,
        artworkSizePx: Int = defaultArtworkSizePx(context),
    ): QinyMediaMetadata = load(
        context = context,
        sourceKey = item.sourceKey,
        fallbackTitle = item.title,
        fallbackArtist = item.artist,
        artworkSizePx = artworkSizePx,
    )

    /** 直接按数据源地址读取；[fallbackTitle] / [fallbackArtist] 仅在标签与平台读取器都缺失时兜底 */
    suspend fun load(
        context: Context,
        sourceKey: String,
        fallbackTitle: String? = null,
        fallbackArtist: String? = null,
        artworkSizePx: Int = defaultArtworkSizePx(context),
    ): QinyMediaMetadata {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            loadBlocking(appContext, sourceKey, fallbackTitle, fallbackArtist, artworkSizePx)
        }
    }

    private fun loadBlocking(
        context: Context,
        sourceKey: String,
        fallbackTitle: String?,
        fallbackArtist: String?,
        artworkSizePx: Int,
    ): QinyMediaMetadata {
        val sizePx = artworkSizePx.coerceAtLeast(1)
        val tags = readTags(context, sourceKey)
        val fields = tags?.fields
        var title = fields?.get(TagField.TITLE).cleanText()
        var artist = (fields?.get(TagField.ARTIST) ?: fields?.get(TagField.ALBUM_ARTIST)).cleanText()
        var album = fields?.get(TagField.ALBUM).cleanText()
        val coverBytes = tags?.cover

        // 字段或封面任一缺失时，用平台读取器补齐一次
        val needRetriever = title == null || artist == null || album == null || coverBytes == null
        var retrieverCover: ByteArray? = null
        if (needRetriever) {
            val extra = readWithRetriever(context, sourceKey)
            if (extra != null) {
                if (title == null) title = extra.title.cleanText()
                if (artist == null) artist = extra.artist.cleanText()
                if (album == null) album = extra.album.cleanText()
                retrieverCover = extra.picture
            }
        }
        var artwork = QinyArtwork.decodeCover(coverBytes, sizePx)
        if (artwork == null && retrieverCover != null && retrieverCover !== coverBytes) {
            artwork = QinyArtwork.decodeCover(retrieverCover, sizePx)
        }

        val finalTitle = title
            ?: fallbackTitle.cleanText()
            ?: displayNameOf(context, sourceKey)?.let(::stripExtension)
        val finalArtist = artist ?: fallbackArtist.cleanText()
        return QinyMediaMetadata(
            title = finalTitle,
            artist = finalArtist,
            album = album,
            artwork = artwork,
        )
    }

    private fun readTags(context: Context, sourceKey: String): TagSnapshot? {
        val file = localFileOf(sourceKey)
        if (file != null) {
            if (!file.isFile) return null
            return runCatching { QinyTags.read(FileTagSource(file)) }.getOrNull()
        }
        val uri = sourceKey.toUriOrNull() ?: return null
        if (uri.scheme != "content") return null
        val contentSource = ContentFileTagSource.open(context, uri) ?: return null
        return try {
            QinyTags.read(contentSource)
        } catch (_: Throwable) {
            null
        } finally {
            contentSource.close()
        }
    }

    private class RetrieverTags(
        val title: String?,
        val artist: String?,
        val album: String?,
        val picture: ByteArray?,
    )

    private fun readWithRetriever(context: Context, sourceKey: String): RetrieverTags? {
        val retriever = MediaMetadataRetriever()
        return try {
            val file = localFileOf(sourceKey)
            val uri = sourceKey.toUriOrNull()
            when {
                file != null && file.isFile -> retriever.setDataSource(file.absolutePath)
                uri != null && uri.scheme in setOf("content", "file", "android.resource") -> retriever.setDataSource(context, uri)
                else -> return null
            }
            RetrieverTags(
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                picture = runCatching { retriever.embeddedPicture }.getOrNull(),
            )
        } catch (_: Throwable) {
            null
        } finally {
            ignoreFailure { retriever.release() }
        }
    }

    private fun displayNameOf(context: Context, sourceKey: String): String? {
        val uri = sourceKey.toUriOrNull()
        if (uri != null && uri.scheme == "content") {
            return runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        return localFileOf(sourceKey)?.name ?: sourceKey.substringAfterLast('/').takeIf { it.isNotBlank() }
    }

    private fun stripExtension(name: String): String =
        name.substringBeforeLast('.', missingDelimiterValue = name).ifBlank { name }

    private fun String?.cleanText(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    private fun localFileOf(sourceKey: String): File? = when {
        sourceKey.startsWith("/") -> File(sourceKey)
        sourceKey.startsWith("file://") -> sourceKey.toUriOrNull()?.path?.let(::File)
        else -> null
    }

    private fun String.toUriOrNull(): Uri? = runCatching { toUri() }.getOrNull()
}

/**
 * 基于 ContentResolver 文件描述符与 FileChannel 定位读的 [TagSource]。
 * 只读区间字节，不把整首音频读进内存，适合几十 MB 以上 WAV 的尾部 ID3 标签解析。
 */
private class ContentFileTagSource private constructor(
    private val stream: ParcelFileDescriptor.AutoCloseInputStream,
    private val channel: FileChannel,
    override val size: Long,
) : TagSource {

    override fun readAt(offset: Long, length: Int): ByteArray? {
        if (offset < 0 || length < 0 || size != TagSource.UNKNOWN_SIZE && offset >= size) return null
        return runCatching {
            val buffer = ByteBuffer.allocate(length)
            var position = offset
            var total = 0
            while (total < length) {
                val read = channel.read(buffer, position)
                if (read <= 0) break
                total += read
                position += read
            }
            if (total == 0 && length > 0) null else java.util.Arrays.copyOfRange(buffer.array(), 0, total)
        }.getOrNull()
    }

    override fun copyRange(start: Long, end: Long, out: OutputStream) {
        val targetEnd = if (end == TagSource.UNKNOWN_SIZE) Long.MAX_VALUE else end
        var position = start.coerceAtLeast(0L)
        val buffer = ByteBuffer.allocate(64 * 1024)
        while (position < targetEnd) {
            val want = minOf(buffer.capacity().toLong(), targetEnd - position).toInt()
            buffer.clear()
            buffer.limit(want)
            val read = channel.read(buffer, position)
            if (read <= 0) break
            out.write(buffer.array(), 0, read)
            position += read
        }
    }

    fun close() {
        ignoreFailure { stream.close() }
    }

    companion object {
        fun open(context: Context, uri: Uri): ContentFileTagSource? = runCatching {
            val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            val channel = stream.channel
            if (!channel.isOpen) {
                stream.close()
                return null
            }
            val declared = descriptor.statSize
            val size = when {
                declared > 0L -> declared
                else -> runCatching { channel.size() }.getOrDefault(0L)
            }
            if (size <= 0L) {
                stream.close()
                return null
            }
            ContentFileTagSource(stream, channel, size)
        }.getOrNull()
    }
}
