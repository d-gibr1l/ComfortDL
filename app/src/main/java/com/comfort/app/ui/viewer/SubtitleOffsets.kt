package com.comfort.app.ui.viewer

import android.content.Context
import android.net.Uri

/** Each video's subtitle timing (⋮ › Subtitle timing), kept so it is still set when the video is
 * opened again. Keyed by the file's uri (its MediaStore row, which a rename keeps); a timing set
 * back to 0 is forgotten. */
internal object SubtitleOffsets {
    private const val PREFS = "subtitle_offsets"

    fun get(context: Context, uri: Uri): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(uri.toString(), 0L)

    fun set(context: Context, uri: Uri, offsetMs: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (offsetMs == 0L) prefs.remove(uri.toString()) else prefs.putLong(uri.toString(), offsetMs)
        prefs.apply()
    }
}
