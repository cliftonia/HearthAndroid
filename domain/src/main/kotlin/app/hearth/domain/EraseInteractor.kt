package app.hearth.domain

/** Erases everything the app keeps on the device, leaving it as it was on first launch. */
class EraseInteractor(
    private val stores: Stores,
    /** Takes down any notifications the app has posted, which may quote a chat that is about to go. */
    private val removeNotifications: suspend () -> Unit = {},
    /**
     * Removes what the app keeps outside the stores: a photo taken for a message, a picture lent to another app,
     * a file that was set aside because it could not be read.
     */
    private val removeLeftovers: suspend () -> Unit = {},
    /**
     * Stops any sync under way, turns sync off and forgets everything it knew, so that nothing erased here is ever
     * deleted from the hub or from another device.
     */
    private val stopSync: suspend () -> Unit = {},
    /** The cloud providers, whose keys and custom address go with the rest; `null` where there are none to forget. */
    private val cloudProviders: CloudProviderStore? = null,
    /** The index that chats are searched by meaning with; `null` where there is none to delete. */
    private val meaningSearch: MeaningSearchStore? = null,
) {
    /** Everything that holds something of the user's. */
    class Stores(
        val conversations: ConversationStore,
        val projects: ProjectStore,
        val memories: MemoryStore,
        val profile: ProfileStore,
        val settings: SettingsStore,
        val tasks: TaskStore,
        /** The saved prompts, which go with the rest. */
        val prompts: PromptStore,
        /** The personas, which go with the rest. Chats that used one go too, and their copies with them. */
        val personas: PersonaStore,
    )

    /**
     * Erases the cloud providers' keys, the index of what the chats mean, the chats, the projects, the memories, the saved prompts,
     * the personas, the scheduled tasks, the profile photo and the saved settings, server addresses included, each through the
     * store that keeps it. This device only:
     * sync is stopped and turned off first, and no deletion is sent anywhere.
     *
     * The settings go last: if anything before them cannot be erased the failure is passed on with the settings,
     * and whatever else is left, still in place to try again.
     */
    suspend fun eraseAll() {
        removeNotifications()
        stopSync()
        cloudProviders?.reset()
        // Before the chats go, so that none of them is read again while the setting that is about to go still says to.
        meaningSearch?.erase()
        stores.conversations.deleteAll()
        stores.projects.deleteAll()
        stores.memories.eraseAll()
        stores.prompts.eraseAll()
        stores.personas.eraseAll()
        stores.tasks.deleteAll()
        stores.profile.removePhoto()
        removeLeftovers()
        stores.settings.reset()
        // Again, for whatever a reading that was ending as the chats went may have left behind.
        meaningSearch?.erase()
    }
}
