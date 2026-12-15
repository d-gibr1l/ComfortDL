package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoClipperTest {
    @Test
    fun `reads the sheet's trim ranges`() {
        assertEquals(listOf(10_000L to 20_000L, 60_000L to 90_500L), VideoClipper.ranges("00:10-00:20,01:00-01:30.5"))
        assertEquals(emptyList<Pair<Long, Long>>(), VideoClipper.ranges("00:20-00:10,nonsense"))
    }
}
