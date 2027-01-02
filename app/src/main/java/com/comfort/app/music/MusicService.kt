package com.comfort.app.music

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.comfort.app.MainActivity
import com.comfort.app.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Plays the Library's songs in the background: an ExoPlayer behind a MediaSession, so playback
 * goes on with the app closed or the phone locked, with Media3's own media notification and the
 * lock-screen, Bluetooth and headset controls that come with a session. The app's screens drive it
 * through [MusicPlayer] (a MediaController); the notification opens Now Playing.
 *
 * From Auxio's playback service: a shuffle that keeps the song on first ([BetterShuffleOrder]),
 * the queue and position saved and brought back when the service starts again (after the app was
 * closed or the phone restarted), a wake lock while playing, and the audio session opened to the
 * system's equalizer apps.
 */
class MusicService : MediaSessionService() {
    private var session: MediaSession? = null
    private var bitmapLoader: CoverBitmapLoader? = null
    // The player on (the session plays it through [PreviousSetting]), for what only an ExoPlayer has
    // (skip silence, its volume, the shuffle order). The crossfade plays the next song on the other
    // one ([spare]), and from then on that's the player on: the two take turns.
    private var exo: ExoPlayer? = null
    private var spare: ExoPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        MusicSettings.init(this)
        com.comfort.app.data.PrivateVault.init(this)
        val player = buildPlayer()
        // Music: takes audio focus (pauses for a call, ducks under navigation), and pauses when
        // headphones come out (Music settings: Pause when headphones disconnect).
        player.setAudioAttributes(musicAttributes, true)
        player.setHandleAudioBecomingNoisy(MusicSettings.pauseOnDisconnect.current)
        exo = player
        val openNowPlaying = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_NOW_PLAYING)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val loader = CoverBitmapLoader(this).also { bitmapLoader = it }
        session = MediaSession.Builder(this, PreviousSetting(this, player))
            .setSessionActivity(openNowPlaying)
            .setCallback(sessionCallback)
            .setBitmapLoader(loader)
            .build()
        // The app's own logo in the status bar and the notification's corner (Media3's is a play icon).
        setMediaNotificationProvider(
            androidx.media3.session.DefaultMediaNotificationProvider.Builder(this).build().apply {
                setSmallIcon(com.comfort.app.R.drawable.ic_notif_logo)
            }
        )
        openAudioEffectSession(player.audioSessionId)
        MusicSettings.setAudioSessionId(player.audioSessionId)
        applySettings()
        restore(player)
        // Where in the song, every few seconds while playing: what a killed process comes back to.
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(10_000)
                if (session?.player?.isPlaying == true) save()
            }
        }
    }

    // A media key (the widget, headphones, a car) with nothing loaded: the saved queue, to resume.
    private val sessionCallback = object : MediaSession.Callback {
        /** The service is exported (MediaSessionService has to be: the system's media controls,
         * Bluetooth, cars and watches connect to it), and Media3's default lets any app that
         * connects replace the queue with whatever media items it likes — any installed app could
         * make the player load and play a URL of its choosing. Other apps get the transport
         * controls (play/pause, skip, seek, shuffle, repeat, volume) and no more; this app's own
         * controllers (MusicPlayer, the media notification, the widget) keep everything. */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val result = super.onConnect(session, controller)
            if (controller.packageName == packageName || !result.isAccepted) return result
            val transportOnly = result.availablePlayerCommands.buildUpon()
                .removeAll(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .build()
            return MediaSession.ConnectionResult.accept(result.availableSessionCommands, transportOnly)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): com.google.common.util.concurrent.ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = com.google.common.util.concurrent.SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                val saved = if (MusicSettings.keepQueue.current) loadSaved() else null
                if (saved == null) {
                    result.setException(IllegalStateException("Nothing saved to resume"))
                } else {
                    result.set(MediaSession.MediaItemsWithStartPosition(saved.items, saved.index, saved.position))
                    session?.player?.let { p ->
                        p.repeatMode = saved.repeat
                        p.shuffleModeEnabled = saved.shuffle
                    }
                }
            }
            return result
        }
    }

    /** A player built for music: volume levelling in the player itself (LevellingSink, not an effect
     * on the audio session), the CPU kept up while playing with the screen off (Auxio's setting),
     * and its own [PlayerListener]. Audio focus and noisy handling are given by whoever turns it on. */
    private fun buildPlayer(): ExoPlayer = ExoPlayer.Builder(this, LevellingRenderersFactory(this))
        .setAudioAttributes(musicAttributes, false)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()
        .also { it.addListener(PlayerListener(it)) }

    private val musicAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

    /** [p]'s events, heard only while it's the player on: the other one is readying or fading out
     * the song before. */
    private inner class PlayerListener(private val p: ExoPlayer) : Player.Listener {
        private val on: Boolean get() = p === exo

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (!on) return
            dropNext()
            if (shuffleModeEnabled) reshuffle()
            save()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (!on) return
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                queueIdsDirty = true
                // The queue changed: a next song readied from the queue before is redone.
                dropNext()
                // A new queue played shuffled: the song picked plays first, the rest after it.
                if (p.shuffleModeEnabled && p.currentTimeline.getFirstWindowIndex(true) != p.currentMediaItemIndex &&
                    p.currentPosition < 1000 && !restoring
                ) reshuffle()
            }
            save()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!on) return
            // Into the next song by itself: it fades in. Anything else (a skip, a pick in the
            // queue) ends a crossfade, the song before stopped.
            if (fadingOut != null) xlog("crossfade ended: song changed (reason $reason)")
            endCrossfade()
            fadingIn = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
            save()
            updateWidget()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!on) return
            // Paused mid-crossfade: the song before stops with it (it isn't picked up again).
            if (!playWhenReady) {
                if (fadingOut != null) xlog("crossfade ended: paused (reason $reason)")
                endCrossfade()
            }
            // The sleep timer's "End of song" has stopped the music: it's done.
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && MusicSettings.sleepAtEndOfSong.value) {
                MusicSettings.clearSleepTimer()
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (!on) return
            // A call or another app's short sound: the player is held quiet with playWhenReady still
            // on, so the song before (which has no audio focus of its own) stops here too.
            if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                if (fadingOut != null) xlog("crossfade ended: playback suppressed (reason $playbackSuppressionReason)")
                endCrossfade()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!on) return
            save()
            updateWidget()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (!on) return
            // A seek: a next song readied for where it was is redone when it's due.
            if (reason == Player.DISCONTINUITY_REASON_SEEK) dropNext()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (!on) return
            dropNext()
            save()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (!on) return
            openAudioEffectSession(audioSessionId)
            MusicSettings.setAudioSessionId(audioSessionId)
        }
    }

    private fun reshuffle() {
        val p = exo ?: return
        if (p.mediaItemCount > 0) p.setShuffleOrder(BetterShuffleOrder(p.mediaItemCount, p.currentMediaItemIndex))
    }

    // --- The queue saved and brought back -------------------------------------------------------

    private var restoring = false
    private var queueIdsDirty = true
    private var cachedSavedIds: List<String> = emptyList()
    private var saveJob: kotlinx.coroutines.Job? = null

    /** The queue (song ids), the song on, where in it, and shuffle/repeat, for [restore].
     * When [synchronous] is true (used in [onDestroy] right before cancelling [scope]), writes
     * directly via `SharedPreferences.Editor.apply()` instead of launching an async coroutine that
     * `scope.cancel()` would abort before it runs. */
    private fun save(synchronous: Boolean = false) {
        val p = session?.player ?: return
        if (restoring) return
        val count = p.mediaItemCount
        if (count == 0) {
            cachedSavedIds = emptyList()
            queueIdsDirty = true
            saveJob?.cancel()
            val writeClear = {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_STATE).apply()
            }
            if (synchronous) writeClear() else saveJob = scope.launch(Dispatchers.IO) { writeClear() }
            return
        }
        if (queueIdsDirty || cachedSavedIds.size != count) {
            cachedSavedIds = List(count) { i ->
                val item = p.getMediaItemAt(i)
                val uri = item.localConfiguration?.uri
                if (uri != null && com.comfort.app.data.PrivateVault.isPrivateUri(this, uri)) null else item.mediaId
            }.filterNotNull()
            queueIdsDirty = false
        }
        if (cachedSavedIds.isEmpty()) {
            saveJob?.cancel()
            val writeClear = {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_STATE).apply()
            }
            if (synchronous) writeClear() else saveJob = scope.launch(Dispatchers.IO) { writeClear() }
            return
        }
        val idsSnapshot = cachedSavedIds
        val currentId = p.currentMediaItem?.mediaId
        val index = idsSnapshot.indexOf(currentId).coerceAtLeast(0)
        val position = p.currentPosition.coerceAtLeast(0)
        val shuffle = p.shuffleModeEnabled
        val repeat = p.repeatMode
        saveJob?.cancel()
        val writeState = {
            val ids = JSONArray()
            for (id in idsSnapshot) ids.put(id)
            val state = JSONObject()
                .put("ids", ids)
                .put("index", index)
                .put("position", position)
                .put("shuffle", shuffle)
                .put("repeat", repeat)
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STATE, state.toString()).apply()
        }
        if (synchronous) writeState() else saveJob = scope.launch(Dispatchers.IO) { writeState() }
    }

    private class Saved(val items: List<MediaItem>, val index: Int, val position: Long, val shuffle: Boolean, val repeat: Int)

    /** The saved queue, songs since deleted left out (null: nothing saved, or none left). */
    private suspend fun loadSaved(): Saved? = runCatching {
        val (state, ids, downloads) = withContext(Dispatchers.IO) {
            val json = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATE, null) ?: return@withContext null
            val parsed = JSONObject(json)
            val parsedIds = parsed.getJSONArray("ids").let { a -> List(a.length()) { a.getString(it) } }
            val dao = AppDatabase.getDatabase(applicationContext).downloadDao()
            // An album's or playlist's songs are "<download id>#<n>" (songsFor): looked up as the
            // download, then its songs read as when it was played. Looked up by the id as it was, an
            // album came back as one song under the album's name, its other songs dropped.
            val baseIds = parsedIds.map { it.substringBefore('#') }.distinct()
            val byBaseId = HashMap<String, com.comfort.app.data.DownloadEntity>(baseIds.size)
            for (chunk in baseIds.chunked(500)) {
                for (entity in dao.getByIds(chunk)) byBaseId[entity.id] = entity
            }
            val found = baseIds.mapNotNull { byBaseId[it] }.filter { it.isAudio && !it.isPrivate }
            Triple(parsed, parsedIds, found)
        } ?: return null
        val byId = songsFor(applicationContext, downloads).associateBy { it.id }
        val kept = ids.mapIndexedNotNull { i, id -> byId[id]?.let { i to it } }
        if (kept.isEmpty()) return null
        val oldIndex = state.optInt("index")
        val newIndex = kept.indexOfFirst { it.first >= oldIndex }.coerceAtLeast(0)
        val position = if (kept.getOrNull(newIndex)?.first == oldIndex) state.optLong("position") else 0L
        Saved(kept.map { it.second.toMediaItem() }, newIndex, position, state.optBoolean("shuffle"), state.optInt("repeat", Player.REPEAT_MODE_OFF))
    }.getOrNull()

    /** The saved queue, paused where it was (the app opened again: the mini player shows it). */
    private fun restore(player: ExoPlayer) {
        restoring = true
        scope.launch {
            // Music settings: Keep the queue. Off, the app opens with nothing queued.
            val saved = if (MusicSettings.keepQueue.current) loadSaved() else null
            if (saved != null && player.mediaItemCount == 0) {
                player.setMediaItems(saved.items, saved.index, saved.position)
                player.repeatMode = saved.repeat
                player.shuffleModeEnabled = saved.shuffle
                if (saved.shuffle) player.setShuffleOrder(BetterShuffleOrder(player.mediaItemCount, saved.index))
                player.prepare()
                queueIdsDirty = true
            }
            restoring = false
            updateWidget()
        }
    }

    // --- The home-screen widget -------------------------------------------------------------------

    private var widgetJob: kotlinx.coroutines.Job? = null
    private var cachedWidgetCoverId: String? = null
    private var cachedWidgetCover: android.graphics.Bitmap? = null

    /** Redraws [MusicWidget] with the song on (its cover loaded off the main thread). */
    private fun updateWidget() {
        val p = session?.player ?: return
        val item = p.currentMediaItem
        val playing = p.isPlaying
        val isPrivateItem = item?.localConfiguration?.uri?.let {
            com.comfort.app.data.PrivateVault.isPrivateUri(this, it)
        } == true
        if (item == null || isPrivateItem) {
            widgetJob?.cancel()
            cachedWidgetCoverId = null
            cachedWidgetCover = null
            MusicWidget.update(this, null, null, false, null)
            return
        }
        val song = Song.from(item)
        if (!MusicWidget.hasWidgets(this)) {
            widgetJob?.cancel()
            MusicWidget.updateStateOnly(this, song.title, song.artist, playing)
            return
        }
        if (cachedWidgetCoverId == song.id) {
            widgetJob?.cancel()
            MusicWidget.update(this, song.title, song.artist, playing, cachedWidgetCover)
            return
        }
        widgetJob?.cancel()
        widgetJob = scope.launch {
            val cover = withContext(Dispatchers.IO) { coverBitmap(song) }
            cachedWidgetCoverId = song.id
            cachedWidgetCover = cover
            MusicWidget.update(this@MusicService, song.title, song.artist, playing, cover)
        }
    }

    /** The song's cover, small (a widget's bitmap travels between processes): the pulled-out
     * cover file, else the system thumbnail of the song, else the one embedded in it. */
    private fun coverBitmap(song: Song): android.graphics.Bitmap? {
        val art = song.cover as? com.comfort.app.util.AudioCover
        // The cover pulled out when it was saved — kept in the cache folder, which Android clears
        // when space runs low (most songs' covers were gone on the phone, and the widget showed
        // none: this read threw and nothing else was tried). Then, like the Library's
        // AudioCoverFetcher, the system's thumbnail of the song, then its embedded cover.
        art?.storedArt?.let { a ->
            decodeSmallUri(android.net.Uri.parse(a))?.let { return it }
        }
        val audio = art?.audioUri?.let(android.net.Uri::parse) ?: song.uri
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && audio.authority == android.provider.MediaStore.AUTHORITY) {
            runCatching { contentResolver.loadThumbnail(audio, android.util.Size(256, 256), null) }.getOrNull()?.let { return it }
        }
        val embedded = runCatching {
            android.media.MediaMetadataRetriever().run {
                try {
                    // Match AudioCoverFetcher: use the exact row's path on Android 9 so playlist
                    // tracks cannot inherit stale embedded artwork from another MediaStore row.
                    val sourcePath = if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.P &&
                        audio.scheme == "content" && audio.authority == android.provider.MediaStore.AUTHORITY
                    ) {
                        runCatching {
                            contentResolver.query(audio, arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)
                                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null }
                        }.getOrNull()
                    } else null
                    if (sourcePath != null) setDataSource(sourcePath) else setDataSource(this@MusicService, audio)
                    embeddedPicture
                } finally {
                    release()
                }
            }
        }.getOrNull() ?: return null
        return decodeSmall(embedded)
    }

    /** Streams [uri] decoded at about 192 px without buffering the entire image file into RAM. */
    private fun decodeSmallUri(uri: android.net.Uri): android.graphics.Bitmap? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 192 && bounds.outHeight / (sample * 2) >= 192) sample *= 2
        contentResolver.openInputStream(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }.getOrNull()

    /** [bytes] decoded at about 192 px (a widget's bitmap travels between processes). */
    private fun decodeSmall(bytes: ByteArray): android.graphics.Bitmap? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 192 && bounds.outHeight / (sample * 2) >= 192) sample *= 2
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    // --- The music settings (MusicSettings) --------------------------------------------------------

    /** Whether the song on came in by itself after the last one, so fades in. */
    private var fadingIn = false

    // --- Crossfade ---------------------------------------------------------------------------------
    // Two players taking turns: a few seconds before the song ends, the other one ([spare]) is
    // readied on the next song with the same queue, paused at its start. At the crossfade point it
    // starts, fading in, and becomes the player on (the session's, the controls', the queue's),
    // while the song before plays on to its end on the player it was on, fading out, and stops.
    // A song never moves from one player to the other partway: an earlier design did that (the
    // end of the song handed to a second player at the crossfade point), and the two, each a
    // separate audio track, never lined up to the sample, so the hand-over clicked on a held note.
    private var nextFor: String? = null
    // The song whose next one wasn't ready in time: no crossfade for it this time through.
    private var crossSkippedFor: String? = null
    private var fadingOut: ExoPlayer? = null
    private var crossfade: kotlinx.coroutines.Job? = null

    /** What the crossfade did (adb logcat -s Crossfade), in debug builds. */
    private fun xlog(msg: String) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) android.util.Log.d("Crossfade", msg)
    }

    /** How loud a song fading in is [v] of the way through its fade (0 to 1): the crossfade's sine. */
    private fun equalPower(v: Float): Float = kotlin.math.sin(v.coerceIn(0f, 1f) * (Math.PI.toFloat() / 2f))

    /** The next song readied on [spare] and not started: let go of (the queue, the place in it, or
     * the shuffle or repeat changed). */
    private fun dropNext() {
        val s = spare
        if (nextFor != null && s != null && s !== fadingOut) {
            runCatching { s.stop(); s.clearMediaItems() }
        }
        nextFor = null
    }

    /** Ends a crossfade (or one readied): the song before stopped, the next song readied let go.
     * Cut short mid-crossfade, the song on finishes fading in where it is (the fades loop picks it
     * up), not at full volume at once. */
    private fun endCrossfade() {
        val running = crossfade
        crossfade = null
        if (running != null) {
            running.cancel()
            fadingIn = true
        }
        fadingOut?.let { old -> runCatching { old.pause(); old.stop(); old.clearMediaItems(); old.volume = 1f } }
        fadingOut = null
        closeFadingEffectSession()
        dropNext()
    }

    /** [player]'s shuffled order, for another player with the same queue to play in the same order. */
    private fun shuffleOrderOf(player: ExoPlayer): androidx.media3.exoplayer.source.ShuffleOrder {
        val timeline = player.currentTimeline
        val order = ArrayList<Int>(player.mediaItemCount)
        var i = timeline.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && order.size <= player.mediaItemCount) {
            order += i
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        return if (order.size == player.mediaItemCount) {
            androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(order.toIntArray(), System.nanoTime())
        } else {
            BetterShuffleOrder(player.mediaItemCount, player.nextMediaItemIndex.coerceAtLeast(0))
        }
    }

    /** The other player readied on [player]'s next song: the same queue, shuffle order, repeat,
     * speed, pitch and skip silence, paused at the song's start, silent, without audio focus. */
    private fun readyNext(player: ExoPlayer) {
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET) return
        val s = spare ?: buildPlayer().also { spare = it }
        s.setAudioAttributes(musicAttributes, false)
        s.setHandleAudioBecomingNoisy(false)
        s.pauseAtEndOfMediaItems = false
        s.volume = 0f
        s.setMediaItems(List(player.mediaItemCount) { player.getMediaItemAt(it) }, nextIndex, 0L)
        s.repeatMode = player.repeatMode
        s.shuffleModeEnabled = player.shuffleModeEnabled
        if (player.shuffleModeEnabled) s.setShuffleOrder(shuffleOrderOf(player))
        s.playbackParameters = player.playbackParameters
        s.skipSilenceEnabled = player.skipSilenceEnabled
        s.playWhenReady = false
        s.prepare()
        nextFor = player.currentMediaItem?.mediaId
    }

    /** The crossfade: [next] (readied) starts and becomes the player on; [old] plays its song on
     * to the end, fading out, then stops and waits as the spare. Along an equal-power curve (sine
     * in, cosine out) so the two together stay as loud as one song. Set every ~16 ms by the clock,
     * not by an animator: a ValueAnimator runs on the display's frames, and with none coming
     * (battery saver, the screen off) it never moved (seen on the phone 2026-11-24). */
    private fun startCrossfade(old: ExoPlayer, next: ExoPlayer, fadeMs: Long) {
        xlog("crossfade start: old at ${old.currentPosition} of ${old.duration}")
        // The old one gives up audio focus and noisy handling (the next one takes them; two
        // holding focus, the second would take it from the first, which would pause) and stops
        // at its song's end instead of moving on.
        old.setAudioAttributes(musicAttributes, false)
        old.setHandleAudioBecomingNoisy(false)
        old.pauseAtEndOfMediaItems = true
        next.setAudioAttributes(musicAttributes, true)
        next.setHandleAudioBecomingNoisy(MusicSettings.pauseOnDisconnect.current)
        next.pauseAtEndOfMediaItems = MusicSettings.sleepAtEndOfSong.value
        next.volume = 0f
        next.play()
        exo = next
        spare = old
        fadingOut = old
        nextFor = null
        fadingIn = false
        session?.player = PreviousSetting(this, next)
        // The song fading out keeps its equalizer until it stops (closeFadingEffectSession): the
        // two players have their own sessions (levelling needs that), and closing its session at
        // the crossfade point dropped the EQ from it for the whole fade, a jump in tone.
        openAudioEffectSession(next.audioSessionId, keepPrevious = true)
        MusicSettings.setAudioSessionId(next.audioSessionId)
        queueIdsDirty = true
        save()
        updateWidget()
        val startedAt = android.os.SystemClock.elapsedRealtime()
        crossfade = scope.launch {
            while (true) {
                val v = ((android.os.SystemClock.elapsedRealtime() - startedAt).toFloat() / fadeMs).coerceIn(0f, 1f)
                val a = v * (Math.PI.toFloat() / 2f)
                next.volume = kotlin.math.sin(a)
                old.volume = kotlin.math.cos(a)
                if (v >= 1f) break
                kotlinx.coroutines.delay(16)
            }
            if (crossfade === coroutineContext[kotlinx.coroutines.Job]) {
                crossfade = null
                next.volume = 1f
                xlog("crossfade done")
                fadingOut?.let { o -> runCatching { o.pause(); o.stop(); o.clearMediaItems(); o.volume = 1f } }
                fadingOut = null
                closeFadingEffectSession()
            }
        }
    }

    /** Follows the music settings as they change, and runs the sleep timer and the fades. */
    private fun applySettings() {
        fun players() = listOfNotNull(exo, spare)
        scope.launch { MusicSettings.skipSilence.value.collect { on -> players().forEach { it.skipSilenceEnabled = on } } }
        scope.launch { MusicSettings.pauseOnDisconnect.value.collect { exo?.setHandleAudioBecomingNoisy(it) } }
        scope.launch {
            kotlinx.coroutines.flow.combine(MusicSettings.speed.value, MusicSettings.pitch.value) { sp, pi -> sp to pi }
                .collect { (sp, pi) ->
                    val params = androidx.media3.common.PlaybackParameters(sp, pi)
                    players().forEach { it.playbackParameters = params }
                }
        }
        scope.launch { MusicSettings.sleepAtEndOfSong.collect { exo?.pauseAtEndOfMediaItems = it } }
        scope.launch {
            com.comfort.app.data.PrivateVault.hideAudioNotifications.collect {
                (session?.player as? PreviousSetting)?.notifyMetadataChanged()
            }
        }
        // The sleep timer and the fades: often while either has something to do, rarely otherwise.
        scope.launch {
            while (true) {
                val player = exo
                if (player == null) {
                    kotlinx.coroutines.delay(500)
                    continue
                }
                val sleepAt = MusicSettings.sleepAt.value
                if (sleepAt != null && android.os.SystemClock.elapsedRealtime() >= sleepAt) {
                    player.pause()
                    MusicSettings.clearSleepTimer()
                }
                val fadeMs = MusicSettings.fadeSeconds.current * 1000L
                val fading = fadeMs > 0 && player.isPlaying
                var nearCross = false
                if (!fading) {
                    if (fadeMs == 0L) endCrossfade()
                    // Paused partway into a fade-in: picked up from there on play.
                    if (crossfade == null && !(fadeMs > 0 && fadingIn)) player.volume = 1f
                } else {
                    val pos = player.currentPosition
                    val dur = player.duration
                    // The fade in the song's own time: the crossfade runs fadeMs on the clock, and at
                    // another speed that's more or less of the song (at 2x, the song before ran out
                    // halfway through the fade; slower, it was cut off before it had faded).
                    val speed = player.playbackParameters.speed.coerceAtLeast(0.1f)
                    val fadeSong = (fadeMs * speed).toLong().coerceAtLeast(1L)
                    // Crossfades into a next song (not past the last one, nor a song on repeat, nor
                    // when the sleep timer stops at the end of this one), and only a song longer
                    // than two fades.
                    val canCross = dur > fadeSong * 2 && player.hasNextMediaItem() &&
                        player.repeatMode != Player.REPEAT_MODE_ONE && !MusicSettings.sleepAtEndOfSong.value
                    val crossAt = dur - fadeSong
                    val id = player.currentMediaItem?.mediaId
                    // Played again from before the readying point (a seek back, repeat): tried anew.
                    if (crossSkippedFor == id && pos < crossAt - 4000) crossSkippedFor = null
                    if (canCross && fadingOut == null && crossSkippedFor != id) {
                        // Readied a few seconds ahead, so it's loaded by the crossfade point.
                        if (pos >= crossAt - 4000 && pos < crossAt && nextFor != id) {
                            readyNext(player)
                            xlog("next readied at pos=$pos crossAt=$crossAt dur=$dur")
                        }
                        val s = spare
                        nearCross = nextFor == id && pos >= crossAt - 300
                        if (nextFor == id && s != null && pos >= crossAt) {
                            if (s.playbackState == Player.STATE_READY) {
                                startCrossfade(player, s, fadeMs)
                            } else if (pos >= crossAt + 300) {
                                // Not loaded in time: no crossfade this once (it fades out below).
                                xlog("FALLBACK: next not ready (state ${s.playbackState}) at pos=$pos")
                                // Once: left with nextFor set and the spare idle, this ran again
                                // every 15 ms (stop() and clearMediaItems() each time) to the end.
                                dropNext()
                                crossSkippedFor = id
                            }
                        }
                    }
                    // Not crossfading (the last song, or the next not ready in time): faded out at
                    // its end only when another song follows. Fades in and out on the crossfade's
                    // own curve, so one cut short carries on without a step in volume.
                    val crossing = crossfade != null || fadingOut != null
                    val out = if (!crossing && dur > 0 && pos >= crossAt && (player.hasNextMediaItem() || player.repeatMode == Player.REPEAT_MODE_ONE)) {
                        equalPower((dur - pos).toFloat() / fadeSong)
                    } else 1f
                    val inn = if (fadingIn) equalPower(pos.toFloat() / fadeSong) else 1f
                    if (fadingIn && pos >= fadeSong) fadingIn = false
                    // During the crossfade its own loop sets the volumes (on the player now on).
                    if (!crossing && exo === player) player.volume = minOf(out, inn)
                }
                // Often just before the crossfade point, so it starts on time.
                kotlinx.coroutines.delay(if (nearCross) 15 else if (fading) 50 else if (sleepAt != null) 1000 else 500)
            }
        }
    }

    /** The player as the session (the notification, headphones, a car, the app) sees it: Previous
     * goes straight to the song before when Music settings › Previous restarts the song is off,
     * and when Private › Hide private audio in notifications is enabled, redacts private track
     * metadata exposed to system notifications, lock screen, and Bluetooth. */
    private class PreviousSetting(
        private val context: android.content.Context,
        player: Player,
    ) : androidx.media3.common.ForwardingPlayer(player) {
        private val listenerWrappers = java.util.IdentityHashMap<Player.Listener, Player.Listener>()

        private fun isRedacted(): Boolean {
            val uri = currentMediaItem?.localConfiguration?.uri ?: return false
            return com.comfort.app.data.PrivateVault.hideAudioNotifications.value &&
                com.comfort.app.data.PrivateVault.isPrivateUri(context, uri)
        }

        private fun redactedMetadata(): androidx.media3.common.MediaMetadata =
            androidx.media3.common.MediaMetadata.Builder()
                .setTitle(context.getString(com.comfort.app.R.string.private_audio_title))
                .build()

        override fun seekToPrevious() {
            if (!MusicSettings.previousRestarts.current && hasPreviousMediaItem()) seekToPreviousMediaItem() else super.seekToPrevious()
        }

        override fun getMediaMetadata(): androidx.media3.common.MediaMetadata =
            if (isRedacted()) redactedMetadata() else super.getMediaMetadata()

        override fun addListener(listener: Player.Listener) {
            val wrapped = object : Player.Listener by listener {
                override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                    listener.onMediaMetadataChanged(if (isRedacted()) redactedMetadata() else mediaMetadata)
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    listener.onEvents(this@PreviousSetting, events)
                }
            }
            synchronized(listenerWrappers) { listenerWrappers[listener] = wrapped }
            super.addListener(wrapped)
        }

        override fun removeListener(listener: Player.Listener) {
            val wrapped = synchronized(listenerWrappers) { listenerWrappers.remove(listener) }
            super.removeListener(wrapped ?: listener)
        }

        fun notifyMetadataChanged() {
            val meta = getMediaMetadata()
            val snapshot = synchronized(listenerWrappers) { listenerWrappers.keys.toList() }
            snapshot.forEach { it.onMediaMetadataChanged(meta) }
        }
    }

    // --- Equalizers ------------------------------------------------------------------------------

    private var openSessionId = C.AUDIO_SESSION_ID_UNSET
    // The song fading out's session, still open to the equalizers until it stops.
    private var fadingSessionId = C.AUDIO_SESSION_ID_UNSET

    /** Tells the system's equalizer apps (Samsung's Sound quality and effects, and others) which
     * audio session to work on, as music players do (Auxio does the same). [keepPrevious]: the
     * crossfade's, the one before stays open until [closeFadingEffectSession]. */
    private fun openAudioEffectSession(sessionId: Int, keepPrevious: Boolean = false) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == openSessionId) return
        if (keepPrevious && openSessionId != C.AUDIO_SESSION_ID_UNSET) {
            closeFadingEffectSession()
            fadingSessionId = openSessionId
            openSessionId = C.AUDIO_SESSION_ID_UNSET
        }
        closeAudioEffectSession(keepFading = keepPrevious)
        sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        )
        openSessionId = sessionId
    }

    private fun closeAudioEffectSession(keepFading: Boolean = false) {
        if (!keepFading) closeFadingEffectSession()
        if (openSessionId == C.AUDIO_SESSION_ID_UNSET) return
        sendCloseEffectSession(openSessionId)
        openSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    /** The song that faded out has stopped: its session closed to the equalizers. */
    private fun closeFadingEffectSession() {
        if (fadingSessionId == C.AUDIO_SESSION_ID_UNSET) return
        if (fadingSessionId != openSessionId) sendCloseEffectSession(fadingSessionId)
        fadingSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    private fun sendCloseEffectSession(sessionId: Int) = sendBroadcast(
        Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
    )

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    // Swiped away from Recents: keep playing if music is on, else there's nothing to keep.
    override fun onTaskRemoved(rootIntent: Intent?) {
        save()
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        MusicWidget.onServiceStopped()
        endCrossfade()
        save(synchronous = true)
        closeAudioEffectSession()
        scope.cancel()
        session?.release()
        bitmapLoader?.shutdown()
        bitmapLoader = null
        exo?.release()
        spare?.release()
        session = null
        exo = null
        spare = null
        super.onDestroy()
    }

    private companion object {
        const val PREFS = "music_player"
        const val KEY_STATE = "saved_queue"
    }
}
