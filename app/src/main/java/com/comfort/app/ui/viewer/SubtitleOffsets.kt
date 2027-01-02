package com.comfort.app.ui.viewer

import android.content.Context
import android.net.Uri

/** Each video's subtitle timing (⋮ › Subtitle timing), kept so it is still set when the video is
 * opened again. Keyed by the file's uri (its MediaStore row, which a rename keeps); a timing set
 * back to 0 is forgotten. */
internal object SubtitleOffsets {
    private const val PREFS = "subtitle_offsets"

    private fun keyFor(context: Context, uri: Uri): String {
        val raw = uri.toString()
        if (!com.comfort.app.data.PrivateVault.isPrivateUri(context, uri)) return raw
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return "priv:" + digest.joinToString("") { "%02x".format(it) }
    }

    fun get(context: Context, uri: Uri): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = keyFor(context, uri)
        if (prefs.contains(key)) return prefs.getLong(key, 0L)
        val legacy = uri.toString()
        return if (key != legacy && prefs.contains(legacy)) prefs.getLong(legacy, 0L) else 0L
    }

    fun set(context: Context, uri: Uri, offsetMs: Long) {
        val key = keyFor(context, uri)
        val legacy = uri.toString()
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (key != legacy) editor.remove(legacy)
        if (offsetMs == 0L) editor.remove(key) else editor.putLong(key, offsetMs)
        editor.apply()
    }
}
