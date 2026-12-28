package com.raival.compose.file.explorer.screen.viewer.text

import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader

/**
 * Pure size guard for loading a text file fully into memory.
 *
 * The editor/viewer holds the whole document as a String plus the Sora
 * editor's own copy, so unbounded reads OOM on large files. The previous
 * guard only compared the provider-reported size, which is -1/unknown for
 * many content:// providers (and 0 when the descriptor could not be opened),
 * letting arbitrarily large streams through to readText().
 *
 * Policy: the viewer and the editor are the same editable surface here, so
 * an over-limit file is refused outright rather than truncated — showing a
 * truncated prefix in an editable buffer would silently delete the rest of
 * the file on save. [readBounded] enforces the limit while streaming, so an
 * unknown or lying size cannot bypass it.
 */
object TextFileGuard {

    /** Existing product limit for editing a text file in memory. */
    const val MAX_TEXT_BYTES: Long = 15L * 1024L * 1024L

    class TooLargeException(val limitBytes: Long) :
        IOException("Text file exceeds the $limitBytes byte in-memory limit")

    /**
     * True when a provider-reported [sizeBytes] already proves the file is
     * over the limit. Unknown sizes (-1, or 0 for a non-empty stream) return
     * false here and are caught by [readBounded] instead.
     */
    fun isKnownTooLarge(sizeBytes: Long, limitBytes: Long = MAX_TEXT_BYTES): Boolean =
        sizeBytes > limitBytes

    /**
     * Reads [input] as UTF-8 text, throwing [TooLargeException] as soon as
     * more than [limitBytes] bytes have been seen, without first allocating
     * the whole stream. Does not close [input]; the caller owns it.
     */
    fun readBounded(input: InputStream, limitBytes: Long = MAX_TEXT_BYTES): String {
        val counting = CountingInputStream(input, limitBytes)
        val reader: Reader = InputStreamReader(counting, Charsets.UTF_8)
        val builder = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val read = reader.read(buffer)
            if (read < 0) break
            builder.append(buffer, 0, read)
        }
        return builder.toString()
    }

    private class CountingInputStream(
        private val delegate: InputStream,
        private val limitBytes: Long
    ) : InputStream() {
        private var total = 0L

        private fun account(count: Int): Int {
            if (count > 0) {
                total += count
                if (total > limitBytes) throw TooLargeException(limitBytes)
            }
            return count
        }

        override fun read(): Int {
            val value = delegate.read()
            if (value >= 0) account(1)
            return value
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            account(delegate.read(bytes, offset, length))
    }
}
