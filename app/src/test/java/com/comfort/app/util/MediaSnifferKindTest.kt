package com.comfort.app.util

import com.comfort.app.util.MediaSniffer.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** How the browser's media finder tells what a link is when its URL and Content-Type don't say. */
class MediaSnifferKindTest {
    private fun kind(bytes: ByteArray) = MediaSniffer.kindOfBytes(bytes, bytes.size)
    private fun kind(text: String) = kind(text.toByteArray())
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test fun playlistsByTheirFirstLine() {
        assertEquals(Kind.STREAM, kind("#EXTM3U\n#EXT-X-VERSION:3\n"))
        assertEquals(Kind.STREAM, kind("﻿\n  #EXTM3U\n"))
        assertEquals(Kind.STREAM, kind("<?xml version=\"1.0\"?>\n<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\">"))
        assertEquals(Kind.STREAM, kind("<MPD type=\"static\">"))
    }

    @Test fun filesByTheirMagic() {
        // ....ftypisom / ftypqt / ftypM4A
        assertEquals(Kind.VIDEO, kind(bytes(0, 0, 0, 0x20) + "ftypisom".toByteArray()))
        assertEquals(Kind.VIDEO, kind(bytes(0, 0, 0, 0x14) + "ftypqt  ".toByteArray()))
        assertEquals(Kind.AUDIO, kind(bytes(0, 0, 0, 0x20) + "ftypM4A ".toByteArray()))
        assertEquals(Kind.VIDEO, kind(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42)))
        assertEquals(Kind.AUDIO, kind("ID3\u0004\u0000\u0000"))
        assertEquals(Kind.AUDIO, kind(bytes(0xFF, 0xFB, 0x90, 0x64)))
        assertEquals(Kind.VIDEO, kind("FLV\u0001\u0005"))
    }

    @Test fun notMedia() {
        assertNull(kind("<!DOCTYPE html><html>"))
        assertNull(kind("{\"video\":\"x\"}"))
        assertNull(kind(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertNull(kind(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertNull(kind("abc"))
    }
}

/** An HLS master's qualities and length, for the media sheet's quality picker. */
class MediaSnifferHlsTest {
    private val master = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",URI="audio/index.m3u8",DEFAULT=YES
        #EXT-X-STREAM-INF:BANDWIDTH=800000,AVERAGE-BANDWIDTH=600000,RESOLUTION=640x360,AUDIO="aud"
        360/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,AUDIO="aud"
        https://cdn.example/v/1080/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO="aud"

        720/index.m3u8
    """.trimIndent()

    @Test fun qualitiesBestFirstWithTheirAddresses() {
        val v = MediaSniffer.hlsVariants(master, "https://cdn.example/v/master.m3u8")
        assertEquals(listOf(1080, 720, 360), v.map { it.height })
        assertEquals("https://cdn.example/v/720/index.m3u8", v[1].url)
        assertEquals("https://cdn.example/v/1080/index.m3u8", v[0].url)
        // The average bitrate when given, not the peak.
        assertEquals(600_000L, v[2].bandwidth)
        assertEquals(5_000_000L, v[0].bandwidth)
    }

    @Test fun lengthAndSize() {
        val media = "#EXTM3U\n#EXTINF:10.0,\na.ts\n#EXTINF:10,\nb.ts\n#EXTINF:4.5,\nc.ts\n#EXT-X-ENDLIST\n"
        assertEquals(24.5, MediaSniffer.hlsDuration(media)!!, 0.001)
        assertNull(MediaSniffer.hlsDuration(media.replace("#EXT-X-ENDLIST\n", "")))
        val v = MediaSniffer.HlsVariant("x", 1280, 720, 2_500_000)
        assertEquals(7_656_250L, v.estimatedBytes(24.5))
        assertNull(v.estimatedBytes(null))
    }

    @Test fun settingsQualityPicksTheDefault() {
        val v = MediaSniffer.hlsVariants(master, "https://cdn.example/v/master.m3u8")
        assertEquals(1080, MediaSniffer.defaultVariant(v, null)?.height)
        assertEquals(720, MediaSniffer.defaultVariant(v, 720)?.height)
        assertEquals(720, MediaSniffer.defaultVariant(v, 1000)?.height)
        assertEquals(360, MediaSniffer.defaultVariant(v, 1)?.height)
        assertEquals(360, MediaSniffer.defaultVariant(v, 240)?.height)
    }
}
