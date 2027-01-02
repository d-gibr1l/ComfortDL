package com.comfort.app.worker

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Which download the gate lets start next: the line's order, the concurrency limit, the In Queue
 * holds and the Instagram lane. */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadConcurrencyGateTest {
    private val gate = DownloadConcurrencyGate
    private val lane = DownloadConcurrencyGate.INSTAGRAM_ACCOUNT_LANE
    private val started = mutableListOf<String>()
    private var limit = 1

    @Before fun reset() = gate.resetForTests()
    @After fun tidy() = gate.resetForTests()

    /** A download's worker at the gate: [order] its place in line. */
    private fun TestScope.arrive(id: String, order: Int, lane: String? = null): Job = backgroundScope.launch {
        gate.acquire(id, order, 0L, lane) { limit }
        started += id
    }

    @Test fun oneSlotOneAtATime() = runTest {
        arrive("a", 1); arrive("b", 2)
        runCurrent()
        assertEquals(listOf("a"), started)
        assertTrue(gate.isWaiting("b"))
        gate.release("a")
        runCurrent()
        assertEquals(listOf("a", "b"), started)
        assertEquals(1, gate.running)
    }

    @Test fun theFrontOfTheLineGoesNext() = runTest {
        arrive("a", 1)
        runCurrent()
        arrive("late", 9); arrive("early", 2)
        runCurrent()
        gate.release("a")
        runCurrent()
        assertEquals(listOf("a", "early"), started)
    }

    @Test fun neverMoreThanTheLimit() = runTest {
        limit = 2
        for (i in 1..5) arrive("d$i", i)
        runCurrent()
        assertEquals(listOf("d1", "d2"), started)
        assertEquals(2, gate.running)
        gate.release("d1")
        runCurrent()
        assertEquals(listOf("d1", "d2", "d3"), started)
        assertEquals(2, gate.running)
    }

    @Test fun aHeldDownloadLetsTheNextOneGo() = runTest {
        arrive("a", 1)
        runCurrent()
        arrive("b", 2); arrive("c", 3)
        runCurrent()
        gate.hold(setOf("b"))
        gate.release("a")
        runCurrent()
        assertEquals(listOf("a", "c"), started)
        assertTrue(gate.isWaiting("b"))
    }

    @Test fun aHeldDownloadKeepsItsPlace() = runTest {
        arrive("a", 1)
        runCurrent()
        arrive("b", 2); arrive("c", 3)
        runCurrent()
        gate.hold(setOf("b"))
        gate.hold(emptySet())
        gate.release("a")
        runCurrent()
        assertEquals(listOf("a", "b"), started)
    }

    @Test fun releasingTheHoldStartsItWhenThereIsRoom() = runTest {
        limit = 2
        gate.hold(setOf("b"))
        arrive("a", 1); arrive("b", 2)
        runCurrent()
        assertEquals(listOf("a"), started)
        gate.hold(emptySet())
        runCurrent()
        assertEquals(listOf("a", "b"), started)
    }

    @Test fun aLaneRunsOneAtATimeAndOthersPass() = runTest {
        limit = 3
        arrive("ig1", 1, lane); arrive("ig2", 2, lane); arrive("other", 3)
        runCurrent()
        assertEquals(listOf("ig1", "other"), started)
        assertTrue(gate.isWaiting("ig2"))
        gate.release("ig1", lane)
        runCurrent()
        assertEquals(listOf("ig1", "other", "ig2"), started)
    }

    @Test fun aLaneIsFreedWhenItsWaiterIsCancelled() = runTest {
        limit = 3
        arrive("ig1", 1, lane)
        runCurrent()
        val second = arrive("ig2", 2, lane)
        runCurrent()
        second.cancel()
        runCurrent()
        assertFalse(gate.isWaiting("ig2"))
        gate.release("ig1", lane)
        arrive("ig3", 3, lane)
        runCurrent()
        assertEquals(listOf("ig1", "ig3"), started)
    }

    @Test fun aCancelledWaiterLeavesTheLine() = runTest {
        arrive("a", 1)
        runCurrent()
        val b = arrive("b", 2)
        arrive("c", 3)
        runCurrent()
        b.cancel()
        runCurrent()
        gate.release("a")
        runCurrent()
        assertEquals(listOf("a", "c"), started)
    }

    @Test fun aReEnqueuedDownloadKeepsItsNewPlace() = runTest {
        arrive("a", 1)
        runCurrent()
        // The same download's old worker winding down while its new one arrives (Up next).
        val old = arrive("b", 5)
        runCurrent()
        arrive("b", 0)
        runCurrent()
        old.cancel()
        runCurrent()
        assertTrue(gate.isWaiting("b"))
        gate.release("a")
        runCurrent()
        assertEquals(listOf("a", "b"), started)
    }

    @Test fun staleWorkerCannotReleaseReplacementWorkersLane() = runTest {
        limit = 2
        val owner1 = Any()
        val owner2 = Any()
        backgroundScope.launch { gate.acquire("ig1", 1, 0L, lane, owner = owner1) { limit }; started += "ig1" }
        runCurrent()
        assertEquals(listOf("ig1"), started)
        // Release ig1 with its own owner, then ig2 acquires with owner2.
        gate.release("ig1", lane, owner = owner1)
        backgroundScope.launch { gate.acquire("ig2", 2, 0L, lane, owner = owner2) { limit }; started += "ig2" }
        backgroundScope.launch { gate.acquire("ig3", 3, 0L, lane, owner = Any()) { limit }; started += "ig3" }
        runCurrent()
        assertEquals(listOf("ig1", "ig2"), started)
        // A late/duplicate release from owner1 must not steal owner2's lane lock.
        gate.release("ig1", lane, owner = owner1)
        runCurrent()
        assertEquals(listOf("ig1", "ig2"), started)
        gate.release("ig2", lane, owner = owner2)
        runCurrent()
        assertEquals(listOf("ig1", "ig2", "ig3"), started)
    }
}
