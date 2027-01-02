package com.comfort.app.music

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.comfort.app.data.DownloadEntity
import com.comfort.app.util.AudioCover
import com.comfort.app.util.thumbnailCacheKey
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A Library song, as the player and its screens need it. */
@androidx.compose.runtime.Immutable
data class Song(
    val id: String,
    val uri: Uri,
    val title: String,
    val artist: String?,
    val album: String?,
    /** For Coil: the cover pulled out of the file, else the file's own (AudioCover). */
    val cover: Any?,
    /** The memory-cache key of its Library thumbnail (the cover), shown at once. */
    val placeholderKey: String,
    /** The cover as a file Uri, for the notification (it reads the song's own embedded cover otherwise). */
    val artworkUri: Uri?,
) {
    /** For the player: plays the file, shows its details, and carries what [Song.from] needs back. */
    fun toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(artworkUri)
                .setExtras(android.os.Bundle().apply {
                    putString(EXTRA_FILE, uri.toString())
                    (cover as? AudioCover)?.storedArt?.let { putString(EXTRA_STORED_ART, it) }
                    putString(EXTRA_PLACEHOLDER, placeholderKey)
                })
                .build()
        )
        .build()

    val subtitle: String? get() = listOfNotNull(artist?.takeIf { it.isNotBlank() }, album?.takeIf { it.isNotBlank() })
        .joinToString(" · ").ifBlank { null }

    companion object {
        /** The song's name without the artist in front ("Artist - Song" is how downloads are
         * titled): the artist is shown under it already. */
        fun trackTitle(title: String, artist: String?): String {
            val t = title.trim()
            val a = artist?.trim().orEmpty()
            if (a.isNotEmpty()) {
                for (sep in listOf(" - ", " – ", " — ")) {
                    val prefix = a + sep
                    if (t.startsWith(prefix, ignoreCase = true) && t.length > prefix.length) return t.substring(prefix.length).trim()
                }
            }
            return t.ifBlank { unknownTitle() }
        }

        private const val EXTRA_FILE = "comfort.file"
        private const val EXTRA_STORED_ART = "comfort.art"
        private const val EXTRA_PLACEHOLDER = "comfort.placeholder"

        /** A song back from a queued item (see [toMediaItem]). */
        fun from(item: MediaItem): Song {
            val md = item.mediaMetadata
            val file = md.extras?.getString(EXTRA_FILE)
            val storedArt = md.extras?.getString(EXTRA_STORED_ART)
            val placeholder = md.extras?.getString(EXTRA_PLACEHOLDER) ?: thumbnailCacheKey(item.mediaId)
            return Song(
                id = item.mediaId,
                uri = file?.let(Uri::parse) ?: Uri.EMPTY,
                title = md.title?.toString() ?: unknownTitle(),
                artist = md.artist?.toString(),
                album = md.albumTitle?.toString(),
                cover = file?.let { AudioCover(it, storedArt) } ?: md.artworkUri,
                placeholderKey = placeholder,
                artworkUri = md.artworkUri,
            )
        }

        fun from(download: DownloadEntity): Song? {
            val file = (download.mediaUri ?: download.thumbnailPath)?.takeIf { it.isNotBlank() } ?: return null
            // mediaUri is set only when a cover was pulled out (thumbnailPath is then that cover).
            val storedArt = download.thumbnailPath.takeIf { download.mediaUri != null }
            return Song(
                id = download.id,
                uri = Uri.parse(file),
                title = trackTitle(download.title, download.artist),
                artist = download.artist,
                album = download.album,
                cover = AudioCover(file, storedArt),
                placeholderKey = thumbnailCacheKey(download.id),
                // The pulled-out cover, else the song itself: MusicService's bitmap loader reads
                // the cover embedded in it (the notification showed none for such a song).
                artworkUri = Uri.parse(storedArt ?: file),
            )
        }
    }
}

/** What the screens show: the song on, and the player's state. */
data class MusicState(
    val song: Song? = null,
    val isPlaying: Boolean = false,
    val index: Int = 0,
    val count: Int = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val duration: Long = 0L,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    /** The queue in play order (shuffled when shuffle is on): each song with its queue index. */
    val queue: List<Pair<Int, Song>> = emptyList(),
    /** Whether the last change of song went forward (next, or a song ending) or back: which way
     * the screens slide the new song in. */
    val forward: Boolean = true,
    /** Goes up by one each time a song starts (also from one queued copy to another of the same
     * song): what the screens key their change of song on. */
    val playId: Int = 0,
    /** Goes up by one each time the position jumps (a seek, Previous restarting the song): the
     * screens read the position only while playing, so a jump while paused needs telling. */
    val seekId: Int = 0,
)

/**
 * The app's side of [MusicService]: a MediaController the screens use to play a queue of Library
 * songs and drive it (play/pause, next/previous, seek, shuffle, repeat), and [state] for them to
 * show. Commands sent before the controller has connected wait for it.
 */
object MusicPlayer {
    private val _state = MutableStateFlow(MusicState())
    val state: StateFlow<MusicState> = _state.asStateFlow()

    private val _playedThisRun = MutableStateFlow(false)
    /** Something has played since the app (its process) started. False after a restart that only
     * brought back the last song, paused: the mini player then shows on the Library page alone. */
    val playedThisRun: StateFlow<Boolean> = _playedThisRun.asStateFlow()

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val waiting = ArrayList<(MediaController) -> Unit>()
    // The queue's songs by id (the controller's items carry the id and metadata, not the cover).
    private val songs = object : LinkedHashMap<String, Song>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Song>?) = size > 2048
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // A queue change that leaves the same song on (a song dragged past it): not a change of
            // song. Counted as one, the player's cover and backdrop reloaded (a black flash).
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && mediaItem?.mediaId == _state.value.song?.id) return
            // Nor one while a move settles (see move): it comes back to the same song.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && movingSongId != null &&
                android.os.SystemClock.uptimeMillis() <= movingUntil) return
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                movingSongId = null
            }
            playId++
            // Which way: a command of ours says; a song ending goes forward; anything else (the
            // notification, a headset) from where the two sit in play order, wraps included.
            // A command's direction counts only just after it: Previous partway into a song restarts
            // it (no change of song), and its direction mustn't wait for a later, unrelated one.
            val pending = pendingForward.takeIf { android.os.SystemClock.uptimeMillis() - pendingAt < 1500 }
            transitionForward = pending ?: if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) true else null
            pendingForward = null
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Paused by another player taking the audio focus (a video with sound): resumed when
            // that's over (resumeAfterInterruption). Any other pause or play clears it.
            pausedByFocus = !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            seekId++
        }

        override fun onEvents(player: Player, events: Player.Events) = publish(player)
    }

    private var playId = 0

    private var seekId = 0
    private var pausedByFocus = false
    private var pendingForward: Boolean? = null
        set(value) {
            field = value
            pendingAt = android.os.SystemClock.uptimeMillis()
        }
    // For text the songs need without a context of their own ("Unknown" for a song with no title).
    internal var appContext: Context? = null
        private set
    private var pendingAt = 0L
    private var transitionForward: Boolean? = null

    private fun withController(context: Context, action: (MediaController) -> Unit) {
        controller?.let { action(it); return }
        waiting += action
        if (future != null) return
        val app = context.applicationContext
        val token = SessionToken(app, ComponentName(app, MusicService::class.java))
        val f = MediaController.Builder(app, token).buildAsync()
        future = f
        f.addListener({
            val c = runCatching { f.get() }.getOrNull()
            if (c == null) {
                future = null
                waiting.clear()
                // A song shown early (play, playQueue) with nothing to play it: no player left open
                // on "playing" with controls that do nothing. Without a controller, whatever is
                // shown is that one.
                _state.value = MusicState()
                return@addListener
            }
            controller = c
            c.addListener(listener)
            // Not an empty player over the song playQueue already shows (its play is in
            // [waiting], just below): "no song" closed the player that had opened with the tap.
            if (c.mediaItemCount > 0 || _state.value.song == null) publish(c)
            val pending = waiting.toList()
            waiting.clear()
            pending.forEach { it(c) }
        }, ContextCompat.getMainExecutor(app))
    }

    /** Connects, so the state shows music already playing (the app reopened while it played). */
    fun connect(context: Context) {
        appContext = context.applicationContext
        MusicSettings.init(context)
        if (controller == null && future == null) withController(context) {}
    }

    /** Plays [downloads]' songs as the queue, from [startId] (the first one if null), shuffled if asked. */
    fun play(context: Context, downloads: List<DownloadEntity>, startId: String? = null, shuffle: Boolean = false) {
        movingSongId = null
        val app = context.applicationContext
        appContext = app
        val audioDownloads = downloads.filter { it.isAudio }
        if (audioDownloads.isEmpty()) return

        val requestedSignature = queueSignature(audioDownloads)
        val connected = controller

        // Fast path 1 (Same-queue instant seek): controller is already connected, unshuffled tap
        // on a specific track, and the current timeline already matches the requested audio list.
        // Seek directly with zero DB/disk I/O and zero setMediaItems reload.
        if (connected != null && !shuffle && startId != null) {
            val currentIds = controllerMediaIds(connected)
            val existingIndex = findSameQueueSeekIndex(
                requestedSignature = requestedSignature,
                startId = startId,
                shuffle = false,
                activeSignature = activeQueueSignature,
                activeMediaIds = activeQueueMediaIds,
                controllerMediaIds = currentIds,
            )
            if (existingIndex >= 0) {
                playGeneration.next()
                playJob?.cancel()
                playJob = null
                if (activeQueueSignature == null) {
                    activeQueueSignature = requestedSignature
                    activeQueueMediaIds = currentIds
                }
                if (connected.shuffleModeEnabled) connected.shuffleModeEnabled = false
                if (existingIndex != connected.currentMediaItemIndex) {
                    pendingForward = existingIndex >= connected.currentMediaItemIndex
                }
                connected.seekToDefaultPosition(existingIndex)
                if (connected.playbackState == Player.STATE_IDLE) connected.prepare()
                connected.play()
                return
            }
        }

        // Fast path 2 (Immediate start + background queue splice): start the tapped track right
        // away and splice the rest of the queue around it off the main thread without interrupting
        // playback. Rapid consecutive taps advance playGeneration so stale loads never overwrite.
        val myGen = playGeneration.next()
        playJob?.cancel()
        playJob = null
        clearTrackedQueue()

        val targetDownloadIndex = resolveTargetDownloadIndex(audioDownloads, startId, shuffle)
        val targetDownload = audioDownloads[targetDownloadIndex]
        val canStartImmediately =
            targetDownload.downloadedItems <= 1 && (startId == null || '#' !in startId)
        val immediateSong = if (canStartImmediately) Song.from(targetDownload) else null

        val currentPlayingId = _state.value.song?.id
        val currentDownloadIdx = currentPlayingId?.substringBefore('#')?.let { curBase ->
            audioDownloads.indexOfFirst { it.id == curBase }
        } ?: -1
        val switchDirection: Boolean? = if (currentPlayingId != null && currentDownloadIdx >= 0) {
            targetDownloadIndex >= currentDownloadIdx
        } else null

        // Nothing loaded yet: show the tapped download immediately on this very frame (including
        // multi-song album/playlist downloads, whose first track keeps the download's id and
        // thumbnailCacheKey) so the player opens right at the tap instead of waiting while
        // songsFor scans every file's tags off disk.
        var shownEarly: Song? = null
        if (_state.value.song == null) {
            shownEarly = immediateSong ?: Song.from(targetDownload)
            shownEarly?.let { song ->
                // The current playId: a different one reads as a change of song, and the player's own
                // report of this same song ran the cover's and title's song-change slide again.
                _state.value = MusicState(
                    song = song,
                    isPlaying = true,
                    count = targetDownload.downloadedItems.coerceAtLeast(1),
                    shuffle = shuffle,
                    queue = listOf(0 to song),
                    playId = playId,
                )
            }
        }

        if (immediateSong != null) {
            startSingleThenSplice(
                app = app,
                audioDownloads = audioDownloads,
                requestedSignature = requestedSignature,
                startSong = immediateSong,
                shuffle = shuffle,
                myGen = myGen,
                shownEarly = shownEarly,
                switchDirection = switchDirection,
            )
        } else {
            startMultiThenSplice(
                app = app,
                audioDownloads = audioDownloads,
                targetDownloadIndex = targetDownloadIndex,
                requestedSignature = requestedSignature,
                startId = startId,
                shuffle = shuffle,
                myGen = myGen,
                shownEarly = shownEarly,
                switchDirection = switchDirection,
            )
        }
    }

    private val playScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playGeneration = PlayGenerationGuard()
    private var playJob: Job? = null
    private var activeQueueSignature: List<QueueDownloadKey>? = null
    private var activeQueueMediaIds: List<String>? = null

    private fun controllerMediaIds(c: MediaController): List<String> =
        List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }

    private fun clearTrackedQueue() {
        activeQueueSignature = null
        activeQueueMediaIds = null
    }

    private suspend fun safeSongsFor(app: Context, downloads: List<DownloadEntity>): List<Song> = try {
        songsFor(app, downloads)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        emptyList()
    }

    private suspend fun safeSongsForSplit(
        app: Context,
        before: List<DownloadEntity>,
        after: List<DownloadEntity>,
    ): Pair<List<Song>, List<Song>> = try {
        songsForSplit(app, before, after)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        emptyList<Song>() to emptyList()
    }

    private fun startSingleThenSplice(
        app: Context,
        audioDownloads: List<DownloadEntity>,
        requestedSignature: List<QueueDownloadKey>,
        startSong: Song,
        shuffle: Boolean,
        myGen: Long,
        shownEarly: Song?,
        switchDirection: Boolean?,
    ) {
        songs[startSong.id] = startSong
        val startItem = startSong.toMediaItem()
        var startedOnController = false
        var fullQueueApplied = false

        withController(app) { c ->
            if (!playGeneration.isCurrent(myGen) || fullQueueApplied) return@withController
            startedOnController = true
            if (switchDirection != null && startSong.id != _state.value.song?.id) {
                pendingForward = switchDirection
            }
            c.shuffleModeEnabled = shuffle
            c.setMediaItems(listOf(startItem), 0, 0L)
            c.prepare()
            c.play()
        }

        playJob = playScope.launch {
            // Unreadable: like no songs (and not an uncaught error, which would close the app).
            val fullQueue = safeSongsFor(app, audioDownloads)
            if (!playGeneration.isCurrent(myGen)) return@launch

            if (fullQueue.isEmpty()) {
                if (startedOnController) {
                    withController(app) { c ->
                        if (!playGeneration.isCurrent(myGen)) return@withController
                        clearTrackedQueue()
                        c.stop()
                        c.clearMediaItems()
                    }
                }
                // Its file gone since: nothing plays, so the song shown early goes again.
                if (shownEarly != null && _state.value.song === shownEarly) _state.value = MusicState()
                return@launch
            }

            fullQueue.forEach { songs[it.id] = it }
            val splice = partitionForSplice(fullQueue, startSong.id) { it.id }

            if (!startedOnController) {
                // Controller has not connected yet: apply the resolved full queue in a single shot.
                fullQueueApplied = true
                val targetIndex = splice?.anchorIndex
                    ?: findTargetMediaIndex(fullQueue.map { it.id }, startSong.id).coerceAtLeast(0)
                applyFullQueue(
                    app = app,
                    fullQueue = fullQueue,
                    startIndex = targetIndex,
                    shuffle = shuffle,
                    requestedSignature = requestedSignature,
                    myGen = myGen,
                    shownEarly = shownEarly,
                    switchDirection = switchDirection,
                )
                return@launch
            }

            withController(app) { c ->
                if (!playGeneration.isCurrent(myGen)) return@withController
                if (splice != null && c.mediaItemCount == 1 && c.getMediaItemAt(0).mediaId == startSong.id) {
                    val beforeItems = splice.before.map { it.toMediaItem() }
                    val afterItems = splice.after.map { it.toMediaItem() }
                    if (beforeItems.isNotEmpty()) c.addMediaItems(0, beforeItems)
                    if (afterItems.isNotEmpty()) c.addMediaItems(beforeItems.size + 1, afterItems)
                    if (splice.anchor.uri != startSong.uri) {
                        c.replaceMediaItem(beforeItems.size, splice.anchor.toMediaItem())
                    }
                    if (c.shuffleModeEnabled && (beforeItems.isNotEmpty() || afterItems.isNotEmpty())) {
                        // Trigger MusicService.onShuffleModeEnabledChanged -> BetterShuffleOrder
                        // so every newly spliced track is genuinely shuffled with the current track first.
                        c.shuffleModeEnabled = false
                        c.shuffleModeEnabled = true
                    }
                    activeQueueSignature = requestedSignature
                    activeQueueMediaIds = fullQueue.map { it.id }
                    publish(c)
                } else if (splice == null) {
                    val fallbackIndex = findTargetMediaIndex(fullQueue.map { it.id }, startSong.id).coerceAtLeast(0)
                    c.shuffleModeEnabled = shuffle
                    c.setMediaItems(fullQueue.map { it.toMediaItem() }, fallbackIndex, 0L)
                    c.prepare()
                    c.play()
                    activeQueueSignature = requestedSignature
                    activeQueueMediaIds = fullQueue.map { it.id }
                }
            }
        }
    }

    private fun startMultiThenSplice(
        app: Context,
        audioDownloads: List<DownloadEntity>,
        targetDownloadIndex: Int,
        requestedSignature: List<QueueDownloadKey>,
        startId: String?,
        shuffle: Boolean,
        myGen: Long,
        shownEarly: Song?,
        switchDirection: Boolean?,
    ) {
        val targetDownload = audioDownloads[targetDownloadIndex]
        playJob = playScope.launch {
            // Resolve only the tapped album/playlist first so playback starts without scanning the rest.
            val targetSongs = safeSongsFor(app, listOf(targetDownload))
            if (!playGeneration.isCurrent(myGen)) return@launch

            if (targetSongs.isEmpty()) {
                val fullQueue = safeSongsFor(app, audioDownloads)
                if (!playGeneration.isCurrent(myGen)) return@launch
                if (fullQueue.isEmpty()) {
                    if (shownEarly != null && _state.value.song === shownEarly) _state.value = MusicState()
                    return@launch
                }
                val startIndex = if (shuffle && startId == null) {
                    fullQueue.indices.random()
                } else if (startId != null) {
                    findTargetMediaIndex(fullQueue.map { it.id }, startId).coerceAtLeast(0)
                } else 0
                applyFullQueue(app, fullQueue, startIndex, shuffle, requestedSignature, myGen, shownEarly, switchDirection)
                return@launch
            }

            targetSongs.forEach { songs[it.id] = it }
            val localStartIndex = when {
                startId != null -> findTargetMediaIndex(targetSongs.map { it.id }, startId).coerceAtLeast(0)
                shuffle -> targetSongs.indices.random()
                else -> 0
            }
            val beforeDownloads = audioDownloads.subList(0, targetDownloadIndex)
            val afterDownloads = audioDownloads.subList(targetDownloadIndex + 1, audioDownloads.size)
            if (beforeDownloads.isEmpty() && afterDownloads.isEmpty()) {
                applyFullQueue(app, targetSongs, localStartIndex, shuffle, requestedSignature, myGen, shownEarly, switchDirection)
                return@launch
            }

            val targetItems = targetSongs.map { it.toMediaItem() }
            var startedOnController = false
            var fullQueueApplied = false

            if (_state.value.song == null || shownEarly != null) {
                _state.value = MusicState(
                    song = targetSongs[localStartIndex],
                    isPlaying = true,
                    index = localStartIndex,
                    count = targetSongs.size,
                    shuffle = shuffle,
                    queue = targetSongs.mapIndexed { i, song -> i to song },
                    playId = playId,
                )
            }

            withController(app) { c ->
                if (!playGeneration.isCurrent(myGen) || fullQueueApplied) return@withController
                startedOnController = true
                if (switchDirection != null && targetSongs[localStartIndex].id != _state.value.song?.id) {
                    pendingForward = switchDirection
                }
                c.shuffleModeEnabled = shuffle
                c.setMediaItems(targetItems, localStartIndex, 0L)
                c.prepare()
                c.play()
            }

            val (beforeSongs, afterSongs) = safeSongsForSplit(app, beforeDownloads, afterDownloads)
            if (!playGeneration.isCurrent(myGen)) return@launch

            beforeSongs.forEach { songs[it.id] = it }
            afterSongs.forEach { songs[it.id] = it }
            val fullQueue = ArrayList<Song>(beforeSongs.size + targetSongs.size + afterSongs.size).apply {
                addAll(beforeSongs)
                addAll(targetSongs)
                addAll(afterSongs)
            }

            if (!startedOnController) {
                fullQueueApplied = true
                applyFullQueue(
                    app = app,
                    fullQueue = fullQueue,
                    startIndex = beforeSongs.size + localStartIndex,
                    shuffle = shuffle,
                    requestedSignature = requestedSignature,
                    myGen = myGen,
                    shownEarly = shownEarly,
                    switchDirection = switchDirection,
                )
                return@launch
            }

            withController(app) { c ->
                if (!playGeneration.isCurrent(myGen)) return@withController
                val matchesTarget = c.mediaItemCount == targetSongs.size &&
                    (0 until c.mediaItemCount).all { c.getMediaItemAt(it).mediaId == targetSongs[it].id }
                if (matchesTarget) {
                    val beforeItems = beforeSongs.map { it.toMediaItem() }
                    val afterItems = afterSongs.map { it.toMediaItem() }
                    if (beforeItems.isNotEmpty()) c.addMediaItems(0, beforeItems)
                    if (afterItems.isNotEmpty()) c.addMediaItems(beforeItems.size + targetSongs.size, afterItems)
                    if (c.shuffleModeEnabled && (beforeItems.isNotEmpty() || afterItems.isNotEmpty())) {
                        c.shuffleModeEnabled = false
                        c.shuffleModeEnabled = true
                    }
                    activeQueueSignature = requestedSignature
                    activeQueueMediaIds = fullQueue.map { it.id }
                    publish(c)
                }
            }
        }
    }

    private fun applyFullQueue(
        app: Context,
        fullQueue: List<Song>,
        startIndex: Int,
        shuffle: Boolean,
        requestedSignature: List<QueueDownloadKey>,
        myGen: Long,
        shownEarly: Song?,
        switchDirection: Boolean?,
    ) {
        fullQueue.forEach { songs[it.id] = it }
        val start = startIndex.coerceIn(0, fullQueue.lastIndex)
        val items = fullQueue.map { it.toMediaItem() }
        // Nothing loaded yet: the tapped song shown at once, so the player opens with the tap
        // rather than after the connection to the music service and the load (~0.45 s on the first
        // song). The player's own report, moments later, takes over (the same song).
        if (_state.value.song == null || shownEarly != null) {
            _state.value = MusicState(
                song = fullQueue[start],
                isPlaying = true,
                index = start,
                count = fullQueue.size,
                shuffle = shuffle,
                queue = fullQueue.mapIndexed { i, song -> i to song },
                playId = playId,
            )
        }
        withController(app) { c ->
            if (!playGeneration.isCurrent(myGen)) return@withController
            if (switchDirection != null && fullQueue[start].id != _state.value.song?.id) {
                pendingForward = switchDirection
            }
            c.shuffleModeEnabled = shuffle
            c.setMediaItems(items, start, 0L)
            c.prepare()
            c.play()
            activeQueueSignature = requestedSignature
            activeQueueMediaIds = fullQueue.map { it.id }
        }
    }

    /** Plays on if the music was paused only because something else took the audio focus (the
     * media viewer playing a video with sound). Android counts that as for good, so it would
     * otherwise stay paused; a pause of the user's own isn't undone. */
    fun resumeAfterInterruption() {
        if (!pausedByFocus) return
        // Music settings: Resume after a video or call.
        if (!MusicSettings.resumeAfterInterruption.current) { pausedByFocus = false; return }
        pausedByFocus = false
        controller?.play()
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(c.currentMediaItemIndex)
            c.play()
        }
    }

    fun next() {
        movingSongId = null
        pendingForward = true
        controller?.seekToNextMediaItem()
    }

    /** To the previous song, or back to the start of this one once it's a few seconds in. */
    fun previous() {
        movingSongId = null
        pendingForward = false
        controller?.seekToPrevious()
    }

    /** Straight to the previous song (a swipe), never back to the start of this one. */
    fun previousSong() {
        movingSongId = null
        pendingForward = false
        controller?.seekToPreviousMediaItem()
    }

    fun seekTo(positionMs: Long) { controller?.seekTo(positionMs) }

    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }

    /** Off → all → one → off. */
    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Stops and clears the queue (the mini player goes away). */
    fun stop() {
        movingSongId = null
        playGeneration.invalidate()
        playJob?.cancel()
        playJob = null
        clearTrackedQueue()
        controller?.run { stop(); clearMediaItems() }
    }

    /** Where the song is (ms); read on a timer by the screens that show it. */
    fun position(): Long = controller?.currentPosition ?: 0L

    /** Moves the queue's song at [from] to [to] (queue indices; a drag in the queue). */
    fun move(from: Int, to: Int) {
        if (from == to) return
        clearTrackedQueue()
        // The song on stays on through a move; the queue settles over a moment, during which the
        // player can report the song that took its old place as playing (caught on video: the
        // title and backdrop flicked to it for two frames, a dark flash). Held over that moment.
        movingSongId = _state.value.song?.id
        movingUntil = android.os.SystemClock.uptimeMillis() + 800
        controller?.moveMediaItem(from, to)
    }

    private var movingSongId: String? = null
    private var movingUntil = 0L

    /** Just after a move, a report that another song is playing: the queue still settling. */
    private fun settlingMove(player: Player): Boolean {
        val id = movingSongId ?: return false
        if (android.os.SystemClock.uptimeMillis() > movingUntil) { movingSongId = null; return false }
        return player.currentMediaItem?.mediaId != id
    }

    /** Songs queued under links that were moved ([moves]: old link → new, MediaAccess.rehome after
     * a restore): their queue entries swapped for the new links (the old ones won't open). */
    fun relink(moves: Map<String, String>) {
        if (moves.isEmpty()) return
        evictPlaylistSongCache(moves.keys)
        clearTrackedQueue()
        playScope.launch {
            val c = controller ?: return@launch
            for (i in 0 until c.mediaItemCount) {
                val item = c.getMediaItemAt(i)
                val song = songs[item.mediaId] ?: continue
                val oldStr = song.uri.toString()
                val newStr = moves[oldStr] ?: continue
                val newUri = Uri.parse(newStr)
                val updatedCover = when (val cov = song.cover) {
                    is AudioCover -> AudioCover(newStr, cov.storedArt?.let { moves[it] ?: it })
                    else -> if (cov?.toString() == oldStr) newUri else cov
                }
                val updatedArtworkUri = song.artworkUri?.let { art ->
                    val artStr = art.toString()
                    moves[artStr]?.let(Uri::parse) ?: if (artStr == oldStr) newUri else art
                }
                val moved = song.copy(uri = newUri, cover = updatedCover, artworkUri = updatedArtworkUri)
                songs[moved.id] = moved
                c.replaceMediaItem(i, moved.toMediaItem())
            }
        }
    }

    /** Takes the queue's song at [index] out (a swipe in the queue). */
    fun removeAt(index: Int) {
        clearTrackedQueue()
        controller?.let { if (index in 0 until it.mediaItemCount) it.removeMediaItem(index) }
    }

    /** Clears the queue but for the song on. */
    fun clearQueue() {
        playGeneration.invalidate()
        playJob?.cancel()
        playJob = null
        clearTrackedQueue()
        val c = controller ?: return
        val current = c.currentMediaItemIndex
        if (current + 1 < c.mediaItemCount) c.removeMediaItems(current + 1, c.mediaItemCount)
        if (current > 0) c.removeMediaItems(0, current)
    }

    /** Plays the queue's song at [index] (a tap in the queue). */
    fun playAt(index: Int) {
        movingSongId = null
        val c = controller ?: return
        val order = _state.value.queue.map { it.first }
        pendingForward = order.indexOf(index) >= order.indexOf(c.currentMediaItemIndex)
        c.seekToDefaultPosition(index)
        c.play()
    }

    // Not one this process queued (the app reopened while it played, or a restored queue): from
    // the item, which carries all of it (Song.toMediaItem).
    private fun songOf(item: MediaItem): Song = songs[item.mediaId] ?: Song.from(item).also { songs[it.id] = it }

    private fun publish(player: Player) {
        // Mid-move, the wrong song reported as playing: not shown (the right one follows).
        if (settlingMove(player)) return
        val song = player.currentMediaItem?.let(::songOf)
        // Play order: the timeline walked with shuffle as it is, so a shuffled queue lists what plays next.
        val timeline = player.currentTimeline
        val order = ArrayList<Int>()
        if (!timeline.isEmpty) {
            var i = timeline.getFirstWindowIndex(player.shuffleModeEnabled)
            while (i != androidx.media3.common.C.INDEX_UNSET && order.size < timeline.windowCount) {
                order += i
                i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
            }
        }
        // Forward unless the new song comes before the old one in play order (a wrap from the last
        // song to the first, with repeat all, is forward too).
        val previous = _state.value
        val forward = when {
            playId == previous.playId -> previous.forward
            transitionForward != null -> transitionForward!!
            else -> {
                // From play order: the shorter way round, so a wrap either way reads right.
                val from = order.indexOf(previous.index)
                val to = order.indexOf(player.currentMediaItemIndex)
                if (from < 0 || to < 0) true else {
                    val ahead = (to - from + order.size) % order.size
                    ahead <= order.size - ahead
                }
            }
        }
        if (player.isPlaying) _playedThisRun.value = true
        _state.value = MusicState(
            song = song,
            // Set to play and still loading counts as playing: the first song's start (a moment
            // of buffering) otherwise read as a pause, and the cover shrank to its paused size and
            // back, and the button showed Play, as the player opened.
            isPlaying = player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING),
            index = player.currentMediaItemIndex,
            count = player.mediaItemCount,
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            duration = player.duration.takeIf { it > 0 } ?: 0L,
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem(),
            queue = order.map { it to songOf(player.getMediaItemAt(it)) },
            forward = forward,
            playId = playId,
            seekId = seekId,
        )
    }
}

/** "Unknown", in the app's language once the player has a context. */
private fun unknownTitle(): String = MusicPlayer.appContext?.getString(com.comfort.app.R.string.unknown_title) ?: "Unknown"

/** Lightweight identity of one audio download in a requested queue order. */
internal data class QueueDownloadKey(
    val id: String,
    val downloadedItems: Int,
    val mediaUri: String?,
    val thumbnailPath: String?,
    val title: String,
    val artist: String?,
    val album: String?,
)

/** Extracts the audio-only queue signature from [downloads] in playback order. */
internal fun queueSignature(downloads: List<DownloadEntity>): List<QueueDownloadKey> =
    downloads.asSequence()
        .filter { it.isAudio }
        .map {
            QueueDownloadKey(
                id = it.id,
                downloadedItems = it.downloadedItems,
                mediaUri = it.mediaUri,
                thumbnailPath = it.thumbnailPath,
                title = it.title,
                artist = it.artist,
                album = it.album,
            )
        }
        .toList()

/** Finds [startId] in [mediaIds] (exact match, or first expanded track `"<startId>#*"` when
 * [startId] has no `#` suffix). Returns -1 if not found. */
internal fun findTargetMediaIndex(mediaIds: List<String>, startId: String): Int {
    val exact = mediaIds.indexOf(startId)
    if (exact >= 0) return exact
    if ('#' !in startId) {
        val prefix = "$startId#"
        val expanded = mediaIds.indexOfFirst { it.startsWith(prefix) }
        if (expanded >= 0) return expanded
    }
    return -1
}

/**
 * Returns the controller index to seek to directly if [controllerMediaIds] already matches
 * [requestedSignature] (either via the tracked [activeSignature]/[activeMediaIds] or, right
 * after a cold-start queue restore, by matching contiguous download runs), else -1.
 */
internal fun findSameQueueSeekIndex(
    requestedSignature: List<QueueDownloadKey>,
    startId: String?,
    shuffle: Boolean,
    activeSignature: List<QueueDownloadKey>?,
    activeMediaIds: List<String>?,
    controllerMediaIds: List<String>,
): Int {
    if (shuffle || startId == null || requestedSignature.isEmpty() || controllerMediaIds.isEmpty()) return -1
    if (activeSignature != null && activeMediaIds != null) {
        if (activeSignature != requestedSignature || controllerMediaIds != activeMediaIds) return -1
        return findTargetMediaIndex(controllerMediaIds, startId)
    }
    if (!restoredQueueMatchesSignature(requestedSignature, controllerMediaIds)) return -1
    return findTargetMediaIndex(controllerMediaIds, startId)
}

/** Checks whether a restored controller's [controllerMediaIds] matches [requestedSignature]'s
 * download order and single/multi-track cardinality without DB access. */
internal fun restoredQueueMatchesSignature(
    requestedSignature: List<QueueDownloadKey>,
    controllerMediaIds: List<String>,
): Boolean {
    if (requestedSignature.isEmpty() || controllerMediaIds.isEmpty()) return false
    var cursor = 0
    for (key in requestedSignature) {
        if (cursor >= controllerMediaIds.size) return false
        val startCursor = cursor
        while (cursor < controllerMediaIds.size && controllerMediaIds[cursor].substringBefore('#') == key.id) {
            cursor++
        }
        val runLen = cursor - startCursor
        if (runLen == 0) return false
        if (key.downloadedItems <= 1) {
            if (runLen != 1 || controllerMediaIds[startCursor] != key.id) return false
        } else {
            if (runLen <= 1) return false
        }
    }
    return cursor == controllerMediaIds.size
}

/** Picks the index in [audioDownloads] of the download to start first for [startId]/[shuffle]. */
internal fun resolveTargetDownloadIndex(
    audioDownloads: List<DownloadEntity>,
    startId: String?,
    shuffle: Boolean,
    randomIndex: (Int) -> Int = { size -> (0 until size).random() },
): Int {
    if (audioDownloads.isEmpty()) return -1
    if (startId != null) {
        val exact = audioDownloads.indexOfFirst { it.id == startId }
        if (exact >= 0) return exact
        val baseId = startId.substringBefore('#')
        val byBase = audioDownloads.indexOfFirst { it.id == baseId }
        if (byBase >= 0) return byBase
    }
    return if (shuffle && startId == null) randomIndex(audioDownloads.size) else 0
}

/** Before/anchor/after split for splicing a resolved queue around an already-playing anchor. */
internal data class SplicePlan<T>(
    val before: List<T>,
    val anchorIndex: Int,
    val anchor: T,
    val after: List<T>,
)

/**
 * Partitions [fullQueue] around the playing item whose id equals [anchorId] so callers can insert
 * [SplicePlan.before] at index 0 and [SplicePlan.after] at `before.size + 1` without interrupting
 * playback. Returns null if [anchorId] is not in [fullQueue].
 */
internal fun <T> partitionForSplice(
    fullQueue: List<T>,
    anchorId: String,
    idOf: (T) -> String,
): SplicePlan<T>? {
    val anchorIndex = fullQueue.indexOfFirst { idOf(it) == anchorId }
    if (anchorIndex < 0) return null
    return SplicePlan(
        before = fullQueue.subList(0, anchorIndex),
        anchorIndex = anchorIndex,
        anchor = fullQueue[anchorIndex],
        after = fullQueue.subList(anchorIndex + 1, fullQueue.size),
    )
}

/** Monotonic generation counter ensuring stale background queue loads never overwrite newer taps. */
internal class PlayGenerationGuard {
    private val current = AtomicLong(0L)

    /** Advances the generation and returns the new token, invalidating all prior tokens. */
    fun next(): Long = current.incrementAndGet()

    /** Invalidates all active tokens (e.g. on stop or clearQueue). */
    fun invalidate(): Long = current.incrementAndGet()

    /** True only while [token] remains the latest generation. */
    fun isCurrent(token: Long): Boolean = current.get() == token
}
