package app.hearth.domain

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

// The index of meanings as it is kept in a file: bytes, not text, since it is almost all numbers.
//
//     "HMI3"                              4 bytes, what the file is and the version of this layout
//     vector length                       UInt32
//     model name                          UInt32 count, then that many bytes of UTF-8
//     server                              UInt64: what the chat server's address comes to, never the address
//     chat count                          UInt32
//     for each chat:
//         chat identifier                 16 bytes
//         stamp                           8 bytes: the chat's `modifiedAt`, in milliseconds
//         message count                   UInt32
//         for each message:               its identifier, 16 bytes, and its fingerprint, UInt64
//         vectors                         message count × vector length signed bytes
//
// Every number is little-endian; an identifier is its sixteen bytes in the order they are written as text. A file
// that is cut short, runs on, or is not one of these, is read as no index at all. So is a file that begins "HMI1",
// the iPhone app's layout before a model's task prefix (`EmbeddingModelRule.prefixes`) was put before each text, or
// "HMI2", the layout before the server was kept: which server made such a file cannot be told.
// The layout is the iPhone app's but for the stamp, which there is the bits of a date: the file is this device's
// alone, and is never synced or exported.

/** What a file of this layout begins with. */
private val magic = "HMI3".toByteArray(Charsets.US_ASCII)

/** How many bytes an identifier, a number of 32 bits and a number of 64 bits take. */
internal const val IDENTIFIER_SIZE = 16
internal const val SHORT_SIZE = 4
internal const val LONG_SIZE = 8

/** The index as the bytes of its file. */
internal fun MeaningIndex.fileBytes(): ByteArray {
    val name = model.toByteArray(Charsets.UTF_8)
    val chatsSize = chats.values.sumOf { chat ->
        IDENTIFIER_SIZE + LONG_SIZE + SHORT_SIZE + chat.messageIds.size.toLong() * (IDENTIFIER_SIZE + LONG_SIZE) + chat.vectors.size
    }
    val headerSize = magic.size + SHORT_SIZE + SHORT_SIZE + name.size + LONG_SIZE + SHORT_SIZE
    val buffer = ByteBuffer.allocate(Math.toIntExact(headerSize + chatsSize)).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put(magic).putInt(dimension).putInt(name.size).put(name).putLong(server).putInt(chats.size)
    for ((id, chat) in chats) {
        buffer.putIdentifier(id).putLong(chat.modifiedAt).putInt(chat.messageIds.size)
        chat.messageIds.forEachIndexed { place, messageId -> buffer.putIdentifier(messageId).putLong(chat.fingerprints[place]) }
        buffer.put(chat.vectors)
    }
    return buffer.array()
}

/** Reads the bytes of a file; `null` for anything but a whole index of this layout. */
internal fun meaningIndex(fileBytes: ByteArray): MeaningIndex? {
    val reader = MeaningFileReader(fileBytes)
    if (reader.bytes(magic.size)?.contentEquals(magic) != true) return null
    val dimension = reader.count() ?: return null
    val name = reader.count()?.let(reader::bytes) ?: return null
    val server = reader.long() ?: return null
    val chatCount = reader.count() ?: return null
    val chats = LinkedHashMap<UUID, MeaningIndex.Chat>()
    repeat(chatCount) {
        val id = reader.identifier() ?: return null
        chats[id] = reader.chat(dimension) ?: return null
    }
    return if (reader.isAtEnd) MeaningIndex(String(name, Charsets.UTF_8), server, dimension, chats) else null
}

/**
 * Reads a file of an index, the chats' or the passages' (`PassageIndexFile.kt`), from its beginning, giving `null`
 * once it asks for more than is there.
 */
internal class MeaningFileReader(bytes: ByteArray) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    val isAtEnd: Boolean get() = !buffer.hasRemaining()

    /** The next bytes, as many as asked for. */
    fun bytes(count: Int): ByteArray? = if (count < 0 || buffer.remaining() < count) null else ByteArray(count).also { buffer.get(it) }

    /**
     * The next bytes, [count] times [size] of them. The product is worked out as a number of 64 bits and weighed
     * against what is left of the file before anything is set aside for it, so that no count a file claims can come
     * out as a small number, or ask for more memory than the file is long.
     */
    fun bytes(count: Int, size: Int): ByteArray? {
        if (count < 0 || size < 0) return null
        val total = count.toLong() * size
        return if (total > buffer.remaining()) null else bytes(total.toInt())
    }

    /** The next number of 32 bits, as a count of things: `null` for one too large to be one. */
    fun count(): Int? = if (buffer.remaining() < SHORT_SIZE) null else buffer.getInt().takeIf { it >= 0 }

    /** The next number of 64 bits. */
    fun long(): Long? = if (buffer.remaining() < LONG_SIZE) null else buffer.getLong()

    fun identifier(): UUID? {
        if (buffer.remaining() < IDENTIFIER_SIZE) return null
        // An identifier's bytes stand in the order they are written as text, whatever the order of the numbers.
        val text = buffer.slice().order(ByteOrder.BIG_ENDIAN)
        buffer.position(buffer.position() + IDENTIFIER_SIZE)
        return UUID(text.getLong(), text.getLong())
    }

    /** What was read of one chat, after its identifier. */
    fun chat(vectorLength: Int): MeaningIndex.Chat? {
        val stamp = long() ?: return null
        val count = count() ?: return null
        // A count the rest of the file cannot hold is not believed, so that nothing is set aside for it.
        if (count.toLong() * (IDENTIFIER_SIZE + LONG_SIZE + vectorLength) > buffer.remaining()) return null
        val messageIds = ArrayList<UUID>(count)
        val fingerprints = LongArray(count)
        for (place in 0 until count) {
            messageIds += identifier() ?: return null
            fingerprints[place] = long() ?: return null
        }
        val vectors = bytes(count, vectorLength) ?: return null
        return MeaningIndex.Chat(stamp, messageIds, fingerprints, vectors)
    }
}

/** Adds an identifier as its sixteen bytes, in the order they are written as text. */
internal fun ByteBuffer.putIdentifier(id: UUID): ByteBuffer {
    order(ByteOrder.BIG_ENDIAN).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
    return order(ByteOrder.LITTLE_ENDIAN)
}
