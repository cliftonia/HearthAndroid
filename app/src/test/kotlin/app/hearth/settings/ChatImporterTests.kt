package app.hearth.settings

import app.hearth.domain.ChatImportError
import app.hearth.domain.ChatImportErrorKind
import app.hearth.domain.ChatImportOutcome
import app.hearth.shared.Outcome
import java.io.IOException
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Bringing chats in from the settings: one file at a time, and how it went said beneath the row. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatImporterTests {
    @Test
    fun `a picked file is read, and how many chats came in is said`() = runTest {
        val asked = mutableListOf<String>()
        val outcome = ChatImportOutcome(importedCount = 3, alreadyHereCount = 2)
        val subject = ChatImporter(this) {
            asked += it
            outcome
        }

        subject.importAction(ADDRESS)
        assertEquals(Outcome.Checking, subject.status.value)
        advanceUntilIdle()

        assertEquals(listOf(ADDRESS), asked)
        assertEquals(Outcome.Succeeded(outcome), subject.status.value)
    }

    @Test
    fun `a file that is refused says why, and any other failure reads as a file that could not be read`() = runTest {
        ChatImportErrorKind.entries.forEach { kind ->
            val subject = ChatImporter(this) { throw ChatImportError(kind) }
            subject.importAction(ADDRESS)
            advanceUntilIdle()
            assertEquals(Outcome.Failed(kind), subject.status.value)
        }
        val broken = ChatImporter(this) { throw IOException("gone") }
        broken.importAction(ADDRESS)
        advanceUntilIdle()
        assertEquals(Outcome.Failed(ChatImportErrorKind.UNREADABLE_FILE), broken.status.value)
    }

    @Test
    fun `one file is read at a time, and leaving the settings forgets how it went only once it has ended`() = runTest {
        val held = CompletableDeferred<Unit>()
        var askedCount = 0
        val subject = ChatImporter(this) {
            askedCount += 1
            held.await()
            ChatImportOutcome(importedCount = 1)
        }

        subject.importAction(ADDRESS)
        runCurrent()
        subject.importAction(ADDRESS)
        subject.pickerUnavailableAction()
        subject.reset()
        assertEquals(Outcome.Checking, subject.status.value)
        held.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, askedCount)
        assertEquals(Outcome.Succeeded(ChatImportOutcome(importedCount = 1)), subject.status.value)
        subject.reset()
        assertEquals(Outcome.Idle, subject.status.value)
    }

    @Test
    fun `a phone with no app to pick a file with says the file could not be read`() = runTest {
        val subject = ChatImporter(this) { ChatImportOutcome(importedCount = 0) }

        subject.pickerUnavailableAction()

        assertEquals(Outcome.Failed(ChatImportErrorKind.UNREADABLE_FILE), subject.status.value)
    }

    private companion object {
        const val ADDRESS = "content://files/conversations.json"
    }
}
