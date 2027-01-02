package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executors

/** PrivateVault's names: each save gets a file of its own, and a file's lyrics, subtitles and
 * info are told by their names. */
class PrivateVaultFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aTakenNameGetsANumber() {
        val dir = tmp.newFolder()
        assertEquals("1.jpg", PrivateVault.uniqueFile(dir, "1.jpg").name)
        assertEquals("1 (1).jpg", PrivateVault.uniqueFile(dir, "1.jpg").name)
        assertEquals("1 (2).jpg", PrivateVault.uniqueFile(dir, "1.jpg").name)
    }

    @Test fun savesOfTheSameNameAtOnceEachGetTheirOwnFile() {
        val dir = tmp.newFolder()
        val pool = Executors.newFixedThreadPool(8)
        val names = (1..40).map { pool.submit<String> { PrivateVault.uniqueFile(dir, "image.jpg").name } }.map { it.get() }
        pool.shutdown()
        assertEquals(40, names.toSet().size)
        assertEquals(40, dir.listFiles()!!.size)
    }

    @Test fun companionsAreNamedAfterTheirFile() {
        val bases = setOf("clip", "Song (1)")
        assertTrue(PrivateVault.isCompanionName("clip.en.vtt", bases))
        assertTrue(PrivateVault.isCompanionName("clip.info.json", bases))
        assertTrue(PrivateVault.isCompanionName("Song (1).lrc", bases))
        assertFalse(PrivateVault.isCompanionName("clip (1).mp4", bases))
        assertFalse(PrivateVault.isCompanionName("clipper.lrc", bases))
        assertFalse(PrivateVault.isCompanionName("Song.lrc", bases))
    }

    @Test fun companionsOfAFileInTheFolder() {
        val dir = tmp.newFolder()
        val clip = java.io.File(dir, "clip.mp4").apply { writeText("v") }
        listOf("clip.en.vtt", "clip.info.json", "clip (1).mp4", "other.lrc").forEach { java.io.File(dir, it).writeText("x") }
        assertEquals(setOf("clip.en.vtt", "clip.info.json"), PrivateVault.companionsOf(clip).map { it.name }.toSet())
    }

    @Test fun anotherFilesCompanionStaysWithIt() {
        val dir = tmp.newFolder()
        val clip = java.io.File(dir, "clip.mp4").apply { writeText("v") }
        listOf("clip.v2.mp4", "clip.v2.en.vtt", "clip.en.vtt").forEach { java.io.File(dir, it).writeText("x") }
        assertEquals(setOf("clip.en.vtt"), PrivateVault.companionsOf(clip, setOf("clip", "clip.v2")).map { it.name }.toSet())
    }

    @Test fun ownerIsTheLongestName() {
        assertEquals("clip.v2", PrivateVault.ownerBase("clip.v2.en.vtt", setOf("clip", "clip.v2")))
        assertEquals("clip", PrivateVault.ownerBase("clip.en.vtt", setOf("clip", "clip.v2")))
        assertEquals(null, PrivateVault.ownerBase("clipper.lrc", setOf("clip")))
    }

    @Test fun uniqueFileSanitizesTraversalNames() {
        val dir = tmp.newFolder()
        val f1 = PrivateVault.uniqueFile(dir, "../../escape.jpg")
        assertEquals("escape.jpg", f1.name)
        assertEquals(dir.canonicalFile, f1.parentFile?.canonicalFile)
        val f2 = PrivateVault.uniqueFile(dir, "..")
        assertEquals("file", f2.name)
        assertEquals(dir.canonicalFile, f2.parentFile?.canonicalFile)
    }
}
