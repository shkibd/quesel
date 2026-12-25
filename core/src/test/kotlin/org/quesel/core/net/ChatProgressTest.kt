package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.quesel.core.net.ChatProgress.State

class ChatProgressTest {
    private fun answers(vararg text: String) = text.map { PageOverview("", it, "", emptyList()) }

    @Test
    fun anAnswerIsDoneWhenItStopsGrowing() {
        val chat = ChatProgress(0)
        assertEquals(State.WAITING, chat.step(emptyList(), 500))
        assertEquals(State.WAITING, chat.step(answers(""), 1_000))
        assertEquals(State.WRITING, chat.step(answers("A"), 2_000))
        assertEquals(State.WRITING, chat.step(answers("A tower"), 5_900))
        assertEquals(State.WRITING, chat.step(answers("A tower"), 5_900 + ChatProgress.QUIET_MS))
        assertEquals(State.DONE, chat.step(answers("A tower"), 5_901 + ChatProgress.QUIET_MS))
    }

    @Test
    fun aPageThatNeverAnswersIsLost() {
        val chat = ChatProgress(1_000)
        assertEquals(State.WAITING, chat.step(emptyList(), 1_000 + ChatProgress.PATIENCE_MS))
        assertEquals(State.LOST, chat.step(emptyList(), 1_001 + ChatProgress.PATIENCE_MS))
    }

    @Test
    fun aFollowUpWaitsForItsOwnAnswer() {
        val chat = ChatProgress(0)
        chat.step(answers("First"), 1_000)
        assertEquals(State.DONE, chat.step(answers("First"), 20_000))
        chat.ask("how tall", 20_000)
        assertEquals(State.WAITING, chat.step(answers("First"), 21_000))
        assertEquals(State.WAITING, chat.step(answers("First", ""), 22_000))
        assertEquals(State.WRITING, chat.step(answers("First", "44 m"), 23_000))
        assertNull(chat.question(0))
        assertEquals("how tall", chat.question(1))
    }

    @Test
    fun turnsAskedOnThePageItselfAreFollowed() {
        val chat = ChatProgress(0)
        chat.step(answers("First"), 1_000)
        assertEquals(State.WRITING, chat.step(answers("First", "Second", "Third"), 90_000))
        assertNull(chat.question(2))
        chat.ask("more", 95_000)
        assertEquals("more", chat.question(3))
    }

    /** Coming back to a finished conversation must not count the time away. */
    @Test
    fun aRestartReadsAgain() {
        val chat = ChatProgress(0)
        chat.step(answers("First"), 1_000)
        chat.restart(100_000)
        assertEquals(State.WRITING, chat.step(answers("First"), 100_300))
    }
}
