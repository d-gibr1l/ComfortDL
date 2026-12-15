package com.comfort.app.util

import com.comfort.app.data.OutputFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GifMakerTest {
    @Test
    fun `GIF downloads as MKV and isn't offered outside the sheet`() {
        assertEquals(OutputFormat.MKV, OutputFormat.GIF.container)
        assertEquals(OutputFormat.MP4, OutputFormat.MP4.container)
        assertFalse(OutputFormat.GIF in OutputFormat.VIDEO)
    }

    @Test
    fun `arguments make a silent looping GIF from the first video stream, capped in length and width`() {
        val args = GifMaker.arguments("in.mkv", "out.gif")
        assertEquals("in.mkv", args[args.indexOf("-i") + 1])
        assertEquals("out.gif", args.last())
        assertEquals("30", args[args.indexOf("-t") + 1])
        assertEquals("0:v:0", args[args.indexOf("-map") + 1])
        assertTrue("-an" in args)
        assertEquals("0", args[args.indexOf("-loop") + 1])
        val filter = args[args.indexOf("-vf") + 1]
        assertTrue(filter.startsWith("fps=15,scale='min(480,iw)':-2"))
        assertTrue("palettegen" in filter && "paletteuse" in filter)
    }
}
