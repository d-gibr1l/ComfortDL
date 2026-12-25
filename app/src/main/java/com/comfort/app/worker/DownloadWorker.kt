package com.comfort.app.worker

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import com.comfort.app.music.lyrics.artistForLyricsSearch
import com.comfort.app.music.lyrics.forLyricsSearch
import com.comfort.app.music.lyrics.toLrcText
import com.comfort.app.music.lyrics.toPlainText
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.CookieStore
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.DownloadNotes
import com.comfort.app.data.DownloadEngine
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.DownloadedFileRecord
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.DownloadLog
import com.comfort.app.util.EngineProbe
import com.comfort.app.util.GalleryDlListing
import com.comfort.app.util.ImageConverter
import com.comfort.app.util.MediaStoreHelper
import com.comfort.app.util.PythonRuntime
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Wraps setForeground(info) with a short settle delay and a safe catch for
 * ForegroundServiceStartNotAllowedException (a subclass of IllegalStateException on API 31+,
 * thrown when the app isn't currently allowed to start a new foreground service — e.g. already
 * backgrounded past the OS's grace period). Modeled directly on YTDLnis's own
 * setForegroundSafely() (work/WorkManagerExtensions.kt) — studied their source while chasing a
 * related foreground-notification issue this session; the delay(500) mirrors theirs verbatim
 * ("avoiding system crash" per their own comment there — a real timing issue with calling
 * Service.startForeground() and then immediately doing more work, separate from the stuck-
 * notification problem the comments below describe). Failing to become foreground this way just
 * means the download proceeds without one, rather than crashing the whole worker over it. */
private suspend fun CoroutineWorker.setForegroundSafely(info: ForegroundInfo): Boolean {
    if (isStopped) return false
    return try {
        setForeground(info)
        true
    } catch (e: IllegalStateException) {
        android.util.Log.e("DownloadWorker", "Not allowed to set foreground state", e)
        false
    } catch (e: SecurityException) {
        android.util.Log.e("DownloadWorker", "Not allowed to set foreground state", e)
        false
    }
}

/** Hard cap on how many DownloadWorkers can be doing real download work at once, independent of
 * DownloadDispatcher's own round-robin unique-work-chain scheduling. Reported live: 5 downloads
 * running concurrently while "Concurrent downloads" was set to 2. That round-robin design assumes
 * WorkManager's APPEND_OR_REPLACE unique-work chains guarantee only one active job per chain at a
 * time — a real, normally-reliable WorkManager guarantee, but retries/reschedules re-picking a
 * slot via the same shared counter, a chain getting silently replaced (not appended) once its head
 * reaches a terminal cancelled/failed state, etc. leave real room for more chains to exist, and
 * therefore more simultaneously-active heads, than the configured limit intends. Rather than fully
 * re-audit every one of those WorkManager edge cases, this enforces the cap directly at the one
 * place that actually matters — whether a worker is allowed to start doing its real work — no
 * matter how many chains/slots exist or how they got there.
 *
 * Poll-based (checked once per [POLL_INTERVAL_MS]) rather than a fixed-size Semaphore specifically
 * so it keeps respecting a concurrency-limit change made mid-session without needing to recreate or
 * resize anything — each wait iteration re-reads the current preference value fresh. */
internal object DownloadConcurrencyGate {
    // Fallback only now, not the steady-state wait — a waiter normally wakes the instant
    // slotFreed fires below, so this only actually matters for the one case that can't signal
    // itself: the user *raising* the concurrency limit in Settings while every existing slot is
    // still legitimately busy (nothing released, so there's nothing for release() to emit).
    // Reproduced-anti-pattern this replaces: the previous version polled on this same 500ms
    // interval *unconditionally*, waking every waiting worker twice a second for the entire time
    // it sat at the concurrency limit regardless of whether anything had actually changed.
    private const val POLL_FALLBACK_MS = 5_000L
    private val active = AtomicInteger(0)

    // release() emits here; a suspended acquire() wakes on the very next line instead of waiting
    // out whatever's left of a fixed poll interval. DROP_OLDEST + capacity 1 because this is a
    // pure "something changed, go recheck the real state" signal, not a value in itself — a
    // waiter that's about to recheck anyway doesn't need every past release queued up for it.
    private val slotFreed = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Everyone currently waiting for a slot, with their place in line — same ordering the Queue
    // screen shows (queueOrder ASC, then dateAdded ASC). Slots used to go to whichever waiter
    // happened to re-check first, so several downloads moved up with "Up next" (see
    // DownloadDispatcher.startNow) raced each other at random instead of going in the order the
    // queue promises. Now only the front of this line may take a free slot.
    // A plain class (identity equality), not a data class: every acquire() gets its own Place, and
    // cleanup removes only *that* instance. A download re-enqueued while its previous worker is
    // still winding down at the gate (Up next, schedule change, ...) has two acquire() calls for
    // the same id briefly overlapping; removing by id alone let the old one's cleanup delete the
    // new one's entry, after which the new worker could never be "first in line" again.
    private class Place(val queueOrder: Int, val dateAdded: Long)
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, Place>()
    private val lineOrder = compareBy<Map.Entry<String, Place>>({ it.value.queueOrder }, { it.value.dateAdded }, { it.key })

    // Downloads on hold: selected in the Queue's In Queue tab, so they don't start while being
    // moved, edited or deleted. They keep their place in line; the next one not on hold takes a
    // free slot meanwhile. In memory: a hold ends with the selection, or the app.
    @Volatile private var held: Set<String> = emptySet()

    /** Puts [ids] on hold, and only those (empty: none). See [held]. */
    fun hold(ids: Set<String>) {
        if (ids == held) return
        held = ids
        // Released ones may take a free slot now.
        slotFreed.tryEmit(Unit)
    }

    // Lanes: downloads that run one at a time among themselves (INSTAGRAM_ACCOUNT_LANE), however
    // many slots there are. Lane -> 1 while one of its downloads holds a slot.
    private val laneOf = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val busyLanes = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Signed-in Instagram downloads through the background browser: one at a time, so the
     * account isn't seen fetching several posts at once (a ban risk). Dev builds only (that route
     * is: GalleryDlPreferences.isBrowserRouteInstagram). */
    const val INSTAGRAM_ACCOUNT_LANE = "instagram-account"

    /** [lane]: one at a time with the other downloads of that lane (null: none). A download whose
     * lane is busy waits, and the next in line not in it takes a free slot meanwhile. Released
     * with [release] and the same lane. */
    suspend fun acquire(context: Context, downloadId: String, queueOrder: Int, dateAdded: Long, lane: String? = null) =
        acquire(downloadId, queueOrder, dateAdded, lane) { GalleryDlPreferences.getEffectiveConcurrentDownloads(context) }

    /** [acquire] with the concurrency limit read from [limit] each time it's checked (Settings',
     * for the app; the tests' own). */
    internal suspend fun acquire(downloadId: String, queueOrder: Int, dateAdded: Long, lane: String?, limit: () -> Int) {
        val place = Place(queueOrder, dateAdded)
        if (lane != null) laneOf[downloadId] = lane
        waiting[downloadId] = place
        try {
            while (true) {
                val limit = limit().coerceAtLeast(1)
                val onHold = held
                fun blocked(id: String) = id in onHold || laneOf[id]?.let { (busyLanes[it] ?: 0) > 0 } == true
                val myTurn = !blocked(downloadId) &&
                    waiting.entries.filter { !blocked(it.key) }.minWithOrNull(lineOrder)?.key == downloadId

                // Perfectly atomic lock-free compare-and-set loop. Eliminates the previous
                // race condition where multiple waiters could read a stale "under limit" value
                // simultaneously and overshoot the cap.
                while (myTurn) {
                    val current = active.get()
                    if (current >= limit) break
                    // Its lane taken first, atomically: two of a lane both passing blocked() above
                    // can't both get in.
                    if (lane != null && busyLanes.putIfAbsent(lane, 1) != null) break
                    if (active.compareAndSet(current, current + 1)) {
                        waiting.remove(downloadId, place)
                        // The next in line may also fit (concurrency limit above 1).
                        slotFreed.tryEmit(Unit)
                        return
                    }
                    // The count moved under it: the lane goes back, and it tries again.
                    if (lane != null) busyLanes.remove(lane, 1)
                }

                withTimeoutOrNull(POLL_FALLBACK_MS) { slotFreed.first() }
            }
        } finally {
            // Cancelled while waiting (paused/cancelled): leave the line so it can't block others.
            if (waiting.remove(downloadId, place) && lane != null) laneOf.remove(downloadId, lane)
        }
    }

    fun release(downloadId: String? = null, lane: String? = null) {
        if (lane != null) {
            busyLanes.remove(lane)
            if (downloadId != null) laneOf.remove(downloadId, lane)
        }
        active.updateAndGet { (it - 1).coerceAtLeast(0) }
        slotFreed.tryEmit(Unit)
    }

    /** Whether [downloadId]'s worker is in line here for a slot — Start now waits for this before
     * freeing one (see DownloadDispatcher.startNow). */
    fun isWaiting(downloadId: String): Boolean = waiting.containsKey(downloadId)

    /** How many slots are taken now (tests). */
    internal val running: Int get() = active.get()

    /** Back to nothing running, waiting, held or in a lane (tests: the gate is one for the app). */
    internal fun resetForTests() {
        active.set(0)
        waiting.clear()
        held = emptySet()
        laneOf.clear()
        busyLanes.clear()
    }
}

/** [DownloadConcurrencyGate.INSTAGRAM_ACCOUNT_LANE] for an Instagram post that goes through the
 * background browser (debug and personal side-by-side release builds only, via
 * [GalleryDlPreferences.hasDevFeatures], with the route on and no engine picked for it) while an
 * account is signed in: in the app's browser (its cookies are the background browser's) or in the
 * cookies saved in Settings (the engines' when it falls back to them). Null otherwise. */
internal fun instagramAccountLane(context: Context, url: String, engineOverride: String?): String? {
    if (!GalleryDlPreferences.hasDevFeatures(context)) return null
    if (engineOverride != null || !VideoSiteRouter.isInstagramPost(url)) return null
    if (!GalleryDlPreferences.isBrowserRouteInstagram(context)) return null
    val browser = runCatching { android.webkit.CookieManager.getInstance().getCookie("https://www.instagram.com/") }.getOrNull().orEmpty()
    return if (isInstagramSignedIn(browser, runCatching { CookieStore.file(context).takeIf { it.isFile }?.readText() }.getOrNull())) {
        DownloadConcurrencyGate.INSTAGRAM_ACCOUNT_LANE
    } else null
}

/** Whether an Instagram account is signed in: a sessionid in the browser's [browserCookies]
 * ("a=b; sessionid=..."), or for instagram.com in [savedCookies] (Netscape cookies.txt). */
internal fun isInstagramSignedIn(browserCookies: String, savedCookies: String?): Boolean =
    Regex("""(?:^|;\s*)sessionid=[^;\s]""").containsMatchIn(browserCookies) ||
        (savedCookies != null && Regex("""(?m)^[^\t\n]*instagram\.com\t(?:[^\t\n]*\t){4}sessionid\t[^\s]""").containsMatchIn(savedCookies))

/** Extensions this app's own yt-dlp wrapper can actually produce for an audio-only download (see
 * yt_dlp_wrapper.py's own ACODECS-driven preferredcodec="best" comment) plus the handful of other
 * common audio containers gallery-dl/yt-dlp might hand back unmodified — used to decide whether a
 * saved file's *own* content Uri is worth trying MediaMetadataRetriever's embedded-artwork
 * extraction on at all, rather than wasting a MediaMetadataRetriever pass on every video/image. */
private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "alac", "wma", "mka")

// Containers that hold video or only audio: which one a file is takes a look inside it.
private val AUDIO_OR_VIDEO_EXTENSIONS = setOf("webm", "mkv")
/** The videos a GIF download (OutputFormat.GIF) makes into a GIF. */
private val GIF_SOURCE_EXTENSIONS = setOf("mkv", "mp4", "webm", "mov", "m4v")

/** Whether [file] (a .webm or .mkv) holds audio and no video: a song saved in a video container
 * (a site's own audio-only .webm, one caught in the browser). Read with the platform's
 * MediaExtractor; a file it can't open counts as video, as before. */
private fun isAudioOnlyContainer(file: File): Boolean = runCatching {
    val extractor = android.media.MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val mimes = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME).orEmpty() }
        mimes.any { it.startsWith("audio/") } && mimes.none { it.startsWith("video/") } &&
            // Android only lists the tracks it can decode: Android 9 left out an AV1 video track,
            // and a YouTube video was saved as a song. The container's own track list says.
            !hasMatroskaVideoTrack(file)
    } finally {
        extractor.release()
    }
}.getOrDefault(false)

/** Whether a Matroska/WebM file declares a video track: its track entries (near the start) carry
 * the codec ID as text, "V_AV1", "V_VP9", "V_MPEG4/ISO/AVC" and so on. */
private fun hasMatroskaVideoTrack(file: File): Boolean = runCatching {
    val cap = minOf(file.length(), 256L * 1024).toInt()
    if (cap <= 0) return@runCatching false
    val head = ByteArray(cap)
    var read = 0
    file.inputStream().use { input ->
        while (read < cap) {
            val n = input.read(head, read, cap - read)
            if (n <= 0) break
            read += n
        }
    }
    MATROSKA_VIDEO_CODEC_BYTES.any { needle -> containsBytes(head, read, needle) }
}.getOrDefault(false)

private fun containsBytes(haystack: ByteArray, length: Int, needle: ByteArray): Boolean {
    val nLen = needle.size
    if (nLen == 0 || nLen > length) return false
    val first = needle[0]
    val maxStart = length - nLen
    var i = 0
    while (i <= maxStart) {
        if (haystack[i] == first) {
            var j = 1
            while (j < nLen && haystack[i + j] == needle[j]) j++
            if (j == nLen) return true
        }
        i++
    }
    return false
}

private val MATROSKA_VIDEO_CODEC_BYTES = listOf(
    "V_AV1", "V_VP9", "V_VP8", "V_MPEG4/", "V_MPEGH/", "V_THEORA", "V_MPEG1", "V_MPEG2",
).map { it.toByteArray(Charsets.US_ASCII) }

class DownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    /** Adds lyrics to a downloaded song (Settings › Processing › Lyrics; lyrics.py looks it up on
     * LRCLIB by its tags and embeds them). Returns the .lrc file it wrote beside [song], if any.
     * Best-effort and capped: a song with no lyrics found, or no network, saves as it is. */
    // The lyrics looked up while the song downloads (startLyricsPrefetch), and where they're left.
    private var lyricsPrefetch: kotlinx.coroutines.Deferred<Unit>? = null
    // The song's length as the engine gave it (EngineEvent.Duration), 0 till then; and whether the
    // early lookup asked the player's lyrics sources too, so addLyrics doesn't ask them again.
    private val songSeconds = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var playerLyricsEarly = false
    private var lyricsCache: File? = null
    // The song's catalogue lookup (music_tags.py --fetch), started with the download.
    private var musicTagsPrefetch: kotlinx.coroutines.Deferred<Unit>? = null
    private var musicTagsCache: File? = null

    /** Looks the song up in MusicBrainz (or Apple Music) while it downloads, from what's known of it
     * already, so its tags are ready when the file is (addMusicTags applies them). */
    private suspend fun startMusicTagsPrefetch(downloadId: String, overrideTitle: String, overrideArtist: String) {
        if (!GalleryDlPreferences.isMusicTags(applicationContext)) return
        val entity = runCatching { AppDatabase.getDatabase(applicationContext).downloadDao().getById(downloadId) }.getOrNull() ?: return
        if (!becomesSong(entity)) return
        val artist = overrideArtist.ifBlank { entity.artist.orEmpty() }
        val title = overrideTitle.ifBlank { entity.track?.takeIf { it.isNotBlank() } ?: entity.title.removePrefix("$artist - ") }
        if (title.isBlank() || artist.isBlank()) return
        val cache = File(applicationContext.cacheDir, "music_tags/$downloadId.json").apply { parentFile?.mkdirs(); delete() }
        musicTagsCache = cache
        musicTagsPrefetch = prefetchScope.async {
            runCatching {
                kotlinx.coroutines.withTimeoutOrNull(MUSIC_TAGS_CAP_MS) {
                    PythonRuntime.run(applicationContext, "music_tags.py", listOf("--fetch", cache.absolutePath, title, artist)) { }
                }
            }
            Unit
        }
    }
    private val prefetchScope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())

    /** Whether [entity]'s download makes a song, known before its file is: isAudio is only set
     * from the saved file, so the lookups started while it downloads never ran for a link shared
     * straight in. A song site's (SoundCloud, YouTube Music), or one downloaded as audio only. */
    private fun becomesSong(entity: com.comfort.app.data.DownloadEntity): Boolean =
        !com.comfort.app.data.VideoSiteRouter.isPodcastEpisode(entity.url) && (
            entity.isAudio || com.comfort.app.data.VideoSiteRouter.isSongSource(entity.url) ||
                (entity.videoQuality?.let { runCatching { com.comfort.app.data.VideoQuality.valueOf(it) }.getOrNull() }
                    ?: GalleryDlPreferences.getVideoQuality(applicationContext)) == com.comfort.app.data.VideoQuality.AUDIO_ONLY
            )

    /** The card's cover, fetched alongside the download rather than before it: waiting for it held
     * up even a one-second picture until the cover came (reported). If the first file is saved
     * first, its picture is the card's (it replaces a cover still on the web, see the file's save)
     * and this stops. */
    private var coverJob: kotlinx.coroutines.Job? = null
    private fun coverAlongside(dao: com.comfort.app.data.DownloadDao, id: String, url: String) {
        if (coverJob?.isActive == true) return
        coverJob = prefetchScope.launch {
            val local = fetchCover(id, url)
            // Only while no file's picture is there: a cover landing after the first file stays out.
            if (local != null) dao.setThumbnailIfAbsentOrRemote(id, local)
            else dao.setThumbnailIfAbsent(id, url)
        }
    }

    /** One song of an album or playlist, its details and lyrics looked up as soon as its file was
     * in (prepareSong), into these caches: saving it (addMusicTags, addLyrics) waits for [job] and
     * uses them instead of looking it up then, one song after another once the album had ended. */
    private class SongPrep(val tagsCache: File, val lyricsCache: File, val job: kotlinx.coroutines.Deferred<Unit>)
    // By the file's path as the engine announced it.
    private val songPreps = java.util.concurrent.ConcurrentHashMap<String, SongPrep>()
    // The songs in so far, in order: a second one makes it an album (prepareSongs).
    private val songsArrived = mutableListOf<File>()
    // One song's lookups at a time, in the order they came: MusicBrainz takes a request a second.
    private val songPrepLock = kotlinx.coroutines.sync.Mutex()

    /** A song file just in. From the second on, the download is an album or playlist: each song so
     * far, and every one after, is looked up now (prepareSong) while the rest download. A single
     * song keeps the lookups started with the download (startMusicTagsPrefetch, startLyricsPrefetch). */
    private fun songArrived(downloadId: String, song: File) {
        val songs = synchronized(songsArrived) { songsArrived += song; songsArrived.toList() }
        if (songs.size >= 2) songs.forEach { prepareSong(downloadId, it) }
    }

    private fun prepareSong(downloadId: String, song: File) {
        val tags = GalleryDlPreferences.isMusicTags(applicationContext)
        val lyrics = GalleryDlPreferences.getLyricsMode(applicationContext) != GalleryDlPreferences.LYRICS_OFF
        if (!tags && !lyrics) return
        val key = song.absolutePath
        if (songPreps.containsKey(key)) return
        val stem = "$downloadId-${Integer.toHexString(key.hashCode())}"
        val tagsCache = File(applicationContext.cacheDir, "music_tags/$stem.json").apply { parentFile?.mkdirs(); delete() }
        val lyricsCache = File(applicationContext.cacheDir, "lyrics/$stem.json").apply { parentFile?.mkdirs(); delete() }
        val job = prefetchScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            songPrepLock.withLock {
                val entity = runCatching { AppDatabase.getDatabase(applicationContext).downloadDao().getById(downloadId) }.getOrNull()
                // The song's names: the catalogue's if it was found, else its file's own tags.
                var info: org.json.JSONObject? = null
                runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(MUSIC_TAGS_CAP_MS) {
                        PythonRuntime.run(
                            applicationContext, "music_tags.py",
                            listOf("--fetch-file", tagsCache.absolutePath, song.absolutePath, if (tags) "1" else "0", "", entity?.artist.orEmpty()),
                        ) { line -> runCatching { org.json.JSONObject(line.trim()) }.getOrNull()?.let { info = it } }
                    }
                }
                val title = info?.optString("title").orEmpty().takeIf { it != "null" }.orEmpty()
                val artist = info?.optString("artist").orEmpty().takeIf { it != "null" }.orEmpty()
                val seconds = info?.optLong("seconds", 0L)?.takeIf { it > 0 }
                if (lyrics && title.isNotBlank() && artist.isNotBlank() && seconds != null) {
                    runCatching {
                        kotlinx.coroutines.withTimeoutOrNull(LYRICS_CAP_MS) {
                            // Keyed by the song itself: the lookup remembers a recording by this key,
                            // and the album's one link for every song gave them all the first's lyrics.
                            lookUpLyricsInto(lyricsCache, title, artist, seconds, "download:${song.absolutePath}", null)
                        }
                    }
                }
            }
            Unit
        }
        if (songPreps.putIfAbsent(key, SongPrep(tagsCache, lyricsCache, job)) == null) job.start() else job.cancel()
    }

    /** Waits for a song's early lookups (prepareSong), as long as both lookups may take. */
    private suspend fun awaitSongPrep(prep: SongPrep) {
        runCatching { kotlinx.coroutines.withTimeoutOrNull(MUSIC_TAGS_CAP_MS + LYRICS_CAP_MS) { prep.job.await() } }
    }

    /** The player's lyrics sources asked for a song (word-timed where one has them), in the Default
     * lyrics provider's order; their answer left in [cache] as LRCLIB's would be, for lyrics.py. */
    private suspend fun lookUpLyricsInto(cache: File, title: String, artist: String, seconds: Long, videoId: String, album: String?) {
        com.comfort.app.music.MusicSettings.init(applicationContext)
        val preferred = com.comfort.app.music.lyrics.LyricsSource.offered
            .firstOrNull { it.name == com.comfort.app.music.MusicSettings.lyricsProvider.current }
        val order = listOfNotNull(preferred) + com.comfort.app.music.lyrics.LyricsSource.entries.filter { it != preferred }
        kotlinx.coroutines.coroutineScope {
            val ytId = com.comfort.app.music.lyrics.YouTubeLyricsAligner.extractVideoId(videoId)
            val signalsDeferred = async {
                ytId?.let { com.comfort.app.music.lyrics.YouTubeLyricsAligner.fetchAlignmentSignals(it) }
            }
            val lines = com.comfort.app.music.lyrics.LyricsRepository.lyrics(
                videoId = videoId,
                title = title,
                artist = artist,
                durationMs = seconds * 1000,
                album = album,
                order = order,
                prioritizeSyllableSync = preferred == null,
            )?.lines?.takeIf { it.isNotEmpty() }
            if (lines != null) {
                val signals = kotlinx.coroutines.withTimeoutOrNull(1_500L) { signalsDeferred.await() }
                    ?: run {
                        signalsDeferred.cancel()
                        com.comfort.app.music.lyrics.YouTubeLyricsAligner.Signals()
                    }
                val plainLrc = GalleryDlPreferences.isLyricsPlainLrc(applicationContext)
                val sponsorBlockRemovesOfftopic =
                    GalleryDlPreferences.getSponsorBlockMode(applicationContext) == GalleryDlPreferences.SPONSORBLOCK_REMOVE &&
                        "music_offtopic" in GalleryDlPreferences.getSponsorBlockCategories(applicationContext)
                val allowSponsorBlock = GalleryDlPreferences.isLyricsSponsorBlock(applicationContext) && !sponsorBlockRemovesOfftopic
                val aligned = com.comfort.app.music.lyrics.YouTubeLyricsAligner.align(
                    lines = lines,
                    sourceUrl = videoId,
                    fileDurationMs = seconds * 1000L,
                    preloadedSignals = signals,
                    allowSponsorBlock = allowSponsorBlock,
                )
                val json = org.json.JSONObject()
                    .put("trackName", title)
                    .put("duration", seconds)
                    .put("plainLyrics", aligned.toPlainText())
                if (aligned.any { it.timeMs > 0 }) json.put("syncedLyrics", aligned.toLrcText(enhanced = !plainLrc))
                runCatching { cache.writeText(json.toString()) }
            } else {
                signalsDeferred.cancel()
            }
        }
    }

    /** A song's lyrics, looked up as its download starts (from its title and artist, already known
     * from the preview) rather than only once it has finished: addLyrics then finds them waiting. */
    private suspend fun startLyricsPrefetch(downloadId: String, overrideTitle: String, overrideArtist: String) {
        if (GalleryDlPreferences.getLyricsMode(applicationContext) == GalleryDlPreferences.LYRICS_OFF) return
        val entity = runCatching { AppDatabase.getDatabase(applicationContext).downloadDao().getById(downloadId) }.getOrNull() ?: return
        if (!becomesSong(entity)) return
        val artist = overrideArtist.ifBlank { entity.artist.orEmpty() }
        val title = overrideTitle.ifBlank {
            entity.track?.takeIf { it.isNotBlank() } ?: entity.title.removePrefix("$artist - ")
        }
        if (title.isBlank() || artist.isBlank()) return
        val cache = File(applicationContext.cacheDir, "lyrics/$downloadId.json").apply { parentFile?.mkdirs(); delete() }
        lyricsCache = cache
        // With the song's length known, the player's sources too (word-timed where one has them),
        // after LRCLIB's and in place of its answer when they have one, as addLyrics did once the
        // song was in: that took 3-5 s after every download (found timing a SoundCloud song's).
        val seconds = songSeconds.get()
        if (seconds > 0) playerLyricsEarly = true
        lyricsPrefetch = prefetchScope.async {
            runCatching {
                kotlinx.coroutines.withTimeoutOrNull(LYRICS_CAP_MS) {
                    PythonRuntime.run(applicationContext, "lyrics.py", listOf("--fetch", cache.absolutePath, title.forLyricsSearch(artist), artist.artistForLyricsSearch(), entity.album.orEmpty())) { }
                }
            }
            if (seconds > 0) runCatching {
                kotlinx.coroutines.withTimeoutOrNull(LYRICS_CAP_MS) {
                    lookUpLyricsInto(cache, title, artist, seconds, entity.url, entity.album)
                }
            }
            Unit
        }
    }

    /** Tags a downloaded song from MusicBrainz, or Apple Music when it has nothing (Settings ›
     * Processing › Song details from MusicBrainz; music_tags.py): title, artist, album, year,
     * track number, genre, full-size cover. Names set by hand (the preview sheet's edits) and a
     * Spotify download's own (already Spotify's) are kept; the rest is filled in. */
    private suspend fun addMusicTags(song: File, title: String, artist: String, downloadId: String, fromSpotify: Boolean, prep: SongPrep? = null) {
        if (!GalleryDlPreferences.isMusicTags(applicationContext)) return
        val dao = AppDatabase.getDatabase(applicationContext).downloadDao()
        val entity = runCatching { dao.getById(downloadId) }.getOrNull()
        val knownArtist = entity?.artist.orEmpty()
        val knownTitle = entity?.track?.takeIf { it.isNotBlank() }
            ?: entity?.title.orEmpty().removePrefix("$knownArtist - ").takeIf { knownArtist.isNotBlank() }.orEmpty()
        val keepNames = title.isNotBlank() || artist.isNotBlank() || fromSpotify
        var album: String? = null
        // The lookup started with the download (or, for an album's song, when its file came in), if
        // it's still going: waited for, then reused.
        val tWait = System.currentTimeMillis()
        if (prep != null) awaitSongPrep(prep)
        else musicTagsPrefetch?.let { runCatching { kotlinx.coroutines.withTimeoutOrNull(MUSIC_TAGS_CAP_MS) { it.await() } } }
        val tagsCache = prep?.tagsCache ?: musicTagsCache
        val tApply = System.currentTimeMillis()
        com.comfort.app.data.DownloadNotes.set(downloadId, applicationContext.getString(R.string.music_tags))
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(MUSIC_TAGS_CAP_MS) {
                PythonRuntime.run(
                    applicationContext, "music_tags.py",
                    listOf(song.absolutePath, title, artist, knownTitle, knownArtist, "", if (keepNames) "1" else "0", tagsCache?.absolutePath.orEmpty()),
                ) { line ->
                    runCatching { org.json.JSONObject(line.trim()) }.getOrNull()
                        ?.takeIf { it.optString("source") != "none" }
                        ?.let { album = it.optString("album").takeIf { a -> a.isNotBlank() } }
                }
            }
        }
        com.comfort.app.data.DownloadNotes.clear(downloadId)
        DownloadLog.line(applicationContext, downloadId, "timing: tags waited ${tApply - tWait} ms for the lookup (${if (prep != null) "song" else if (musicTagsPrefetch != null) "early" else "none"}), applied in ${System.currentTimeMillis() - tApply} ms")
        album?.let { runCatching { dao.setAlbum(downloadId, it) } }
    }

    private suspend fun addLyrics(song: File, title: String, artist: String, downloadId: String, prep: SongPrep? = null): File? {
        val mode = GalleryDlPreferences.getLyricsMode(applicationContext)
        if (mode == GalleryDlPreferences.LYRICS_OFF) return null
        // The early lookup, if it's still going: waited for (it's further along than a new one).
        val tWait = System.currentTimeMillis()
        if (prep != null) awaitSongPrep(prep)
        else lyricsPrefetch?.let { runCatching { kotlinx.coroutines.withTimeoutOrNull(LYRICS_CAP_MS) { it.await() } } }
        val tLook = System.currentTimeMillis()
        // An album's song was looked up by its own names when its file came in: that answer (or
        // none) is used. (By the album's own name, as below, it was the album that was asked for.)
        val cachePath = (prep?.lyricsCache ?: lyricsCache)?.absolutePath.orEmpty()
        val writeLrc = GalleryDlPreferences.isLyricsLrcFile(applicationContext)
        // What the app already knows about the song, for a file whose own tags can't be read
        // (a .webm): the engine's artist and track, or its "Artist - Title" title.
        val entity = runCatching { AppDatabase.getDatabase(applicationContext).downloadDao().getById(downloadId) }.getOrNull()
        val knownArtist = entity?.artist.orEmpty()
        val knownTitle = entity?.track?.takeIf { it.isNotBlank() }
            ?: entity?.title.orEmpty().removePrefix("$knownArtist - ").takeIf { knownArtist.isNotBlank() }.orEmpty()
        val seconds = runCatching {
            android.media.MediaMetadataRetriever().run {
                try {
                    setDataSource(song.absolutePath)
                    extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000)
                } finally { release() }
            }
        }.getOrNull()
        // On the card while it looks (up to LYRICS_CAP_MS a song): the download is otherwise done
        // and would sit there with nothing moving.
        com.comfort.app.data.DownloadNotes.set(downloadId, applicationContext.getString(R.string.finding_lyrics))
        // The player's sources first (word-timed where one has them), in the Default lyrics
        // provider's order: their answer, as LRC, is what lyrics.py embeds. None of them having the
        // song, lyrics.py looks it up on LRCLIB as before.
        val lookTitle = title.ifBlank { knownTitle }
        val lookArtist = artist.ifBlank { knownArtist }
        if (prep == null && !playerLyricsEarly && lookTitle.isNotBlank() && lookArtist.isNotBlank() && seconds != null) {
            val cache = lyricsCache ?: File(applicationContext.cacheDir, "lyrics/$downloadId.json").also { it.parentFile?.mkdirs(); lyricsCache = it }
            runCatching {
                kotlinx.coroutines.withTimeoutOrNull(LYRICS_CAP_MS) {
                    lookUpLyricsInto(cache, lookTitle, lookArtist, seconds, entity?.url.orEmpty(), entity?.album)
                }
            }
        }
        val tEmbed = System.currentTimeMillis()
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(LYRICS_CAP_MS) {
                PythonRuntime.run(
                    applicationContext, "lyrics.py",
                    listOf(
                        // Asked for the way every lyrics source is (forLyricsSearch): "[youtube]",
                        // the video id, "(Official Video)" and the like taken off.
                        song.absolutePath, mode, if (writeLrc) "1" else "0",
                        title.takeIf { it.isNotBlank() }?.forLyricsSearch(artist).orEmpty(), artist.artistForLyricsSearch(),
                        knownTitle.takeIf { it.isNotBlank() }?.forLyricsSearch(knownArtist).orEmpty(), knownArtist.artistForLyricsSearch(), seconds?.toString().orEmpty(), if (prep != null) cachePath else lyricsCache?.absolutePath.orEmpty(),
                        if (GalleryDlPreferences.isLyricsPlainLrc(applicationContext)) "1" else "0",
                    ),
                ) { }
            }
        }
        com.comfort.app.data.DownloadNotes.clear(downloadId)
        DownloadLog.line(applicationContext, downloadId, "timing: lyrics waited ${tLook - tWait} ms for the lookup (${if (prep != null) "song" else if (lyricsPrefetch != null) "early" else "none"}), player sources ${tEmbed - tLook} ms, lyrics.py ${System.currentTimeMillis() - tEmbed} ms")
        return File(song.parentFile, song.nameWithoutExtension + ".lrc").takeIf { writeLrc && it.isFile }
    }

    /** A worker the system stopped (battery saver, a constraint going away, a job timeout) gets
     * cancelled like a user Pause, but nothing has written a new status for it: the row stays
     * RUNNING while WorkManager re-runs it later, so the Queue showed a "downloading" card with
     * nothing moving while the real attempt waited for a slot. Only RUNNING rows still owned by this
     * job are reset — a user pause/cancel (PAUSED/CANCELLED) or a re-enqueue under a new job id
     * (whose own worker may already be RUNNING) are left alone. NonCancellable: this runs from the
     * cancellation path itself. */
    private suspend fun requeueIfStillRunning(dao: com.comfort.app.data.DownloadDao, downloadId: String) {
        withContext(NonCancellable) {
            runCatching {
                if (dao.getById(downloadId)?.workRequestId == id.toString()) {
                    dao.updateStatusIfIn(downloadId, DownloadStatus.QUEUED, listOf(DownloadStatus.RUNNING))
                }
            }
        }
    }

    /** Whether [dir] holds a file still being downloaded (yt-dlp's .part / .ytdl / fragment files,
     * aria2c's .aria2). */
    private fun hasPartialFiles(dir: File): Boolean = runCatching {
        dir.walkTopDown().any { f ->
            f.isFile && (f.name.endsWith(".part") || f.name.endsWith(".ytdl") || f.name.endsWith(".aria2") || ".part-Frag" in f.name)
        }
    }.getOrDefault(false)

    /** Whether [title] is still the "Downloading from X" placeholder a link is added with
     * (LinkRouterViewModel), or the bare link: then the engine's title replaces it. In the app's
     * language as well as English (the language may have changed since): only the English word
     * was checked, so in every other language a download kept "Lädt von Instagram" for good. */
    private fun isPlaceholderTitle(title: String, url: String): Boolean {
        if (title.isBlank() || title == url || title.startsWith("Downloading")) return true
        val format = applicationContext.getString(com.comfort.app.R.string.downloading_from_x)
        val parts = format.split("%1\$s")
        if (parts.size != 2) return false
        return title.startsWith(parts[0]) && title.endsWith(parts[1]) && title.length > parts[0].length + parts[1].length
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = createForegroundInfo()

    private fun createForegroundInfo(): ForegroundInfo = ForegroundInfo(
        DownloadNotifications.FOREGROUND_SERVICE_NOTIFICATION_ID,
        DownloadNotifications.foregroundServiceNotification(applicationContext),
        // Service types are Android 10+ (WorkManager ignores one before it anyway).
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        },
    )

    // An engine update put off for this download goes in once the downloads are done.
    override suspend fun doWork(): Result = try {
        val deferredDuplicate = if (inputData.getBoolean("checkShareDuplicate", false)) {
            val id = inputData.getString("downloadId")
            val u = inputData.getString("url")
            if (id != null && u != null && com.comfort.app.data.DownloadDispatcher.isPathSafeId(id)) {
                val entity = AppDatabase.getDatabase(applicationContext).downloadDao().getById(id)
                entity != null && com.comfort.app.data.DownloadDispatcher.claimDeferredShareDuplicate(
                    context = applicationContext,
                    downloadId = id,
                    url = u,
                    itemFilter = entity.itemFilter,
                    title = entity.title.ifBlank { u },
                )
            } else false
        } else false
        if (deferredDuplicate) Result.success() else runDownload()
    } finally {
        inputData.getString("downloadId")?.let { com.comfort.app.data.DownloadNotes.setSizedWhole(it, false) }
        runCatching { com.comfort.app.worker.EngineUpdateWorker.afterDownload(applicationContext) }
    }

    private suspend fun runDownload(): Result {
        // Result.success() here too (never expected to actually trigger — WorkManager's own input
        // is always set by DownloadDispatcher) — same reasoning throughout this file: failure()
        // would cascade and kill every other download sharing this WorkManager concurrency slot.
        val downloadId = inputData.getString("downloadId") ?: return Result.success()
        // The id names this run's folders (gallery-dl-staging/<id>, its archive), deleted whole on
        // failure: one that isn't a plain name ("../..", from a backup made before restores kept
        // only real ids) would delete the app's own data. Refused here, for every path at once.
        if (!com.comfort.app.data.DownloadDispatcher.isPathSafeId(downloadId)) return Result.success()
        val url = inputData.getString("url") ?: return Result.success()

        val dao = AppDatabase.getDatabase(applicationContext).downloadDao()
        val entity = dao.getById(downloadId)
        // Skip promoting dead, deleted, paused, or already-finished downloads to a foreground
        // service: starting SystemForegroundService only to exit milliseconds later can trigger
        // ForegroundServiceDidNotStartInTimeException on Android 15+.
        if (entity == null || entity.status !in listOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.RUNNING)) {
            return Result.success()
        }
        // This run's live bytes and speed (see LiveProgress): a run of the same download still
        // winding down from before stops counting from here.
        val liveRun = com.comfort.app.data.LiveProgress.begin(downloadId)
        val foregroundStarted = AtomicBoolean(false)
        val gateAcquired = AtomicBoolean(false)
        val gateLane = instagramAccountLane(applicationContext, url, entity.engineOverride)
        // Random start times (Settings › Downloads › Schedule, see PacingGate): downloads given a
        // random time in the window run one at a time; one whose time comes while another is still
        // running waits for it here, before the network and a download slot, so it takes no slot
        // meanwhile. Start now and a time the user picked ("Start at…") skip it.
        val pacing = PacingGate.groupFor(applicationContext, downloadId, entity.forceStart, entity.scheduledAt)
        val pacingClaimed = AtomicBoolean(false)
        val ownStartTime = entity.scheduledAt != null &&
            !com.comfort.app.data.RandomGaps.isRandomStart(applicationContext, downloadId)
        try {
        // Guard against premature WorkManager wakeups (e.g. clock jump or OS delay quirk) for
        // downloads with a specific start time ("Start at…" or random start time).
        if (!entity.forceStart && entity.scheduledAt != null) {
            val remaining = entity.scheduledAt - System.currentTimeMillis()
            if (remaining > com.comfort.app.data.DispatchTiming.EARLY_WAKE_GRACE_MS) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    DownloadDispatcher.enqueueWork(
                        applicationContext,
                        downloadId,
                        url,
                        expectedStatus = setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.RUNNING),
                    )
                }
                return Result.success()
            } else if (remaining > 0L) {
                kotlinx.coroutines.delay(remaining)
            }
        }
        // The Configure sheet's GIF: each video that arrives is made into a GIF (GifMaker).
        val makesGif = entity.outputFormat == com.comfort.app.data.OutputFormat.GIF.name
        // Items with settings of their own (DownloadEntity.itemSettings), by item number: run on
        // their own (ItemOverrides.passes), or on the browser route applied to their slide's file.
        val itemOwnSettings = com.comfort.app.data.ItemOverrides.decode(entity.itemSettings)
        // Whether the run going on makes GIFs: the download's own setting, or one item's.
        val passGif = AtomicBoolean(makesGif)
        // The browser route fetches a carousel's slides itself: each file's slide number.
        val slideOfFile = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val displayTitle = entity.title.ifBlank { url }
        // The title the notifications show, kept to the download's own: it starts as the
        // "Downloading from X" placeholder, which the engine's name for it (or its first file's)
        // replaces — the finished notice still said "Downloading from Wikimedia" when the Library
        // card had the file's name.
        val liveTitle = java.util.concurrent.atomic.AtomicReference(displayTitle)
        suspend fun updateTitle(title: String) {
            dao.updateTitle(downloadId, title)
            liveTitle.set(title)
        }
        val incognito = entity.incognito
        // Saved into the app's private folder (PrivateVault), not the gallery.
        val isPrivate = entity.isPrivate
        DownloadNotifications.setPrivate(downloadId, isPrivate)
        DownloadLog.setIncognito(downloadId, incognito || isPrivate)
        DownloadLog.line(applicationContext, downloadId, "start $url")
        // The song preview sheet's own editable title/artist (SongPreviewCard) — see
        // DownloadEntity.overrideTitle/overrideArtist's own doc comment. Empty string (not null)
        // is this argv's own "not set" sentinel, same convention every other optional string arg
        // passed to the Python wrappers already uses. Computed here (not in EngineCommands with
        // the other wrapper arguments) since the final-file handling block, well above that point in
        // the file, also needs these to update the DB's own displayed title/artist.
        val overrideTitle = entity.overrideTitle.orEmpty()
        val overrideArtist = entity.overrideArtist.orEmpty()

        // A resumed/retried download already has real progress sitting in the DB from its last
        // run — starting the notification back at a bare indeterminate spinner (only for the first
        // real progress line or file to arrive to correct it) would visibly regress what the user
        // already saw before it paused. Same item-count-wins-over-bytes priority as
        // computeProgressPercent below (not reused directly — that closure isn't in scope yet here).
        val initialPercent = when {
            entity.totalItems > 1 -> ((entity.downloadedItems.toFloat() / entity.totalItems) * 100).toInt().coerceIn(0, 100)
            entity.expectedBytes > 0 -> (((entity.totalBytes + entity.liveBytes).toFloat() / entity.expectedBytes) * 100).toInt().coerceIn(0, 100)
            else -> null
        }
        // A single, fixed, generic notification id shared by every concurrently running download
        // — never a per-download one — is the only thing setForeground(ForegroundInfo(...)) ever
        // registers now. See FOREGROUND_SERVICE_NOTIFICATION_ID's doc comment for why: a
        // per-download id here used to leave that exact notification permanently stuck (flags
        // ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE, uncancellable) once this worker finished,
        // reproduced live even long after the underlying service was confirmed destroyed.
        //
        // Called *before* DownloadConcurrencyGate.acquire() below, not after — a worker that has to
        // wait its turn at the gate used to sit as an unprotected plain background task for however
        // long that wait takes (potentially indefinite — see the gate's own doc comment), which
        // Android's background execution limits can kill outright before the worker ever gets to
        // become a real foreground service. Promoting first means the wait itself happens under
        // foreground-service protection.
        // Kept inside the outer try/finally and paired before the 500ms settle delay so cancellation
        // during the delay or subsequent DB writes can never leak markForegroundStarted().
        if (setForegroundSafely(createForegroundInfo())) {
            foregroundStarted.set(true)
            DownloadNotifications.markForegroundStarted()
            delay(500)
        }
        // Woken inside the schedule window, no scheduled download is waiting for the window any
        // more, only for a slot: all of them go to QUEUED now. Each only changed when it got a
        // slot (RUNNING), and Android wakes their jobs one at a time, so with the alarm off a big
        // batch kept saying "waiting for the scheduled time window" long after it opened, then
        // went to Running one by one (seen live with 8). Start now only moves this one, and so
        // does a start time of its own ("Start at…"): its job only runs once that time has come.
        if (DownloadDispatcher.isWithinScheduleWindow(applicationContext)) {
            dao.releaseScheduled(System.currentTimeMillis())
        } else if (entity.forceStart || entity.scheduledAt != null) {
            dao.updateStatusIfIn(downloadId, DownloadStatus.QUEUED, listOf(DownloadStatus.SCHEDULED))
        }
            if (pacing != null) {
                val go = PacingGate.await(
                    applicationContext, downloadId, this@DownloadWorker, pacing,
                    queueOrder = entity?.queueOrder ?: 0,
                    dateAdded = entity?.dateAdded ?: System.currentTimeMillis(),
                ) { note -> if (note != null) DownloadNotes.set(downloadId, note) else DownloadNotes.clear(downloadId) }
                if (!go) {
                    // Its start would come after the window closes: the next window.
                    DownloadDispatcher.suspendForSchedule(applicationContext, downloadId)
                    return Result.success()
                }
                pacingClaimed.set(true)
            }
            // Blocks here (not a hard failure) until a concurrency slot is actually free. Every
            // queued download's worker waits here in line (one job per download, see
            // DownloadDispatcher.enqueueWork) — this is what enforces the limit and the order. release() is in
            // its own try/finally right below, not this outer one — so that if acquire() itself
            // throws/gets cancelled before ever incrementing the counter, release() correctly never
            // runs for a slot this worker never actually took.
            // The job has no network condition (see DownloadDispatcher.enqueueWorkMany): it waits
            // here, before taking a slot, until the network is usable — Wi-Fi with Wi-Fi only on.
            // The Queue card says "Waiting for a network connection" meanwhile (NetworkStatus).
            // Re-check the schedule window on each poll so a Wi-Fi drop past window close suspends
            // back to SCHEDULED instead of holding the foreground service and PacingGate all day.
            while (com.comfort.app.util.downloadNetwork(applicationContext) != com.comfort.app.util.DownloadNetwork.OK) {
                if (!entity.forceStart && !ownStartTime &&
                    GalleryDlPreferences.isScheduleEnabled(applicationContext) &&
                    DownloadDispatcher.scheduleDelayMillis(applicationContext) > com.comfort.app.data.DispatchTiming.EARLY_WAKE_GRACE_MS
                ) {
                    DownloadDispatcher.suspendForSchedule(applicationContext, downloadId)
                    return Result.success()
                }
                kotlinx.coroutines.delay(NETWORK_POLL_MS)
            }
            if (gateLane != null) DownloadLog.line(applicationContext, downloadId, "Instagram: signed in, one at a time with other Instagram downloads")
            DownloadConcurrencyGate.acquire(
                applicationContext, downloadId,
                queueOrder = entity?.queueOrder ?: 0,
                dateAdded = entity?.dateAdded ?: System.currentTimeMillis(),
                lane = gateLane,
            )
            gateAcquired.set(true)
            // The real, per-download notification the user actually reads - posted as a plain
            // notify() to its own id, entirely separate from the foreground-service one above, so
            // it's always freely updatable/cancellable regardless of that service's lifecycle.
            // Only once this download has a slot: every queued download's worker now waits at the
            // gate (one job per download, see DownloadDispatcher.enqueueWork), and posting before
            // it gave each waiting one its own "downloading" notification.
            // Inside the try (not before it): acquire() has already taken a slot, so anything that
            // throws between there and the finally's release() — this notification call included —
            // would otherwise leak it permanently and starve every other queued download.
            try {
            DownloadNotifications.updateProgress(applicationContext, downloadId, liveTitle.get(), entity?.downloadedItems ?: 0, initialPercent)
            return withContext(Dispatchers.IO) {
                try {
                // Re-checked fresh here, not the `entity` snapshot fetched before this worker ever
                // waited at the concurrency gate above — a Pause/Cancel tapped while this worker
                // was blocked there already wrote PAUSED/CANCELLED and requested this exact job's
                // own cancellation, but per this file's other cancellation-race comments, that's
                // only noticed at this coroutine's own next suspension point, not synchronously.
                // An unconditional RUNNING write here would silently overwrite that already-
                // recorded pause/cancel the instant the gate lets this worker through, before its
                // own cancellation ever catches up — showing "Downloading..." for a download the
                // user just explicitly stopped.
                // One conditional write, not a read then a write: a pause/cancel landing between the
                // two used to be overwritten with RUNNING, and the cancellation then requeued it
                // (RUNNING -> QUEUED), bringing a paused download back. Only a download still
                // waiting to start (or one whose earlier run was cut off, still RUNNING) starts.
                // The window may have closed while this worker waited for a slot: only an open
                // window was checked when it woke, so a long queue kept starting downloads after
                // the end time until it was empty. Back to waiting for the next window instead,
                // the way a download the window closes on mid-transfer goes (Up next excepted).
                // A start time of its own ("Start at…") replaces the window, like Start now. A
                // random start time (Random start times, kept in the same column) doesn't: it's
                // the window's own, so the window still applies.
                if (!entity.forceStart && !ownStartTime &&
                    GalleryDlPreferences.isScheduleEnabled(applicationContext)
                ) {
                    val windowDelay = DownloadDispatcher.scheduleDelayMillis(applicationContext)
                    if (windowDelay > com.comfort.app.data.DispatchTiming.EARLY_WAKE_GRACE_MS) {
                        DownloadDispatcher.suspendForSchedule(applicationContext, downloadId)
                        return@withContext Result.success()
                    } else if (windowDelay > 0L) {
                        // Alarm woke a few seconds before the window opened: wait out the tiny
                        // remainder here instead of bouncing back to SCHEDULED.
                        kotlinx.coroutines.delay(windowDelay)
                    }
                }
                val started = dao.updateStatusIfIn(
                    downloadId, DownloadStatus.RUNNING,
                    listOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.RUNNING),
                )
                if (started == 0) {
                    DownloadNotifications.cancel(applicationContext, downloadId)
                    return@withContext Result.success()
                }
                val startTime = System.currentTimeMillis()
                dao.setStartTime(downloadId, startTime)

                // Sites gallery-dl can't parse at all skip the gallery-dl attempt entirely;
                // everything else goes through gallery-dl first since that's the engine with real
                // gallery/image support, with yt-dlp used afterward as a fallback or a same-post
                // video supplement (see below) — including TikTok, whose "photo mode" slideshow
                // posts are real image galleries, not video (see VideoSiteRouter's own doc comment).
                // Instagram posts/reels start on Instaloader when that setting is on (see
                // VideoSiteRouter.resolveEngine) — except when this download asked for something
                // only yt-dlp can do: a trimmed clip or an audio-only extraction. Instaloader just
                // fetches the original file, so it would silently ignore both.
                val wantsYtDlpOnlyProcessing = !entity?.clipRange.isNullOrBlank() ||
                    (entity?.videoQuality ?: GalleryDlPreferences.getVideoQuality(applicationContext).name) == VideoQuality.AUDIO_ONLY.name
                // A blocked Instagram post: Instaloader alone (DownloadDispatcher refused the rest).
                val instaloaderOnly = VideoSiteRouter.isInstaloaderOnly(applicationContext, url)
                val engine = VideoSiteRouter.resolveEngine(applicationContext, url).let {
                    if (it == DownloadEngine.INSTALOADER && wantsYtDlpOnlyProcessing && !instaloaderOnly) VideoSiteRouter.classify(url) else it
                }

                // The share-picker flow already knows the total (it enumerated the gallery to
                // render itself) and passes it in up front; everything else — Home screen,
                // instant share — starts with it unknown. Enumerate once here (gallery-dl sites
                // only — yt-dlp-routed sites don't have gallery-dl item metadata to enumerate) so
                // the progress bar can show a real percentage instead of indeterminate, and so we
                // know up front whether the gallery contains a video worth a yt-dlp supplement
                // pass afterward. A count exactly at MAX_ITEMS might just be where the listing got
                // truncated, not the real total, so it's deliberately not trusted in that case.
                // Mirrors the totalItems DB column for the notification's own progress percent (see
                // computeProgressPercent below) — set here upfront and again just below once the
                // gallery-dl listing pass (if any) determines the real count, same two points that
                // already write it to the DB.
                val totalItemsRef = AtomicInteger(entity?.totalItems ?: 0)
                var hasVideoItem = false
                // Every listed item is a video — see EnginePlan.GalleryDlFirst. Only trusted from a
                // complete listing (under MAX_ITEMS), so a truncated one can't hide an image.
                var onlyVideos = false
                // The listing is only a helper (item count, video check), so it gets LISTING_CAP_MS
                // before the download goes ahead without it. On Reddit gallery-dl's shared client ID
                // can be rate-limited, and gallery-dl then sleeps silently until the limit resets —
                // 6 minutes seen live (2026-10-06), with the queue card showing nothing. Cancelling
                // kills the Python job (PythonRuntime.run).
                var listingTimedOut = false
                // Engines switched on, and their order (Settings › Updates and engines).
                val engineChoice = EngineChoice.load(applicationContext)
                // Pictures alongside videos — so a yt-dlp-first order still hands them to gallery-dl.
                var hasImageItem = false
                // Listing runs whenever itemFilter is null, NOT only when totalItems isn't known
                // yet — those are two separate concerns that used to share one gate. totalItems
                // already being known (a resumed/retried download whose first attempt already
                // wrote it) is a reason to skip *re-writing* it, but it says nothing about
                // whether hasVideoItem was ever actually determined; hasVideoItem itself is never
                // persisted, so without this every resume of a paused/interrupted download
                // silently defaulted it back to false — on a host outside
                // VideoSiteRouter.alwaysSupplementVideoHosts (Reddit, Twitter/X, ...), that
                // permanently dropped the yt-dlp video-supplement pass for a mixed post's video on
                // every subsequent resume, with no error and no trace it had ever been there.
                // The Configure sheet's engine pick, if any: that engine alone runs (see below).
                val engineOverride = entity?.engineOverride?.let { name -> DownloadEngine.entries.firstOrNull { it.name == name } }
                val wantsListing = engine == DownloadEngine.GALLERY_DL && entity?.itemFilter == null &&
                    engineChoice.isOn(DownloadEngine.GALLERY_DL) && (engineOverride == null || engineOverride == DownloadEngine.GALLERY_DL)
                // yt-dlp set to go first (Settings › Updates and engines): the listing only decides
                // whether gallery-dl fetches pictures after it, so it runs alongside yt-dlp rather
                // than before — a video no longer waits for it (see EnginePlan.YtDlpFirst).
                val listingAlongside = wantsListing && engineOverride == null &&
                    engineChoice.isOn(DownloadEngine.YT_DLP) && !VideoSiteRouter.isGalleryDlOnly(url) &&
                    !engineChoice.before(DownloadEngine.GALLERY_DL, DownloadEngine.YT_DLP)
                // Set when that listing starts (inside the engines' scope below); the plan asks it.
                val alongsideListing = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Deferred<Boolean>?>(null)
                // What a listing tells the card before the first file: the whole download's size
                // when every file's is known (its bar by bytes, the count beside it, as an Instagram
                // carousel's), and its first picture as its cover.
                val listedWhole = AtomicLong(0)
                // The sheet looked the selected items' sizes up (a YouTube list gives none): the
                // whole download's size, as a listing's would be.
                entity?.listedBytes?.takeIf { it > 0L }?.let { whole ->
                    com.comfort.app.data.DownloadNotes.setSizedWhole(downloadId, true)
                    dao.setExpectedBytes(downloadId, whole)
                    listedWhole.set(whole)
                }
                suspend fun fromListing(listed: List<com.comfort.app.util.GalleryItem>) {
                    if (listed.size in 2 until GalleryDlListing.MAX_ITEMS && listed.all { (it.sizeBytes ?: 0L) > 0L }) {
                        val whole = listed.sumOf { it.sizeBytes ?: 0L }
                        com.comfort.app.data.DownloadNotes.setSizedWhole(downloadId, true)
                        dao.setExpectedBytes(downloadId, whole)
                        listedWhole.set(whole)
                    }
                    if (entity?.thumbnailPath.isNullOrBlank()) {
                        listed.firstOrNull { it.url.startsWith("http") && it.filename?.let(VideoSiteRouter::isVideoFilename) != true }?.url?.let { cover ->
                            coverAlongside(dao, downloadId, cover)
                        }
                    }
                }
                if (wantsListing && !listingAlongside) {
                    val listing = withTimeoutOrNull(LISTING_CAP_MS) { GalleryDlListing.listItems(applicationContext, url) }
                    listingTimedOut = listing == null
                    val listed = listing?.items.orEmpty()
                    if ((entity?.totalItems ?: 0) <= 0 && listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS) {
                        dao.setTotalItems(downloadId, listed.size)
                        totalItemsRef.set(listed.size)
                    }
                    fromListing(listed)
                    hasVideoItem = listed.any { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) == true }
                    onlyVideos = listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS &&
                        listed.all { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) == true }
                    hasImageItem = listed.any { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) != true }
                }
                // Spotify album/playlist links need the same upfront item count a gallery-dl
                // gallery gets (a track link's own listing is always exactly 1, so this is a
                // no-op for that case) — spotify_wrapper.py's own download() call below reports
                // each track's real final file the same way a multi-item gallery-dl download
                // already does, so this is the only Spotify-specific wiring the multi-item case
                // actually needs; everything downstream (item counting, progress %) is engine-
                // agnostic already.
                if (engine == DownloadEngine.SPOTIFY && (entity?.totalItems ?: 0) <= 0 && entity?.itemFilter == null) {
                    val listed = GalleryDlListing.listItems(applicationContext, url).items
                    if (listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS) {
                        dao.setTotalItems(downloadId, listed.size)
                        totalItemsRef.set(listed.size)
                    }
                }
                if (isStopped) {
                    // Result.success(), not failure() — this WorkRequest only shares a WorkManager
                    // "queue" name with unrelated downloads to cap concurrency (see
                    // DownloadDispatcher's round-robin slots), not because they depend on each
                    // other. Result.failure() propagates through enqueueUniqueWork's chain and
                    // auto-fails every OTHER download still queued behind this one in the same
                    // slot — without ever running them — permanently freezing them at "waiting to
                    // start" with no error surfaced (reproduced live). Our own DB status column is
                    // the real source of truth for this download's outcome; WorkManager's Result
                    // only needs to say "done, move on to the next queued item".
                    requeueIfStillRunning(dao, downloadId)
                    DownloadNotifications.cancel(applicationContext, downloadId)
                    return@withContext Result.success()
                }

                // Normalized into a private per-download temp copy — NOT rewritten in place on the
                // real cookies.txt, which this used to do. cookies.txt is shared by every
                // concurrently running download (see DownloadDispatcher's round-robin queues), and
                // an in-place read-then-write with no locking around it is a genuine TOCTOU race:
                // reproduced live as the real cookies.txt getting reduced to 0 bytes — permanently,
                // no way to recover the content — after enough concurrent downloads hit this same
                // line close together (one worker's writeText() truncating the file out from under
                // another worker's concurrent readText()). A private copy per worker sidesteps the
                // shared-mutable-file problem entirely instead of trying to lock around it.
                val cookiesPath = CookieStore.file(applicationContext)
                // length() > 0, not just exists() — an empty cookies.txt (reproduced live: a
                // corrupted 0-byte file, from the very race this normalization step used to cause)
                // still "exists" but gallery-dl/yt-dlp both hard-reject it as not looking like a
                // real Netscape cookies file, which used to fail every download outright even
                // though a *missing* cookies file downloads just fine anonymously. Treating "empty"
                // the same as "absent" means a bad cookies file degrades to normal anonymous
                // behavior instead of breaking every download regardless of whether that particular
                // site even needs cookies.
                val savedCookies = if (cookiesPath.exists() && cookiesPath.length() > 0) {
                    GalleryDlPreferences.filterCookiesByDisabledDomains(
                        cookiesPath.readText().replace("\r\n", "\n"),
                        GalleryDlPreferences.getDisabledCookieDomains(applicationContext),
                    )
                } else null
                val browserExtracted = if (
                    engineOverride == null &&
                    (entity?.itemFilter == null || pickedSlides(entity.itemFilter) != null) &&
                    VideoSiteRouter.isInstagramPost(url) &&
                    GalleryDlPreferences.isBrowserRouteInstagram(applicationContext)
                ) {
                    DownloadLog.line(applicationContext, downloadId, "Instagram: trying passive background browser extraction")
                    val effectiveQuality = entity?.videoQuality?.let { runCatching { com.comfort.app.data.VideoQuality.valueOf(it) }.getOrNull() }
                        ?: GalleryDlPreferences.getVideoQuality(applicationContext)
                    // What the preview's browser found a minute ago (GalleryDlListing), else afresh.
                    (com.comfort.app.util.GalleryDlListing.recentBrowserExtraction(url, effectiveQuality)
                        ?: com.comfort.app.util.BackgroundBrowserExtractor.extractInstagram(applicationContext, url, effectiveQuality)).also { got ->
                        if (got != null) {
                            // Its card's picture while it downloads, as an engine's thumbnail
                            // report gives (the first file saved replaces it). A direct file has none.
                            got.coverUrl?.let { cover -> coverAlongside(dao, downloadId, cover) }
                            DownloadLog.line(applicationContext, downloadId, "Instagram: resolved via background browser (video=${got.isVideo}, pairedAudio=${got.pairedAudioUrl != null}, slides=${got.carouselSlides.size}, quality='${got.qualityNote}', title='${got.pageTitle.take(60)}', uploader='${got.uploader}', cover=${got.coverUrl?.substringBefore('?')?.takeLast(40) ?: "none"})")
                            runCatching {
                                val cm = android.webkit.CookieManager.getInstance()
                                val cookies = linkedMapOf<String, String>()
                                for (link in listOfNotNull(url, got.primaryUrl, got.pairedAudioUrl)) {
                                    val host = android.net.Uri.parse(link).host ?: continue
                                    cm.getCookie(link)?.takeIf { it.isNotBlank() }?.let { cookies[host] = it }
                                }
                                com.comfort.app.data.BrowserCookies.save(applicationContext, got.primaryUrl, cookies)
                            }
                        } else {
                            DownloadLog.line(applicationContext, downloadId, "Instagram: background browser found no direct media, falling back to engines")
                        }
                    }
                } else null
                if (browserExtracted == null && VideoSiteRouter.isBrowserOnly(applicationContext, url)) {
                    throw java.io.IOException("Background browser found no media and other engines are blocked for instagram.com")
                }
                val effectiveUrl = browserExtracted?.primaryUrl ?: url
                val effectiveEntity = if (browserExtracted != null && entity != null) {
                    fun shellQ(v: String) = "'" + v.replace("'", "'\\''") + "'"
                    fun metaLit(v: String) = "#" + v.replace("\\", "/").replace("%", "%%").replace(":", "\\:")
                    val extra = buildString {
                        if (!entity.extraCommands.isNullOrBlank()) append(entity.extraCommands).append(' ')
                        append("--referer ").append(shellQ(browserExtracted.referer))
                        if (browserExtracted.userAgent.isNotBlank()) append(" --user-agent ").append(shellQ(browserExtracted.userAgent))
                        append(" --comfort-direct-fallback")
                        browserExtracted.pairedAudioUrl?.let { append(" --comfort-merge-audio ").append(shellQ(it)) }
                        val uploader = browserExtracted.uploader.trim().ifBlank { "instagram.com" }
                        append(" --parse-metadata ").append(shellQ(metaLit(uploader) + ":#(?P<uploader>.+)"))
                        // Without this, yt-dlp runs the generic extractor on the signed fbcdn.net /
                        // cdninstagram.com CDN link, making [{category}] in the filename say "fbcdn".
                        append(" --parse-metadata ").append(shellQ("#instagram:#(?P<extractor>.+)"))
                        append(" --parse-metadata ").append(shellQ("#Instagram:#(?P<extractor_key>.+)"))
                        val shortcode = android.net.Uri.parse(url).pathSegments.lastOrNull { it.isNotBlank() && it != "reel" && it != "reels" && it != "p" }
                        val cleanTitle = browserExtracted.description.trim()
                            .ifBlank {
                                browserExtracted.pageTitle.trim()
                                    .removeSuffix("• Instagram").removeSuffix("| Instagram").trim()
                            }
                            .ifBlank { if (shortcode != null) "Instagram $shortcode" else "Instagram" }
                        append(" --parse-metadata ").append(shellQ(metaLit(cleanTitle) + ":#(?P<title>.+)"))
                        // The post's date (for "Use upload date", and the file's own tags) and its
                        // whole caption, from the page's data: a direct file has neither.
                        browserExtracted.uploadedAt?.let { at ->
                            val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(at * 1000))
                            append(" --parse-metadata ").append(shellQ("#$day:#(?P<upload_date>.+)"))
                        }
                        browserExtracted.description.takeIf { it.isNotBlank() }?.let { caption ->
                            append(" --parse-metadata ").append(shellQ(metaLit(caption) + ":(?s)#(?P<description>.+)"))
                        }
                    }
                    if (browserExtracted.pageTitle.isNotBlank()) {
                        val extractedTitle = browserExtracted.pageTitle.trim()
                            .removeSuffix("• Instagram").removeSuffix("| Instagram").trim()
                        if (extractedTitle.isNotBlank()) updateTitle(extractedTitle)
                    }
                    entity.copy(extraCommands = extra)
                } else entity

                // A file caught in the in-app browser: the browser's cookies for it, for this
                // download alone (BrowserCookies), never the cookie list's.
                val withBrowserCookies = com.comfort.app.data.BrowserCookies.mergeInto(applicationContext, effectiveUrl, savedCookies.orEmpty())
                val normalizedCookiesPath = (withBrowserCookies ?: savedCookies)?.let { text ->
                    // Always this download's own copy, filtered or not: the engines write their
                    // cookie jar back to the file they were given when they finish (yt-dlp with a
                    // plain truncating open), so handing every run the shared cookies.txt let one
                    // run empty it while another was reading it — the same 0-byte loss as above,
                    // only when no site was switched off (the default).
                    File(applicationContext.cacheDir, "cookies-normalized-$downloadId.txt").apply { writeText(text) }
                }

                // gallery-dl needs a real filesystem path to write to; stage downloads here,
                // then move each finished file into the public gallery via MediaStore so it's
                // actually visible in the Photos/Gallery app instead of stuck in private storage.
                val stagingDir = File(applicationContext.cacheDir, "gallery-dl-staging/$downloadId").apply { mkdirs() }
                // Not started on a full phone: it would fail part-way with a half-written file and
                // an engine's I/O error instead of saying why (the error lands in the catch below).
                StorageCheck.shortfall(stagingDir, entity?.expectedBytes ?: 0)?.let { free ->
                    throw java.io.IOException(applicationContext.getString(
                        R.string.not_enough_space_x_free, android.text.format.Formatter.formatShortFileSize(applicationContext, free),
                    ))
                }
                val savedCount = AtomicInteger(entity?.downloadedItems ?: 0)
                // Files done but not handed over yet: a carousel's slides are handed over in the
                // post's order, and one done before an earlier one waits. Shown in the count all
                // the same ("2 of 7" stayed with five done, waiting on the third: recorded).
                val countAhead = AtomicInteger(0)
                val bytesSoFar = AtomicLong(entity?.totalBytes ?: 0L)
                // Local mirror of the [size] line's DB column for the notification's own percent —
                // cheaper than a DB round-trip per progress line. Same item-count-wins-over-bytes
                // priority QueueScreen's own progress bar uses, so the notification and the in-app
                // card never visibly disagree.
                val expectedBytesRef = AtomicLong(listedWhole.get())
                val currentFileBytesRef = AtomicLong(0)
                // Finished sub-stream bytes (e.g. a video stream finished while its audio stream
                // downloads before merging) in a whole-sized multi-item download, so switching to
                // the audio stream doesn't drop the bar backwards.
                val pendingStreamBytes = AtomicLong(0)
                // Remaining in-flight bytes of parallel slides (Instagram browser carousel) while
                // another slide finishes and emits File, so finishing slide 1 doesn't wipe slide 2's
                // progress until the next 1-second tick.
                val parallelInFlightBytes = AtomicLong(0)
                // Files handed over and held until they're saved (saveHeldFiles): still part of
                // what's come down. An engine's progress is its file's alone, so without them the
                // card's bar went back each time one finished, until the end saved them.
                val heldBytes = AtomicLong(0)
                fun computeProgressPercent(): Int? {
                    val totalItems = totalItemsRef.get()
                    // Sized as a whole (DownloadNotes.sizedWhole): by bytes, as its card.
                    if (expectedBytesRef.get() > 0 && downloadId in com.comfort.app.data.DownloadNotes.sizedWhole.value) {
                        val soFar = bytesSoFar.get() + heldBytes.get() + pendingStreamBytes.get() + currentFileBytesRef.get()
                        return ((soFar.toFloat() / expectedBytesRef.get()) * 100).toInt().coerceIn(0, 100)
                    }
                    if (totalItems > 1) {
                        val done = savedCount.get() + countAhead.get()
                        return ((done.toFloat() / maxOf(totalItems, done)) * 100).toInt().coerceIn(0, 100)
                    }
                    // Multi-item download with unknown total count after item 1 finished: stay
                    // indeterminate instead of bouncing against each new file's single-file size.
                    if (savedCount.get() >= 1) return null
                    val expectedBytes = expectedBytesRef.get()
                    if (expectedBytes > 0) {
                        val soFar = bytesSoFar.get() + currentFileBytesRef.get()
                        return ((soFar.toFloat() / expectedBytes) * 100).toInt().coerceIn(0, 100)
                    }
                    return null
                }
                // The actual reason nothing came down, straight from gallery-dl/yt-dlp's own
                // "[error] ..." lines — shown instead of the generic fallback below when nothing
                // gets saved, so a real cause (blocked, login required, no formats found, ...) is
                // visible instead of every failure looking identical.
                // Set when the engine process itself failed to start (ENGINE_START_FAILURE).
                val enginesCouldntStart = java.util.concurrent.atomic.AtomicBoolean(false)
                val lastErrorLine = java.util.concurrent.atomic.AtomicReference<String?>(null)
                // A site said "too many requests" during the run (EngineEvent.SiteLimited): "" or,
                // when it said, the time its limit resets ("21:54"; Tumblr's daily limit).
                val siteLimited = java.util.concurrent.atomic.AtomicReference<String?>(null)
                // Files the engines downloaded that couldn't be saved to the gallery, with their
                // place in the download. By name: the end-of-run sweep tries a file that failed
                // again, and one saved then isn't missing any more (it was still counted, "1 of 10"
                // for a post of 9) and keeps its place.
                val saveFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
                // Each file's place in the download (SavedFile.position), apart from savedCount:
                // that goes down when a save fails, so a later file took the same place, and a file
                // a retry fetched went last. Places an earlier run left empty (files it couldn't
                // save) are filled first, in the engine's order: the retried file goes back where
                // it was.
                val usedPositions = dao.savedFilePositions(downloadId).toSet()
                // A download that finished before (this run fetches its missing items): files are
                // saved with its time, so they sit with the rest in the gallery, not as today's.
                val originalSavedAt = entity?.finishedAt
                val lastUsedPosition = usedPositions.maxOrNull() ?: 0
                val lastPosition = AtomicInteger(maxOf(lastUsedPosition, savedCount.get()))
                val emptyPositions = java.util.ArrayDeque((1..lastUsedPosition).filter { it !in usedPositions })
                fun nextPosition(): Int = synchronized(emptyPositions) { emptyPositions.pollFirst() } ?: lastPosition.incrementAndGet()
                // Each engine's own error, for the errored card's info sheet (lastErrorLine above is
                // the one-line summary). Keyed by engine name in the order the engines ran; an
                // engine that ran without an error is listed too (see errorDetailsJson below).
                val engineErrors = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
                // The wrappers' notes on extra commands they left out (see EngineEvent.Note).
                val extraNotes = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
                val attemptedEngines = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
                val currentEngine = java.util.concurrent.atomic.AtomicReference<String?>(null)
                fun recordEngineError(message: String) {
                    val engine = currentEngine.get() ?: return
                    // First error per engine wins, unless it's the unusable kind (see
                    // sanitizeErrorMessage) — same rule as lastErrorLine.
                    engineErrors.merge(engine, message) { current, new ->
                        if (GalleryDlListing.sanitizeErrorMessage(current) != current) new else current
                    }
                }
                fun errorDetailsJson(extra: Pair<String, String>? = null): String? {
                    val entries = org.json.JSONArray()
                    synchronized(attemptedEngines) {
                        for (engine in attemptedEngines) {
                            val message = engineErrors[engine] ?: applicationContext.getString(R.string.ran_but_found_nothing_to_download)
                            entries.put(org.json.JSONObject().put("engine", engine).put("message", message.take(2000)))
                        }
                    }
                    extra?.let { (engine, message) ->
                        entries.put(org.json.JSONObject().put("engine", engine).put("message", message.take(2000)))
                    }
                    // Left-out extra commands, after the engines: often the reason it failed.
                    val notes = synchronized(extraNotes) { extraNotes.toList() }
                    if (notes.isNotEmpty()) {
                        entries.put(
                            org.json.JSONObject()
                                .put("engine", applicationContext.getString(R.string.extra_notes_title))
                                .put("message", notes.joinToString("\n").take(2000)),
                        )
                    }
                    return if (entries.length() == 0) null else entries.toString()
                }

                // The placeholder title set at enqueue time (see DownloadDispatcher) always starts
                // this way — used below to tell "still showing the placeholder" apart from "the
                // user already renamed this" so a real poster/caption title only ever replaces the
                // former, never clobbers a deliberate rename.
                val hasPlaceholderTitle = entity?.title?.let { isPlaceholderTitle(it, url) } != false
                // Set once an engine has named the download itself (EngineEvent.Title). Its title is
                // the real one; the filename-derived one would replace it with restricted-filename
                // underscores ("jawed - Me_at_the_zoo"). First one wins: Spotify's own beats the
                // matched YouTube video's that its yt-dlp run sends after.
                val engineNamedTitle = AtomicBoolean(false)
                // The video sub-file's format tags ("240p|MP4"). A merge reports the audio's last, so
                // the card kept "106 kbps OPUS" for a finished video; restored once the file lands.
                val videoFormatTags = java.util.concurrent.atomic.AtomicReference<String?>(null)
                val downloadingAudio = AtomicBoolean(false)

                // A multi-item gallery-dl download pins its thumbnail to whichever item finishes
                // first (setThumbnailIfAbsent below) so it doesn't keep flickering to the latest
                // item as more come in. That ambiguity doesn't exist for a single-item download —
                // every yt-dlp download, or a lone-item gallery-dl one — so its real local file
                // should always be free to replace an earlier remote thumbnail preview (see the
                // [thumbnail] branch below) rather than being blocked by an already-filled slot.
                val singleItemDownload = (entity?.totalItems ?: 1) <= 1

                // The schedule window only ever gated a download from *starting* (see
                // DownloadDispatcher.enqueueWork's own setInitialDelay) — nothing here noticed the
                // window closing on a download already RUNNING, so a long-running one (a big video,
                // a large gallery) could freely bleed straight through into the restricted hours a
                // "night-time only" schedule is meant to keep data usage out of. Re-checked at most
                // once every 60s of wall-clock (not on every single output line, which for a fast
                // multi-item gallery-dl gallery can be many times a second) to keep this cheap;
                // scheduleClosedPauseRequested guards against firing pauseDownload() more than once
                // if several lines arrive in the same window right as it closes — WorkManager's own
                // cancellation of this same job takes a moment to actually propagate back in.
                val lastScheduleCheckMs = AtomicLong(0L)
                val scheduleClosedPauseRequested = AtomicBoolean(false)
                // forceStart is startNow()'s own marker for "the user explicitly jumped
                // this past the schedule window" (see DownloadDispatcher.startNow/repairIfJobDead).
                // Without this, the periodic check below would pause a Start-Now'd download within
                // its first minute anyway the instant the window happens to already be closed —
                // silently undoing the very override the user just tapped. Snapshotted once from the
                // entity fetched at the top of doWork(), not re-read live, so this exemption covers
                // this entire run exactly like the initial forceImmediate skip already did.
                // A start time the user set ("Start at…") is the same explicit override; a random
                // start time (ownStartTime above) is not.
                val startedViaStartNow = entity?.forceStart == true || ownStartTime

                // suspend, not a plain lambda — PythonRuntime's onLine has no JNI-reentrancy
                // constraint (unlike Chaquopy's old synchronous callback), so every DB write below
                // is a direct, awaited suspend call instead of a fire-and-launch job collected into
                // a separate list and joined afterward.
                // When data last arrived, and when the engine itself last reported progress (only
                // yt-dlp does) — see the transfer monitor around the engine run below.
                // The network went away at some point during this run (the watchdog below), and
                // whether this run already sent the download back to wait for it (once only).
                val networkInterrupted = AtomicBoolean(false)
                val networkWaitRequested = AtomicBoolean(false)
                val lastDataAt = java.util.concurrent.atomic.AtomicLong(0L)
                val lastProgressLineAt = java.util.concurrent.atomic.AtomicLong(0L)
                // That monitor's measured speed (MB/s), so a file landing doesn't overwrite it with a
                // whole-download average.
                val measuredSpeedMbs = java.util.concurrent.atomic.AtomicReference(0f)
                // Android counts the app's traffic here: the speed shown is that (NetSpeed).
                val netCounted = com.comfort.app.data.NetSpeed.supported
                // Files are saved to the gallery here, not as each one arrives: the File event holds
                // them (heldFiles), and saveHeldFiles() saves them together when the download ends —
                // also on pause or cancel, so nothing finished is lost — or in batches for a big one.
                // (file, is audio, its 1-based place in the download — SavedFile.position)
                val heldFiles = java.util.Collections.synchronizedList(mutableListOf<Triple<File, Boolean, Int>>())
                // Names the engines shortened to leave room for their temporary names, without the
                // extension -> the longer name to save the file under (EngineEvent.File.fullName):
                // renamed in the staging folder just before it's copied into the gallery.
                val savedNames = java.util.concurrent.ConcurrentHashMap<String, String>()
                // A file's name without extension as saved -> as the gallery (or the private
                // folder) named it, when that differs: "clip (1)" for a name already taken. Its
                // info, description and subtitles are saved after it under the same name
                // ("clip (1).info.json"), not their own "(1)" ("clip.info (1).json"), which no
                // longer went with it (Move to private couldn't find them, reported).
                val galleryStems = java.util.concurrent.ConcurrentHashMap<String, String>()
                // Staging path -> when it was published (ms), for "Use upload date as file date".
                val uploadDates = java.util.concurrent.ConcurrentHashMap<String, Long>()
                val useUploadDate = GalleryDlPreferences.isUploadDateAsFileDate(applicationContext)
                // "A folder per site" / "A folder per playlist or album": the folders below the usual
                // one the files go in. The playlist's name comes from the engine (Collection), before
                // its first file.
                val folderPerSite = GalleryDlPreferences.isFolderPerSite(applicationContext)
                val folderPerPlaylist = GalleryDlPreferences.isFolderPerPlaylist(applicationContext)
                val collectionName = java.util.concurrent.atomic.AtomicReference<String?>(null)
                fun saveSubPath(): String? = MediaStoreHelper.subPath(
                    if (folderPerSite) com.comfort.app.data.VideoSiteRouter.siteName(url, "") else null,
                    if (folderPerPlaylist) collectionName.get() else null,
                )

                val imageSaveFormat = com.comfort.app.data.ImageSaveFormat.fromStored(entity?.outputFormat)

                // [firstOfDownload]: the download's first file, whose thumbnail is the Library's.
                suspend fun saveFile(original: File, isAudioFile: Boolean, firstOfDownload: Boolean = false, position: Int = 0) {
                    val originalSize = original.length()
                    var candidate = when (imageSaveFormat) {
                        com.comfort.app.data.ImageSaveFormat.JPG,
                        com.comfort.app.data.ImageSaveFormat.PNG,
                        com.comfort.app.data.ImageSaveFormat.WEBP,
                        -> ImageConverter.convertImage(original, imageSaveFormat)
                        com.comfort.app.data.ImageSaveFormat.CBZ -> original
                        com.comfort.app.data.ImageSaveFormat.ORIGINAL ->
                            if (GalleryDlPreferences.isWebpToJpg(applicationContext)) ImageConverter.webpToJpg(original) else original
                    }
                    // Saved under its longer name when the engine's was shortened (savedNames); put
                    // back if it doesn't make it to the gallery, for the sweep's second try.
                    val shortNamed = candidate
                    savedNames[original.nameWithoutExtension]?.let { longStem ->
                        val target = File(candidate.parentFile, if (candidate.extension.isEmpty()) longStem else "$longStem.${candidate.extension}")
                        if (!target.exists() && candidate.renameTo(target)) candidate = target
                    }
                    val fileSize = candidate.length()
                    // A file fetched again keeps the download's own date; otherwise, with the option
                    // on, the date it was published.
                    val savedAt = originalSavedAt ?: uploadDates[original.absolutePath]?.takeIf { useUploadDate }
                    // Lyrics go into the staging file's tags before it's saved;
                    // a synced .lrc lands beside it and is saved after the song.
                    // The song's details from a music catalogue, then its lyrics (looked up by those).
                    // An album's song: looked up when its file came in (prepareSong).
                    val prep = if (isAudioFile) songPreps[original.absolutePath] else null
                    // A podcast episode is audio but no song: no song details or lyrics for it.
                    val asSong = isAudioFile && !com.comfort.app.data.VideoSiteRouter.isPodcastEpisode(url)
                    if (asSong) addMusicTags(candidate, overrideTitle, overrideArtist, downloadId, engine == DownloadEngine.SPOTIFY, prep)
                    val lrcFile = if (asSong) addLyrics(candidate, overrideTitle, overrideArtist, downloadId, prep) else null
                    val subPath = saveSubPath()
                    val savedUri = MediaStoreHelper.saveMediaToGallery(
                        applicationContext, candidate, forceAudioMime = isAudioFile, savedAt = savedAt, subPath = subPath, private = isPrivate,
                    )
                    val savedName = if (savedUri == null) null else runCatching {
                        applicationContext.contentResolver.query(
                            savedUri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null,
                        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    }.getOrNull()
                    savedName?.substringBeforeLast('.')?.takeIf { it != candidate.nameWithoutExtension && candidate.nameWithoutExtension.isNotEmpty() }
                        ?.let { galleryStems[candidate.nameWithoutExtension] = it }
                    if (savedUri != null && lrcFile != null) {
                        // Named after the song as it was saved: a name already taken makes it
                        // "Song (1).opus", and the .lrc must follow for players (and Now Playing) to
                        // pair them.
                        val lrc = savedName?.substringBeforeLast('.')?.takeIf { it != candidate.nameWithoutExtension }
                            ?.let { base -> File(lrcFile.parentFile, "$base.lrc").takeIf { lrcFile.renameTo(it) } } ?: lrcFile
                        runCatching { MediaStoreHelper.saveMediaToGallery(applicationContext, lrc, savedAt = savedAt, subPath = subPath, private = isPrivate) }
                        lrc.delete()
                    }
                    lrcFile?.delete()
                    // Where it went, in the post's order: what the media viewer pages through.
                    if (savedUri != null) dao.recordSavedFile(com.comfort.app.data.SavedFile(downloadId, savedUri.toString(), position, path = original.name))
                    if (savedUri == null) {
                        if (candidate !== shortNamed) candidate.renameTo(shortNamed)
                        // Counted when it arrived; it didn't make it to the gallery (storage full,
                        // the chosen folder's permission gone). Counted as missing, not dropped
                        // without a word, and forgotten so a retry saves it (see saveFailures).
                        savedCount.decrementAndGet()
                        saveFailures[original.name] = position
                        lastErrorLine.compareAndSet(null, "Couldn't save ${original.name} to the gallery")
                        dao.forgetDownloadedFile(downloadId, original.name)
                        if (heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(downloadId, heldBytes.updateAndGet { (it - originalSize).coerceAtLeast(0L) })
                        dao.setDownloadedItems(downloadId, savedCount.get() + countAhead.get())
                    } else {
                        // A song's cover read from the downloaded file itself, before it's
                        // deleted: the gallery copy can be read back as another row's on older
                        // Android (after Vmratef's fork, 35d65f4/6f9b25f).
                        val artworkUri = if (isAudioFile) {
                            MediaStoreHelper.extractAudioArtworkUri(applicationContext, savedUri, downloadId, sourceFile = candidate)
                        } else {
                            null
                        }
                        // Update bytesSoFar before deleting from staging so the watchdog's
                        // bytesSoFar + stagingDir sum never dips when a file is removed.
                        val totalBytes = bytesSoFar.addAndGet(fileSize)
                        candidate.delete()
                        // Saved on a second try (the sweep): no longer missing.
                        if (saveFailures.remove(original.name) != null && saveFailures.isEmpty() &&
                            lastErrorLine.get()?.startsWith("Couldn't save ") == true
                        ) {
                            lastErrorLine.set(null)
                        }
                        val count = savedCount.get()
                        // This file's bytes now live in bytesSoFar — without resetting
                        // this, the next file's progress would double-count them.
                        // Preserve any parallel in-flight slide bytes (Instagram browser carousel).
                        currentFileBytesRef.set(parallelInFlightBytes.get())
                        // A held file's pre-conversion size, no longer held.
                        if (heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(downloadId, heldBytes.updateAndGet { (it - originalSize).coerceAtLeast(0L) })
                        // What's still to save stays counted. An engine that doesn't report its
                        // progress is measured by what's in staging, the held files waiting
                        // there included: counted as nothing once the first was saved, a post of
                        // 9 went back from "12.4 MB of 13.5 MB, 91%" to "2.5 MB, 18%" and climbed
                        // again as the rest were saved (recorded).
                        if (lastProgressLineAt.get() <= 0L) {
                            currentFileBytesRef.set(runCatching { stagingDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L))
                        }
                        val elapsedSeconds = ((System.currentTimeMillis() - startTime) / 1000f).coerceAtLeast(0.5f)
                        val speedMbs = if (netCounted) measuredSpeedMbs.get() else measuredSpeedMbs.get().takeIf { it > 0f }
                            ?: ((totalBytes / (1024f * 1024f)) / elapsedSeconds)
                        dao.setDownloadedItems(downloadId, count + countAhead.get())
                        com.comfort.app.data.LiveProgress.speed(liveRun, speedMbs)
                        // An audio file's own Uri has no frame Coil can decode, so its
                        // embedded cover art is pulled out to its own file when there
                        // is one (extractAudioArtworkUri). Only then does thumbnailPath
                        // stop being the real file's Uri, so only then does mediaUri
                        // need to carry it separately (Library's tap-to-open).
                        // isAudio is extension-derived and always right for a given
                        // file, so it's set unconditionally, not IfAbsent.
                        if (isAudioFile) dao.setIsAudio(downloadId, true)
                        val thumbnailUri = artworkUri ?: savedUri
                        // The download's first item is its card's picture, and only that one: a
                        // video saved with its thumbnail counts as a single item, and each of its
                        // files set the picture in turn, the thumbnail (saved last) winning, so the
                        // card showed it while a tap played the video (reported). A run fetching
                        // missing items again leaves it too, unless the first item is what came back.
                        // A file's picture is in: the cover isn't needed any more.
                        coverJob?.cancel()
                        if (position <= 1 && (singleItemDownload || firstOfDownload)) {
                            dao.setThumbnail(downloadId, thumbnailUri.toString())
                            if (artworkUri != null) dao.setMediaUri(downloadId, savedUri.toString())
                        } else {
                            dao.setThumbnailIfAbsentOrRemote(downloadId, thumbnailUri.toString())
                            if (artworkUri != null) dao.setMediaUriIfAbsent(downloadId, savedUri.toString())
                        }
                        // Atomically move saved bytes into totalBytes and drop them from liveBytes
                        // so totalBytes + liveBytes never briefly double-counts or dips on save.
                        com.comfort.app.data.LiveProgress.commitSaved(
                            dao, liveRun,
                            addedBytes = fileSize,
                            newTotalBytes = totalBytes,
                            remainingLiveBytes = heldBytes.get() + pendingStreamBytes.get() + currentFileBytesRef.get(),
                            speedMbs = speedMbs,
                        )
                        if (hasPlaceholderTitle && !engineNamedTitle.get()) {
                            derivePosterCaptionTitle(candidate.name)?.let { updateTitle(it) }
                        }
                        // The merged file is the video: show its tags again, and stop
                        // saying "downloading audio". (Audio-only downloads have no
                        // video tags and keep their own.)
                        videoFormatTags.get()?.let { dao.setFormatTags(downloadId, it) }
                        if (downloadingAudio.getAndSet(false)) dao.setDownloadingAudioTrack(downloadId, false)
                        // The song preview sheet's editable title/artist — applied
                        // last, unconditionally, so the user's edit always wins in the
                        // Library, matching what the wrappers embedded in the file's tags.
                        if (overrideTitle.isNotBlank()) updateTitle(overrideTitle)
                        if (overrideArtist.isNotBlank()) dao.setArtist(downloadId, overrideArtist)
                        DownloadNotifications.updateProgress(
                            applicationContext, downloadId, liveTitle.get(), count + countAhead.get(), computeProgressPercent(),
                            speedMbs = speedMbs, currentBytes = totalBytes, expectedBytes = expectedBytesRef.get(),
                        )
                    }
                }

                // A manga / comic site's chapter (Settings › Processing › Comics) or a user who
                // picked "Save as CBZ" on the picture picker: its pages are held to the end and
                // saved as one .cbz (packComic), not as loose pictures.
                val comicMode = imageSaveFormat == com.comfort.app.data.ImageSaveFormat.CBZ ||
                    (engine == DownloadEngine.GALLERY_DL && com.comfort.app.data.ComicSites.packs(applicationContext, url))
                // A song's lyrics and details: looked up now, while it downloads (see
                // startLyricsPrefetch), or once the engine has named it (its Artist and Track).
                // [named]: called as the engine names the song (its Artist and Track). Checked by
                // the engine the download started with, they never ran for a SoundCloud link,
                // which starts on gallery-dl and goes on to yt-dlp; only the call at the start is.
                suspend fun startSongLookups(named: Boolean = false) {
                    if (!named && engine == DownloadEngine.GALLERY_DL) return
                    if (lyricsPrefetch == null) startLyricsPrefetch(downloadId, overrideTitle, overrideArtist)
                    if (musicTagsPrefetch == null) startMusicTagsPrefetch(downloadId, overrideTitle, overrideArtist)
                }
                startSongLookups()

                // Last file first: galleries put the newest first, so a carousel's first picture ends
                // up first in the gallery too. Saved last, the first file still sets the thumbnail.
                val firstBatchSaved = java.util.concurrent.atomic.AtomicBoolean(false)
                // Media files this download has saved: their size and contents' hash. A second
                // engine's copy of the same picture (or video when multiple engines ran) is
                // dropped so neither is saved or counted twice.
                val savedMediaHashes = HashSet<Pair<Long, String>>()
                /** Whether [file] is one this download already saved (same size, same contents);
                 * else it's remembered. Always checks images; checks videos too when multiple
                 * engines ran on the same post. */
                fun sameMediaSaved(file: File): Boolean {
                    val ext = file.extension.lowercase()
                    val checkable = ext in SWEEP_IMAGE_EXTENSIONS ||
                        (attemptedEngines.size > 1 && ext in SWEEP_MEDIA_EXTENSIONS && ext !in AUDIO_EXTENSIONS)
                    if (!checkable) return false
                    val hash = runCatching {
                        val digest = java.security.MessageDigest.getInstance("SHA-256")
                        file.inputStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                digest.update(buffer, 0, n)
                            }
                        }
                        digest.digest().joinToString("") { "%02x".format(it) }
                    }.getOrNull() ?: return false
                    return !savedMediaHashes.add(file.length() to hash)
                }

                suspend fun saveHeldFiles() {
                    val batch = synchronized(heldFiles) { heldFiles.toList().also { heldFiles.clear() } }
                    if (batch.isEmpty()) return
                    val firstBatch = !firstBatchSaved.getAndSet(true)
                    // Under the staging lock: a cancel waits for these copies to finish before it
                    // deletes the staging dir (DownloadDispatcher.withStagingLock).
                    DownloadDispatcher.withStagingLock(downloadId) {
                    // A second engine's copy of a file already saved: worked out in the files'
                    // own order, so the later copy is the one dropped. Saved last-first, the check
                    // dropped the first file, and with it the download's link to its file
                    // (mediaUri): the finished notification shared its cover's path instead, which
                    // Android refuses (FileUriExposedException).
                    val repeats = batch.filter { (f, isAudio, _) -> f.isFile && !isAudio && sameMediaSaved(f) }.toSet()
                    // A web page saved under a media file's name: not saved. Giphy's page came out
                    // as an .mp4 that wouldn't play (yt-dlp's generic extractor followed a link in
                    // it back to the page; found testing new sites).
                    val webPages = batch.filter { (f, _, _) -> f.isFile && isWebPageNamedAsMedia(f) }.toSet()
                    val ordered = batch.withIndex().reversed()
                    var countDecremented = false
                    for ((n, entry) in ordered.withIndex()) {
                        val (index, held) = entry
                        // Stopped (pause, Start now, the window or the network) between two files:
                        // the ones not saved yet go back in the list for the stop's own final save
                        // (doWork's finally). They used to be dropped with the batch, left unsaved
                        // in staging though already counted.
                        if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) {
                            val rest = ordered.drop(n).map { it.value }
                            synchronized(heldFiles) { heldFiles.addAll(rest) }
                            throw CancellationException("stopped while saving")
                        }
                        val (file, isAudio, position) = held
                        if (held in webPages) {
                            DownloadLog.line(applicationContext, downloadId, "a web page, not the file, skipped: ${file.name}")
                            val skippedSize = file.length()
                            savedCount.decrementAndGet()
                            countDecremented = true
                            if (heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(downloadId, heldBytes.updateAndGet { (it - skippedSize).coerceAtLeast(0L) })
                            runCatching { dao.forgetDownloadedFile(downloadId, file.name) }
                            lastErrorLine.compareAndSet(null, "No video formats found: the site sent a web page instead of the file")
                            file.delete()
                            continue
                        }
                        if (held in repeats) {
                            DownloadLog.line(applicationContext, downloadId, "same file already saved, skipped: ${file.name}")
                            val skippedSize = file.length()
                            savedCount.decrementAndGet()
                            countDecremented = true
                            if (heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(downloadId, heldBytes.updateAndGet { (it - skippedSize).coerceAtLeast(0L) })
                            runCatching { dao.forgetDownloadedFile(downloadId, file.name) }
                            file.delete()
                            continue
                        }
                        try {
                            // One file is saved whole (gallery copy and its record together): a
                            // stop part-way left a file in the gallery with no record of it.
                            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                if (file.isFile) {
                                    saveFile(file, isAudio, firstOfDownload = firstBatch && index == 0, position = position)
                                } else {
                                    savedCount.decrementAndGet()
                                    countDecremented = true
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            savedCount.decrementAndGet()
                            countDecremented = true
                            saveFailures[file.name] = position
                            lastErrorLine.compareAndSet(null, "Couldn't save ${file.name} to the gallery")
                            runCatching { dao.forgetDownloadedFile(downloadId, file.name) }
                            android.util.Log.e("DownloadEngine", "Failed to save ${file.name}", e)
                        }
                    }
                    // Always sync the DB count if any held file was skipped or failed to save,
                    // even if it was the last file in the batch.
                    if (countDecremented) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            dao.setDownloadedItems(downloadId, savedCount.get() + countAhead.get())
                        }
                    }
                    }
                }

                /** A comic chapter's held pages, in their order, zipped into "<title>.cbz" (stored, not
                 * compressed: pictures don't shrink, and a reader opens stored entries fastest) and
                 * saved as the download's one file, its first page kept as the Library's cover. */
                suspend fun packComicPages() {
                    val held = synchronized(heldFiles) { heldFiles.toList().also { heldFiles.clear() } }
                    val pages = held.filter { (f, isAudio, _) -> !isAudio && f.isFile && f.extension.lowercase() in SWEEP_IMAGE_EXTENSIONS }
                        .sortedWith(compareBy<Triple<File, Boolean, Int>> { it.third }.thenBy { it.first.name })
                    val others = held - pages.toSet()
                    if (pages.isEmpty()) {
                        synchronized(heldFiles) { heldFiles.addAll(others) }
                        saveHeldFiles()
                        return
                    }
                    // Named after the chapter ("<manga> c001", from COMIC_FILENAME_FORMAT's page names).
                    val chapterName = pages.first().first.nameWithoutExtension.substringBeforeLast(" - p", "").takeIf { it.isNotBlank() }
                    val safeTitle = (chapterName ?: liveTitle.get()).replace(Regex("""[\\/:*?"<>|\n\r\t]"""), " ").trim().take(120).ifBlank { "Comic" }
                    val cbz = File(stagingDir, "$safeTitle.cbz")
                    DownloadDispatcher.withStagingLock(downloadId) {
                        java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(cbz.outputStream())).use { zip ->
                            pages.forEachIndexed { i, (f, _, _) ->
                                // Numbered, so every reader keeps the order: "0001.jpg", "0002.jpg"…
                                val name = "%04d.%s".format(i + 1, f.extension.lowercase())
                                val entry = java.util.zip.ZipEntry(name).apply {
                                    method = java.util.zip.ZipEntry.STORED
                                    size = f.length()
                                    compressedSize = f.length()
                                    crc = java.util.zip.CRC32().also { c -> f.inputStream().use { input ->
                                        val buf = ByteArray(64 * 1024)
                                        while (true) { val n = input.read(buf); if (n < 0) break; c.update(buf, 0, n) }
                                    } }.value
                                }
                                zip.putNextEntry(entry)
                                f.inputStream().use { it.copyTo(zip) }
                                zip.closeEntry()
                            }
                        }
                    }
                    // The cover: the first page, kept with the app (the .cbz itself is no picture).
                    val coverDir = File(applicationContext.filesDir, "comic_covers").apply { mkdirs() }
                    val cover = File(coverDir, "$downloadId.${pages.first().first.extension.lowercase()}")
                    runCatching { pages.first().first.copyTo(cover, overwrite = true) }
                    pages.forEach { (f, _, _) -> f.delete() }
                    DownloadLog.line(applicationContext, downloadId, "packed ${pages.size} pages into ${cbz.name}")
                    savedCount.set(savedCount.get() - pages.size + 1)
                    // The .cbz first in the batch: it's the download's first item (its picture).
                    synchronized(heldFiles) { heldFiles.add(Triple(cbz, false, 1)); heldFiles.addAll(others) }
                    saveHeldFiles()
                    // One item now: the comic. Its picture is the cover; its file the .cbz.
                    dao.setDownloadedItems(downloadId, savedCount.get())
                    dao.setTotalItems(downloadId, 0)
                    // The Library shows the chapter's name, not "Downloading from …".
                    if (chapterName != null) dao.updateTitle(downloadId, chapterName)
                    val saved = dao.savedFiles(downloadId).firstOrNull { it.path == cbz.name }
                    if (saved != null) {
                        dao.setMediaUri(downloadId, saved.uri)
                        if (cover.isFile) dao.setThumbnail(downloadId, android.net.Uri.fromFile(cover).toString())
                    }
                }

                // The card says it's converting while the pages are packed.
                suspend fun packComic() {
                    com.comfort.app.data.DownloadNotes.set(downloadId, applicationContext.getString(R.string.comic_converting))
                    try { packComicPages() } finally {
                        com.comfort.app.data.DownloadNotes.clear(downloadId)
                        com.comfort.app.data.ComicFinish.clear(downloadId)
                    }
                }

                // At most once a minute; called for every engine line and every second by the
                // watchdog below — a silent stretch (an ffmpeg step, a stalled connection) printed
                // nothing, so the download ran on past the window's end.
                suspend fun checkScheduleWindow() {
                    // Everything it was getting is already downloaded (a song's lyrics lookup and
                    // saving are what's left): it finishes. Sent back to wait, its finished file was
                    // saved and it was downloaded all over again when the window reopened (seen
                    // live: a song saved at 17:05:41, then left "Scheduled").
                    // With the total unknown (yt-dlp doesn't count a playlist up front, nor a single
                    // video), "done" is: something saved and nothing being downloaded right now (no
                    // partial file in staging). Counting the first file as all of it let a playlist
                    // run on past the window for good; this lets at most the next item start
                    // before the check a minute later stops it.
                    if (scheduleClosedPauseRequested.get() || startedViaStartNow) return
                    val now = System.currentTimeMillis()
                    val last = lastScheduleCheckMs.get()
                    if (now - last < 60_000L) return
                    if (!GalleryDlPreferences.isScheduleEnabled(applicationContext)) {
                        lastScheduleCheckMs.compareAndSet(last, now)
                        return
                    }
                    val total = totalItemsRef.get()
                    val saved = savedCount.get()
                    if (total > 0 && saved >= total) return
                    if (total <= 0 && saved > 0 && !hasPartialFiles(stagingDir)) return
                    if (lastScheduleCheckMs.compareAndSet(last, now) &&
                        !DownloadDispatcher.isWithinScheduleWindow(applicationContext) &&
                        scheduleClosedPauseRequested.compareAndSet(false, true)
                    ) {
                        // Same mechanism a manual Pause tap already uses while this download
                        // is running: this cancels the WorkManager job *this worker is
                        // itself running under*, which this coroutine hierarchy notices at
                        // its own next suspension point (PythonRuntime.run()'s own killer
                        // sibling coroutine force-kills the subprocess, unblocking the
                        // blocking readLine() loop) — the outer catch(CancellationException)
                        // below already knows to leave whatever status this just set alone.
                        DownloadDispatcher.suspendForSchedule(applicationContext, downloadId)
                    }
                }

                val actualCallback: suspend (String) -> Unit = actualCallback@{ line ->
                    // Not in the system log either for an incognito one: Export logs includes it.
                    if (!incognito) android.util.Log.d("DownloadEngine", "Python output: $line")
                    // The engine itself couldn't start (its program or libraries refused by the
                    // device: an x86 emulator translating ARM, a broken install): said so at the
                    // end, not "No downloadable content found", which blamed the link.
                    if (ENGINE_START_FAILURE.containsMatchIn(line)) enginesCouldntStart.set(true)
                    DownloadLog.line(applicationContext, downloadId, line)
                    checkScheduleWindow()

                    // What the line reports — see EngineEventParser for every shape it understands.
                    when (val event = EngineEventParser.parse(line)) {
                        // Sized as a whole already (the listing's sizes, or the carousel's): an
                        // engine's size is one file's then, and taking it put the card at "81.7 MB
                        // of 14.1 MB", 100%, with five files to go (recorded). The carousel sends
                        // its whole size once it knows it, the only one then.
                        is EngineEvent.Size -> {
                            val alreadySizedWhole = listedWhole.get() > 0L && downloadId in com.comfort.app.data.DownloadNotes.sizedWhole.value
                            val unknownMultiPastFirst = totalItemsRef.get() <= 1 && savedCount.get() >= 1 &&
                                downloadId !in com.comfort.app.data.DownloadNotes.sizedWhole.value && engine != DownloadEngine.INSTALOADER
                            if (!alreadySizedWhole && !unknownMultiPastFirst) {
                                // Instaloader's size is the remaining (pending) files of the post:
                                // on a resumed download, add bytesSoFar so expectedBytes is the
                                // whole download rather than only what's left (which pinned the bar at 100%).
                                val wholeBytes = if (engine == DownloadEngine.INSTALOADER) {
                                    com.comfort.app.data.DownloadNotes.setSizedWhole(downloadId, true)
                                    bytesSoFar.get() + event.bytes
                                } else {
                                    event.bytes
                                }
                                dao.setExpectedBytes(downloadId, wholeBytes)
                                expectedBytesRef.set(wholeBytes)
                            }
                        }
                        // Engine-reported item count (Instaloader, browser carousel, yt-dlp playlist).
                        // Also replaces an earlier upfront listing count if that listing saw fewer
                        // items than the engine actually found (e.g. gallery-dl saw 1 cover slide
                        // of a 5-slide Instagram carousel).
                        is EngineEvent.Total -> {
                            val currentTotal = totalItemsRef.get()
                            if (currentTotal <= 0 || (entity?.itemFilter == null && event.count > currentTotal)) {
                                dao.setTotalItems(downloadId, event.count)
                                totalItemsRef.set(event.count)
                            }
                        }
                        // Sent once per sub-file (a merge's separate audio track, or an audio-only
                        // download's sole file) — see DownloadEntity.downloadingAudioTrack.
                        is EngineEvent.Phase -> {
                            downloadingAudio.set(event.isAudio)
                            dao.setDownloadingAudioTrack(downloadId, event.isAudio)
                        }
                        // Same per-sub-file timing — see DownloadEntity.formatTags.
                        is EngineEvent.Format -> {
                            if (!downloadingAudio.get()) videoFormatTags.set(event.tags)
                            dao.setFormatTags(downloadId, event.tags)
                        }
                        is EngineEvent.Progress -> {
                            DownloadNotes.clear(downloadId)
                            val nowMs = System.currentTimeMillis()
                            lastProgressLineAt.set(nowMs)
                            val prevBytes = currentFileBytesRef.getAndSet(event.downloadedBytes)
                            // Only mark data as arriving when downloadedBytes actually moved,
                            // so a 0-byte startup event or stalled ticker doesn't look active.
                            val bytesMoved = event.downloadedBytes > 0L && event.downloadedBytes != prevBytes
                            if (bytesMoved) {
                                lastDataAt.set(nowMs)
                            }
                            // In a whole-sized multi-item download, yt-dlp downloading a video's
                            // audio stream after its video stream resets downloadedBytes to 0 before
                            // emitting File. Keep the finished stream's bytes until File arrives.
                            if (downloadId in com.comfort.app.data.DownloadNotes.sizedWhole.value &&
                                parallelInFlightBytes.get() == 0L &&
                                currentEngine.get() != "browser" &&
                                event.downloadedBytes < prevBytes
                            ) {
                                pendingStreamBytes.addAndGet(prevBytes)
                            }
                            val liveNow = heldBytes.get() + pendingStreamBytes.get() + event.downloadedBytes
                            val totalNow = bytesSoFar.get() + liveNow
                            // Sample NetSpeed right as progress arrives so the progress bar and
                            // speed update in lockstep (even on 0.5 s ticks and the very first chunk).
                            val speedMbs = if (netCounted) {
                                val receiving = lastDataAt.get() > 0L && nowMs - lastDataAt.get() <= STALL_AFTER_MS
                                (com.comfort.app.data.NetSpeed.report(downloadId, totalNow, receiving)
                                    ?: measuredSpeedMbs.get()).also { measuredSpeedMbs.set(it) }
                            } else {
                                event.speedBytesPerSecond / (1024f * 1024f)
                            }
                            com.comfort.app.data.LiveProgress.bytes(dao, liveRun, liveNow, speedMbs)
                            // The wrappers already throttle these to about one a second. This is
                            // what moves the notification's bar during a single large file (the
                            // other updateProgress call only fires once per finished file).
                            DownloadNotifications.updateProgress(
                                applicationContext, downloadId, liveTitle.get(), savedCount.get() + countAhead.get(), computeProgressPercent(),
                                speedMbs = speedMbs, currentBytes = totalNow, expectedBytes = expectedBytesRef.get(),
                            )
                        }
                        // Sent as soon as extraction finishes, so the card shows a real preview for
                        // the whole transfer. IfAbsent: a resumed download keeps its thumbnail, and
                        // the real local file still replaces it once it lands (singleItemDownload).
                        is EngineEvent.Thumbnail -> dao.setThumbnailIfAbsent(downloadId, event.url)
                        // Also sent before the first byte lands, so the card stops showing the
                        // "Downloading from X" placeholder. gallery-dl has no such early hook — its
                        // downloads rely on derivePosterCaptionTitle once a file lands instead.
                        is EngineEvent.Title -> if (hasPlaceholderTitle && engineNamedTitle.compareAndSet(false, true)) {
                            updateTitle(event.title)
                        }
                        // yt-dlp's info_dict metadata or Spotify's scraped metadata — see
                        // DownloadEntity.artist/album/track.
                        // With the artist and track known, a song's details and lyrics are looked up
                        // now, while it downloads: a shared link (Instant) knew neither when the
                        // download began, so the lookups waited for the file, and a SoundCloud song
                        // took 18 s more to save (reported). Each start does nothing till both are
                        // known, and only once.
                        is EngineEvent.Artist -> {
                            dao.setArtistIfAbsent(downloadId, event.artist)
                            startSongLookups(named = true)
                        }
                        is EngineEvent.Album -> dao.setAlbumIfAbsent(downloadId, event.album)
                        is EngineEvent.Track -> {
                            dao.setTrackIfAbsent(downloadId, event.track)
                            startSongLookups(named = true)
                        }
                        is EngineEvent.Duration -> songSeconds.compareAndSet(0, event.seconds)
                        is EngineEvent.Item -> DownloadNotes.setItem(downloadId, event.title)
                        is EngineEvent.Collection -> collectionName.compareAndSet(null, event.name)
                        // First error wins, unless it's unusable garbage — or only an engine saying
                        // the post isn't its kind (isNotItsKind), which a later engine's real error
                        // replaces. When gallery-dl and a
                        // yt-dlp fallback both fail, gallery-dl's message is normally the real cause
                        // and yt-dlp's a symptom — except gallery-dl's raw HTML/CSS-blob
                        // AbortExtraction (reproduced on Reddit), where yt-dlp's message ("Account
                        // authentication is required") is the useful one. sanitizeErrorMessage
                        // changing the text is the signal that the kept error is that garbage.
                        is EngineEvent.Error -> {
                            LIMIT_RESETS_AT.find(event.message)?.let { siteLimited.set(it.groupValues[1]) }
                            lastErrorLine.getAndUpdate { current ->
                                if (current == null || GalleryDlListing.sanitizeErrorMessage(current) != current || (isNotItsKind(current) && !isNotItsKind(event.message))) event.message else current
                            }
                            recordEngineError(event.message)
                        }
                        // gallery-dl's "no results" outcome is an info line, not an error. Captured
                        // so it wins (first-wins) over a less relevant yt-dlp fallback error — a
                        // tweet gallery-dl couldn't see used to show yt-dlp's "No video could be
                        // found in this tweet" for a picture carousel.
                        is EngineEvent.NoResults -> {
                            recordEngineError(applicationContext.getString(R.string.no_content_found_at_this_link))
                            lastErrorLine.getAndUpdate { current ->
                                if (current == null || GalleryDlListing.sanitizeErrorMessage(current) != current || isNotItsKind(current)) {
                                    applicationContext.getString(R.string.no_content_found_at_this_link_2)
                                } else current
                            }
                        }
                        // Listing-only progress text, and the engines' warnings/debug/status lines.
                        is EngineEvent.RateLimited -> DownloadNotes.set(downloadId, applicationContext.getString(R.string.rate_limited_by_x_waiting_until, event.site, event.until))
                        EngineEvent.SiteLimited -> siteLimited.compareAndSet(null, "")
                        is EngineEvent.Status, EngineEvent.Ignored -> Unit
                        // An extra command left out: on the card while it runs, and in the finished
                        // or failed notice (each said once, though both engines may report it).
                        is EngineEvent.Note -> {
                            val text = ExtraCommandNotes.text(applicationContext, event)
                            if (extraNotes.add(text)) DownloadNotes.set(downloadId, text)
                        }
                        is EngineEvent.File -> {
                            DownloadNotes.clear(downloadId)
                            try {
                                var candidate = File(event.path)
                                if (candidate.isAbsolute && candidate.isFile &&
                                    candidate.canonicalPath.startsWith(stagingDir.canonicalPath)
                                ) {
                                    // gallery-dl's own --download-archive isn't reliably updated
                                    // before a pause/cancel interrupt can land, so a file we've
                                    // already moved and counted can still get re-announced as "fresh"
                                    // on a later resume. This is the actual source of truth for
                                    // whether we've handled this exact file for this download before
                                    // — a duplicate announcement is dropped here instead of being
                                    // recounted and saved as a second copy.
                                    val isNewFile = dao.recordDownloadedFile(DownloadedFileRecord(downloadId, candidate.name)) != -1L
                                    if (!isNewFile) {
                                        candidate.delete()
                                        return@actualCallback
                                    }
                                    // A browser-route slide with settings of its own: its trim (no
                                    // engine cut it) and its format.
                                    val slideSettings = slideOfFile[candidate.absolutePath]?.let { itemOwnSettings[it] }
                                    slideSettings?.clipRange?.takeIf { it.isNotBlank() && candidate.extension.lowercase() in GIF_SOURCE_EXTENSIONS }?.let { range ->
                                        DownloadNotes.set(downloadId, applicationContext.getString(R.string.trimming_video))
                                        val cut = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                                            com.comfort.app.util.VideoClipper.cut(applicationContext, candidate, range)
                                        }
                                        DownloadNotes.clear(downloadId)
                                        if (cut != null) {
                                            candidate.delete()
                                            candidate = cut
                                        }
                                    }
                                    val fileGif = slideSettings?.let { it.outputFormat == com.comfort.app.data.OutputFormat.GIF.name } ?: passGif.get()
                                    if (fileGif && candidate.extension.lowercase() in GIF_SOURCE_EXTENSIONS && !isAudioOnlyContainer(candidate)) {
                                        DownloadNotes.set(downloadId, applicationContext.getString(R.string.making_gif))
                                        val gif = File(candidate.parentFile, "${candidate.nameWithoutExtension}.gif")
                                        val made = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                                            com.comfort.app.util.GifMaker.convert(applicationContext, candidate, gif)
                                        }
                                        DownloadNotes.clear(downloadId)
                                        // Couldn't: the video is kept, rather than nothing.
                                        if (made) {
                                            candidate.delete()
                                            candidate = gif
                                        }
                                    }
                                    event.uploadedAt?.let { uploadDates[candidate.absolutePath] = it * 1000 }
                                    event.fullName?.let { full ->
                                        val dotExt = if (candidate.extension.isEmpty()) "" else ".${candidate.extension}"
                                        savedNames[candidate.nameWithoutExtension] = if (dotExt.isNotEmpty() && full.endsWith(dotExt)) full.dropLast(dotExt.length) else full.substringBeforeLast('.', full)
                                    }
                                    // Extension-derived, except for Spotify: this app's stripped
                                    // ffmpeg has no ogg/opus muxer, so an opus/vorbis extraction
                                    // lands as a bare .webm — a container AUDIO_EXTENSIONS can't
                                    // list without misclassifying real webm video. Every Spotify
                                    // download is audio, so that engine check covers it.
                                    // Any other engine's .webm/.mkv is looked inside: audio with no
                                    // video is a song (it played as a video before, not in the music
                                    // player).
                                    val ext = candidate.extension.lowercase()
                                    val isAudioFile = ext in AUDIO_EXTENSIONS ||
                                        engine == DownloadEngine.SPOTIFY ||
                                        (ext in AUDIO_OR_VIDEO_EXTENSIONS && isAudioOnlyContainer(candidate))
                                    // Held back and saved with the rest when the download ends (see
                                    // saveHeldFiles), so a carousel lands in the gallery all at once.
                                    // Counted now, so progress still moves file by file.
                                    lastDataAt.set(System.currentTimeMillis())
                                    // Lyrics and subtitles are saved but aren't items of their own.
                                    val count = if (com.comfort.app.data.DeletedFiles.isSidecarName(candidate.name)) savedCount.get() else savedCount.incrementAndGet()
                                    heldFiles += Triple(candidate, isAudioFile, nextPosition())
                                    // An engine reporting its progress (one that doesn't is measured by
                                    // what's in staging, held files included).
                                    if (lastProgressLineAt.get() > 0L) {
                                        com.comfort.app.data.DownloadNotes.setHeld(downloadId, heldBytes.addAndGet(candidate.length()))
                                        pendingStreamBytes.set(0)
                                        val remaining = parallelInFlightBytes.get()
                                        currentFileBytesRef.set(remaining)
                                        com.comfort.app.data.LiveProgress.bytes(dao, liveRun, heldBytes.get() + remaining, measuredSpeedMbs.get())
                                    }
                                    // An album's songs are looked up as they come in, not when it ends.
                                    if (isAudioFile && engine != DownloadEngine.GALLERY_DL) songArrived(downloadId, candidate)
                                    val doneNow = count + countAhead.get()
                                    if (totalItemsRef.get() > 0 && doneNow > totalItemsRef.get()) {
                                        dao.setTotalItems(downloadId, doneNow)
                                        totalItemsRef.set(doneNow)
                                    }
                                    dao.setDownloadedItems(downloadId, doneNow)
                                    // A list's video saved, more to come: the engine reads the next
                                    // one's page and waits on its server, seconds the card sat on
                                    // the last one's full bar in. Cleared by its first bytes, so only
                                    // for a video from an engine that reports them: after a picture
                                    // (a carousel's, from gallery-dl, which reports none) it named the
                                    // wrong thing and stayed until the download ended.
                                    if (!isAudioFile && VideoSiteRouter.isVideoFilename(candidate.name) &&
                                        lastProgressLineAt.get() > 0L && totalItemsRef.get() > count + countAhead.get()
                                    ) {
                                        DownloadNotes.set(downloadId, applicationContext.getString(R.string.preparing_next_video))
                                    }
                                    com.comfort.app.data.LiveProgress.speed(liveRun, measuredSpeedMbs.get())
                                    DownloadNotifications.updateProgress(
                                        applicationContext, downloadId, liveTitle.get(), count + countAhead.get(), computeProgressPercent(),
                                        speedMbs = measuredSpeedMbs.get(), expectedBytes = expectedBytesRef.get(),
                                    )
                                    // A big download (a whole profile) saves in batches rather than
                                    // filling the phone's storage with all of it first.
                                    // A comic's chapter is held whole: its pages go into one .cbz.
                                    val shouldSave = !comicMode && synchronized(heldFiles) {
                                        heldFiles.size >= HOLD_MAX_FILES || heldFiles.sumOf { it.first.length() } >= HOLD_MAX_BYTES
                                    }
                                    if (shouldSave) {
                                        saveHeldFiles()
                                    }
                                }
                            } catch (e: Exception) {
                                // A stop is passed on, not logged away as a bad line.
                                if (e is CancellationException) throw e
                                android.util.Log.e("DownloadEngine", "Failed to process output line: $line", e)
                            }
                        }
                    }
                }

                val cookiesArg = normalizedCookiesPath?.absolutePath ?: ""
                // Each engine's command line, from this download's own choices and the Settings.
                fun commandsFor(forEntity: com.comfort.app.data.DownloadEntity?) = EngineCommands(
                    applicationContext, forEntity, effectiveUrl, downloadId,
                    if (browserExtracted != null) DownloadEngine.YT_DLP else engine,
                    stagingDir, cookiesArg, overrideTitle, overrideArtist,
                )
                // Replaced for each run when items have settings of their own (see the runs below).
                var commands = commandsFor(effectiveEntity)
                // Files saved before the run going on: a run's engines fall back by what they saved.
                var savedBeforeRun = 0

                // Each download is its own OS subprocess (see PythonRuntime), so downloads run
                // genuinely concurrently up to the "Concurrent downloads" setting.
                // Wraps actualCallback so every line is filed under the engine that printed it (see
                // engineErrors). Created as each runner starts, which also marks that engine as run.
                fun callbackFor(engine: String): suspend (String) -> Unit {
                    attemptedEngines.add(engine)
                    return { line ->
                        currentEngine.set(engine)
                        actualCallback(line)
                    }
                }

                val savedSoFar = savedCount
                val executor = object : EngineExecutor {
                    override suspend fun run(engine: DownloadEngine, excludeVideo: Boolean) {
                        // Reset per-engine progress flags so a second engine (e.g. Instaloader
                        // after yt-dlp) is measured properly instead of inheriting yt-dlp's flag.
                        lastProgressLineAt.set(0L)
                        pendingStreamBytes.set(0L)
                        val command = commands.forEngine(engine, excludeVideo)
                        if (!comicMode) {
                            PythonRuntime.run(applicationContext, command.script, command.args, callbackFor(command.label))
                            return
                        }
                        // A comic: its Cancel stops the engine here, and the pages so far are packed.
                        kotlinx.coroutines.coroutineScope {
                            val run = launch { PythonRuntime.run(applicationContext, command.script, command.args, callbackFor(command.label)) }
                            val watch = launch {
                                com.comfort.app.data.ComicFinish.requested.first { downloadId in it }
                                DownloadLog.line(applicationContext, downloadId, "cancelled: packing the pages so far")
                                run.cancel()
                            }
                            run.join()
                            watch.cancel()
                        }
                    }
                    // A live, no-network check against the bundled engines (EngineProbe) — only a
                    // gallery-dl-routed plan asks, to skip a gallery-dl attempt that can't work.
                    override suspend fun probe() = EngineProbe.probeBoth(applicationContext, url)
                    override val savedCount: Int get() = savedSoFar.get() - savedBeforeRun
                    // A comic asked to finish early runs no further engine either.
                    override val isStopped: Boolean get() = this@DownloadWorker.isStopped || com.comfort.app.data.ComicFinish.isRequested(downloadId)
                    override fun fail(message: Int) {
                        val text = applicationContext.getString(message)
                        lastErrorLine.compareAndSet(null, text)
                        recordEngineError(text)
                    }
                    override suspend fun listedImages(): Boolean = alongsideListing.get()?.await() ?: false
                }
                // Which engines run and when one falls back to another — see EnginePlan. A gallery-dl
                // download also hands its video to yt-dlp when its listing found one, or on hosts
                // whose listings miss them (VideoSiteRouter.alwaysSupplementsVideo — an Instagram
                // carousel's video can be missing from the API response entirely).
                val plan = if (browserExtracted != null) EnginePlan.Single(DownloadEngine.YT_DLP)
                else if (instaloaderOnly) EnginePlan.Single(DownloadEngine.INSTALOADER)
                else if (engineOverride != null) EnginePlan.Single(engineOverride) else EnginePlan.planFor(
                    engine,
                    classicEngine = VideoSiteRouter.classify(url),
                    supplementVideo = hasVideoItem || VideoSiteRouter.alwaysSupplementsVideo(url),
                    onlyVideos = onlyVideos,
                    listingTimedOut = listingTimedOut,
                    choice = engineChoice,
                    hasImageItem = hasImageItem,
                    galleryDlOnly = VideoSiteRouter.isGalleryDlOnly(url),
                    listingAlongside = listingAlongside,
                )

                // Transfer monitor. Only yt-dlp reports progress while a file downloads; gallery-dl
                // and Instaloader only announce a file once it's complete, so their speed used to
                // change only between files, and sat on the last number through a stall (e.g.
                // "167 KB/s" for 2 minutes). All three write in-progress files into the staging
                // folder, so the bytes arriving there (plus the files already saved out of it) are
                // the real transfer — measured once a second, smoothed, and zeroed when nothing
                // has arrived for STALL_AFTER_MS. Once an engine reports progress itself (yt-dlp),
                // only the stall check applies: measuring its folder would count its ffmpeg merge
                // output as download speed.
                kotlinx.coroutines.coroutineScope {
                    if (listingAlongside) {
                        alongsideListing.set(async {
                            val listed = withTimeoutOrNull(LISTING_CAP_MS) { GalleryDlListing.listItems(applicationContext, url) }
                                ?.items.orEmpty()
                            if ((entity?.totalItems ?: 0) <= 0 && listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS) {
                                dao.setTotalItems(downloadId, listed.size)
                                totalItemsRef.set(listed.size)
                            }
                            fromListing(listed)
                            if (listedWhole.get() > 0L) expectedBytesRef.set(listedWhole.get())
                            listed.any { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) != true }
                        })
                    }
                    val stallWatchdog = launch {
                        // Prime NetSpeed's baseline byte counter immediately so the very first
                        // progress update (~0.5 s later) reports real speed instead of 0.
                        com.comfort.app.data.NetSpeed.prime()
                        // When the network went away (0: it's there), for the check below.
                        var networkLostAt = 0L
                        var previousTotal = bytesSoFar.get()
                        var previousAt = System.currentTimeMillis()
                        var smoothed = 0f
                        var zeroed = false
                        while (true) {
                            kotlinx.coroutines.delay(1_000)
                            checkScheduleWindow()
                            val now = System.currentTimeMillis()
                            // A blink in the connection used to stop the whole job (WorkManager's
                            // network condition); now the engines ride it out with their retries.
                            // Gone for longer than NETWORK_GRACE_MS, or Wi-Fi only on with mobile
                            // data taking over (which would download over it), back to waiting.
                            when (com.comfort.app.util.downloadNetwork(applicationContext)) {
                                com.comfort.app.util.DownloadNetwork.OK -> networkLostAt = 0L
                                com.comfort.app.util.DownloadNetwork.NONE -> {
                                    networkInterrupted.set(true)
                                    if (networkLostAt == 0L) networkLostAt = now
                                    if (now - networkLostAt > NETWORK_GRACE_MS && networkWaitRequested.compareAndSet(false, true)) {
                                        DownloadLog.line(applicationContext, downloadId, "no network for ${NETWORK_GRACE_MS / 1000}s: waiting for it")
                                        DownloadDispatcher.waitForNetwork(applicationContext, downloadId)
                                    }
                                }
                                com.comfort.app.util.DownloadNetwork.METERED_ONLY -> {
                                    networkInterrupted.set(true)
                                    if (networkWaitRequested.compareAndSet(false, true)) {
                                        DownloadLog.line(applicationContext, downloadId, "Wi-Fi only, now on mobile data: waiting for Wi-Fi")
                                        DownloadDispatcher.waitForNetwork(applicationContext, downloadId)
                                    }
                                }
                            }
                            val engineReporting = lastProgressLineAt.get() > 0L
                            // With the held files (as LiveProgress.bytes has them): left out, each one
                            // saved (moved into bytesSoFar) counted as received in a moment, its
                            // size the download's speed share with nothing coming in.
                            val staged = if (engineReporting) heldBytes.get() + pendingStreamBytes.get() + currentFileBytesRef.get() else runCatching {
                                stagingDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                            }.getOrDefault(0L)
                            val total = bytesSoFar.get() + staged
                            if (total > previousTotal) lastDataAt.set(now)
                            // The real speed (NetSpeed): what the app is receiving, this download's
                            // part of it. Null where Android doesn't count it: the engine's own
                            // numbers then, as before. Only counts as receiving once this run has
                            // actually seen new bytes (lastDataAt > 0), so a resumed download
                            // doesn't borrow another download's speed while still fetching info.
                            val lastData = lastDataAt.get()
                            val receiving = lastData > 0L && now - lastData <= STALL_AFTER_MS
                            val netSpeed = com.comfort.app.data.NetSpeed.report(downloadId, total, receiving)
                            if (netSpeed != null) {
                                measuredSpeedMbs.set(netSpeed)
                                com.comfort.app.data.LiveProgress.speed(liveRun, netSpeed)
                                if (!engineReporting && staged != currentFileBytesRef.get()) {
                                    // Progress for the engines that only announce finished files.
                                    currentFileBytesRef.set(staged)
                                    com.comfort.app.data.LiveProgress.bytes(dao, liveRun, staged, netSpeed)
                                }
                                if (receiving && !engineReporting) {
                                    DownloadNotifications.updateProgress(
                                        applicationContext, downloadId, liveTitle.get(), savedCount.get() + countAhead.get(), computeProgressPercent(),
                                        speedMbs = netSpeed, currentBytes = total, expectedBytes = expectedBytesRef.get(),
                                    )
                                }
                            } else if (!engineReporting) {
                                val seconds = ((now - previousAt) / 1000f).coerceAtLeast(0.2f)
                                // A saved file leaves staging a moment before bytesSoFar counts it,
                                // which reads as a dip; never negative.
                                val instant = ((total - previousTotal).coerceAtLeast(0L) / (1024f * 1024f)) / seconds
                                smoothed = if (instant <= 0f) 0f else if (smoothed == 0f) instant else smoothed * 0.6f + instant * 0.4f
                                // Progress too, not just speed: these engines only announce a file once
                                // it's complete (Instaloader streams it into a ".temp" file here), so the
                                // bar sat at 0 and jumped to done — reported on an 11 MB Instagram reel.
                                // What's in staging is this file's bytes so far.
                                if (staged != currentFileBytesRef.get()) {
                                    currentFileBytesRef.set(staged)
                                    com.comfort.app.data.LiveProgress.bytes(dao, liveRun, staged, smoothed)
                                }
                                if (lastData == 0L || now - lastData > STALL_AFTER_MS || smoothed <= 0f) {
                                    smoothed = 0f
                                    measuredSpeedMbs.set(0f)
                                    if (!zeroed) com.comfort.app.data.LiveProgress.speed(liveRun, 0f)
                                    zeroed = true
                                } else {
                                    zeroed = false
                                    measuredSpeedMbs.set(smoothed)
                                    com.comfort.app.data.LiveProgress.speed(liveRun, smoothed)
                                    DownloadNotifications.updateProgress(
                                        applicationContext, downloadId, liveTitle.get(), savedCount.get() + countAhead.get(), computeProgressPercent(),
                                        speedMbs = smoothed, currentBytes = total, expectedBytes = expectedBytesRef.get(),
                                    )
                                }
                            } else if (engineReporting) {
                                val stalled = lastData == 0L || now - lastData > STALL_AFTER_MS
                                if (stalled && !zeroed) com.comfort.app.data.LiveProgress.speed(liveRun, 0f)
                                zeroed = stalled
                            }
                            previousTotal = total
                            previousAt = now
                        }
                    }
                    try {
                        var executeCompleted = false
                        try {
                            if (browserExtracted != null && browserExtracted.carouselSlides.size > 1) {
                                val cb = callbackFor("browser")
                                fun emit(obj: org.json.JSONObject) = "${EngineEventParser.MARK}${obj}"
                                // The ones picked in the preview's picker, if some were.
                                val picked = pickedSlides(entity?.itemFilter)
                                val slides = browserExtracted.carouselSlides.filterIndexed { i, _ -> picked == null || (i + 1) in picked }
                                // Each one's number in the post, for its own settings (itemOwnSettings).
                                val slideNums = browserExtracted.carouselSlides.indices.filter { picked == null || (it + 1) in picked }.map { it + 1 }
                                // The card's bar goes by bytes against the slides' sizes (sent below):
                                // by whole pictures, on a slow network it sat empty for minutes ("0 of
                                // 4") with a slide or two well on their way.
                                val uploader = browserExtracted.uploader.ifBlank { "instagram" }
                                val rawTitle = browserExtracted.description.ifBlank { browserExtracted.pageTitle }.ifBlank { "Instagram" }
                                if (browserExtracted.uploader.isNotBlank()) {
                                    cb(emit(org.json.JSONObject().put("type", "artist").put("artist", uploader)))
                                }
                                if (rawTitle.isNotBlank()) {
                                    cb(emit(org.json.JSONObject().put("type", "title").put("title", "$uploader - $rawTitle")))
                                }
                                val maxBaseChars = if (GalleryDlPreferences.isTrimFilenames(applicationContext)) 150 else 180
                                val safeBase = "$uploader - $rawTitle"
                                    .replace(Regex("""[\\/:*?"<>|\r\n]+"""), " ")
                                    .replace(Regex("""\s+"""), " ")
                                    .trim()
                                    .take(maxBaseChars)
                                val cm = android.webkit.CookieManager.getInstance()
                                fun open(url: String, isVideo: Boolean = false) = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                                    instanceFollowRedirects = true
                                    if (browserExtracted.userAgent.isNotBlank()) setRequestProperty("User-Agent", browserExtracted.userAgent)
                                    setRequestProperty("Accept", if (isVideo) "*/*" else "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                                    setRequestProperty("Referer", "https://www.instagram.com/")
                                    setRequestProperty("Sec-Fetch-Site", "cross-site")
                                    setRequestProperty("Sec-Fetch-Mode", "no-cors")
                                    setRequestProperty("Sec-Fetch-Dest", if (isVideo) "video" else "image")
                                    val host = android.net.Uri.parse(url).host?.lowercase().orEmpty()
                                    val isSignedCdn = host.endsWith("cdninstagram.com") || host.endsWith("fbcdn.net")
                                    if (!isSignedCdn) {
                                        cm.getCookie(url)?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Cookie", it) }
                                    }
                                }
                                cb(emit(org.json.JSONObject().put("type", "total").put("count", slides.size)))
                                // The slides' sizes, from asking (all at once, alongside the downloads,
                                // not holding them up: on a busy network the asking timed out) or
                                // from each one's own download as it starts. All known: the whole
                                // download's size, the card's bar by bytes with the count beside it
                                // (DownloadNotes.sizedWhole); till then by pictures ("2 of 7").
                                // Bytes of the slides got so far (a failed try's taken back off). Reported
                                // less what's been saved to the gallery (bytesSoFar): a slide handed
                                // over is held until the download's end, and dropping its bytes when
                                // handed over sent the card's bar back until then (recorded).
                                val inFlight = java.util.concurrent.atomic.AtomicLong(0L)
                                fun unsaved() = inFlight.get().coerceAtLeast(0L)
                                // All bytes received (never taken back), for the speed.
                                val received = java.util.concurrent.atomic.AtomicLong(0L)
                                val sizes = java.util.concurrent.atomic.AtomicLongArray(slides.size)
                                val sizeSent = java.util.concurrent.atomic.AtomicBoolean(false)
                                suspend fun sizeKnown(idx: Int, bytes: Long) {
                                    if (bytes <= 0L) return
                                    sizes.compareAndSet(idx, 0L, bytes)
                                    if ((0 until slides.size).all { sizes.get(it) > 0L } && sizeSent.compareAndSet(false, true)) {
                                        val totalBytes = (0 until slides.size).sumOf { sizes.get(it) }
                                        val doneCount = savedCount.get() + countAhead.get()
                                        val itemFraction = if (slides.size > 1) doneCount.toFloat() / slides.size else 0f
                                        val byteFraction = if (totalBytes > 0L) {
                                            (bytesSoFar.get() + heldBytes.get() + unsaved()).toFloat() / totalBytes
                                        } else 0f
                                        // Only switch from item-count mode to whole-bytes mode if it
                                        // won't yank the bar backwards mid-carousel.
                                        if (doneCount == 0 || byteFraction >= itemFraction) {
                                            com.comfort.app.data.DownloadNotes.setSizedWhole(downloadId, true)
                                            cb(emit(org.json.JSONObject().put("type", "size").put("bytes", totalBytes)))
                                        }
                                    }
                                }
                                // Two at a time, and a few in all (CAROUSEL_SLOTS): three per download,
                                // with three downloads, was nine on a slow network, slides timing out
                                // and retried (recorded). Two each, so every download moves on at
                                // once rather than the first taking them all.
                                val gate = kotlinx.coroutines.sync.Semaphore(2)
                                // Reported in the post's order, each as soon as those before it are done:
                                // the Library numbers a download's files as they're reported, and its
                                // card shows the first (in parallel, slide 4 came in first and would
                                // have been the cover).
                                val saved = arrayOfNulls<File>(slides.size)
                                val finished = BooleanArray(slides.size)
                                var reported = 0
                                val reportLock = kotlinx.coroutines.sync.Mutex()
                                suspend fun reportReady() = reportLock.withLock {
                                    while (reported < slides.size && finished[reported]) {
                                        saved[reported]?.let { outFile ->
                                            slideNums.getOrNull(reported)?.let { slideOfFile[outFile.absolutePath] = it }
                                            countAhead.decrementAndGet()
                                            // Capture size and move it out of inFlight BEFORE cb(file):
                                            // cb(file) may trim/GIF/save and delete outFile (so
                                            // outFile.length() would read 0 afterward), and needs the
                                            // remaining parallel slide bytes to avoid dipping the bar.
                                            val slideSize = outFile.length()
                                            val remainingInFlight = inFlight.addAndGet(-slideSize).coerceAtLeast(0L)
                                            parallelInFlightBytes.set(remainingInFlight)
                                            val file = org.json.JSONObject().put("type", "file").put("path", outFile.absolutePath)
                                            // The post's date, as an engine reports it (EngineEvent.File.uploadedAt).
                                            browserExtracted.uploadedAt?.let { file.put("uploaded", it) }
                                            cb(emit(file))
                                        }
                                        reported++
                                    }
                                }
                                // Bytes come in, about once a second, for the card's speed and size
                                // (on a slow network a slide took a minute or two with nothing moving).
                                // With the speed: a downloader that reports its progress gives its own
                                // (the app's estimate stops then), and without it the card said 0 kB/s.
                                // A progress line at once: this download reports its own, so a slide
                                // done before the first tick is counted as held (heldBytes).
                                cb(emit(org.json.JSONObject().put("type", "progress").put("downloaded", 0)))
                                val ticker = launch {
                                    var lastReceived = 0L
                                    var lastAt = android.os.SystemClock.elapsedRealtime()
                                    var speed = 0.0
                                    while (true) {
                                        kotlinx.coroutines.delay(1_000L)
                                        val at = android.os.SystemClock.elapsedRealtime()
                                        val got = received.get()
                                        val instant = (got - lastReceived) * 1000.0 / (at - lastAt).coerceAtLeast(1L)
                                        speed = if (speed == 0.0) instant else speed * 0.6 + instant * 0.4
                                        lastReceived = got
                                        lastAt = at
                                        val now = unsaved()
                                        reportLock.withLock {
                                            cb(emit(org.json.JSONObject().put("type", "progress").put("downloaded", now).put("speed", speed)))
                                        }
                                    }
                                }
                                try { kotlinx.coroutines.coroutineScope {
                                slides.forEachIndexed { idx, slide ->
                                    launch(kotlinx.coroutines.Dispatchers.IO) {
                                        val bytes = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                                            runCatching {
                                                val conn = open(slide.url, isVideo = slide.isVideo).apply { requestMethod = "HEAD"; connectTimeout = 15_000; readTimeout = 15_000 }
                                                try { if (conn.responseCode in 200..299) conn.contentLengthLong else -1L } finally { conn.disconnect() }
                                            }.getOrDefault(-1L)
                                        } ?: -1L
                                        reportLock.withLock { sizeKnown(idx, bytes) }
                                    }
                                }
                                val alreadyDownloaded = dao.downloadedFileNames(downloadId).toSet()
                                slides.forEachIndexed { idx, slide -> launch { gate.withPermit { CAROUSEL_SLOTS.withPermit {
                                    if (isStopped) return@withPermit
                                    val ext = if (slide.isVideo) "mp4" else {
                                        val path = android.net.Uri.parse(slide.url).path.orEmpty().lowercase()
                                        when {
                                            path.endsWith(".png") -> "png"
                                            path.endsWith(".webp") -> "webp"
                                            else -> "jpg"
                                        }
                                    }
                                    val outFile = File(stagingDir, "${safeBase}_${String.format(java.util.Locale.US, "%02d", idx + 1)}.$ext")
                                    // On resume, skip slides already saved by an earlier run so
                                    // they aren't re-downloaded or temporarily double-counted.
                                    if (outFile.name in alreadyDownloaded) {
                                        finished[idx] = true
                                        reportReady()
                                        return@withPermit
                                    }
                                    var ok = false
                                    var lastWhy = ""
                                    val slideStart = android.os.SystemClock.elapsedRealtime()
                                    for (attempt in 1..3) {
                                        if (isStopped) break
                                        var why = ""
                                        ok = runCatching {
                                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                val conn = open(slide.url, isVideo = slide.isVideo).apply {
                                                    connectTimeout = 15_000
                                                    readTimeout = 30_000
                                                }
                                                val disconnector = launch {
                                                    try {
                                                        kotlinx.coroutines.awaitCancellation()
                                                    } finally {
                                                        runCatching { conn.disconnect() }
                                                    }
                                                }
                                                try {
                                                    if (conn.responseCode !in 200..299) {
                                                        why = "HTTP ${conn.responseCode}"
                                                        return@withContext false
                                                    }
                                                    val length = conn.contentLengthLong
                                                    if (length > 0L) {
                                                        reportLock.withLock { sizeKnown(idx, length) }
                                                    }
                                                    var got = 0L
                                                    try {
                                                        conn.inputStream.use { input ->
                                                            outFile.outputStream().use { output ->
                                                                val buf = ByteArray(64 * 1024)
                                                                while (true) {
                                                                    if (isStopped || !kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive) {
                                                                        throw kotlinx.coroutines.CancellationException("cancelled")
                                                                    }
                                                                    val n = input.read(buf)
                                                                    if (n < 0) break
                                                                    output.write(buf, 0, n)
                                                                    got += n
                                                                    inFlight.addAndGet(n.toLong())
                                                                    received.addAndGet(n.toLong())
                                                                }
                                                            }
                                                        }
                                                    } catch (e: Exception) {
                                                        inFlight.addAndGet(-got)
                                                        throw e
                                                    }
                                                    outFile.length() > 0L
                                                } finally {
                                                    disconnector.cancel()
                                                    conn.disconnect()
                                                }
                                            }
                                        }.getOrElse { e ->
                                            if (e is kotlinx.coroutines.CancellationException) throw e
                                            why = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
                                            false
                                        }
                                        if (ok) break
                                        lastWhy = why.ifBlank { "empty" }
                                        DownloadLog.line(applicationContext, downloadId, "Instagram: slide ${idx + 1} of ${slides.size}, try $attempt failed (${why.ifBlank { "empty" }}) after ${(android.os.SystemClock.elapsedRealtime() - slideStart) / 1000}s")
                                        outFile.delete()
                                        if (attempt < 3) kotlinx.coroutines.delay(attempt * 1_000L)
                                    }
                                    if (ok) {
                                        countAhead.incrementAndGet()
                                        saved[idx] = outFile
                                    } else {
                                        inFlight.addAndGet(-outFile.length().coerceAtLeast(0L))
                                        outFile.delete()
                                        // An error, so the download ends as "N of M couldn't be
                                        // downloaded" (with Download missing), not as all of it.
                                        if (!isStopped) reportLock.withLock {
                                            cb(emit(org.json.JSONObject().put("type", "error").put("message", "Slide ${idx + 1} of ${slides.size} couldn't be downloaded ($lastWhy)")))
                                        }
                                    }
                                    finished[idx] = true
                                    reportReady()
                                    if (ok) reportLock.withLock {
                                        val done = savedCount.get() + countAhead.get()
                                        dao.setDownloadedItems(downloadId, done)
                                        DownloadNotifications.updateProgress(
                                            applicationContext, downloadId, liveTitle.get(), done, computeProgressPercent(),
                                            speedMbs = measuredSpeedMbs.get(), expectedBytes = expectedBytesRef.get(),
                                        )
                                    }
                                    DownloadLog.line(applicationContext, downloadId, "Instagram: slide ${idx + 1} of ${slides.size} ${if (ok) "saved (${outFile.length() / 1024} KB)" else "not saved"} in ${(android.os.SystemClock.elapsedRealtime() - slideStart) / 1000}s")
                                } } } } } } finally {
                                    ticker.cancel()
                                    parallelInFlightBytes.set(0L)
                                    // If paused/cancelled while out-of-order slides were still
                                    // waiting in countAhead (never handed over or saved), roll
                                    // the DB count back to what was actually saved.
                                    if (countAhead.getAndSet(0) > 0) {
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                            dao.setDownloadedItems(downloadId, savedCount.get())
                                        }
                                    }
                                }
                                cb(emit(org.json.JSONObject().put("type", "exit").put("status", "Done")))
                            } else {
                                // Items with settings of their own each run alone, after the rest
                                // (ItemOverrides.passes); otherwise one run, as always.
                                val runs = effectiveEntity?.let { com.comfort.app.data.ItemOverrides.passes(it) }
                                if (runs == null) {
                                    plan.execute(executor)
                                } else {
                                    for ((i, run) in runs.withIndex()) {
                                        if (isStopped) break
                                        DownloadLog.line(applicationContext, downloadId, "run ${i + 1} of ${runs.size}: ${run.itemFilter} (${run.videoQuality ?: "quality from Settings"}, ${run.outputFormat ?: "format from Settings"})")
                                        commands = commandsFor(run)
                                        passGif.set(run.outputFormat == com.comfort.app.data.OutputFormat.GIF.name)
                                        savedBeforeRun = savedSoFar.get()
                                        plan.execute(executor)
                                    }
                                }
                            }
                            executeCompleted = true
                        } finally {
                            DownloadNotes.clear(downloadId)
                            // A comic that ran to the end is packed below, after the staging sweep;
                            // stopped part-way (a pause, a cancel, or an unexpected error), its pages
                            // are saved as they are so they aren't lost on retry.
                            if (!(comicMode && !isStopped && executeCompleted)) {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { saveHeldFiles() }
                            }
                        }
                    } finally {
                        stallWatchdog.cancel()
                        com.comfort.app.data.NetSpeed.leave(downloadId)
                        // How far it got, for the paused card and the next run (see LiveProgress).
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            runCatching { com.comfort.app.data.LiveProgress.flush(dao, liveRun) }
                        }
                    }
                }

                // Finished files whose "file" line was never read: a stop came while a batch save
                // held up the reading (it runs inside it), the engine had already finished the next
                // file and put it in its archive, and the run that picked up again skipped it as
                // done — it sat in staging unseen and went with the folder below (seen: image 3 of
                // 9 lost after a pause). Saved here like any other, unless already recorded.
                if (!isStopped) {
                    // yt-dlp's (and Spotify's) pictures are its thumbnails: by the engines that
                    // actually ran, not the link's first engine. An x.com video is routed to
                    // gallery-dl and downloaded by yt-dlp: its "Save thumbnail" picture was swept
                    // up here as a second item of a one-video download.
                    val ytDlpRan = "yt-dlp" in attemptedEngines || "Spotify" in attemptedEngines
                    val galleryDlRan = "gallery-dl" in attemptedEngines
                    // With gallery-dl's pictures beside them (a mixed post), exclude thumbnails
                    // named after any downloaded video/audio (including videos converted to GIF or
                    // renamed via savedNames, or sharing the same bracketed [id] token).
                    val recordedNames = dao.downloadedFileNames(downloadId)
                    val nonImageNames = recordedNames.filter {
                        val ext = it.substringAfterLast('.', "").lowercase()
                        ext !in SWEEP_IMAGE_EXTENSIONS || ext == "gif"
                    }
                    val nonImageStems = nonImageNames.map { it.substringBeforeLast('.') }.toSet()
                    val mediaStems = buildSet {
                        addAll(nonImageStems)
                        nonImageStems.forEach { stem -> savedNames[stem]?.let(::add) }
                    }
                    val bracketIdRe = Regex("""\[([^\]\s]{4,})]""")
                    val mediaIds = nonImageNames.flatMap { name -> bracketIdRe.findAll(name).map { it.groupValues[1] } }.toSet()
                    val alreadyHeldPaths = synchronized(heldFiles) { heldFiles.mapTo(HashSet()) { it.first.absolutePath } }
                    val alreadySavedNames = dao.savedFiles(downloadId).mapTo(HashSet()) { it.path }
                    val leftovers = stagingDir.walkTopDown().filter { f ->
                        val ext = f.extension.lowercase()
                        val matchesMediaThumb = f.nameWithoutExtension in mediaStems ||
                            (mediaIds.isNotEmpty() && bracketIdRe.findAll(f.nameWithoutExtension).any { it.groupValues[1] in mediaIds })
                        f.isFile && ext in SWEEP_MEDIA_EXTENSIONS &&
                            f.absolutePath !in alreadyHeldPaths &&
                            f.name !in alreadySavedNames &&
                            // yt-dlp's own images are thumbnails (embedded, or the sidecar sweep's).
                            // Spotify's too: it downloads through yt-dlp, which leaves the matched
                            // YouTube upload's thumbnail behind after embedding — saved here as a
                            // second file, another release's cover the Library then showed for
                            // the song in place of Spotify's.
                            !((engine == DownloadEngine.YT_DLP || engine == DownloadEngine.SPOTIFY) && ext in SWEEP_IMAGE_EXTENSIONS) &&
                            !(ytDlpRan && ext in SWEEP_IMAGE_EXTENSIONS && (!galleryDlRan || matchesMediaThumb)) &&
                            // A stream still to be merged, or a file being written.
                            !YTDLP_PART_STREAM.containsMatchIn(f.name) && ".temp." !in f.name && ".part" !in f.name
                    }.toList().sortedWith { a, b -> naturalFilenameCompare(a.name, b.name) }
                    var swept = 0
                    leftovers.forEachIndexed { idx, f ->
                        // A previous run killed mid-download (e.g. process restart before packComic()
                        // or saveHeldFiles() ran) already recorded these files in downloaded_files,
                        // so recordDownloadedFile() returns -1L — still recover them into heldFiles
                        // since they are neither in heldFiles nor in saved_files yet.
                        val newlyRecorded = dao.recordDownloadedFile(DownloadedFileRecord(downloadId, f.name)) != -1L
                        val ext = f.extension.lowercase()
                        val isAudio = ext in AUDIO_EXTENSIONS || engine == DownloadEngine.SPOTIFY ||
                            (ext in AUDIO_OR_VIDEO_EXTENSIONS && isAudioOnlyContainer(f))
                        if (newlyRecorded && !com.comfort.app.data.DeletedFiles.isSidecarName(f.name)) {
                            savedCount.incrementAndGet()
                        }
                        // Earlier-run files get negative positions in natural filename order so they
                        // precede this run's pages when packComicPages() sorts by position.
                        val pos = saveFailures[f.name] ?: if (comicMode) (-leftovers.size + idx) else nextPosition()
                        synchronized(heldFiles) { heldFiles += Triple(f, isAudio, pos) }
                        swept++
                    }
                    if (swept > 0 && !comicMode) {
                        DownloadLog.line(applicationContext, downloadId, "saved $swept file(s) left in staging by an earlier run")
                        withContext(NonCancellable) { saveHeldFiles() }
                        dao.setDownloadedItems(downloadId, savedCount.get())
                    } else if (swept > 0) {
                        DownloadLog.line(applicationContext, downloadId, "recovered $swept page(s) left in staging by an earlier run")
                    }
                }
                // The chapter's pages as one .cbz (the rest of what was held saved as usual).
                if (comicMode && !isStopped) {
                    withContext(NonCancellable) { packComic() }
                }

                if (commands.writeInfoFiles || commands.saveThumbnail || commands.saveSubtitleFiles || commands.extrasWriteSidecars) {
                    // gallery-dl's --write-metadata, yt-dlp's --write-description/--write-info-json,
                    // and yt-dlp's own --write-thumbnail (this sheet's "Save thumbnail" chip, see
                    // saveThumbnail above) all write these silently to disk — neither engine ever
                    // prints their path the way it prints the actual media file's, so the normal
                    // line-by-line callback above never sees them, never moves them out of
                    // stagingDir, and they'd otherwise just be wiped out by the
                    // deleteRecursively() below along with the rest of the now-empty staging dir.
                    // (Reproduced live: "Save thumbnail" appeared to work — no error, download
                    // finished normally — but nothing ever showed up in the gallery, because this
                    // sweep used to run only for writeInfoFiles and only matched .json/.description.)
                    stagingDir.walkTopDown()
                        .filter {
                            it.isFile && (
                                it.extension == "json" || it.name.endsWith(".description") ||
                                    it.extension in setOf("jpg", "jpeg", "png", "webp") ||
                                    // Save subtitle files (Settings > Processing) — the sidecar
                                    // .srt/.vtt yt_dlp_wrapper.py's own writesubtitles produces
                                    // when requested independently of embedding.
                                    it.extension in setOf("srt", "vtt", "ass") ||
                                    // gallery-dl's --write-tags.
                                    (commands.extrasWriteSidecars && it.extension == "txt")
                                )
                        }
                        .forEach { sidecarFile ->
                            // Named after a file saved under a longer name: the same longer name
                            // ("name.en.vtt" beside "name.mp4"), so players still pair them.
                            val renamed = savedNames.entries
                                .filter { sidecarFile.name.startsWith(it.key) }
                                .maxByOrNull { it.key.length }
                                ?.let { (short, long) -> File(sidecarFile.parentFile, long + sidecarFile.name.substring(short.length)) }
                                ?.takeIf { it.name.toByteArray().size <= 235 && !it.exists() && sidecarFile.renameTo(it) }
                                ?: sidecarFile
                            // And after the name its file was saved under, when the gallery changed it.
                            val following = galleryStems.entries
                                .filter { renamed.name.startsWith(it.key + ".") }
                                .maxByOrNull { it.key.length }
                                ?.let { (stem, saved) -> File(renamed.parentFile, saved + renamed.name.substring(stem.length)) }
                                ?.takeIf { it.name.toByteArray().size <= 235 && !it.exists() && renamed.renameTo(it) }
                                ?: renamed
                            runCatching { MediaStoreHelper.saveMediaToGallery(applicationContext, following, subPath = saveSubPath(), private = isPrivate) }
                        }
                }

                // Superseded, not just stopped: some other reschedule already moved this row onto a
                // *new* WorkManager job before this one's own cancellation was actually observed —
                // suspendForSchedule() (called from this same actualCallback above when the
                // schedule window closes mid-download) cancels this worker's own job and writes a
                // fresh workRequestId + SCHEDULED status, but that cancellation is only "noticed at
                // its own next suspension point" (see its call site's doc comment above), not
                // synchronous. If gallery-dl/yt-dlp finishes its last file in that exact window,
                // execution reaches here with isStopped still false, and without this check the
                // code below would overwrite the newer job's SCHEDULED status with FINISHED/ERRORED
                // — while that newer job is still separately armed to run this same download again
                // later, sometimes flipping an already-finished download back to ERRORED once it
                // finds nothing new via the download-archive. Comparing this worker's own [id]
                // against the row's current workRequestId is a general check, not specific to the
                // schedule case — it's true for a plain pause/cancel racing the same way too.
                if (isStopped || dao.getById(downloadId)?.workRequestId != id.toString()) {
                    // Defensive fallback only now — a genuine Pause/Cancel mid-download normally
                    // throws CancellationException straight out of plan.execute() these
                    // days (PythonRuntime kills the subprocess the moment this coroutine's Job is
                    // cancelled, which is what isStopped flipping true actually means; see its own
                    // doc comment), caught by the outer catch block below instead of reaching here.
                    // Leave whatever status pauseDownload()/cancelDownload()/suspendForSchedule()
                    // already set instead of overwriting it either way.
                    // Result.success() — see the isStopped branch above for why.
                    // The staging dir is kept: its partial files are what the next run resumes.
                    requeueIfStillRunning(dao, downloadId)
                    DownloadNotifications.cancel(applicationContext, downloadId)
                    return@withContext Result.success()
                }

                // The network went away during the run and the engines gave up on what was left
                // (gallery-dl stops retrying after ~10 s): that's the connection, not the link, so
                // back to waiting for it rather than failed or "some couldn't be downloaded". The
                // staging folder stays, so the next run picks up where this one stopped.
                if (networkInterrupted.get() && (savedCount.get() == 0 || lastErrorLine.get() != null) &&
                    networkWaitRequested.compareAndSet(false, true)
                ) {
                    DownloadLog.line(applicationContext, downloadId, "the network dropped during the download: waiting for it to try again")
                    DownloadDispatcher.waitForNetwork(applicationContext, downloadId)
                    return@withContext Result.success()
                }

                // Nothing saved is a failure: its partial files (a big video's .part) follow Settings'
                // "delete leftover on failure", like the other failure path below, so with it off a
                // Retry resumes instead of starting over. Always deleted after a success.
                if (savedCount.get() > 0 || GalleryDlPreferences.isDeleteLeftoverOnFailure(applicationContext)) {
                    stagingDir.deleteRecursively()
                }

                if (savedCount.get() == 0) {
                    // Neither engine found anything to save. Previously this silently reported
                    // FINISHED with 0 items regardless — a real error now, since there's a genuine
                    // reason to show the user (unsupported link, blocked request, nothing there).
                    // Sanitized the same way GalleryDlListing's own error messages are — reproduced
                    // live a second time here: a real download attempt (not just the listing/
                    // preview step) can also surface gallery-dl's raw HTML/CSS-blob exception text
                    // verbatim as its "error", which used to show up unfiltered in this terminal
                    // failure notification and toast.
                    val errorMsg = if (enginesCouldntStart.get()) {
                        applicationContext.getString(R.string.engines_couldnt_start)
                    } else {
                        val explained = GalleryDlListing.sanitizeErrorMessage(lastErrorLine.get() ?: applicationContext.getString(R.string.no_downloadable_content_found_at_this), applicationContext.resources)
                            ?: applicationContext.getString(R.string.no_downloadable_content_found_at_this)
                        // A site that said "too many requests" is why, over what the engines then
                        // failed on, unless that names something more specific (private, DRM…).
                        val limited = siteLimited.get()
                        val vague = setOf(
                            R.string.engine_error_no_media, R.string.engine_error_network, R.string.engine_error_rate_limited,
                            R.string.engine_error_forbidden, R.string.engine_error_unavailable, R.string.no_downloadable_content_found_at_this,
                            R.string.no_content_found_at_this_link_2, R.string.listing_no_usable_response,
                        ).map { applicationContext.getString(it) }
                        when {
                            limited == null || explained !in vague -> explained
                            limited.isNotEmpty() -> applicationContext.getString(R.string.engine_error_rate_limited_until, limited)
                            else -> applicationContext.getString(R.string.engine_error_rate_limited)
                        }
                    }
                    dao.updateError(downloadId, DownloadStatus.ERRORED, errorMsg)
                    DownloadLog.line(applicationContext, downloadId, "failed: $errorMsg")
                    dao.setErrorDetails(downloadId, errorDetailsJson())
                    DownloadNotifications.notifyFailed(applicationContext, downloadId, liveTitle.get(), errorMsg)
                    DownloadDispatcher.forgetLock(downloadId)
                    // Result.success(), not failure() — see the isStopped branch above for why:
                    // this download's own ERRORED status is already recorded in our DB; returning
                    // failure() here would additionally auto-kill every other download still
                    // queued behind this one in the same WorkManager concurrency slot.
                    return@withContext Result.success()
                }

                // Some of it saved, some of it failed: a carousel whose later items errored, a
                // playlist with tracks that wouldn't download. It still finishes (what's saved stays
                // in the Library), but marked: the missing count is kept as the row's errorMessage and
                // the Library offers to fetch just those (this download's archives skip what's saved).
                // Only with a real error: fewer files than listed items alone can be one file holding
                // several items. A later complete run clears the mark.
                val totalItems = totalItemsRef.get()
                // A file that couldn't be saved is missing too, whatever the engines said. Its id
                // is in the engines' archives (they downloaded it), which would make a retry skip
                // it: they go, and the files already saved are kept from a second copy by
                // downloaded_files.
                val unsaved = saveFailures.size
                if (unsaved > 0) {
                    java.io.File(applicationContext.filesDir, "archives/$downloadId.sqlite3").delete()
                    java.io.File(applicationContext.filesDir, "archives/$downloadId.ytdlp.txt").delete()
                    java.io.File(applicationContext.filesDir, "archives/$downloadId.instaloader.txt").delete()
                }
                val missingItems = maxOf(
                    if (lastErrorLine.get() != null && totalItems > savedCount.get()) totalItems - savedCount.get() else 0,
                    unsaved,
                )
                val incompleteMessage = if (missingItems > 0) {
                    val outOf = maxOf(totalItems, savedCount.get() + missingItems)
                    applicationContext.resources.getQuantityString(R.plurals.items_couldnt_be_downloaded, missingItems, missingItems, outOf)
                } else null
                DownloadLog.line(applicationContext, downloadId, "finished: ${savedCount.get()} saved" + (incompleteMessage?.let { ", $it" } ?: ""))
                val finishedEntity = dao.getById(downloadId)
                val finalThumbnail = finishedEntity?.thumbnailPath
                val finalMediaUri = finishedEntity?.mediaUri ?: finalThumbnail
                DownloadNotifications.notifyFinished(
                    applicationContext, downloadId, liveTitle.get(), savedCount.get(), finalThumbnail, missingItems,
                    notes = synchronized(extraNotes) { extraNotes.toList() },
                    mediaUri = finalMediaUri,
                )
                // Never for a private download: its files are only reachable through its row.
                if (entity?.incognito == true && !isPrivate) {
                    // Imported from YTDLnis's own Incognito setting (see
                    // GalleryDlPreferences.isIncognitoDefault's doc comment): the real file is
                    // already saved to the gallery/Downloads folder by this point (savedCount > 0
                    // is what got here at all) — only the app's own record of the download ever
                    // having happened is removed: the row, and with it what DownloadDispatcher.
                    // deleteDownload also clears (the files' names and saved Uris, the engines'
                    // archives of item ids). Only the row went before, the rest stayed for good.
                    // (Not the shared app log: Settings › Advanced › Logs clears that.)
                    java.io.File(applicationContext.filesDir, "archives/$downloadId.sqlite3").delete()
                    java.io.File(applicationContext.filesDir, "archives/$downloadId.ytdlp.txt").delete()
                    java.io.File(applicationContext.filesDir, "archives/$downloadId.instaloader.txt").delete()
                    dao.clearDownloadedFileRecords(downloadId)
                    dao.clearSavedFiles(downloadId)
                    dao.delete(downloadId)
                } else {
                    dao.markFinished(downloadId, incompleteMessage)
                    dao.setErrorDetails(downloadId, if (incompleteMessage != null) errorDetailsJson() else null)
                }
                DownloadDispatcher.forgetLock(downloadId)
                Result.success()
            } catch (e: CancellationException) {
                // A paused/cancelled download: leave whatever status pauseDownload()/cancelDownload()
                // already set instead of overwriting it with an error. Stopped by the system instead
                // (battery saver, a constraint change), it's still RUNNING — put it back to waiting.
                DownloadLog.line(applicationContext, downloadId, "stopped (paused, cancelled or by the system)")
                requeueIfStillRunning(dao, downloadId)
                DownloadNotifications.cancel(applicationContext, downloadId)
                // Whatever stopped it, have the queue checked for a download left waiting without a
                // live job (debounced, so a burst of these is one check).
                DownloadDispatcher.requestQueueRepair(applicationContext)
                throw e
            } catch (e: Exception) {
                // Result.success() in both branches below, not failure() — same reasoning as the
                // isStopped/savedCount==0 branches above: this download's outcome is already
                // recorded in our own DB (or intentionally left alone, for the isStopped case), and
                // failure() would cascade to kill every other download sharing this WorkManager
                // concurrency slot without ever running them.
                if (isStopped) {
                    requeueIfStillRunning(dao, downloadId)
                    DownloadNotifications.cancel(applicationContext, downloadId)
                    Result.success()
                } else {
                    val sanitized = e.localizedMessage?.let { GalleryDlListing.sanitizeErrorMessage(it, applicationContext.resources) }
                    // The whole exception here, not just its message: this is the app failing,
                    // and the stack is what says where.
                    DownloadLog.line(applicationContext, downloadId, "failed in the app: ${android.util.Log.getStackTraceString(e)}")
                    dao.updateError(downloadId, DownloadStatus.ERRORED, sanitized)
                    // Not an engine's error (the app itself failed), and the per-engine record is out
                    // of scope here: clear any older details so the sheet shows this message.
                    dao.setErrorDetails(downloadId, null)
                    DownloadNotifications.notifyFailed(applicationContext, downloadId, liveTitle.get(), sanitized)
                    // Imported from YTDLnis's own "Cleanup leftover downloads" setting — a genuine
                    // failure here (like the savedCount==0 branch above, which follows the same setting) leaves
                    // whatever partial fragments/staging files exist untouched by default, so this
                    // is the one real place leftover files actually accumulate. Deleting them is
                    // still the default (matches every prior release's behavior); off lets a user
                    // inspect or manually resume a failed download's partial files instead.
                    if (GalleryDlPreferences.isDeleteLeftoverOnFailure(applicationContext)) {
                        // stagingDir itself is out of scope here (declared inside the try block
                        // above) — reconstructed the same way DownloadDispatcher's own
                        // deleteStagingDir() does, from the one thing both always agree on: this
                        // download's id.
                        runCatching {
                            File(applicationContext.cacheDir, "gallery-dl-staging/$downloadId").deleteRecursively()
                        }
                    }
                    DownloadDispatcher.forgetLock(downloadId)
                    Result.success()
                }
            }
        }
        } finally {
            if (gateAcquired.compareAndSet(true, false)) {
                DownloadConcurrencyGate.release(downloadId, gateLane)
            }
        }
        } finally {
            if (pacing != null && pacingClaimed.compareAndSet(true, false)) PacingGate.release(applicationContext, pacing, this@DownloadWorker)
            // A random start time is used up once its download is over (finished, failed,
            // cancelled); one sent back to wait keeps the mark until suspendForSchedule clears it.
            if (pacing != null) {
                val over = runCatching { dao.getById(downloadId)?.status in com.comfort.app.data.DispatchTiming.FINISHED_STATUSES }.getOrDefault(false)
                if (over) com.comfort.app.data.RandomGaps.unmarkRandomStart(applicationContext, downloadId)
            }
            com.comfort.app.data.LiveProgress.end(liveRun)
            com.comfort.app.data.DownloadNotes.clearItem(downloadId)
            if (foregroundStarted.compareAndSet(true, false)) {
                DownloadNotifications.markForegroundStopped(applicationContext)
            }
            // Matches the temp file created above for the cookies-normalization fix — cleaned up
            // unconditionally here (success, failure, or cancellation) rather than only on the
            // success path, same reasoning as markForegroundStopped needing its own finally.
            File(applicationContext.cacheDir, "cookies-normalized-$downloadId.txt").delete()
            // A caught file's browser cookies: kept while it may run again, gone once it's done.
            val done = runCatching { dao.getById(downloadId)?.status == com.comfort.app.data.DownloadStatus.FINISHED }.getOrDefault(false)
            if (done) com.comfort.app.data.BrowserCookies.forget(applicationContext, url)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                DownloadDispatcher.syncScheduleAlarmsAndWatchdog(applicationContext)
            }
        }
    }
}

/** Both gallery_dl_wrapper.py's and yt_dlp_wrapper.py's default filename formats are shaped
 * "poster - caption [unique-id].ext" specifically so this can recover a real display title from
 * whatever they actually saved to disk, without needing a separate metadata channel from either
 * engine — stripping the bracketed id/hash and the extension leaves exactly the poster/caption
 * text. Returns null for a name that doesn't look like that shape (e.g. the user configured a
 * custom filename format), leaving the placeholder title in place rather than showing something
 * worse. */
internal fun derivePosterCaptionTitle(filename: String): String? {
    val withoutExtension = filename.substringBeforeLast('.', "").ifBlank { return null }
    // Every trailing "[...]": the id, and the site after it ("... [abc123] [instagram]").
    val stripped = withoutExtension.replace(Regex("(\\s*\\[[^\\[\\]]*])+\\s*$"), "").trim()
    return stripped.take(255).trim().ifBlank { null }
}

/** An engine saying only that the link isn't its kind — yt-dlp's "No video could be found in
 * this tweet" on a picture post — rather than why it failed. With yt-dlp set to run first, that
 * used to become a failed download's summary even when gallery-dl, after it, had the real reason
 * (a private account, a login needed). */
internal fun isNotItsKind(message: String): Boolean {
    val m = message.lowercase()
    return "no video could be found" in m || "there's no video in this" in m || "no video formats found" in m ||
        "unsupported url" in m
}

/** No data for this long counts as stalled; see the stall watchdog in doWork(). */
private const val STALL_AFTER_MS = 6_000L

/** How often a download waiting for the network looks again. */
private const val NETWORK_POLL_MS = 2_000L

/** How long a running download rides out having no network at all before it goes back to waiting
 * for it. About what yt-dlp's retries now cover (yt_dlp_wrapper.py's retry_sleep_functions). */
private const val NETWORK_GRACE_MS = 180_000L

/** How long the pre-download listing may take before the download goes ahead without it. 30 s, not
 * less: a real listing on a slow connection (600 ms round trips seen) takes several seconds. */
private const val LISTING_CAP_MS = 30_000L

/** What the end-of-run staging sweep saves: media, never sidecars or partial files. */
/** gallery-dl's "Rate limit will reset at 21:54:06" (Tumblr's daily limit): the hour and minute. */
private val LIMIT_RESETS_AT = Regex("""[Rr]ate limit will reset at (\d{1,2}:\d{2})""")

/** Whether [file], named as a picture, video or song, is really a web page (an HTML document). */
private fun isWebPageNamedAsMedia(file: File): Boolean {
    if (file.extension.lowercase() in setOf("html", "htm", "xml", "txt", "json", "md", "description", "lrc", "srt", "vtt", "ass")) return false
    val head = runCatching { file.inputStream().use { input -> ByteArray(256).let { b -> b.copyOf(input.read(b).coerceAtLeast(0)) } } }.getOrNull() ?: return false
    val text = String(head, Charsets.ISO_8859_1).trimStart('\uFEFF', '\u00EF', '\u00BB', '\u00BF', ' ', '\t', '\r', '\n').lowercase()
    return text.startsWith("<!doctype html") || text.startsWith("<html")
}

private val SWEEP_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heic")
private val SWEEP_MEDIA_EXTENSIONS = SWEEP_IMAGE_EXTENSIONS + setOf("mp4", "mkv", "webm", "mov", "m4v", "mp3", "m4a", "opus", "ogg", "flac", "wav", "aac")
// yt-dlp's separate streams before merging: "Title [id].f137.mp4", "….f251.webm".
private val YTDLP_PART_STREAM = Regex("""\.f[\w-]+\.(mp4|webm|m4a|mkv|mp3|opus|ogg|flac|wav|aac|mov|m4v)$""")

/** How many finished files a download holds back before saving them (see saveHeldFiles), and
 * how many bytes: a carousel saves at once, a whole profile in batches. */
private const val HOLD_MAX_FILES = 30
private const val HOLD_MAX_BYTES = 300L * 1024 * 1024

// lyrics.py makes at most two LRCLIB requests (10s timeout each); past this the song saves without.
private const val LYRICS_CAP_MS = 25_000L

/** The longest a song's catalogue lookup (music_tags.py) may hold up its save. */
private const val MUSIC_TAGS_CAP_MS = 25_000L

/** What the system prints when a program can't be started at all: the dynamic linker refusing it
 * or one of its libraries (the wrong architecture, a missing or broken file), or the kernel
 * refusing the program itself. */
private val ENGINE_START_FAILURE = Regex("CANNOT LINK EXECUTABLE|Exec format error|cannot execute binary file|has unexpected e_machine")

/** Carousel slides downloading at once, all downloads together (Instagram's, fetched directly). */
private val CAROUSEL_SLOTS = kotlinx.coroutines.sync.Semaphore(4)

/** The post's cover, fetched here before its files start (a few seconds at most), into the app's
 * cache: the card shows it at once. Left to the card, it was fetched alongside the slides on a
 * busy network and showed late (recorded). Null if it couldn't be had in time: the card fetches
 * it then. Covers over a day old are cleared out. */
private suspend fun DownloadWorker.fetchCover(id: String, url: String): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val started = android.os.SystemClock.elapsedRealtime()
    val dir = File(applicationContext.cacheDir, "covers").apply { mkdirs() }
    runCatching {
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
    }
    val out = File(dir, "$id.jpg")
    // Twenty seconds in all (nothing waits for it now: coverAlongside), kept by cutting the
    // connection: a timeout around it waited for the blocking read, and a connection trickling a
    // byte at a time ran over three minutes (recorded); the read timeout is per read, so it never came.
    val conn = runCatching {
        (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 4_000; readTimeout = 4_000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
        }
    }.getOrNull() ?: return@withContext null
    val cutAt = System.currentTimeMillis() + 20_000L
    val cutter = Thread {
        try { Thread.sleep(20_000L); conn.disconnect() } catch (_: InterruptedException) {}
    }.apply { isDaemon = true; start() }
    val got = try {
        runCatching {
            if (conn.responseCode !in 200..299) return@runCatching false
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (System.currentTimeMillis() > cutAt) return@runCatching false
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
            out.length() > 0L
        }.getOrDefault(false)
    } finally {
        cutter.interrupt()
        conn.disconnect()
    }
    DownloadLog.line(applicationContext, id, "Cover ${if (got) "fetched (${out.length() / 1024} KB)" else "not fetched"} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
    if (got) android.net.Uri.fromFile(out).toString() else { out.delete(); null }
}

/** The slides picked in a preview's picker, from its filter ("num in {1, 3}"); null for all of
 * them, or a filter that isn't a plain pick. */
private fun pickedSlides(filter: String?): Set<Int>? {
    val inner = Regex("""^\s*num\s+in\s*\{([\d\s,]*)\}\s*$""").find(filter ?: return null)?.groupValues?.get(1) ?: return null
    return inner.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet().ifEmpty { null }
}

/** Natural filename comparison so numbered pages/slides (e.g. `_2` vs `_10`) sort in numeric order. */
internal fun naturalFilenameCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var ei = i
            while (ei < a.length && a[ei].isDigit()) ei++
            var ej = j
            while (ej < b.length && b[ej].isDigit()) ej++
            val na = a.substring(i, ei).trimStart('0')
            val nb = b.substring(j, ej).trimStart('0')
            if (na.length != nb.length) return na.length.compareTo(nb.length)
            val cmp = na.compareTo(nb)
            if (cmp != 0) return cmp
            i = ei
            j = ej
        } else {
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            i++
            j++
        }
    }
    return a.length.compareTo(b.length)
}
