package app.hearth.domain

import java.io.IOException

/**
 * Reads the chats, projects, memories and scheduled tasks saved on this device, once, as the app starts. Each store is read on its
 * own, so that one that cannot be read does not keep the others empty.
 *
 * @param local What is kept on this device alone and never synced (the saved prompts, the personas), by name. Each
 *   is one small file and is read first, with the memories, so that none of them waits behind the chats, which can
 *   be many. One that cannot be read is logged and holds nothing back: sync never weighs it.
 * @param log Told which store could not be read, and the kind of failure only.
 */
class SavedDataLoader(
    private val conversations: ConversationStore,
    private val projects: ProjectStore,
    private val memories: MemoryStore,
    private val tasks: TaskStore,
    private val local: Map<String, suspend () -> Unit> = emptyMap(),
    private val log: (String) -> Unit = {},
) {
    /**
     * Reads every store and returns whether all of them were read. Sync waits for that, so that what arrives from the
     * hub is never weighed against a list that only looks empty.
     */
    suspend fun load(): Boolean {
        local.forEach { (name, load) -> read(name, load) }
        val results = listOf(
            read("memories") { memories.load() },
            read("chats") { conversations.load() },
            read("projects") { projects.load() },
            read("scheduled tasks") { tasks.load() },
        )
        return results.all { it }
    }

    private suspend fun read(name: String, load: suspend () -> Unit): Boolean = try {
        load()
        true
    } catch (failure: IOException) {
        log("Loading the saved $name failed: ${failure.javaClass.simpleName}")
        false
    }
}
