package org.quesel.core.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class CancelScopeTest {
    @Test
    fun cancellingRunsEveryActionOnceAndIsIdempotent() {
        val scope = CancelScope()
        var runs = 0
        scope.onCancel { runs++ }
        scope.onCancel { runs++ }
        scope.cancel()
        scope.cancel()
        assertEquals(2, runs)
        assertTrue(scope.isCancelled)
    }

    @Test
    fun cancellingTheParentCancelsEveryChildIncludingLateOnes() {
        val parent = CancelScope()
        val early = parent.child()
        val sibling = parent.child()
        parent.cancel()
        assertTrue(early.isCancelled)
        assertTrue(sibling.isCancelled)
        assertTrue(parent.child().isCancelled)
    }

    @Test
    fun cancellingAChildLeavesTheParentAndSiblingsRunning() {
        val parent = CancelScope()
        val child = parent.child()
        val sibling = parent.child()
        child.cancel()
        assertTrue(child.isCancelled)
        assertFalse(parent.isCancelled)
        assertFalse(sibling.isCancelled)
    }

    @Test
    fun onCancelRunsAtOnceOnACancelledScope() {
        val scope = CancelScope()
        scope.cancel()
        var ran = false
        scope.onCancel { ran = true }
        assertTrue(ran)
    }

    @Test
    fun removingTheHandleKeepsTheActionFromRunning() {
        val scope = CancelScope()
        var ran = false
        val remove = scope.onCancel { ran = true }
        remove()
        scope.cancel()
        assertFalse(ran)
    }

    @Test
    fun oneFailingActionDoesNotKeepTheOthersQueued() {
        val scope = CancelScope()
        var second = false
        scope.onCancel { throw IllegalStateException("this clean-up failed") }
        scope.onCancel { second = true }
        scope.cancel()
        assertTrue(second)
    }

    @Test
    fun cancellingAnOwnedFutureInterruptsIt() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val task = FutureTask(Callable {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
        })
        val thread = Thread(task)
        thread.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val scope = CancelScope()
        assertEquals(task, scope.own(task))
        scope.cancel()
        assertTrue(task.isCancelled)
        thread.join(5000)
        assertFalse(thread.isAlive)
    }

    @Test
    fun aCancelledChildIsReleasedByItsParent() {
        val parent = CancelScope()
        val child = parent.child()
        child.cancel()
        val field = CancelScope::class.java.getDeclaredField("children").apply { isAccessible = true }
        assertEquals(0, (field.get(parent) as List<*>).size)
    }

    @Test
    fun owningAFinishedFutureDoesNotCancelIt() {
        val finished = RecordingFuture(done = true)
        val running = RecordingFuture(done = false)
        val scope = CancelScope()
        scope.own(finished)
        scope.own(running)
        scope.cancel()
        assertFalse(finished.cancelled)
        assertTrue(running.cancelled)
    }

    @Test
    fun isCancelledIsAVolatileRead() {
        val field = CancelScope::class.java.getDeclaredField("cancelled")
        assertTrue("isCancelled must not take the scope lock", java.lang.reflect.Modifier.isVolatile(field.modifiers))
    }

    @Test
    fun aFutureCompletedNormallyIsDetachedFromTheScope() {
        val scope = CancelScope()
        val future = java.util.concurrent.CompletableFuture<String>()
        scope.own(future)
        assertEquals("own() must register a live future", 1, actionCount(scope))
        future.complete("done")
        assertEquals("a completed future must not stay registered", 0, actionCount(scope))
        scope.cancel()
        assertFalse("a future completed before cancel is not cancelled", future.isCancelled)
    }

    @Test
    fun aFutureCompletingAfterTheScopeWasCancelledIsReleased() {
        val scope = CancelScope()
        val future = java.util.concurrent.CompletableFuture<String>()
        scope.own(future)
        scope.cancel()
        assertTrue("cancel() cancels an owned future", future.isCancelled)
        assertEquals(0, actionCount(scope))
        future.complete("late")
        assertEquals("late completion must not leave an action behind", 0, actionCount(scope))
    }

    private fun actionCount(scope: CancelScope): Int {
        val field = CancelScope::class.java.getDeclaredField("actions").apply { isAccessible = true }
        return (field.get(scope) as List<*>).size
    }

    private class RecordingFuture(private val done: Boolean) : java.util.concurrent.Future<Int> {
        var cancelled = false
        override fun cancel(mayInterruptIfRunning: Boolean): Boolean { cancelled = true; return true }
        override fun isCancelled(): Boolean = cancelled
        override fun isDone(): Boolean = done
        override fun get(): Int = 1
        override fun get(timeout: Long, unit: TimeUnit): Int = 1
    }
}
