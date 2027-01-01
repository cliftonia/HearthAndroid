package app.hearth.domain

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

// The index of passages as it is kept in a file, beside the chats' index and in the same manner.
//
//     "HPI2"                              4 bytes, what the file is and the version of this layout
//     vector length                       UInt32
//     model name                          UInt32 count, then that many bytes of UTF-8
//     server                              UInt64: what the chat server's address comes to, never the address
//     file count                          UInt32
//     for each reference file:
//         document identifier             16 bytes
//         fingerprint of its text         UInt64
//         passage count                   UInt32, how many passages the text is cut into
//         read count                      UInt32, how many of them, from the first, have a vector
//         vectors                         read count × vector length signed bytes
//
// Every number is little-endian; an identifier is its sixteen bytes in the order they are written as text. A file
// that is cut short, runs on, or is not one of these, is read as no index at all, and so is one whose counts cannot
// be: more passages read than there are, or more vectors than the rest of the file holds. So is a file of the first
// version, "HPI1", the iPhone app's layout before the server was kept: which server made it cannot be told.

/** What a file of this layout begins with. */
private val magic = "HPI2".toByteArray(Charsets.US_ASCII)

/** The index as the bytes of its file. */
internal fun PassageIndex.fileBytes(): ByteArray {
    val name = model.toByteArray(Charsets.UTF_8)
    val filesSize = files.values.sumOf { file -> IDENTIFIER_SIZE + LONG_SIZE + SHORT_SIZE + SHORT_SIZE + file.length.toLong() }
    val headerSize = magic.size + SHORT_SIZE + SHORT_SIZE + name.size + LONG_SIZE + SHORT_SIZE
    val buffer = ByteBuffer.allocate(Math.toIntExact(headerSize + filesSize)).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put(magic).putInt(dimension).putInt(name.size).put(name).putLong(server).putInt(files.size)
    for ((id, file) in files) {
        buffer.putIdentifier(id).putLong(file.fingerprint).putInt(file.passageCount)
        buffer.putInt(if (dimension > 0) file.length / dimension else 0).put(file.vectors, 0, file.length)
    }
    return buffer.array()
}

/** Reads the bytes of a file; `null` for anything but a whole index of this layout. */
internal fun passageIndex(fileBytes: ByteArray): PassageIndex? {
    val reader = MeaningFileReader(fileBytes)
    if (reader.bytes(magic.size)?.contentEquals(magic) != true) return null
    val dimension = reader.count() ?: return null
    val name = reader.count()?.let(reader::bytes) ?: return null
    val server = reader.long() ?: return null
    val fileCount = reader.count() ?: return null
    val files = LinkedHashMap<UUID, PassageIndex.File>()
    repeat(fileCount) {
        val id = reader.identifier() ?: return null
        files[id] = reader.passageFile(dimension) ?: return null
    }
    return if (reader.isAtEnd) PassageIndex(String(name, Charsets.UTF_8), server, dimension, files) else null
}

/** What was read of one file, after its identifier. */
private fun MeaningFileReader.passageFile(vectorLength: Int): PassageIndex.File? {
    val fingerprint = long() ?: return null
    val passageCount = count() ?: return null
    val readCount = count() ?: return null
    // Passages read without a vector's length to read them by are no reading at all.
    if (readCount > passageCount || (readCount > 0 && vectorLength == 0)) return null
    val vectors = bytes(readCount, vectorLength) ?: return null
    return PassageIndex.File(fingerprint, passageCount, vectors)
}
