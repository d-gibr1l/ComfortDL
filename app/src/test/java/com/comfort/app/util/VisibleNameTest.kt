package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

/** OldNames.visibleName: no saved file starts with a dot (a hidden file to Android). */
class VisibleNameTest {
    @Test fun leadingDotsGo() {
        assertEquals(
            "keigan - had to get some sweeping out [23moin] [tiktok].mp4",
            OldNames.visibleName("...keigan - had to get some sweeping out [23moin] [tiktok].mp4"),
        )
        assertEquals("song.lrc", OldNames.visibleName(". song.lrc"))
    }

    @Test fun sidecarKeepsItsWholeExtension() {
        assertEquals("poster [id].info.json", OldNames.visibleName(".poster [id].info.json"))
    }

    @Test fun nothingButDots() {
        assertEquals("download.mp4", OldNames.visibleName("....mp4"))
        assertEquals("download", OldNames.visibleName("..."))
    }

    @Test fun ordinaryNamesUnchanged() {
        assertEquals("Poster - caption [abc].jpg", OldNames.visibleName("Poster - caption [abc].jpg"))
        assertEquals("a...b.mp4", OldNames.visibleName("a...b.mp4"))
    }
}
