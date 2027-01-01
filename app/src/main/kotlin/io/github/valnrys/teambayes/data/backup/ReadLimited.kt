package io.github.valnrys.teambayes.data.backup

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Reads [input] to its end, but never more than [maxBytes] bytes plus one: the size is
 * counted while reading, so a huge (or endless) file can't fill memory. Returns `null` if
 * the stream is longer than [maxBytes]. Leaves [input] open; the caller closes it.
 *
 * @throws java.io.IOException if reading fails.
 */
fun readLimited(input: InputStream, maxBytes: Int = MAX_BACKUP_BYTES): ByteArray? {
    require(maxBytes >= 0) { "maxBytes must not be negative, was $maxBytes" }
    val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024) + 1)
    val buffer = ByteArray(8 * 1024)
    var total = 0L
    while (true) {
        // Never ask for more than one byte past the limit.
        val wanted = minOf(buffer.size.toLong(), maxBytes - total + 1).toInt()
        val read = input.read(buffer, 0, wanted)
        if (read < 0) return out.toByteArray()
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
}

/**
 * [bytes] as text, strictly: malformed or truncated UTF-8 (including encoded surrogates
 * and overlong forms) gives `null` rather than replacement characters. A byte order mark
 * is kept, as U+FEFF; [BackupCodec.decode] drops one.
 */
internal fun strictUtf8(bytes: ByteArray): String? {
    val decoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

/** How many bytes [text] takes as UTF-8 (a lone surrogate counts as 3, like any other BMP char). */
internal fun utf8Length(text: String): Long {
    var bytes = 0L
    var i = 0
    while (i < text.length) {
        val c = text[i]
        bytes += when {
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                i++
                4
            }
            else -> 3
        }
        i++
    }
    return bytes
}
