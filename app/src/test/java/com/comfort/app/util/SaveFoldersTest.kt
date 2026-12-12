package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SaveFoldersTest {
    @Test
    fun `folder names lose characters storage refuses`() {
        assertEquals("AC DC - Back in Black", MediaStoreHelper.folderName("AC/DC - Back in Black"))
        assertEquals("What Why", MediaStoreHelper.folderName("What? Why*"))
        assertEquals("a b", MediaStoreHelper.folderName("a\\b"))
        assertEquals("Mix", MediaStoreHelper.folderName("  ..Mix.. "))
        assertEquals("📚📚", MediaStoreHelper.folderName("📚📚"))
    }

    @Test
    fun `empty names give no folder`() {
        assertNull(MediaStoreHelper.folderName(null))
        assertNull(MediaStoreHelper.folderName(""))
        assertNull(MediaStoreHelper.folderName(" / ? "))
        assertNull(MediaStoreHelper.folderName("..."))
    }

    @Test
    fun `long names are cut without splitting an emoji`() {
        val name = "a".repeat(79) + "📚📚"
        val cut = MediaStoreHelper.folderName(name)!!
        assertEquals(80, cut.codePointCount(0, cut.length))
        assertEquals("a".repeat(79) + "📚", cut)
    }

    @Test
    fun `sub path joins the parts it has`() {
        assertEquals("YouTube/Breach", MediaStoreHelper.subPath("YouTube", "Breach"))
        assertEquals("YouTube", MediaStoreHelper.subPath("YouTube", null))
        assertEquals("Breach", MediaStoreHelper.subPath(null, "Breach"))
        assertEquals("Spotify/x y", MediaStoreHelper.subPath("Spotify", "x / y"))
        assertNull(MediaStoreHelper.subPath(null, " "))
    }
}
