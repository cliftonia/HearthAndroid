package app.hearth

import app.hearth.domain.ConversationId
import app.hearth.tags.TagsPresenterDelegate

// The sheets that rise over everything, and the tags sheet among them: asked for from a chat's menu in the list or
// from the open chat's own, and closed by itself.

/** The sheets that have to do with projects and tags. Only one shows at a time, and one may give way to another. */
enum class ProjectSheetKind {
    /** The sheet that makes or edits a project. */
    EDITOR,

    /** The sheet that chooses a project for a chat. */
    PICKER,

    /** The sheet that adds and removes a chat's tags. */
    TAGS,
}

/**
 * Has the chat list and the open chat ask the coordinator for the tags sheet, each through the closure it is given,
 * and the sheet tell it when to close.
 */
internal fun AppCoordinator.connectTags() {
    drawer.onTagsRequested = ::presentTags
    chat.onTagsRequested = ::presentTags
    tags.delegate = object : TagsPresenterDelegate {
        // Whatever else has come up since the sheet asked to close stays up.
        override fun tagsPresenterDidFinish() {
            if (projectSheetState.value == ProjectSheetKind.TAGS) projectSheetState.value = null
        }
    }
}

/** Opens the sheet that adds and removes a chat's tags. */
private fun AppCoordinator.presentTags(id: ConversationId) {
    tags.begin(id)
    projectSheetState.value = ProjectSheetKind.TAGS
}
