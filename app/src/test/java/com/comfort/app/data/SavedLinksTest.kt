package com.comfort.app.data

import com.comfort.app.data.SavedLinks.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedLinksTest {

    @Test
    fun added_newLinkGoesToTheTop() {
        val list = listOf(Link("https://example.com/a", "A", 1))
        val (got, isNew) = SavedLinks.added(list, "https://example.com/b", "B", 2)
        assertTrue(isNew)
        assertEquals(listOf("https://example.com/b", "https://example.com/a"), got.map { it.url })
    }

    @Test
    fun added_sameLinkMovesUpOnceAndKeepsItsTitle() {
        val list = listOf(
            Link("https://example.com/b", "B", 2),
            Link("https://www.example.com/a/", "Page A", 1),
        )
        val (got, isNew) = SavedLinks.added(list, "https://example.com/a", "", 3)
        assertFalse(isNew)
        assertEquals(2, got.size)
        assertEquals("https://example.com/a", got.first().url)
        assertEquals("Page A", got.first().title)
        assertEquals(3L, got.first().addedAt)
    }
}
