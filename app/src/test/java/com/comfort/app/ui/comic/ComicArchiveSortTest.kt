package com.comfort.app.ui.comic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JVM unit tests for [sortNatural] extracted into [ComicArchiveLoader]. */
class ComicArchiveSortTest {

    @Test fun sortNatural_ordersNumbersNumericallyIncludingLargeIndices() {
        val unsorted = listOf(
            "ch1/page10.jpg",
            "ch1/page2.jpg",
            "ch1/page1.jpg",
            "ch1/page003.jpg",
            "ch1/page999999999999999999999.jpg",
            "ch1/page100.jpg",
        )
        assertEquals(
            listOf(
                "ch1/page1.jpg",
                "ch1/page2.jpg",
                "ch1/page003.jpg",
                "ch1/page10.jpg",
                "ch1/page100.jpg",
                "ch1/page999999999999999999999.jpg",
            ),
            sortNatural(unsorted),
        )
    }

    @Test fun sortNatural_handlesEmptyAndSingleElement() {
        assertEquals(emptyList<String>(), sortNatural(emptyList()))
        assertEquals(listOf("cover.png"), sortNatural(listOf("cover.png")))
    }
}
