package app.hearth.settings

// Moving between the list of settings and the pages it leads to, and the app lock's switch.

/** Opens the profile page. */
fun SettingsPresenter.profileAction() {
    profileErrorState.value = null
    pageState.value = SettingsPageKind.PROFILE
}

/** Opens the welcome tour over the settings, from its first page. */
fun SettingsPresenter.tourAction() {
    delegate?.settingsPresenterDidRequestTour()
}

/** Opens the memory page. */
fun SettingsPresenter.memoryAction() {
    // How the last tidying went is not said again.
    memoryTidier.reset()
    pageState.value = SettingsPageKind.MEMORY
}

/** Opens the saved prompts page. */
fun SettingsPresenter.promptsAction() {
    pageState.value = SettingsPageKind.PROMPTS
}

/** Opens the personas page. */
fun SettingsPresenter.personasAction() {
    pageState.value = SettingsPageKind.PERSONAS
}

/** Opens the web search page. */
fun SettingsPresenter.webSearchAction() {
    pageState.value = SettingsPageKind.WEB_SEARCH
}

/** Opens the voice page. With no speech server there is nothing to choose, and its row cannot be tapped. */
fun SettingsPresenter.voiceAction() {
    if (settings.value.speechUrl == null) return
    pageState.value = SettingsPageKind.VOICE
}

/** Opens the pictures page. */
fun SettingsPresenter.picturesAction() {
    pageState.value = SettingsPageKind.PICTURES
}

/** Opens the notifications page. */
fun SettingsPresenter.notificationsAction() {
    pageState.value = SettingsPageKind.NOTIFICATIONS
}

/** Opens the servers page, noting the chat server's address so that leaving can tell whether it changed. */
fun SettingsPresenter.serversAction() {
    serversOpenedWith = settings.value.ollamaAddress
    serversActedOn = settings.value.ollamaUrl.orEmpty()
    // The key for the cloud plan is never read into the page, and one half typed earlier is not kept.
    cloudKeyDraftState.value = ""
    cloudKeySaveFailedState.value = false
    pageState.value = SettingsPageKind.SERVERS
}

/**
 * Goes back: from the task editor to the tasks, unsaved, from one cloud provider to the list of them, from a page to
 * the list of settings, and from the list out of the settings. Tasks reached from the chat's composer go straight back
 * to the chat. What was typed on the page is kept on the way. A task with changes is not left unsaved without asking: the user is asked whether to discard
 * them, and nothing moves until they answer.
 */
fun SettingsPresenter.backAction() {
    val page = pageState.value
    if (page == SettingsPageKind.TASK && hasUnsavedTask()) {
        taskDiscardState.value = true
        return
    }
    if (page == SettingsPageKind.MAIN) return doneAction()
    if (isTaskFromChat && (page == SettingsPageKind.TASK || page == SettingsPageKind.TASKS)) return doneAction()
    leavePage()
    pageState.value = when (page) {
        SettingsPageKind.TASK -> SettingsPageKind.TASKS
        SettingsPageKind.CLOUD_PROVIDER -> SettingsPageKind.CLOUD_PROVIDERS
        else -> SettingsPageKind.MAIN
    }
}

/**
 * Turns the app lock on or off. Turning it on needs the holder of the phone to prove who they are, through
 * [confirm]; turning it off does not, since whoever can see the switch has already unlocked the app.
 */
fun SettingsPresenter.lockAction(isOn: Boolean, confirm: (onResult: (Boolean) -> Unit) -> Unit) {
    if (!isOn) {
        updateAction { it.copy(isLockEnabled = false) }
        return
    }
    confirm { isConfirmed -> if (isConfirmed) updateAction { it.copy(isLockEnabled = true) } }
}

/**
 * What leaving the page showing does: the hub address typed on the sync page is kept, and a chat server address
 * changed on the servers page is tested, now that the typing is over, and what another server's model read for
 * searching by meaning is deleted. A task being drafted is let go of, and so is a cloud provider's key half typed.
 */
internal fun SettingsPresenter.leavePage() {
    when (pageState.value) {
        SettingsPageKind.SYNC -> syncAddressAction()
        SettingsPageKind.SERVERS -> {
            val opened = serversOpenedWith
            serversOpenedWith = null
            if (opened != null && opened != settings.value.ollamaAddress) testConnectionAction()
            // The index of what the chats mean was made by the server the address led to before.
            chatServerEditedAction()
            serversActedOn = null
        }
        // A key half typed does not outlive the page it was typed on.
        SettingsPageKind.CLOUD_PROVIDER -> clearCloudProviderForm()
        SettingsPageKind.CLOUD_PROVIDERS,
        SettingsPageKind.MAIN, SettingsPageKind.PROFILE, SettingsPageKind.MEMORY, SettingsPageKind.PROMPTS, SettingsPageKind.PERSONAS,
        SettingsPageKind.WEB_SEARCH, SettingsPageKind.MEANING_SEARCH, SettingsPageKind.TASKS, SettingsPageKind.TASK, SettingsPageKind.VOICE,
        SettingsPageKind.PICTURES, SettingsPageKind.NOTIFICATIONS -> Unit
    }
    taskDraftState.value = null
    taskOpenedDraft = null
    taskDiscardState.value = false
}
