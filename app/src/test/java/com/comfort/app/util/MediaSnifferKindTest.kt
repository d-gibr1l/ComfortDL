package com.comfort.app.util

import com.comfort.app.util.MediaSniffer.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun theBrowsersOwnWordForAMediaRequest() {
        assertEquals(Kind.VIDEO, MediaSniffer.destinationKind(mapOf("Sec-Fetch-Dest" to "video")))
        assertEquals(Kind.AUDIO, MediaSniffer.destinationKind(mapOf("sec-fetch-dest" to "audio")))
        assertNull(MediaSniffer.destinationKind(mapOf("Sec-Fetch-Dest" to "image")))
        assertTrue(MediaSniffer.looksLikeMedia("https://cdn.example/v/abc123", mapOf("Sec-Fetch-Dest" to "video")))
        assertFalse(MediaSniffer.looksLikeMedia("https://cdn.example/app.js", mapOf("Sec-Fetch-Dest" to "video")))
        assertFalse(MediaSniffer.looksLikeMedia("https://cdn.example/v/abc123", mapOf("Sec-Fetch-Dest" to "empty")))
    }
}
