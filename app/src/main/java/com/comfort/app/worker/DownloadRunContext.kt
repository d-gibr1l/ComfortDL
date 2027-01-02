package com.comfort.app.worker

import android.content.Context
import com.comfort.app.R
import com.comfort.app.data.DownloadDao
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.DownloadEngine
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.util.GalleryDlListing
import com.comfort.app.util.MediaStoreHelper
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Shared mutable state for a single active download execution, passed across [DownloadWorker],
 * [DownloadEngineRunners], and [DownloadFinalizer] sibling files. */
internal class DownloadRunContext(
    val applicationContext: Context,
    val downloadId: String,
    val url: String,
    val dao: DownloadDao,
    val entity: DownloadEntity?,
    val stagingDir: File,
    val engine: DownloadEngine,
    val isPrivate: Boolean,
    val incognito: Boolean,
    val overrideTitle: String,
    val overrideArtist: String,
    val startTime: Long,
    val liveRun: com.comfort.app.data.LiveProgress.Run,
    val liveTitle: java.util.concurrent.atomic.AtomicReference<String>,
    val totalItemsRef: AtomicInteger,
    val listedWhole: AtomicLong,
    val itemOwnSettings: Map<Int, com.comfort.app.data.ItemSettings>,
    val passGif: AtomicBoolean,
    val slideOfFile: java.util.concurrent.ConcurrentHashMap<String, Int>,
    val hasPlaceholderTitle: Boolean,
    val startedViaStartNow: Boolean,
    usedPositions: Set<Int>,
) {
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
    // Post-conversion staging filename (e.g. clip.gif or img.jpg) -> original filename recorded
    // in downloaded_files (e.g. clip.mp4 or img.webp), so save failures forget the exact DB row.
    val recordedNames = java.util.concurrent.ConcurrentHashMap<String, String>()
    // A download that finished before (this run fetches its missing items): files are
    // saved with its time, so they sit with the rest in the gallery, not as today's.
    val originalSavedAt = entity?.finishedAt
    private val lastUsedPosition = usedPositions.maxOrNull() ?: 0
    private val lastPosition = AtomicInteger(maxOf(lastUsedPosition, savedCount.get()))
    private val emptyPositions = java.util.ArrayDeque((1..lastUsedPosition).filter { it !in usedPositions })

    // Each engine's own error, for the errored card's info sheet (lastErrorLine above is
    // the one-line summary). Keyed by engine name in the order the engines ran; an
    // engine that ran without an error is listed too (see errorDetailsJson below).
    val engineErrors = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
    // The wrappers' notes on extra commands they left out (see EngineEvent.Note).
    val extraNotes = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    val attemptedEngines = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    val currentEngine = java.util.concurrent.atomic.AtomicReference<String?>(null)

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
    private val lastScheduleCheckMs = AtomicLong(0L)
    private val scheduleClosedPauseRequested = AtomicBoolean(false)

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
    private val folderPerSite = GalleryDlPreferences.isFolderPerSite(applicationContext)
    private val folderPerPlaylist = GalleryDlPreferences.isFolderPerPlaylist(applicationContext)
    val collectionName = java.util.concurrent.atomic.AtomicReference<String?>(null)

    val imageSaveFormat = com.comfort.app.data.ImageSaveFormat.fromStored(entity?.outputFormat)
    // A manga / comic site's chapter (Settings › Processing › Comics) or a user who
    // picked "Save as CBZ" on the picture picker: its pages are held to the end and
    // saved as one .cbz (packComic), not as loose pictures.
    val comicMode = imageSaveFormat == com.comfort.app.data.ImageSaveFormat.CBZ ||
        (engine == DownloadEngine.GALLERY_DL && com.comfort.app.data.ComicSites.packs(applicationContext, url))

    // Last file first: galleries put the newest first, so a carousel's first picture ends
    // up first in the gallery too. Saved last, the first file still sets the thumbnail.
    val firstBatchSaved = java.util.concurrent.atomic.AtomicBoolean(false)
    // Media files this download has saved: their size and contents' hash. A second
    // engine's copy of the same picture (or video when multiple engines ran) is
    // dropped so neither is saved or counted twice.
    val savedMediaHashes = HashSet<Pair<Long, String>>()

    suspend fun updateTitle(title: String) {
        dao.updateTitle(downloadId, title)
        liveTitle.set(title)
    }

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

    fun nextPosition(): Int = synchronized(emptyPositions) { emptyPositions.pollFirst() } ?: lastPosition.incrementAndGet()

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

    fun saveSubPath(): String? = MediaStoreHelper.subPath(
        if (folderPerSite) com.comfort.app.data.VideoSiteRouter.siteName(url, "") else null,
        if (folderPerPlaylist) collectionName.get() else null,
    )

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
}
