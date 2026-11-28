package com.comfort.app.music.lyrics

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf

/** Each song's lyrics timing (Now Playing › ⋮ › Lyrics timing): how much later (positive) or
 * earlier the lyrics are shown than they're timed, for lyrics out of step with the song. Kept per
 * song, so it's still set when the song plays again; set back to 0, it's forgotten. */
object LyricsOffsets {
    private const val PREFS = "lyrics_offsets"
    private val cache = mutableStateMapOf<String, Long>()

    /** [songId]'s offset in ms (read in composition, it follows changes). */
    fun get(context: Context, songId: String): Long =
        cache[songId] ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(songId, 0L)
            .also { cache[songId] = it }

    fun set(context: Context, songId: String, offsetMs: Long) {
        cache[songId] = offsetMs
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (offsetMs == 0L) prefs.remove(songId) else prefs.putLong(songId, offsetMs)
        prefs.apply()
    }
}
