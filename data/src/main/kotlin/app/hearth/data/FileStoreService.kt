package app.hearth.data

import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Keeps named pieces of text as files in one directory. */
class FileStoreService(private val directory: File) {

    /**
     * Held for each write and removal, and taken before the work moves to another thread, so that they land in the
     * order they were asked for. Two saves of one name would otherwise share its temporary file, and the earlier
     * could be the one left on disk.
     */
    private val writes = Mutex()

    /** Writes the text under the name, replacing whatever was there. */
    suspend fun save(text: String, name: String) = writes.withLock { write(text, name) }

    /**
     * Writes under the name the text that [encode] gives, replacing whatever was there. The text is made off the
     * caller's thread, and only once this save's turn has come: its place among the writes and removals is taken
     * when it is asked for, so a save that takes long to encode is still not overtaken by one asked for after it.
     */
    suspend fun saveEncoded(name: String, encode: () -> String) = writes.withLock {
        write(withContext(Dispatchers.Default) { encode() }, name)
    }

    private suspend fun write(text: String, name: String) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        // Written beside the target and moved into place, so a crash never leaves half a file.
        val temporary = File(directory, "$name.tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(File(directory, name))) {
            File(directory, name).writeText(text)
            temporary.delete()
        }
    }

    /** Writes the bytes under the name, replacing whatever was there. */
    suspend fun saveBytes(bytes: ByteArray, name: String) = writes.withLock {
        withContext(Dispatchers.IO) {
            directory.mkdirs()
            val temporary = File(directory, "$name.tmp")
            temporary.writeBytes(bytes)
            if (!temporary.renameTo(File(directory, name))) {
                File(directory, name).writeBytes(bytes)
                temporary.delete()
            }
        }
    }

    /** The bytes of the file of that name, or `null` if there is none. */
    suspend fun loadBytes(name: String): ByteArray? = withContext(Dispatchers.IO) {
        File(directory, name).takeIf { it.isFile }?.readBytes()
    }

    /** The text of every file in the directory, in no particular order. Files that were set aside are left out. */
    suspend fun loadAll(): List<String> = withContext(Dispatchers.IO) {
        directory.listFiles { file -> file.isFile && !file.name.endsWith(".tmp") && !file.name.endsWith(CORRUPT_SUFFIX) }
            ?.map { it.readText() }
            .orEmpty()
    }

    /** The text of the file of that name, or `null` if there is none. */
    suspend fun load(name: String): String? = withContext(Dispatchers.IO) {
        File(directory, name).takeIf { it.isFile }?.readText()
    }

    /**
     * Moves a file that can no longer be read out of the way, keeping what is in it under the same name with
     * `.corrupt` added. An earlier copy set aside under that name is replaced. Returns whether it was moved.
     */
    suspend fun setAside(name: String): Boolean = writes.withLock {
        withContext(Dispatchers.IO) {
            val kept = File(directory, name + CORRUPT_SUFFIX)
            kept.delete()
            File(directory, name).renameTo(kept)
        }
    }

    /** Removes the file of that name; nothing happens if there is none. */
    suspend fun delete(name: String) = writes.withLock {
        withContext(Dispatchers.IO) {
            File(directory, name).delete()
            Unit
        }
    }

    /**
     * Removes every file in the directory, those set aside and half written included. Nothing happens if there
     * are none; a file that will not go is a failure.
     */
    suspend fun deleteAll() = writes.withLock {
        // Waits its turn behind every write asked for before it, so that none of them lands after the erasing.
        withContext(Dispatchers.IO) {
            directory.listFiles()?.forEach { file ->
                if (!file.deleteRecursively()) throw IOException("A file could not be removed")
            }
            Unit
        }
    }

    private companion object {
        /** Ends the name of a file that was set aside. */
        const val CORRUPT_SUFFIX = ".corrupt"
    }
}
