package app.hearth.voice

import app.hearth.voice.VoiceFixture.Turn
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What a voice conversation does when the app leaves the screen, and what it says of a turn that failed. */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceTurnTests {
    /** A conversation that has opened and is listening. It runs in the background of the test, which ends it. */
    private fun TestScope.opened(): VoiceFixture {
        val fixture = VoiceFixture(backgroundScope)
        fixture.subject.startAction(isMicrophoneAllowed = true)
        runCurrent()
        return fixture
    }

    @Test
    fun `the app leaving the screen mutes the conversation, and it stays muted until the user unmutes it`() = runTest {
        val fixture = opened()
        assertEquals(VoiceStateKind.LISTENING, fixture.subject.viewModel.value.state)

        fixture.subject.backgroundedAction()
        runCurrent()
        assertEquals(VoiceStateKind.MUTED, fixture.subject.viewModel.value.state)
        // Nothing is listening: what is said now goes nowhere, and leaving again does not lift the mute.
        fixture.say("Is anyone there?")
        fixture.subject.backgroundedAction()
        runCurrent()
        assertEquals(VoiceStateKind.MUTED, fixture.subject.viewModel.value.state)
        // The screen asks to start again as the app comes back; the mute holds.
        fixture.subject.startAction(true)
        runCurrent()
        fixture.say("Still there?")
        runCurrent()
        assertEquals(VoiceStateKind.MUTED, fixture.subject.viewModel.value.state)
        assertTrue(fixture.turns.isEmpty())

        fixture.subject.muteAction()
        runCurrent()
        fixture.say("What is this?")
        runCurrent()
        assertEquals(listOf(Turn("What is this?", null)), fixture.turns)
    }

    @Test
    fun `a turn that failed is said so while the phone listens again, until the next turn`() = runTest {
        val fixture = opened()
        fixture.isTurnFailing = true

        fixture.say("What is this?")
        runCurrent()

        assertEquals(VoiceStateKind.LISTENING, fixture.subject.viewModel.value.state)
        assertEquals(VoiceFailureKind.REPLY_FAILED, fixture.subject.viewModel.value.failure)
        assertTrue(fixture.spoken.isEmpty())

        fixture.isTurnFailing = false
        fixture.say("And now?")
        runCurrent()

        assertNull(fixture.subject.viewModel.value.failure)
        assertEquals(listOf("It is a mug."), fixture.spoken)
    }
}
