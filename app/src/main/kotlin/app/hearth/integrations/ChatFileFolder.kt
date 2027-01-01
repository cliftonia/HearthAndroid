package app.hearth.integrations

import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The folder a chat's file waits in to be shared, and the keeping of it: only the latest file is there, alone in a
 * folder with a name made up for it, so that the address one app was lent never leads to a later file.
 *
 * It knows files and nothing else of the phone, so its care is tested without one.
 *
 * @param folder Where shared files wait. It must lie inside what the app's file provider may lend.
 */
internal class ChatFileFolder(private val folder: File) {

    /** Empties the folder and makes room in it for a file of the given name, which is not yet written. */
    fun newFile(name: String): File {
        folder.deleteRecursively()
        val own = File(folder, UUID.randomUUID().toString())
        if (!own.mkdirs()) throw IOException("The folder for the file could not be made")
        val file = File(own, name)
        // The name was made safe where it was made; a name that still led out of its folder is refused here.
        if (file.canonicalFile.parentFile != own.canonicalFile) {
            own.deleteRecursively()
            throw IOException("The file's name leads out of its folder")
        }
        return file
    }

    /** Removes a file that [newFile] made room for, with the folder made up for it. */
    fun remove(file: File) {
        file.parentFile?.takeIf { it.parentFile == folder }?.deleteRecursively()
    }

    /** Removes the file an address leads to, if the address is one of this folder's. Any other address removes nothing. */
    fun remove(address: String) {
        val own = ownFolder(address) ?: return
        File(folder, own).deleteRecursively()
    }

    companion object {
        /** The name made up for the folder of one file. */
        private val OWN_FOLDER = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        /** The made-up folder a file's address names: the last part but one. `null` if that is no name this makes up. */
        fun ownFolder(address: String): String? =
            address.substringBeforeLast('/', "").substringAfterLast('/').takeIf { OWN_FOLDER.matches(it) }
    }
}
