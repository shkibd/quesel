package org.quesel.core.work

import java.util.concurrent.CompletableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadlineAnswerTest {
    private var now = 0L
    private val deadline = 5_000L
    private val delivered = ArrayList<String?>()
    private val answer = DeadlineAnswer<String>({ now }, deadline) { delivered += it }

    private fun attach(future: CompletableFuture<String>) {
        future.whenComplete { value, error ->
            if (error == null && value != null) answer.complete(value) else answer.fail()
        }
    }

    @Test
    fun aPermanentlyIncompleteFutureTimesOutOnceAndIgnoresALateSuccess() {
        val future = CompletableFuture<String>()
        attach(future)
        now = deadline
        assertTrue(answer.expire())
        assertEquals(listOf<String?>(null), delivered)
        assertFalse(answer.expire())
        future.complete("late")
        assertFalse(answer.complete("late"))
        assertEquals(listOf<String?>(null), delivered)
    }

    @Test
    fun aCompletionAfterTheDeadlineTimesOutEvenBeforeExpireRuns() {
        val future = CompletableFuture<String>()
        attach(future)
        now = deadline + 1
        future.complete("late")
        assertEquals(listOf<String?>(null), delivered)
        assertFalse(answer.expire())
        assertFalse(answer.complete("later"))
        assertEquals(1, delivered.size)
    }

    @Test
    fun aSuccessBeforeTheDeadlineDeliversOnce() {
        val future = CompletableFuture<String>()
        attach(future)
        now = 100L
        future.complete("ok")
        assertEquals(listOf<String?>("ok"), delivered)
        assertFalse(answer.complete("again"))
        assertFalse(answer.expire())
        assertFalse(answer.fail())
    }

    @Test
    fun aFailureBeforeTheDeadlineIsTerminal() {
        val future = CompletableFuture<String>()
        attach(future)
        now = 100L
        future.completeExceptionally(IllegalStateException("failed"))
        assertEquals(listOf<String?>(null), delivered)
        assertFalse(answer.complete("late"))
        assertFalse(answer.expire())
    }
}
