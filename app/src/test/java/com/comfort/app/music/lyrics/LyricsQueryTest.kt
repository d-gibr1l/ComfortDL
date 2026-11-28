package com.comfort.app.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsQueryTest {

    private fun q(title: String, artist: String = "") = title.forLyricsSearch(artist)

    @Test fun creditsAndPackagingGoOff() {
        assertEquals("Dracula", q("Dracula (feat. JENNIE)"))
        assertEquals("Dracula", q("Dracula ft. JENNIE"))
        assertEquals("Godzilla", q("Godzilla (Official Video)"))
        assertEquals("Godzilla", q("Godzilla [Official Music Video]"))
        assertEquals("Godzilla", q("Godzilla (Lyrics)"))
        assertEquals("Godzilla", q("Godzilla - Official Video"))
        assertEquals("Zaalima", q("Zaalima | Official Audio"))
        assertEquals("Zaalima", q("Zaalima (From \"Raees\")"))
        assertEquals("Zaalima", q("Zaalima (Lyrical)"))
    }

    @Test fun fileNameNoiseGoesOff() {
        assertEquals("Godzilla", q("Godzilla [youtube] [r_0JjYUe5jo]"))
        assertEquals("Cherry Bomb", q("Cherry Bomb [spotify]"))
        assertEquals("Cherry Bomb", q("Cherry Bomb [dQw4w9WgXcQ]"))
    }

    @Test fun artistInFrontGoesOffOnlyWhenItIsTheArtist() {
        assertEquals("Godzilla", q("Eminem - Godzilla", "Eminem"))
        assertEquals("Godzilla", q("Eminem - Godzilla (Official Video)", "Eminem, Juice WRLD"))
        assertEquals("Pet Cheetah", q("twenty one pilots – Pet Cheetah", "twenty one pilots - Topic"))
        assertEquals("Song - Radio Edit", q("Song - Radio Edit", "Someone"))
        assertEquals("Song - Radio Edit", q("Song - Radio Edit"))
    }

    @Test fun differentRecordingsStay() {
        assertEquals("Song (Remix)", q("Song (Remix)"))
        assertEquals("Song (Live)", q("Song (Live) [Official Video]"))
        assertEquals("Song (Acoustic)", q("Song (Acoustic)"))
        assertEquals("Song (Sped Up)", q("Song (Sped Up) (feat. X)"))
        assertEquals("Her Majesty (Remastered 2009)", q("Her Majesty (Remastered 2009)"))
        // A bracketed word that isn't an id or a site stays.
        assertEquals("Song [Instrumental]", q("Song [Instrumental]"))
        assertEquals("Song [Remastered]", q("Song [Remastered]"))
    }

    @Test fun onlyPackagingKeepsWhatWasGiven() {
        assertEquals("(Official Video)", q("(Official Video)"))
    }

    @Test fun artistChannelNames() {
        assertEquals("Eminem", "EminemVEVO".artistForLyricsSearch())
        assertEquals("Kid Cudi", "Kid Cudi - Topic".artistForLyricsSearch())
        assertEquals("Djo", "Djo".artistForLyricsSearch())
    }
}
