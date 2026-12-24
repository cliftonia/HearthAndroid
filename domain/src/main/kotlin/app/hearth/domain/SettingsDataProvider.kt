package app.hearth.domain

import app.hearth.data.FileStoreService
import java.io.File

/** Where the settings are kept between launches, as text the store encodes and decodes. */
class SettingsDataProvider(
    /** The saved text, or `null` when nothing has been saved yet. */
    val load: suspend () -> String?,
    val save: suspend (String) -> Unit,
    /** Removes the saved text, so that the next launch finds none. */
    val clear: suspend () -> Unit = {},
) {
    companion object {
        private const val FILE_NAME = "settings.json"

        /**
         * Settings kept as one JSON file, on the device only, read and written off the main thread. A save is
         * written beside the file and moved into place, so a crash part way leaves the settings as they were.
         */
        fun live(directory: File): SettingsDataProvider {
            val store = FileStoreService(directory)
            return SettingsDataProvider(
                load = { store.load(FILE_NAME) },
                save = { text -> store.save(text, FILE_NAME) },
                clear = { store.delete(FILE_NAME) },
            )
        }
    }
}
