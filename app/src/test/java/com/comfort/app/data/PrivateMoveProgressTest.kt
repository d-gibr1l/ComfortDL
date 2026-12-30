package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivateMoveProgressTest {

    @Test
    fun fractionAndPercent_preferByteProgressWhenTotalBytesKnown() {
        val p = PrivateMoves.Progress(
            toPrivate = true,
            completedItems = 0,
            totalItems = 1,
            bytesCopied = 250L,
            totalBytes = 1_000L,
        )
        assertEquals(0.25f, p.fraction!!, 1e-4f)
        assertEquals(25, p.percent)
    }

    @Test
    fun fractionAndPercent_fallBackToItemCountWhenBytesUnknown() {
        val p = PrivateMoves.Progress(
            toPrivate = false,
            completedItems = 3,
            totalItems = 4,
            bytesCopied = 0L,
            totalBytes = 0L,
        )
        assertEquals(0.75f, p.fraction!!, 1e-4f)
        assertEquals(75, p.percent)
    }

    @Test
    fun fractionAndPercent_returnNullWhileFinalizing() {
        val p = PrivateMoves.Progress(
            toPrivate = true,
            completedItems = 5,
            totalItems = 5,
            bytesCopied = 10_000L,
            totalBytes = 10_000L,
            finalizing = true,
        )
        assertNull(p.fraction)
        assertNull(p.percent)
    }
}
