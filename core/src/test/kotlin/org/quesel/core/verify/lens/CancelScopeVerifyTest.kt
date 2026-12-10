package org.quesel.core.verify.lens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.work.CancelScope
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray

/**
 * The cancellation scope's contract (review 5.4 Option B), tested independently of the branch's
 * own tests: cancelling is idempotent, a child is cancelled with its parent, a child of an
 * already cancelled parent is born cancelled, a callback registered after cancel runs at once,
 * concurrent cancel/registration loses nothing and runs nothing twice, no lock is held while a
 * callback runs, and a long-lived parent does not retain every cancelled child.
 */
class CancelScopeVerifyTest {

    @Test
    fun cancelRunsEveryActionExactlyOnceEvenWhenManyThreadsCancelTogether() {
        repeat(25) {
            val scope = CancelScope()
            val runs = AtomicInteger()
            scope.onCancel { runs.incrementAndGet() }
            scope.onCancel { runs.incrementAndGet() }
            val start = CountDownLatch(1)
            val threads = (0 until 8).map { Thread { start.await(); scope.cancel() } }
            threads.forEach { it.start() }
            start.countDown()
            threads.forEach { it.join(5000) }
            threads.forEach { assertFalse("cancel() did not return", it.isAlive) }
            assertEquals(2, runs.get())
            assertTrue(scope.isCancelled)
        }
    }

    @Test
    fun aCallbackRegisteredAfterCancelRunsAtOnceAndOnlyOnce() {
        val scope = CancelScope()
        scope.cancel()
        val runs = AtomicInteger()
        scope.onCancel { runs.incrementAndGet() }
        assertEquals(1, runs.get())
        scope.cancel()
        assertEquals(1, runs.get())
    }

    @Test
    fun aChildAddedToACancelledParentIsBornCancelledAndReachesItsOwnChildren() {
        val parent = CancelScope()
        parent.cancel()
        val late = parent.child()
        assertTrue(late.isCancelled)
        assertTrue(late.child().isCancelled)
    }

    @Test
    fun cancellingARootCancelsTheWholeTreeButAChildNeverCancelsItsParent() {
        val root = CancelScope()
        val child = root.child()
        val grandchild = child.child()
        child.cancel()
        assertTrue(child.isCancelled)
        assertTrue(grandchild.isCancelled)
        assertFalse(root.isCancelled)
        val sibling = root.child()
        root.cancel()
        assertTrue(sibling.isCancelled)
        assertTrue(root.isCancelled)
    }

    @Test
    fun concurrentCancelAndRegistrationLoseNothingAndRunNothingTwice() {
        repeat(25) {
            val scope = CancelScope()
            val actions = 200
            val ran = AtomicIntegerArray(actions)
            val start = CountDownLatch(1)
            val registrars = (0 until 4).map { lane ->
                Thread {
                    start.await()
                    for (i in lane until actions step 4) scope.onCancel { ran.incrementAndGet(i) }
                }
            }
            val canceller = Thread { start.await(); scope.cancel() }
            (registrars + canceller).forEach { it.start() }
            start.countDown()
            (registrars + canceller).forEach { it.join(5000) }
            (registrars + canceller).forEach { assertFalse("a cancel/registration thread hung", it.isAlive) }
            for (i in 0 until actions) assertEquals("action $i ran a wrong number of times", 1, ran.get(i))
        }
    }

    @Test
    fun callbacksMayCancelOtherScopesAndRegisterAgainWithoutDeadlock() {
        val a = CancelScope()
        val b = CancelScope()
        val nested = AtomicInteger()
        a.onCancel {
            b.cancel()
            a.onCancel { nested.incrementAndGet() }
        }
        b.onCancel { a.cancel() }
        a.cancel()
        assertTrue(b.isCancelled)
        assertEquals(1, nested.get())
    }

    @Test
    fun noLockIsHeldWhileAnActionRuns() {
        val scope = CancelScope()
        val finished = AtomicInteger()
        scope.onCancel {
            val second = Thread { scope.cancel() }
            second.start()
            second.join(4000)
            assertFalse("a second cancel() blocked: the scope lock was held during the action", second.isAlive)
            finished.incrementAndGet()
        }
        scope.cancel()
        assertEquals(1, finished.get())
    }

    @Test
    fun aCancelledChildIsReleasedByItsParent() {
        val parent = CancelScope()
        val children = (0 until 1000).map { parent.child() }
        children.forEach { it.cancel() }
        assertEquals("a long-lived parent keeps every cancelled child", 0, childCount(parent))
    }

    /** The parent's children list, the only state a long-lived scope retains per interaction. */
    private fun childCount(scope: CancelScope): Int {
        val field = CancelScope::class.java.getDeclaredField("children").apply { isAccessible = true }
        return (field.get(scope) as List<*>).size
    }
}
