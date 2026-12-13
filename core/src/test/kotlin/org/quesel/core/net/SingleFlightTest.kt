package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SingleFlightTest {
    private class Caller(name: String, body: () -> String) {
        val result = AtomicReference<Any?>()
        val thread = Thread({ result.set(try { body() } catch (e: Exception) { e }) }, name)
        fun start() = apply { thread.start() }
        fun join(): Any? { thread.join(5_000); assertTrue("caller still running", !thread.isAlive); return result.get() }
    }

    /** Waits until [t] is parked in the shared request's get(). */
    private fun awaitParked(t: Thread) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (t.state != Thread.State.WAITING && t.state != Thread.State.TIMED_WAITING) {
            check(System.nanoTime() < until) { "waiter never joined" }
            Thread.sleep(5)
        }
    }

    private fun ownerThatHolds(flight: SingleFlight<String>, entered: CountDownLatch, release: CountDownLatch, end: () -> String) =
        Caller("owner") { flight.run("k", { entered.countDown(); release.await(); end() }) }

    @Test
    fun aWaiterGetsTheOwnersAnswerWithoutComputing() {
        val flight = SingleFlight<String>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val stored = AtomicInteger()
        val owner = Caller("owner") { flight.run("k", { entered.countDown(); release.await(); "answer" }) { stored.incrementAndGet() } }.start()
        entered.await()
        val waiterRuns = AtomicInteger()
        val waiter = Caller("waiter") { flight.run("k", { waiterRuns.incrementAndGet(); "own" }) { stored.incrementAndGet() } }.start()
        awaitParked(waiter.thread)
        release.countDown()
        assertEquals("answer", owner.join())
        assertEquals("answer", waiter.join())
        assertEquals(0, waiterRuns.get())
        assertEquals("only the owner stores", 1, stored.get())
    }

    @Test
    fun aCancelledOwnerDoesNotCancelItsWaiter() {
        val flight = SingleFlight<String>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val owner = ownerThatHolds(flight, entered, release) { throw CancellationException("owner superseded") }.start()
        entered.await()
        val stored = AtomicReference<String>()
        val waiter = Caller("waiter") { flight.run("k", { "waiter's own answer" }) { stored.set(it) } }.start()
        awaitParked(waiter.thread)
        release.countDown()
        assertTrue(owner.join() is CancellationException)
        assertEquals("waiter's own answer", waiter.join())
        assertEquals("the waiter ran it, so it stores it", "waiter's own answer", stored.get())
    }

    @Test
    fun aWaiterThatIsItselfCancelledStops() {
        val flight = SingleFlight<String>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val owner = ownerThatHolds(flight, entered, release) { throw CancellationException("owner superseded") }.start()
        entered.await()
        val waiter = Caller("waiter") { flight.run("k", { throw CancellationException("waiter superseded") }) }.start()
        awaitParked(waiter.thread)
        release.countDown()
        owner.join()
        val r = waiter.join()
        assertTrue(r is CancellationException)
        assertEquals("waiter superseded", (r as CancellationException).message)
    }

    @Test
    fun aRealFailureReachesTheWaiterWithoutARerun() {
        val flight = SingleFlight<String>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val owner = ownerThatHolds(flight, entered, release) { throw IOException("server down") }.start()
        entered.await()
        val waiterRuns = AtomicInteger()
        val waiter = Caller("waiter") { flight.run("k", { waiterRuns.incrementAndGet(); "own" }) }.start()
        awaitParked(waiter.thread)
        release.countDown()
        assertTrue(owner.join() is IOException)
        assertTrue(waiter.join() is IOException)
        assertEquals(0, waiterRuns.get())
    }

    @Test
    fun aSocketTimeoutIsSharedAndNeverSentAgain() {
        // The provider may already have the body when the read times out: a second send could
        // bill or upload twice, so every waiter gets the timeout.
        val flight = SingleFlight<String>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val owner = ownerThatHolds(flight, entered, release) { throw java.net.SocketTimeoutException("read timed out") }.start()
        entered.await()
        val waiterRuns = AtomicInteger()
        val waiters = (1..3).map { n -> Caller("waiter$n") { flight.run("k", { waiterRuns.incrementAndGet(); "own" }) }.start() }
        waiters.forEach { awaitParked(it.thread) }
        release.countDown()
        assertTrue(owner.join() is java.net.SocketTimeoutException)
        waiters.forEach { assertTrue(it.join() is java.net.SocketTimeoutException) }
        assertEquals(0, waiterRuns.get())
    }

    @Test
    fun anInterruptedOwnerStillHandsOverToItsWaiter() {
        val flight = SingleFlight<String>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val owner = ownerThatHolds(flight, entered, release) { throw java.io.InterruptedIOException("owner interrupted") }.start()
        entered.await()
        val waiter = Caller("waiter") { flight.run("k", { "waiter's own answer" }) }.start()
        awaitParked(waiter.thread)
        release.countDown()
        owner.join()
        assertEquals("waiter's own answer", waiter.join())
    }

    @Test
    fun aFinishedRequestIsNotShared() {
        val flight = SingleFlight<String>()
        assertEquals("one", flight.run("k", { "one" }))
        assertEquals("two", flight.run("k", { "two" }))
    }
}
