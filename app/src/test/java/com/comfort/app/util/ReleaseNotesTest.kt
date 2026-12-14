package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {
    @Test
    fun sizesSectionIsLeftOut() {
        val notes = "A fix-up release.\r\n\r\n**Fixes**\r\n- One\r\n\r\n<!-- sizes -->\r\n| File | Size |\r\n|---|---|\r\n| a.apk | 26.5 MB |\r\n<!-- /sizes -->\r\n"
        assertEquals("A fix-up release.\r\n\r\n**Fixes**\r\n- One", withoutPageOnly(notes))
    }

    @Test
    fun notesWithoutSizesAreKept() {
        assertEquals("Just notes.", withoutPageOnly("Just notes.\n"))
    }
}
