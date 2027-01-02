package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadArchivesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parseTextLine_recognizesYtDlpAndGalleryDlAndSkipsComments() {
        assertNull(DownloadArchives.parseTextLine(""))
        assertNull(DownloadArchives.parseTextLine("   # a comment"))

        val yt = DownloadArchives.parseTextLine("youtube dQw4w9WgXcQ")
        assertEquals(DownloadArchives.EngineKind.YT_DLP to ("youtube" to "dQw4w9WgXcQ"), yt)

        val ytTab = DownloadArchives.parseTextLine("YoutubeTab PL12345")
        assertEquals(DownloadArchives.EngineKind.YT_DLP to ("youtube" to "PL12345"), ytTab)

        val gdl = DownloadArchives.parseTextLine("twitter_18293019283_1")
        assertEquals(DownloadArchives.EngineKind.GALLERY_DL to ("twitter" to "18293019283_1"), gdl)
    }

    @Test
    fun parseGalleryDlKey_extractsNormalizedSiteAndId() {
        assertEquals("reddit" to "abc123_1", DownloadArchives.parseGalleryDlKey("reddit_abc123_1"))
        assertEquals("other" to "barekey", DownloadArchives.parseGalleryDlKey("barekey"))
    }

    @Test
    fun importTextInto_deduplicatesAndSeparatesEngines() {
        val ytFile = File(tmp.root, "shared.ytdlp.txt")
        ytFile.writeText("youtube existing1\n")
        val seenGallery = mutableListOf<String>()

        val text = """
            # Desktop yt-dlp & gallery-dl archive
            youtube existing1
            youtube freshVideo1
            youtube freshVideo1
            instagram Cx999
            twitter_12345_1
            pixiv_8888_p0
        """.trimIndent()

        val result = DownloadArchives.importTextInto(ytFile, text) { gdl ->
            seenGallery.addAll(gdl)
            gdl.size to 0
        }

        assertEquals(2, result.addedYtDlp)
        assertEquals(2, result.addedGalleryDl)
        assertEquals(2, result.skippedDuplicates)
        assertEquals(listOf("youtube existing1", "youtube freshVideo1", "instagram Cx999"), ytFile.readLines())
        assertEquals(listOf("twitter_12345_1", "pixiv_8888_p0"), seenGallery)
    }

    @Test
    fun mergeTextArchive_appendsOnlyMissingSharedLines() {
        val shared = File(tmp.root, "shared.ytdlp.txt")
        val target = File(tmp.root, "job.ytdlp.txt")
        shared.writeText("youtube a1\nyoutube a2\n")
        target.writeText("youtube a1\nyoutube localOnly\n")

        DownloadArchives.mergeTextArchive(shared, target)

        assertEquals(listOf("youtube a1", "youtube localOnly", "youtube a2"), target.readLines())
    }

    @Test
    fun importTextInto_normalizesTabsAndMultipleSpacesInYtDlpLines() {
        val ytFile = File(tmp.root, "shared.ytdlp.txt")
        val text = "Youtube\t\tabc123\nYOUTUBE   abc123\nyoutube   xyz789\n"

        val result = DownloadArchives.importTextInto(ytFile, text)

        assertEquals(2, result.addedYtDlp)
        assertEquals(1, result.skippedDuplicates)
        assertEquals(listOf("youtube abc123", "youtube xyz789"), ytFile.readLines())
    }

    @Test
    fun isSqliteHeader_detectsSqliteMagicBytes() {
        assertTrue(DownloadArchives.isSqliteHeader("SQLite format 3\u0000extra".toByteArray(Charsets.US_ASCII)))
        assertFalse(DownloadArchives.isSqliteHeader("youtube dQw4w9WgXcQ\n".toByteArray(Charsets.UTF_8)))
    }
}
