package com.comfort.app.ui.main

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class FastScrollerTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance(utc, Locale.US).apply {
            clear()
            set(year, month - 1, day, hour, 0, 0)
        }.timeInMillis

    @Test
    fun formatFastScrollDate_smartGranularity() {
        val now = utcMillis(2026, 12, 17, 18)

        assertEquals(
            "Today",
            formatFastScrollDate(
                timestampMs = utcMillis(2026, 12, 17, 6),
                nowMs = now,
                todayLabel = "Today",
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
                timeZone = utc,
                sameYearPattern = "MMM d",
                otherYearPattern = "MMM yyyy",
            ),
        )
        assertEquals(
            "Yesterday",
            formatFastScrollDate(
                timestampMs = utcMillis(2026, 12, 16, 23),
                nowMs = now,
                todayLabel = "Today",
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
                timeZone = utc,
                sameYearPattern = "MMM d",
                otherYearPattern = "MMM yyyy",
            ),
        )
        assertEquals(
            "Dec 14",
            formatFastScrollDate(
                timestampMs = utcMillis(2026, 12, 14, 12),
                nowMs = now,
                todayLabel = "Today",
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
                timeZone = utc,
                sameYearPattern = "MMM d",
                otherYearPattern = "MMM yyyy",
            ),
        )
        assertEquals(
            "Nov 2025",
            formatFastScrollDate(
                timestampMs = utcMillis(2025, 11, 20, 12),
                nowMs = now,
                todayLabel = "Today",
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
                timeZone = utc,
                sameYearPattern = "MMM d",
                otherYearPattern = "MMM yyyy",
            ),
        )
    }

    @Test
    fun formatFastScrollDate_handlesYesterdayAcrossYearBoundary() {
        val newYearsDay = utcMillis(2027, 1, 1, 9)
        assertEquals(
            "Yesterday",
            formatFastScrollDate(
                timestampMs = utcMillis(2026, 12, 31, 22),
                nowMs = newYearsDay,
                todayLabel = "Today",
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
                timeZone = utc,
                sameYearPattern = "MMM d",
                otherYearPattern = "MMM yyyy",
            ),
        )
    }

    @Test
    fun formatFastScrollName_lettersDigitsAndFallback() {
        assertEquals("A", formatFastScrollName("apple video", "https://example.com"))
        assertEquals("M", formatFastScrollName("  [Music] clip", "https://example.com"))
        assertEquals("#", formatFastScrollName("2026 highlights", "https://example.com"))
        assertEquals("H", formatFastScrollName("", "https://example.com/post"))
        assertEquals("#", formatFastScrollName("!!!", ""))
    }

    @Test
    fun positionLabelAndHapticBuckets() {
        assertEquals("1 / 120", formatPositionLabel(0, 120, Locale.US))
        assertEquals("14 / 120", formatPositionLabel(13, 120, Locale.US))
        assertEquals("120 / 120", formatPositionLabel(999, 120, Locale.US))

        val b0 = positionHapticBucket(0, 50)
        val b5 = positionHapticBucket(5, 50)
        val b9 = positionHapticBucket(9, 50)
        val b10 = positionHapticBucket(10, 50)
        val bLast = positionHapticBucket(49, 50)

        assertNotEquals(b0, b5)
        assertEquals(b5, b9)
        assertNotEquals(b9, b10)
        assertNotEquals(b10, bLast)
    }

    @Test
    fun computeGridGeometryAndScrubTarget_mapsVariableRowsAccurately() {
        val density = Density(1f)
        // Row 0: two 30-span cells (height 200) -> y = 0
        // Row 1: one 60-span cell (height 300)  -> y = 202
        // Row 2: three 20-span cells (height 150) -> y = 504
        val cells = listOf(
            JustifiedCell(span = 30, height = 200f),
            JustifiedCell(span = 30, height = 200f),
            JustifiedCell(span = 60, height = 300f),
            JustifiedCell(span = 20, height = 150f),
            JustifiedCell(span = 20, height = 150f),
            JustifiedCell(span = 20, height = 150f),
        )
        val geom = computeGridGeometry(cells, gapPx = 2, density = density)
        assertEquals(0, geom.rowTopsPx[0])
        assertEquals(0, geom.rowTopsPx[1])
        assertEquals(202, geom.rowTopsPx[2])
        assertEquals(504, geom.rowTopsPx[3])
        assertEquals(504, geom.rowTopsPx[4])
        assertEquals(504, geom.rowTopsPx[5])
        assertEquals(654, geom.totalTilesHeightPx)

        // Start of list lands at exact (0, 0, cell 0).
        assertEquals(
            Triple(0, 0, 0),
            gridScrubTarget(0f, geom, headerPx = 200f, gapPx = 2, viewportPx = 400f, bottomPaddingPx = 50f),
        )
        // Mid-list lands cleanly on row 1 (item index = cell 2 + 1 = 3) with non-negative offset.
        val mid = gridScrubTarget(0.55f, geom, headerPx = 200f, gapPx = 2, viewportPx = 400f, bottomPaddingPx = 50f)
        assertTrue(mid.first in 1..cells.size)
        assertTrue(mid.second >= 0)

        // End of list reports the final cell for the bubble label.
        val end = gridScrubTarget(1f, geom, headerPx = 200f, gapPx = 2, viewportPx = 400f, bottomPaddingPx = 50f)
        assertEquals(cells.lastIndex, end.third)
    }
}
