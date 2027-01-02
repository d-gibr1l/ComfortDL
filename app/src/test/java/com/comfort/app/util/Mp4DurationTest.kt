package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Mp4DurationTest {
    private fun box(version: Int, timescale: Long, duration: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u32(v: Long) = repeat(4) { out.write(((v shr (24 - it * 8)) and 0xFF).toInt()) }
        out.write(ByteArray(20)) // what comes before it in the file
        u32(0); out.write("mvhd".toByteArray()); out.write(version); out.write(ByteArray(3))
        if (version == 0) { u32(0); u32(0); u32(timescale); u32(duration) } else { u32(0); u32(0); u32(0); u32(0); u32(timescale); u32(duration shr 32); u32(duration and 0xFFFFFFFFL) }
        out.write(ByteArray(80))
        return out.toByteArray()
    }

    @Test
    fun `reads an X GIF's header (387 at 100 a second)`() = assertEquals(3870L, Mp4Duration.parse(box(0, 100, 387)))

    @Test
    fun `reads a version 1 header`() = assertEquals(12_500L, Mp4Duration.parse(box(1, 90_000, 1_125_000)))

    @Test
    fun `no header, or a cut-off one, is no length`() {
        assertNull(Mp4Duration.parse(ByteArray(200)))
        assertNull(Mp4Duration.parse(box(0, 100, 387).copyOf(34)))
    }

    @Test
    fun `rejects unknown sentinel duration and invalid box flags`() {
        assertNull(Mp4Duration.parse(box(0, 100, 0xFFFFFFFFL)))
        assertNull(Mp4Duration.parse(box(1, 1000, -1L)))
        // Non-zero flags in mvhd (corrupt or false-positive "mvhd" inside mdat) must be ignored.
        val bogus = box(0, 100, 500).also { it[29] = 1 }
        assertNull(Mp4Duration.parse(bogus))
    }
}
