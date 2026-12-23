package app.hearth.chat

import app.hearth.R
import kotlin.test.assertEquals
import org.junit.Test

/** The words in the empty composer, and what the plus button's menu offers. */
class ComposerPlaceholderTests {
    @Test
    fun `at rest the composer mentions holding to talk`() {
        assertEquals(R.string.composer_placeholder_resting, composerPlaceholder(ComposerPlaceholderState()))
        assertEquals(R.string.composer_placeholder_reply, composerPlaceholder(ComposerPlaceholderState(hasMessages = true)))
    }

    @Test
    fun `opened out it asks how it can help, and for a reply once the chat has begun`() {
        assertEquals(R.string.composer_placeholder_writing_new, composerPlaceholder(ComposerPlaceholderState(isExpanded = true)))
        assertEquals(R.string.composer_placeholder_writing_reply, composerPlaceholder(ComposerPlaceholderState(isExpanded = true, hasMessages = true)))
    }

    @Test
    fun `research and picture mode keep their own words, at rest and opened out`() {
        listOf(false, true).forEach { isExpanded ->
            val state = ComposerPlaceholderState(isExpanded = isExpanded, hasMessages = true)
            assertEquals(R.string.research_placeholder, composerPlaceholder(state.copy(isResearchChosen = true)))
            assertEquals(R.string.picture_placeholder, composerPlaceholder(state.copy(isPictureMode = true)))
            assertEquals(R.string.picture_follow_up_placeholder, composerPlaceholder(state.copy(isPictureMode = true, hasPicture = true)))
            assertEquals(R.string.picture_change_placeholder, composerPlaceholder(state.copy(isPictureMode = true, hasPendingImages = true, hasPicture = true)))
            // Picture mode comes before research.
            assertEquals(R.string.picture_placeholder, composerPlaceholder(state.copy(isPictureMode = true, isResearchChosen = true)))
        }
    }

    @Test
    fun `the menu opens with a few rows and keeps the rest behind More, in order`() {
        assertEquals(
            listOf(
                listOf(AttachmentChoiceKind.CAMERA, AttachmentChoiceKind.PHOTO_LIBRARY, AttachmentChoiceKind.FILE, AttachmentChoiceKind.NEW_PROJECT),
                listOf(AttachmentChoiceKind.PICTURE_MODE),
            ),
            attachmentMenuGroups(hasCamera = true, canMakePictures = true),
        )
        assertEquals(
            listOf(AttachmentChoiceKind.SCHEDULE_TASK, AttachmentChoiceKind.RESEARCH, AttachmentChoiceKind.READ_ALOUD),
            attachmentMenuMore(canResearch = true, canReadAloud = true),
        )
    }

    @Test
    fun `the menu leaves out what cannot be had, and a group left empty`() {
        assertEquals(
            listOf(listOf(AttachmentChoiceKind.PHOTO_LIBRARY, AttachmentChoiceKind.FILE, AttachmentChoiceKind.NEW_PROJECT)),
            attachmentMenuGroups(hasCamera = false, canMakePictures = false),
        )
        assertEquals(listOf(AttachmentChoiceKind.SCHEDULE_TASK), attachmentMenuMore(canResearch = false, canReadAloud = false))
        assertEquals(AttachmentChoiceKind.READ_ALOUD, attachmentMenuMore(canResearch = false, canReadAloud = true).last())
    }
}
