package app.hearth.domain

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.IllegalCharsetNameException
import java.nio.charset.UnsupportedCharsetException

/**
 * Finds the encoding the bytes of a file are in and hands their text over a character at a time, so that no more of
 * it is held than is kept.
 */
internal object FileTextDecoder {
    private class Mark(val bytes: List<Int>, val charset: String)

    /** The marks a file may begin with, the longer before the shorter that begins it. */
    private val marks = listOf(
        Mark(listOf(0xEF, 0xBB, 0xBF), "UTF-8"),
        Mark(listOf(0xFF, 0xFE, 0x00, 0x00), "UTF-32LE"),
        Mark(listOf(0x00, 0x00, 0xFE, 0xFF), "UTF-32BE"),
        Mark(listOf(0xFF, 0xFE), "UTF-16LE"),
        Mark(listOf(0xFE, 0xFF), "UTF-16BE"),
    )

    /**
     * What the bytes from 0x80 to 0x9F are in Windows-1252; every other byte is the character of its own number. The
     * five that Windows-1252 gives no character (0x81, 0x8D, 0x8F, 0x90, 0x9D) are the control characters of their
     * own numbers, as Windows itself and the web read them. It is spelled out here because decoders differ over
     * those five: one refuses them, another passes them, and the same file must read the same everywhere.
     */
    private const val WINDOWS_1252_HIGH =
        "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F" +
            "\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178"

    private const val CHUNK_LENGTH = 8192

    /** Hands the text of the bytes to [into], in the encoding they are found to be in. Returns `false` for bytes that are not text. */
    fun decode(bytes: ByteArray, into: TakenText): Boolean {
        val mark = marks.firstOrNull { mark -> bytes.size >= mark.bytes.size && mark.bytes.indices.all { bytes[it].toInt() and 0xFF == mark.bytes[it] } }
        if (mark != null) return strict(bytes, mark.bytes.size, mark.charset, into)
        unmarkedUtf16(bytes)?.let { return strict(bytes, 0, it, into) }
        if (isBinary(bytes)) return false
        val scan = Utf8Scan(bytes, into)
        return when {
            scan.invalidCount == 0 -> true
            scan.multiByteCount >= 1 -> scan.invalidCount.toLong() * 100 <= bytes.size
            else -> {
                into.clear()
                windows1252(bytes, into)
                true
            }
        }
    }

    private fun windows1252(bytes: ByteArray, into: TakenText) {
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            into.take(if (value in 0x80..0x9F) WINDOWS_1252_HIGH[value - 0x80] else value.toChar())
        }
    }

    /**
     * Hands over the bytes from [start] on in the named encoding, a piece at a time. Returns `false` where they are
     * not in it, or the device does not know it.
     */
    private fun strict(bytes: ByteArray, start: Int, charset: String, into: TakenText): Boolean {
        val decoder = try {
            Charset.forName(charset).newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        } catch (_: UnsupportedCharsetException) {
            return false
        } catch (_: IllegalCharsetNameException) {
            return false
        }
        val input = ByteBuffer.wrap(bytes, start, bytes.size - start)
        val piece = CharBuffer.allocate(CHUNK_LENGTH)
        var isFlushing = false
        while (true) {
            val result = if (isFlushing) decoder.flush(piece) else decoder.decode(input, piece, true)
            if (result.isError) return false
            piece.flip()
            while (piece.hasRemaining()) into.take(piece.get())
            piece.clear()
            if (result.isUnderflow) {
                if (isFlushing) return true
                isFlushing = true
            }
        }
    }

    /**
     * The UTF-16 the bytes are in, if they have the look of it without a mark: an even number of bytes, of which at
     * least four in ten of those in one place of each pair are NUL and none of those in the other.
     */
    private fun unmarkedUtf16(bytes: ByteArray): String? {
        if (bytes.size < 2 || bytes.size % 2 != 0) return null
        var evenNuls = 0L
        var oddNuls = 0L
        for (place in bytes.indices) {
            if (bytes[place].toInt() != 0) continue
            if (place % 2 == 0) evenNuls += 1 else oddNuls += 1
        }
        val pairs = bytes.size / 2L
        return when {
            evenNuls == 0L && oddNuls * 10 >= pairs * 4 -> "UTF-16LE"
            oddNuls == 0L && evenNuls * 10 >= pairs * 4 -> "UTF-16BE"
            else -> null
        }
    }

    /**
     * Whether bytes are something other than text: they hold a NUL, or more than one in ten of them are control
     * characters other than the tab, the line breaks and the form feed.
     */
    private fun isBinary(bytes: ByteArray): Boolean {
        var controls = 0L
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            if (value == 0) return true
            if ((value < 0x20 && value !in plainControls) || value == 0x7F) controls += 1
        }
        return controls * 10 > bytes.size
    }

    /** The control characters a text is expected to hold: tab, line feed, form feed, carriage return. */
    private val plainControls = setOf(0x09, 0x0A, 0x0C, 0x0D)
}

/**
 * Bytes gone through once as UTF-8: how many of them are in no valid sequence and how many characters of more than
 * one byte there are, the text handed to [into] as it is read, with U+FFFD for each byte that is in no sequence.
 */
private class Utf8Scan(bytes: ByteArray, into: TakenText) {
    var invalidCount = 0
        private set
    var multiByteCount = 0
        private set

    init {
        var place = 0
        while (place < bytes.size) {
            val first = bytes[place].toInt() and 0xFF
            val length = sequenceLength(bytes, place)
            when {
                first < 0x80 -> into.take(first.toChar())
                length == 0 -> {
                    invalidCount += 1
                    into.take('\uFFFD')
                }
                else -> {
                    multiByteCount += 1
                    take(codePoint(bytes, place, length), into)
                }
            }
            place += maxOf(length, 1)
        }
    }

    private fun take(codePoint: Int, into: TakenText) {
        if (Character.isBmpCodePoint(codePoint)) {
            into.take(codePoint.toChar())
        } else {
            into.take(Character.highSurrogate(codePoint))
            into.take(Character.lowSurrogate(codePoint))
        }
    }

    /** A sequence of more than one byte, by its first: how long it is, and what its second byte may be. */
    private class Shape(val length: Int, val second: IntRange)

    /**
     * The sequence a first byte begins; `null` for a byte that begins none. The second byte's range keeps out what a
     * shorter sequence could say, the halves of a surrogate pair, and anything past the last character there is.
     */
    private fun shape(first: Int): Shape? = when (first) {
        in 0xC2..0xDF -> Shape(2, 0x80..0xBF)
        0xE0 -> Shape(3, 0xA0..0xBF)
        0xED -> Shape(3, 0x80..0x9F)
        in 0xE1..0xEF -> Shape(3, 0x80..0xBF)
        0xF0 -> Shape(4, 0x90..0xBF)
        0xF4 -> Shape(4, 0x80..0x8F)
        in 0xF1..0xF3 -> Shape(4, 0x80..0xBF)
        else -> null
    }

    /** How many bytes the well-formed sequence at [place] takes; 1 for a plain letter, 0 where none begins. */
    private fun sequenceLength(bytes: ByteArray, place: Int): Int {
        val first = bytes[place].toInt() and 0xFF
        if (first < 0x80) return 1
        val shape = shape(first)?.takeIf { place + it.length <= bytes.size } ?: return 0
        if (bytes[place + 1].toInt() and 0xFF !in shape.second) return 0
        for (offset in 2 until shape.length) {
            if (bytes[place + offset].toInt() and 0xFF !in 0x80..0xBF) return 0
        }
        return shape.length
    }

    private fun codePoint(bytes: ByteArray, place: Int, length: Int): Int {
        var value = (bytes[place].toInt() and 0xFF) and (0xFF shr (length + 1))
        for (offset in 1 until length) value = (value shl 6) or (bytes[place + offset].toInt() and 0x3F)
        return value
    }
}
