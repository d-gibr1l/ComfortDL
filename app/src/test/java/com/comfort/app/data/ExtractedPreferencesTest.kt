package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for extracted preference helpers ([UserAgentPreferences], [NetworkPreferences], [BrowserOptions]). */
class ExtractedPreferencesTest {

    @Test fun filterCookiesByDisabledDomains_emptySetReturnsOriginal() {
        val raw = "# Netscape HTTP Cookie File\n.instagram.com\tTRUE\t/\tTRUE\t0\tsessionid\tabc"
        assertEquals(raw, UserAgentPreferences.filterCookiesByDisabledDomains(raw, emptySet()))
    }

    @Test fun filterCookiesByDisabledDomains_stripsDisabledDomainAndHttpOnlyPrefix() {
        val raw = listOf(
            "# Netscape HTTP Cookie File",
            "",
            ".instagram.com\tTRUE\t/\tTRUE\t0\tcsrftoken\txyz",
            "#HttpOnly_.instagram.com\tTRUE\t/\tTRUE\t0\tsessionid\tsecret",
            "www.instagram.com\tFALSE\t/\tTRUE\t0\tmid\t123",
            ".youtube.com\tTRUE\t/\tTRUE\t0\tPREF\tok",
            "#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t0\tSID\tkeep",
        ).joinToString("\r\n")

        val filtered = UserAgentPreferences.filterCookiesByDisabledDomains(raw, setOf("instagram.com"))
        val lines = filtered.lines()

        assertTrue(lines.contains("# Netscape HTTP Cookie File"))
        assertTrue(lines.contains(""))
        assertFalse(lines.any { it.contains("instagram.com") })
        assertTrue(lines.any { it.startsWith(".youtube.com\t") })
        assertTrue(lines.any { it.startsWith("#HttpOnly_.youtube.com\t") })
    }

    @Test fun sanitizeRateOrSize_stripsTrailingByteUnitAndTrims() {
        assertEquals("500k", NetworkPreferences.sanitizeRateOrSize("500kb"))
        assertEquals("500k", NetworkPreferences.sanitizeRateOrSize("  500kB  "))
        assertEquals("2M", NetworkPreferences.sanitizeRateOrSize("2MB"))
        assertEquals("1.5G", NetworkPreferences.sanitizeRateOrSize("1.5Gb"))
        assertEquals("10M", NetworkPreferences.sanitizeRateOrSize("10M"))
        assertEquals("", NetworkPreferences.sanitizeRateOrSize("   "))
    }

    @Test fun browserSearchEngine_fromKeyAndSearchUrl() {
        assertEquals(BrowserSearchEngine.GOOGLE, BrowserSearchEngine.fromKey("google"))
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, BrowserSearchEngine.fromKey("ddg"))
        assertEquals(BrowserSearchEngine.BRAVE, BrowserSearchEngine.fromKey("brave"))
        assertEquals(BrowserSearchEngine.BING, BrowserSearchEngine.fromKey("bing"))
        assertEquals(BrowserSearchEngine.STARTPAGE, BrowserSearchEngine.fromKey("startpage"))
        assertEquals(BrowserSearchEngine.GOOGLE, BrowserSearchEngine.fromKey("unknown"))
        assertEquals(BrowserSearchEngine.GOOGLE, BrowserSearchEngine.fromKey(null))

        assertEquals(
            "https://duckduckgo.com/?q=hello+world+%26+more",
            BrowserSearchEngine.DUCKDUCKGO.searchUrl("hello world & more"),
        )
    }

    @Test fun browserStartAndFabModes_fromKeyFallbacks() {
        assertEquals(BrowserStartMode.START_PAGE, BrowserStartMode.fromKey("start_page"))
        assertEquals(BrowserStartMode.SEARCH_ENGINE, BrowserStartMode.fromKey("search_engine"))
        assertEquals(BrowserStartMode.START_PAGE, BrowserStartMode.fromKey(null))
        assertEquals(BrowserStartMode.START_PAGE, BrowserStartMode.fromKey("nope"))

        assertEquals(BrowserFabMode.ALWAYS, BrowserFabMode.fromKey("always"))
        assertEquals(BrowserFabMode.WHEN_FOUND, BrowserFabMode.fromKey("when_found"))
        assertEquals(BrowserFabMode.OFF, BrowserFabMode.fromKey("off"))
        assertEquals(BrowserFabMode.ALWAYS, BrowserFabMode.fromKey(null))
        assertEquals(BrowserFabMode.ALWAYS, BrowserFabMode.fromKey("invalid"))
    }

    @Test fun desktopWidth_clampsPercentAndScalesInversely() {
        assertEquals(800, BrowserPreferences.desktopWidth(100))
        assertEquals(BrowserPreferences.desktopWidth(70), BrowserPreferences.desktopWidth(10))
        assertEquals(BrowserPreferences.desktopWidth(150), BrowserPreferences.desktopWidth(300))
        assertTrue(BrowserPreferences.desktopWidth(70) > BrowserPreferences.desktopWidth(100))
        assertTrue(BrowserPreferences.desktopWidth(100) > BrowserPreferences.desktopWidth(150))
    }
}
