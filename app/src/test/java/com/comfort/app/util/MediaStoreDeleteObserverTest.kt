package com.comfort.app.util

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaStoreDeleteObserverTest {

    @Test
    fun debouncedBurstCollapsesIntoSingleTrigger() = runTest {
        var triggers = 0
        val coalescer = MediaChangeCoalescer(
            scope = this,
            debounceMs = 200L,
            onTrigger = { triggers++ },
        )

        coalescer.scheduleDebounced()
        advanceTimeBy(100L)
        coalescer.scheduleDebounced()
        advanceTimeBy(100L)
        coalescer.scheduleDebounced()
        advanceTimeBy(199L)
        runCurrent()
        assertEquals(0, triggers)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, triggers)
    }

    @Test
    fun triggerImmediateCancelsPendingDebounce() = runTest {
        var triggers = 0
        val coalescer = MediaChangeCoalescer(
            scope = this,
            debounceMs = 200L,
            onTrigger = { triggers++ },
        )

        coalescer.scheduleDebounced()
        advanceTimeBy(50L)
        coalescer.triggerImmediate()
        assertEquals(1, triggers)

        // Pending debounced job must not fire a second time.
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(1, triggers)
    }

    @Test
    fun cancelDropsPendingDebouncedTrigger() = runTest {
        var triggers = 0
        val coalescer = MediaChangeCoalescer(
            scope = this,
            debounceMs = 200L,
            onTrigger = { triggers++ },
        )

        coalescer.scheduleDebounced()
        advanceTimeBy(100L)
        coalescer.cancel()

        advanceTimeBy(500L)
        runCurrent()
        assertEquals(0, triggers)
    }
}
