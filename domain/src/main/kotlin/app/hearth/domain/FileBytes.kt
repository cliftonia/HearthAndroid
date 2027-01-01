package app.hearth.domain

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Takes in the bytes of a picked file: no further than it may be long, and without holding them more than once. */
object FileBytes {
    private const val BUFFER_SIZE = 64 * 1024

    /**
     * The bytes of a file, or `null` for one with more than [limit] of them. Where its size was told beforehand they
     * are read straight into room of that size, with nothing set aside to grow in; a file that turns out longer than
     * it was said to be is still read to its end, or to the limit.
     *
     * @param expected The file's size as its provider told it, if it did.
     */
    fun read(stream: InputStream, limit: Int, expected: Long?): ByteArray? {
        val size = expected?.takeIf { it in 0..limit }?.toInt() ?: return grown(stream, limit, ByteArray(0))
        val bytes = ByteArray(size)
        var filled = 0
        while (filled < size) {
            val count = stream.read(bytes, filled, size - filled)
            if (count < 0) return bytes.copyOf(filled)
            filled += count
        }
        val next = stream.read()
        return if (next < 0) bytes else grown(stream, limit, bytes + next.toByte())
    }

    /** What was read already and whatever follows it, as a file of unknown size is read; `null` past the limit. */
    private fun grown(stream: InputStream, limit: Int, read: ByteArray): ByteArray? {
        val output = ByteArrayOutputStream(maxOf(read.size, BUFFER_SIZE))
        output.write(read)
        return if (copy(stream, output, limit.toLong() - read.size) && output.size() <= limit) output.toByteArray() else null
    }

    /**
     * Copies a file to [output], and returns whether all of it was copied: `false` as soon as it is found to hold
     * more than [limit] bytes, with no more than the limit written.
     *
     * @param beforeEach Called before each piece is read, as to stop when the copying is no longer wanted.
     */
    fun copy(stream: InputStream, output: OutputStream, limit: Long, beforeEach: () -> Unit = {}): Boolean {
        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        while (true) {
            beforeEach()
            val count = stream.read(buffer)
            if (count < 0) return true
            if (copied + count > limit) return false
            output.write(buffer, 0, count)
            copied += count
        }
    }
}
