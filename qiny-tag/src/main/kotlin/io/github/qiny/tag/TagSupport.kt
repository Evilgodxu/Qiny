package io.github.qiny.tag

import java.nio.charset.StandardCharsets

/** 按魔数识别图片 MIME：JPEG / PNG / WEBP，未识别按 JPEG */
fun sniffImageMimeType(bytes: ByteArray): String = when {
    bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> "image/jpeg"
    bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
    ) -> "image/png"
    bytes.size >= 12 && String(bytes, 0, 4, StandardCharsets.US_ASCII) == "RIFF" &&
        String(bytes, 8, 4, StandardCharsets.US_ASCII) == "WEBP" -> "image/webp"
    else -> "image/jpeg"
}

/** 尽力而为的收尾动作，清理失败不传播 */
internal inline fun ignoreFailure(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // 收尾失败不影响主流程
    }
}

internal fun ByteArray.startsWithAscii(value: String, at: Int = 0): Boolean {
    if (at < 0 || at + value.length > size) return false
    for (index in value.indices) {
        if (this[at + index].toInt() and 0xFF != value[index].code) return false
    }
    return true
}