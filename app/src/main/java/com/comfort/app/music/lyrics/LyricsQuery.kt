// Adapted from Mixify (https://github.com/MixifyTeam/Mixify, GPL-3.0), as Comfort is.
package com.comfort.app.music.lyrics

/**
 * A YouTube title, as a lyrics database would have indexed it.
 *
 * Every source here but [SimpMusicLyrics] is asked for a name, and the name
 * this app has is YouTube's, which is not the name anyone catalogued. "Dracula
 * (feat. JENNIE)" is filed by Apple, LRCLIB and everyone else as "Dracula", and
 * asked for verbatim it misses all of them — which is exactly how a track ends
 * up answered by whichever source happened to clean the title on its own
 * ([PaxSenix] was the only one that did) regardless of the order the user put
 * their sources in.
 *
 * ### What is taken off, and what is deliberately left on
 *
 * Only credits and packaging: who else is on the record, how the upload was
 * labelled ("(Official Video)", "| Official Audio", "(From "Raees")"), and what
 * the download added to a file's name ("[youtube]", the video id, "Artist - "
 * in front when [artist] is known). Those are not part of the recording's name
 * anywhere. Every source is asked with this one name (LyricsRepository), not
 * each with its own cleaning.
 *
 * Anything that names a *different recording* stays — "(Remix)", "(Acoustic)",
 * "(Live)", "(Remastered 2011)", "(Sped Up)". Those look like the same kind of
 * bracket and are the opposite: stripping them turns a search for one recording
 * into a search for another, and the lyrics that come back are confidently
 * wrong rather than merely missing. A miss is recoverable; the wrong words
 * scrolling in time with the right song is not.
 */
fun String.forLyricsSearch(artist: String = ""): String {
    var name = FILE_NOISE.replace(this) { m -> if (m.value.isFileTag()) " " else m.value }
    name = name.withoutArtistPrefix(artist)
    // "Song | Official Audio", "Song | Movie Name | Singer": the song is the first part.
    name = name.substringBefore(" | ")
    CREDITS.forEach { pattern -> name = pattern.replace(name, " ") }
    return name.replace(WHITESPACE, " ").trim().trimEnd(',', '-', '–', '—', '|').trim()
        // A title that was *only* packaging is no title at all; better to ask
        // with what we were given than with nothing.
        .ifBlank { trim() }
}

/**
 * Trims " - Topic" off an auto-generated channel name, and "VEVO" off a VEVO
 * channel's ("EminemVEVO").
 *
 * YouTube's own artist channels for licensed music are named this way, and it
 * reaches the player as the artist on anything played from one.
 */
fun String.artistForLyricsSearch(): String =
    trim().removeSuffix(" - Topic").removeSuffix("VEVO").trim().ifBlank { trim() }

/** "Artist - Song" (how downloads are titled, and how many uploads are): the song. Only with the
 * artist known, and only that artist (or its first name, for "A, B - Song"): a title such as
 * "Song - Radio Edit" keeps its dash. */
private fun String.withoutArtistPrefix(artist: String): String {
    val credited = artist.artistForLyricsSearch()
    if (credited.isBlank()) return this
    val first = credited.split(ARTIST_SEPARATORS, limit = 2).first().trim()
    val text = trim()
    for (who in listOf(credited, first).distinct().filter { it.isNotBlank() }) {
        for (dash in listOf(" - ", " – ", " — ")) {
            if (text.startsWith(who + dash, ignoreCase = true)) {
                val rest = text.substring(who.length + dash.length).trim()
                if (rest.isNotBlank()) return rest
            }
        }
    }
    return this
}

/** A bracketed site tag or video id a download put in the file's name. */
private fun String.isFileTag(): Boolean {
    val inner = trim('[', ']', ' ')
    if (inner.lowercase() in SITE_TAGS) return true
    // A YouTube video id: 11 characters, never a word — it has a digit, "-" or "_", or capitals
    // after the first letter.
    return inner.length == 11 && inner.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
        (inner.any { it.isDigit() || it == '-' || it == '_' } || inner.drop(1).any { it.isUpperCase() })
}

private val SITE_TAGS = setOf("youtube", "youtube music", "spotify", "soundcloud", "bandcamp", "deezer", "tidal", "apple music")

private val FILE_NOISE = Regex("""\[[^\]]*]""")

private val ARTIST_SEPARATORS = Regex(""",|;|&| x | feat\.? | ft\.? """, RegexOption.IGNORE_CASE)

private val WHITESPACE = Regex("""\s+""")

private val CREDITS = listOf(
    // Bracketed credits: (feat. X), [ft. X], (with X).
    Regex("""\s*[(\[]\s*(feat|ft|featuring|with)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE),
    // The same, unbracketed and running to the end of the title.
    Regex("""\s+(feat|ft|featuring)\.?\s+.*$""", RegexOption.IGNORE_CASE),
    // A film or show it's from: (From "Raees"), [From the Netflix series ...].
    Regex("""\s*[(\[]\s*from\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE),
    // How the upload was labelled, not what was recorded.
    Regex(
        """\s*[(\[]\s*(official\s*)?(music\s*)?""" +
            """(video|audio|visuali[sz]er|lyrics?\s*video|lyrical(\s*video)?|lyrics?|m/?v|hd|hq|4k(\s*video)?|full\s*(song|video)|audio\s*only)""" +
            """\s*[)\]]""",
        RegexOption.IGNORE_CASE,
    ),
    Regex("""\s*[(\[]\s*official\s*[)\]]""", RegexOption.IGNORE_CASE),
    // The same after a dash: "Song - Official Video".
    Regex(
        """\s+[-–—]\s+(official\s+)?(music\s+)?(video|audio|visuali[sz]er|lyrics?\s*video|lyrics)\s*$""",
        RegexOption.IGNORE_CASE,
    ),
)
