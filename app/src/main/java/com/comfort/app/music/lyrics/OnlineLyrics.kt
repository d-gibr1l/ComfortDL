package com.comfort.app.music.lyrics

import com.comfort.app.music.Lyrics
import com.comfort.app.music.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The player's lyrics from the web (Mixify's sources, [LyricsRepository]), for a song whose own
 * lyrics aren't timed word by word, and which lyrics are showing (the Lyrics source sheet picks).
 * Each song's answers are kept for the session.
 */
object OnlineLyrics {
    /** How a source fared for a song. */
    enum class State { Searching, Found, NotFound }

    /** A song's sources: how each fared, and the lyrics of each that had them. */
    data class Status(
        val songId: String?,
        val sources: Map<LyricsSource, State> = emptyMap(),
        val found: Map<LyricsSource, Lyrics> = emptyMap(),
    )

    /** What's showing for a song: its own lyrics ([source] null) or a source's. */
    data class Shown(val songId: String, val lyrics: Lyrics?, val source: LyricsSource?)

    private val _status = MutableStateFlow(Status(null))
    /** The sources of the song asked about last. */
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _shown = MutableStateFlow<Shown?>(null)
    /** The lyrics showing for the song asked about last (null: not settled yet). */
    val shown: StateFlow<Shown?> = _shown.asStateFlow()

    // The song's own lyrics, for the sheet's "In the song".
    private val _own = MutableStateFlow<Pair<String, Lyrics?>?>(null)
    val own: StateFlow<Pair<String, Lyrics?>?> = _own.asStateFlow()

    private val statuses = object : LinkedHashMap<String, Status>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Status>?) = size > 30
    }
    private val picks = object : LinkedHashMap<String, Shown>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Shown>?) = size > 60
    }
    // Each source's own lines for a song, as found: what LyricsCache keeps.
    private val rawLines = object : LinkedHashMap<String, MutableMap<LyricsSource, List<LyricLine>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableMap<LyricsSource, List<LyricLine>>>?) = size > 30
    }

    /** [songId]'s answers from the phone (LyricsCache), into the session's, once. */
    private suspend fun loadKept(songId: String) {
        if (!com.comfort.app.music.MusicSettings.cacheLyrics.current) return
        if (synchronized(statuses) { statuses.containsKey(songId) }) return
        val kept = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { LyricsCache.read(songId) } ?: return
        val (asked, lines) = kept
        if (asked.isEmpty()) return
        val found = lines.mapNotNull { (s, l) -> Lyrics.fromRich(l, s)?.let { s to it } }.toMap()
        val status = Status(songId, asked.mapValues { (s, had) -> if (had && s in found) State.Found else State.NotFound }, found)
        synchronized(statuses) { statuses.putIfAbsent(songId, status) }
        synchronized(rawLines) { rawLines.getOrPut(songId) { HashMap() }.putAll(lines) }
    }

    /** Keeps [songId]'s answers on the phone (LyricsCache). */
    private suspend fun keep(songId: String) {
        if (!com.comfort.app.music.MusicSettings.cacheLyrics.current) return
        val status = statusOf(songId)
        val asked = status.sources.filterValues { it != State.Searching }.mapValues { it.value == State.Found }
        if (asked.isEmpty()) return
        val lines = synchronized(rawLines) { rawLines[songId]?.toMap() }.orEmpty()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { LyricsCache.write(songId, asked, lines) }
    }

    /** Instant in-memory lookup for [songId] (user pick or already-loaded session cache),
     * avoiding a 1-frame null gap when returning to a song whose lyrics are already known. */
    fun peek(songId: String, preferred: String = ""): Lyrics? {
        synchronized(picks) { picks[songId] }?.let { return it.lyrics }
        if (preferred == com.comfort.app.music.MusicSettings.LYRICS_IN_SONG) return null
        val cached = synchronized(statuses) { statuses[songId] } ?: return null
        val first = LyricsSource.offered.firstOrNull { it.name == preferred }
        if (first != null) cached.found[first]?.let { return it }
        return bestOf(cached)?.second
    }

    /** Fast local-only check (in-memory picks + disk [LyricsCache]) that runs before waiting for
     * ExoPlayer duration or network lookup, so cached synced lyrics appear without a layout bounce. */
    suspend fun warmCached(song: Song, own: Lyrics?, lookUp: Boolean, preferred: String = ""): Lyrics? {
        _own.value = song.id to own
        if (!lookUp) {
            _shown.value = own?.let { Shown(song.id, it, null) }
            _status.value = Status(song.id)
            return own
        }
        synchronized(picks) { picks[song.id] }?.let {
            _shown.value = it
            _status.value = statusOf(song.id)
            return it.lyrics
        }
        loadKept(song.id)
        if (preferred == com.comfort.app.music.MusicSettings.LYRICS_IN_SONG && own != null) {
            _shown.value = Shown(song.id, own, null)
            _status.value = statusOf(song.id)
            return own
        }
        val status = statusOf(song.id)
        val first = LyricsSource.offered.firstOrNull { it.name == preferred }
        val preferredHit = first?.let { src -> status.found[src]?.let { src to it } }
        if (preferredHit != null) {
            _shown.value = Shown(song.id, preferredHit.second, preferredHit.first)
            _status.value = status
            return preferredHit.second
        }
        val best = bestOf(status)
        if (best != null && (own == null || best.second.wordSynced || (best.second.synced && !own.synced))) {
            _shown.value = Shown(song.id, best.second, best.first)
            _status.value = status
            return best.second
        }
        if (own != null) {
            _shown.value = Shown(song.id, own, null)
        }
        return own
    }

    /** [song]'s lyrics to show: [own] (its own, from its tags) unless a source's are better (timed
     * where they aren't, or word by word), or the one picked in the sheet. [durationMs]: the
     * song's length, which the sources match on; [lookUp] off: its own only. */
    suspend fun settle(song: Song, own: Lyrics?, durationMs: Long, lookUp: Boolean, preferred: String = "") {
        _own.value = song.id to own
        synchronized(picks) { picks[song.id] }?.let { _shown.value = it; _status.value = statusOf(song.id); return }
        if (lookUp) loadKept(song.id)
        if (_shown.value?.songId != song.id) {
            _shown.value = Shown(song.id, own, null)
        }
        // The default provider (Settings): its lyrics first, whatever they are; none, the best.
        if (preferred == com.comfort.app.music.MusicSettings.LYRICS_IN_SONG && own != null) {
            _status.value = statusOf(song.id)
            return
        }
        val first = LyricsSource.offered.firstOrNull { it.name == preferred }
        if (first != null && lookUp) {
            val have = statusOf(song.id).found[first] ?: run {
                if (statusOf(song.id).sources[first] == State.NotFound) null
                else { search(song, durationMs, first); statusOf(song.id).found[first] }
            }
            if (have != null) {
                if (_shown.value?.songId == song.id) _shown.value = Shown(song.id, have, first)
                return
            }
        }
        if (!lookUp || own?.wordSynced == true) { _status.value = statusOf(song.id); return }
        // Kept answers settle it when every source answered OR a word-synced result is already
        // cached (the racing search cancels slower providers as soon as a word-synced match wins,
        // so those cancelled providers aren't in c.sources).
        val cached = synchronized(statuses) { statuses[song.id] }
            ?.takeIf { c -> bestOf(c)?.second?.wordSynced == true || LyricsSource.offered.all { it in c.sources } }
        val best = if (cached != null) { _status.value = cached; bestOf(cached) } else search(song, durationMs, null)
        if (best != null && (own == null || best.second.wordSynced || (best.second.synced && !own.synced))) {
            if (_shown.value?.songId == song.id) _shown.value = Shown(song.id, best.second, best.first)
        }
    }

    /** Shows [source]'s lyrics for [song] (null: its own), searching that source first if needed. */
    suspend fun pick(song: Song, source: LyricsSource?, durationMs: Long) {
        if (source == null) {
            val own = _own.value?.takeIf { it.first == song.id }?.second
            Shown(song.id, own, null).also { synchronized(picks) { picks[song.id] = it }; _shown.value = it }
            return
        }
        val have = statusOf(song.id).found[source] ?: run {
            search(song, durationMs, source)
            statusOf(song.id).found[source]
        } ?: return
        Shown(song.id, have, source).also { synchronized(picks) { picks[song.id] = it }; _shown.value = it }
    }

    private fun statusOf(songId: String) = synchronized(statuses) { statuses[songId] } ?: Status(songId)

    private fun bestOf(status: Status): Pair<LyricsSource, Lyrics>? =
        LyricsSource.offered.mapNotNull { s -> status.found[s]?.let { s to it } }.let { list ->
            list.firstOrNull { it.second.wordSynced } ?: list.firstOrNull { it.second.synced } ?: list.firstOrNull()
        }

    /** Asks the sources ([only]: just that one) for [song]; their answers go into its [Status]. */
    private suspend fun search(song: Song, durationMs: Long, only: LyricsSource?): Pair<LyricsSource, Lyrics>? {
        fun change(block: (Status) -> Status) {
            val next = synchronized(statuses) { block(statuses[song.id] ?: Status(song.id)).also { statuses[song.id] = it } }
            if (_status.value.songId == song.id || _status.value.songId == null) _status.value = next
        }
        _status.value = statusOf(song.id)
        val result = runCatching {
            LyricsRepository.lyrics(
                videoId = song.id,
                title = song.title,
                artist = song.artist.orEmpty(),
                durationMs = durationMs,
                album = song.album,
                sources = only?.let { setOf(it) } ?: LyricsSource.entries.toSet(),
                order = only?.let { listOf(it) } ?: LyricsSource.entries,
                prioritizeSyllableSync = true,
                onSourceStarted = { s -> change { it.copy(sources = it.sources + (s to State.Searching)) } },
                onSourceResult = { s, found ->
                    val lyrics = found?.let { Lyrics.fromRich(it.lines, it.source) }
                    if (found != null && lyrics != null) synchronized(rawLines) { rawLines.getOrPut(song.id) { HashMap() }[s] = found.lines }
                    change {
                        it.copy(
                            sources = it.sources + (s to if (lyrics != null) State.Found else State.NotFound),
                            found = if (lyrics != null) it.found + (s to lyrics) else it.found,
                        )
                    }
                },
                // Not reached: a race already won. Not asked, as far as the sheet goes.
                onSourceCancelled = { s -> change { it.copy(sources = it.sources - s) } },
                // Got no answer (offline): not asked, so not kept, and asked again next time.
                onSourceFailed = { s -> change { it.copy(sources = it.sources - s) } },
            )
        }.getOrNull()
        android.util.Log.i("OnlineLyrics", "${result?.source ?: "none"}: ${result?.lines?.size ?: 0} lines")
        keep(song.id)
        return result?.let { r -> statusOf(song.id).found[r.source]?.let { r.source to it } }
    }
}
