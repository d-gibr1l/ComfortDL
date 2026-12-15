package com.comfort.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Short live notes about a running download that the database has no column for — today, an
 * engine waiting out a site's rate limit ("Rate-limited by Reddit — waiting until 21:19"), which
 * otherwise looks like a frozen card. In memory only: DownloadWorker runs in the app's process,
 * sets a note when the engine reports the wait and clears it when data moves or the run ends. */
object DownloadNotes {
    /** Downloads whose expected size is all of their files (an Instagram carousel's slides, sized
     * up front): their card's bar goes by bytes, with the file count beside it ("2 of 7"). Without
     * this a count means the bar goes by files: elsewhere the size can be one file's alone (a
     * gallery's video), and by bytes the bar went back to 0 for it. */
    private val _sizedWhole = MutableStateFlow<Set<String>>(emptySet())
    val sizedWhole: StateFlow<Set<String>> = _sizedWhole.asStateFlow()
    fun setSizedWhole(downloadId: String, on: Boolean) = _sizedWhole.update { if (on) it + downloadId else it - downloadId }

    private val _notes = MutableStateFlow<Map<String, String>>(emptyMap())
    val notes: StateFlow<Map<String, String>> = _notes.asStateFlow()

    fun set(downloadId: String, note: String) = _notes.update { it + (downloadId to note) }

    fun clear(downloadId: String) {
        if (downloadId in _notes.value) _notes.update { it - downloadId }
    }

    /** The item a multi-item download is on now ("Artist - Song" of a playlist), for its card. */
    private val _items = MutableStateFlow<Map<String, String>>(emptyMap())
    val items: StateFlow<Map<String, String>> = _items.asStateFlow()

    fun setItem(downloadId: String, title: String) = _items.update { it + (downloadId to title) }

    fun clearItem(downloadId: String) {
        if (downloadId in _items.value) _items.update { it - downloadId }
        if (downloadId in _held.value) _held.update { it - downloadId }
    }

    /** How much of a download's live bytes are files done and held till it ends (to land in the
     * gallery together): a playlist's song bar takes them off, to go by the song's own. */
    private val _held = MutableStateFlow<Map<String, Long>>(emptyMap())
    val held: StateFlow<Map<String, Long>> = _held.asStateFlow()

    fun setHeld(downloadId: String, bytes: Long) = _held.update { if (bytes > 0L) it + (downloadId to bytes) else it - downloadId }
}
