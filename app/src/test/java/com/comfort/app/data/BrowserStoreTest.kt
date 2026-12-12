package com.comfort.app.data

import com.comfort.app.data.BrowserStore.Bookmark
import com.comfort.app.data.BrowserStore.Shortcut
import com.comfort.app.data.BrowserStore.Visit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserStoreTest {

    @Test
    fun key_dropsFragmentAndBareSiteSlash() {
        assertEquals("https://example.com", BrowserStore.key("https://example.com/"))
        assertEquals("https://example.com", BrowserStore.key("https://example.com/#top"))
        assertEquals("https://example.com/a/", BrowserStore.key("https://example.com/a/"))
        assertEquals("https://example.com/a?b=1", BrowserStore.key("https://example.com/a?b=1#c"))
    }

    @Test
    fun recordable_onlyWebPages() {
        assertTrue(BrowserStore.recordable("https://example.com"))
        assertTrue(BrowserStore.recordable("HTTP://example.com"))
        assertFalse(BrowserStore.recordable("about:blank"))
        assertFalse(BrowserStore.recordable("data:text/html,hi"))
        assertFalse(BrowserStore.recordable(null))
    }

    @Test
    fun suggest_bookmarksFirstThenHistoryWithoutRepeats() {
        val bookmarks = listOf(Bookmark("https://news.example.com/", "Example News", 1))
        val history = listOf(
            Visit("https://news.example.com", "Example News", 5, visits = 9),
            Visit("https://other.org/example", "Other", 4, visits = 1),
            Visit("https://example.com/page", "A page", 3, visits = 3),
            Visit("https://unrelated.net", "Nothing", 2, visits = 50),
        )
        val got = BrowserStore.suggest("example", bookmarks, history, limit = 6).map { it.url to it.bookmarked }
        assertEquals(
            listOf(
                "https://news.example.com/" to true,
                // Its site starts with what's typed, so it comes before a more visited match elsewhere.
                "https://example.com/page" to false,
                "https://other.org/example" to false,
            ),
            got,
        )
    }

    @Test
    fun suggest_matchesTitlesCaseIgnoredAndHonoursLimit() {
        val history = (1..10).map { Visit("https://site$it.com", "Recipe $it", it.toLong(), visits = it) }
        val got = BrowserStore.suggest("RECIPE", emptyList(), history, limit = 3)
        assertEquals(3, got.size)
        assertEquals("https://site10.com", got.first().url)
        assertTrue(BrowserStore.suggest("  ", emptyList(), history, limit = 3).isEmpty())
    }

    @Test
    fun mostVisited_onePerSiteSkippingStartPageSitesAndSingleVisits() {
        val history = listOf(
            Visit("https://www.youtube.com/watch?v=1", "Video", 9, visits = 20),
            Visit("https://blog.dev/a", "A", 8, visits = 4),
            Visit("https://blog.dev/b", "B", 7, visits = 6),
            Visit("https://once.io", "Once", 6, visits = 1),
            Visit("https://shop.com", "Shop", 5, visits = 2),
        )
        val shortcuts = listOf(Shortcut("https://m.youtube.com", "YouTube"), Shortcut("https://youtube.com", "YT"))
        val got = BrowserStore.mostVisited(history, shortcuts, limit = 8).map { it.url }
        assertEquals(listOf("https://blog.dev/b", "https://shop.com"), got)
    }

    @Test
    fun hostOf_lowercasedWithoutWww() {
        assertEquals("example.com", BrowserStore.hostOf("https://WWW.Example.com/x"))
        assertEquals("m.youtube.com", BrowserStore.hostOf("https://m.youtube.com"))
    }
}
