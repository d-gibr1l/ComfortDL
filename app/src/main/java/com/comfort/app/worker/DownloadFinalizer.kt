package com.comfort.app.worker

import com.comfort.app.R
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.DownloadEngine
import com.comfort.app.data.DownloadNotes
import com.comfort.app.data.DownloadedFileRecord
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.music.lyrics.artistForLyricsSearch
import com.comfort.app.music.lyrics.forLyricsSearch
import com.comfort.app.music.lyrics.toLrcText
import com.comfort.app.music.lyrics.toPlainText
import com.comfort.app.util.DownloadLog
import com.comfort.app.util.ImageConverter
import com.comfort.app.util.MediaStoreHelper
import com.comfort.app.util.PythonRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Looks the song up in MusicBrainz (or Apple Music) while it downloads, from what's known of it
 * already, so its tags are ready when the file is (addMusicTags applies them). */
internal suspend fun DownloadWorker.startMusicTagsPrefetch(downloadId: String, overrideTitle: String, overrideArtist: String) {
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

/** Whether [entity]'s download makes a song, known before its file is: isAudio is only set
 * from the saved file, so the lookups started while it downloads never ran for a link shared
 * straight in. A song site's (SoundCloud, YouTube Music), or one downloaded as audio only. */
internal fun DownloadWorker.becomesSong(entity: com.comfort.app.data.DownloadEntity): Boolean =
    !com.comfort.app.data.VideoSiteRouter.isPodcastEpisode(entity.url) && (
        entity.isAudio || com.comfort.app.data.VideoSiteRouter.isSongSource(entity.url) ||
            (entity.videoQuality?.let { runCatching { com.comfort.app.data.VideoQuality.valueOf(it) }.getOrNull() }
                ?: GalleryDlPreferences.getVideoQuality(applicationContext)) == com.comfort.app.data.VideoQuality.AUDIO_ONLY
        )

internal fun DownloadWorker.coverAlongside(dao: com.comfort.app.data.DownloadDao, id: String, url: String) {
    if (coverJob?.isActive == true) return
    coverJob = prefetchScope.launch {
        val local = fetchCover(id, url)
        // Only while no file's picture is there: a cover landing after the first file stays out.
        if (local != null) dao.setThumbnailIfAbsentOrRemote(id, local)
        else dao.setThumbnailIfAbsent(id, url)
    }
}

/** A song file just in. From the second on, the download is an album or playlist: each song so
 * far, and every one after, is looked up now (prepareSong) while the rest download. A single
 * song keeps the lookups started with the download (startMusicTagsPrefetch, startLyricsPrefetch). */
internal fun DownloadWorker.songArrived(downloadId: String, song: File) {
    val songs = synchronized(songsArrived) { songsArrived += song; songsArrived.toList() }
    if (songs.size >= 2) songs.forEach { prepareSong(downloadId, it) }
}

private fun DownloadWorker.prepareSong(downloadId: String, song: File) {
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
    if (songPreps.putIfAbsent(key, DownloadWorker.SongPrep(tagsCache, lyricsCache, job)) == null) job.start() else job.cancel()
}

/** Waits for a song's early lookups (prepareSong), as long as both lookups may take. */
private suspend fun DownloadWorker.awaitSongPrep(prep: DownloadWorker.SongPrep) {
    runCatching { kotlinx.coroutines.withTimeoutOrNull(MUSIC_TAGS_CAP_MS + LYRICS_CAP_MS) { prep.job.await() } }
}

/** The player's lyrics sources asked for a song (word-timed where one has them), in the Default
 * lyrics provider's order; their answer left in [cache] as LRCLIB's would be, for lyrics.py. */
private suspend fun DownloadWorker.lookUpLyricsInto(cache: File, title: String, artist: String, seconds: Long, videoId: String, album: String?) {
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
            val effectiveSponsorBlock =
                com.comfort.app.data.SiteProfiles.forUrl(applicationContext, videoId)?.sponsorBlockMode
                    ?: GalleryDlPreferences.getSponsorBlockMode(applicationContext)
            val sponsorBlockRemovesOfftopic =
                effectiveSponsorBlock == GalleryDlPreferences.SPONSORBLOCK_REMOVE &&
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
internal suspend fun DownloadWorker.startLyricsPrefetch(downloadId: String, overrideTitle: String, overrideArtist: String) {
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

// A song's lyrics and details: looked up now, while it downloads (see
// startLyricsPrefetch), or once the engine has named it (its Artist and Track).
// [named]: called as the engine names the song (its Artist and Track). Checked by
// the engine the download started with, they never ran for a SoundCloud link,
// which starts on gallery-dl and goes on to yt-dlp; only the call at the start is.
internal suspend fun DownloadWorker.startSongLookups(run: DownloadRunContext, named: Boolean = false) {
    if (!named && run.engine == DownloadEngine.GALLERY_DL) return
    if (lyricsPrefetch == null) startLyricsPrefetch(run.downloadId, run.overrideTitle, run.overrideArtist)
    if (musicTagsPrefetch == null) startMusicTagsPrefetch(run.downloadId, run.overrideTitle, run.overrideArtist)
}

/** Tags a downloaded song from MusicBrainz, or Apple Music when it has nothing (Settings ›
 * Processing › Song details from MusicBrainz; music_tags.py): title, artist, album, year,
 * track number, genre, full-size cover. Names set by hand (the preview sheet's edits) and a
 * Spotify download's own (already Spotify's) are kept; the rest is filled in. */
private suspend fun DownloadWorker.addMusicTags(song: File, title: String, artist: String, downloadId: String, fromSpotify: Boolean, prep: DownloadWorker.SongPrep? = null) {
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
    try {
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
    } finally {
        com.comfort.app.data.DownloadNotes.clear(downloadId)
    }
    DownloadLog.line(applicationContext, downloadId, "timing: tags waited ${tApply - tWait} ms for the lookup (${if (prep != null) "song" else if (musicTagsPrefetch != null) "early" else "none"}), applied in ${System.currentTimeMillis() - tApply} ms")
    album?.let { runCatching { dao.setAlbum(downloadId, it) } }
}

private suspend fun DownloadWorker.addLyrics(song: File, title: String, artist: String, downloadId: String, prep: DownloadWorker.SongPrep? = null): File? {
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
    val tEmbed: Long
    try {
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
        tEmbed = System.currentTimeMillis()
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
    } finally {
        com.comfort.app.data.DownloadNotes.clear(downloadId)
    }
    DownloadLog.line(applicationContext, downloadId, "timing: lyrics waited ${tLook - tWait} ms for the lookup (${if (prep != null) "song" else if (lyricsPrefetch != null) "early" else "none"}), player sources ${tEmbed - tLook} ms, lyrics.py ${System.currentTimeMillis() - tEmbed} ms")
    return File(song.parentFile, song.nameWithoutExtension + ".lrc").takeIf { writeLrc && it.isFile }
}

/** Applies per-slide trim and GIF conversion to a newly-arrived media file in staging. */
internal suspend fun DownloadWorker.postProcessMediaFile(run: DownloadRunContext, initialFile: File): File {
    var candidate = initialFile
    // A browser-route slide with settings of its own: its trim (no
    // engine cut it) and its format.
    val slideNum = run.slideOfFile[candidate.absolutePath]
    val slideSettings = slideNum?.let { run.itemOwnSettings[it] }
    val slideClipRange = slideSettings?.clipRange?.takeIf { it.isNotBlank() }
        ?: run.entity?.clipRange?.takeIf { slideNum != null && it.isNotBlank() }
    val redactLogs = run.isPrivate || run.entity?.incognito == true
    slideClipRange?.takeIf { candidate.extension.lowercase() in GIF_SOURCE_EXTENSIONS }?.let { range ->
        DownloadNotes.set(run.downloadId, applicationContext.getString(R.string.trimming_video))
        val cut = try {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                com.comfort.app.util.VideoClipper.cut(applicationContext, candidate, range, redactLogs = redactLogs)
            }
        } finally {
            DownloadNotes.clear(run.downloadId)
        }
        if (cut != null) {
            candidate.delete()
            candidate = cut
        }
    }
    val fileGif = slideSettings?.let { it.outputFormat == com.comfort.app.data.OutputFormat.GIF.name } ?: run.passGif.get()
    if (fileGif && candidate.extension.lowercase() in GIF_SOURCE_EXTENSIONS && !isAudioOnlyContainer(candidate)) {
        DownloadNotes.set(run.downloadId, applicationContext.getString(R.string.making_gif))
        val gif = File(candidate.parentFile, "${candidate.nameWithoutExtension}.gif")
        val made = try {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                com.comfort.app.util.GifMaker.convert(applicationContext, candidate, gif, redactLogs = redactLogs)
            }
        } finally {
            DownloadNotes.clear(run.downloadId)
        }
        // Couldn't: the video is kept, rather than nothing.
        if (made) {
            candidate.delete()
            candidate = gif
        }
    }
    return candidate
}

// [firstOfDownload]: the download's first file, whose thumbnail is the Library's.
// Returns true when the file was saved to the gallery / PrivateVault.
private suspend fun DownloadWorker.saveFile(run: DownloadRunContext, original: File, isAudioFile: Boolean, firstOfDownload: Boolean = false, position: Int = 0): Boolean {
    val originalSize = original.length()
    val postConfig = com.comfort.app.data.PostDownloadRules.load(applicationContext)
    val effectiveImageFormat = com.comfort.app.data.PostDownloadRules.resolveImageFormat(
        url = run.url,
        explicitDownloadFormat = run.imageSaveFormat,
        config = postConfig,
    )
    var candidate = when (effectiveImageFormat) {
        com.comfort.app.data.ImageSaveFormat.JPG,
        com.comfort.app.data.ImageSaveFormat.PNG,
        com.comfort.app.data.ImageSaveFormat.WEBP,
        -> ImageConverter.convertImage(original, effectiveImageFormat)
        com.comfort.app.data.ImageSaveFormat.CBZ -> original
        com.comfort.app.data.ImageSaveFormat.ORIGINAL -> {
            val skipWebpToJpg = com.comfort.app.data.PostDownloadRules.siteExplicitlyKeepsOriginalImage(run.url, postConfig)
            if (!skipWebpToJpg && GalleryDlPreferences.isWebpToJpg(applicationContext)) ImageConverter.webpToJpg(original) else original
        }
    }
    var extraCompressedCopy: File? = null
    if (!isAudioFile && candidate.extension.lowercase() in GIF_SOURCE_EXTENSIONS) {
        val compressRule = com.comfort.app.data.PostDownloadRules.resolveVideoCompress(run.url, postConfig)
        if (compressRule.matchesSize(candidate.length())) {
            com.comfort.app.data.DownloadNotes.set(run.downloadId, applicationContext.getString(R.string.post_rules_compressing))
            val beforeBytes = candidate.length()
            val compressed = try {
                com.comfort.app.util.VideoCompressor.compressFile(
                    context = applicationContext,
                    input = candidate,
                    target = compressRule.targetHeight,
                    redactLogs = run.isPrivate || run.entity?.incognito == true,
                )
            } finally {
                com.comfort.app.data.DownloadNotes.clear(run.downloadId)
            }
            if (compressed != null) {
                val afterBytes = compressed.length()
                DownloadLog.line(
                    applicationContext,
                    run.downloadId,
                    "auto-compressed ${candidate.name} (${beforeBytes / (1024 * 1024)} MB -> ${afterBytes / (1024 * 1024)} MB at ${compressRule.targetHeight}p)",
                )
                if (compressRule.replaceOriginal) {
                    candidate.delete()
                    candidate = compressed
                } else {
                    extraCompressedCopy = compressed
                }
            }
        }
    }
    // Saved under its longer name when the engine's was shortened (savedNames); put
    // back if it doesn't make it to the gallery, for the sweep's second try.
    val shortNamed = candidate
    run.savedNames[original.nameWithoutExtension]?.let { longStem ->
        val target = File(candidate.parentFile, if (candidate.extension.isEmpty()) longStem else "$longStem.${candidate.extension}")
        if (!target.exists() && candidate.renameTo(target)) candidate = target
    }
    val fileSize = candidate.length()
    // A file fetched again keeps the download's own date; otherwise, with the option
    // on, the date it was published.
    val savedAt = run.originalSavedAt ?: run.uploadDates[original.absolutePath]?.takeIf { run.useUploadDate }
    // Lyrics go into the staging file's tags before it's saved;
    // a synced .lrc lands beside it and is saved after the song.
    // The song's details from a music catalogue, then its lyrics (looked up by those).
    // An album's song: looked up when its file came in (prepareSong).
    val prep = if (isAudioFile) songPreps[original.absolutePath] else null
    // A podcast episode is audio but no song: no song details or lyrics for it.
    val asSong = isAudioFile && !com.comfort.app.data.VideoSiteRouter.isPodcastEpisode(run.url)
    if (asSong) addMusicTags(candidate, run.overrideTitle, run.overrideArtist, run.downloadId, run.engine == DownloadEngine.SPOTIFY, prep)
    val lrcFile = if (asSong) addLyrics(candidate, run.overrideTitle, run.overrideArtist, run.downloadId, prep) else null
    val subPath = run.saveSubPath()
    val savedUri = MediaStoreHelper.saveMediaToGallery(
        applicationContext, candidate, forceAudioMime = isAudioFile, savedAt = savedAt, subPath = subPath, private = run.isPrivate,
    )
    var extraSavedUri: android.net.Uri? = null
    var extraSavedName: String? = null
    var extraSavedBytes = 0L
    extraCompressedCopy?.let { extra ->
        if (savedUri != null) {
            extraSavedBytes = extra.length()
            extraSavedName = extra.name
            extraSavedUri = runCatching {
                MediaStoreHelper.saveMediaToGallery(applicationContext, extra, savedAt = savedAt, subPath = subPath, private = run.isPrivate)
            }.getOrNull()
        }
        extra.delete()
    }
    val savedName = if (savedUri == null) null else runCatching {
        applicationContext.contentResolver.query(
            savedUri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()
    savedName?.substringBeforeLast('.')?.takeIf { it != candidate.nameWithoutExtension && candidate.nameWithoutExtension.isNotEmpty() }
        ?.let { run.galleryStems[candidate.nameWithoutExtension] = it }
    if (savedUri != null && lrcFile != null) {
        // Named after the song as it was saved: a name already taken makes it
        // "Song (1).opus", and the .lrc must follow for players (and Now Playing) to
        // pair them.
        val lrc = savedName?.substringBeforeLast('.')?.takeIf { it != candidate.nameWithoutExtension }
            ?.let { base -> File(lrcFile.parentFile, "$base.lrc").takeIf { lrcFile.renameTo(it) } } ?: lrcFile
        runCatching { MediaStoreHelper.saveMediaToGallery(applicationContext, lrc, savedAt = savedAt, subPath = subPath, private = run.isPrivate) }
        lrc.delete()
    }
    lrcFile?.delete()
    // Where it went, in the post's order: what the media viewer pages through.
    if (savedUri != null) {
        run.dao.recordSavedFile(com.comfort.app.data.SavedFile(run.downloadId, savedUri.toString(), position, path = original.name))
        extraSavedUri?.let { extraUri ->
            run.dao.recordSavedFile(com.comfort.app.data.SavedFile(run.downloadId, extraUri.toString(), run.nextPosition(), path = extraSavedName))
        }
    }
    if (savedUri == null) {
        if (candidate !== shortNamed) candidate.renameTo(shortNamed)
        val failureKey = shortNamed.name
        val recordedName = run.recordedNames[original.name] ?: original.name
        if (failureKey != original.name) run.recordedNames[failureKey] = recordedName
        // Counted when it arrived; it didn't make it to the gallery (storage full,
        // the chosen folder's permission gone). Counted as missing, not dropped
        // without a word, and forgotten so a retry saves it (see saveFailures).
        run.savedCount.decrementAndGet()
        run.saveFailures[failureKey] = position
        run.lastErrorLine.compareAndSet(null, "Couldn't save ${original.name} to the gallery")
        run.dao.forgetDownloadedFile(run.downloadId, recordedName)
        if (failureKey != recordedName) run.dao.forgetDownloadedFile(run.downloadId, failureKey)
        if (run.heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(run.downloadId, run.heldBytes.updateAndGet { (it - originalSize).coerceAtLeast(0L) })
        run.dao.setDownloadedItems(run.downloadId, run.savedCount.get() + run.countAhead.get())
        return false
    } else {
        // A song's cover read from the downloaded file itself, before it's
        // deleted: the gallery copy can be read back as another row's on older
        // Android (after Vmratef's fork, 35d65f4/6f9b25f).
        val artworkUri = if (isAudioFile) {
            MediaStoreHelper.extractAudioArtworkUri(applicationContext, savedUri, run.downloadId, sourceFile = candidate)
        } else {
            null
        }
        // Update bytesSoFar before deleting from staging so the watchdog's
        // bytesSoFar + stagingDir sum never dips when a file is removed.
        val totalBytes = run.bytesSoFar.addAndGet(fileSize + if (extraSavedUri != null) extraSavedBytes else 0L)
        candidate.delete()
        // Saved on a second try (the sweep): no longer missing.
        val clearedFailure = run.saveFailures.remove(original.name) != null ||
            (shortNamed.name != original.name && run.saveFailures.remove(shortNamed.name) != null)
        run.recordedNames.remove(original.name)
        run.recordedNames.remove(shortNamed.name)
        if (clearedFailure && run.saveFailures.isEmpty() &&
            run.lastErrorLine.get()?.startsWith("Couldn't save ") == true
        ) {
            run.lastErrorLine.set(null)
        }
        val count = run.savedCount.get()
        // This file's bytes now live in bytesSoFar — without resetting
        // this, the next file's progress would double-count them.
        // Preserve any parallel in-flight slide bytes (Instagram browser carousel).
        run.currentFileBytesRef.set(run.parallelInFlightBytes.get())
        // A held file's pre-conversion size, no longer held.
        if (run.heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(run.downloadId, run.heldBytes.updateAndGet { (it - originalSize).coerceAtLeast(0L) })
        // What's still to save stays counted. An engine that doesn't report its
        // progress is measured by what's in staging, the held files waiting
        // there included: counted as nothing once the first was saved, a post of
        // 9 went back from "12.4 MB of 13.5 MB, 91%" to "2.5 MB, 18%" and climbed
        // again as the rest were saved (recorded).
        if (run.lastProgressLineAt.get() <= 0L) {
            run.currentFileBytesRef.set(runCatching { run.stagingDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L))
        }
        val elapsedSeconds = ((System.currentTimeMillis() - run.startTime) / 1000f).coerceAtLeast(0.5f)
        val speedMbs = if (run.netCounted) run.measuredSpeedMbs.get() else run.measuredSpeedMbs.get().takeIf { it > 0f }
            ?: ((totalBytes / (1024f * 1024f)) / elapsedSeconds)
        run.dao.setDownloadedItems(run.downloadId, count + run.countAhead.get())
        com.comfort.app.data.LiveProgress.speed(run.liveRun, speedMbs)
        // An audio file's own Uri has no frame Coil can decode, so its
        // embedded cover art is pulled out to its own file when there
        // is one (extractAudioArtworkUri). Only then does thumbnailPath
        // stop being the real file's Uri, so only then does mediaUri
        // need to carry it separately (Library's tap-to-open).
        // isAudio is extension-derived and always right for a given
        // file, so it's set unconditionally, not IfAbsent.
        if (isAudioFile) run.dao.setIsAudio(run.downloadId, true)
        val thumbnailUri = artworkUri ?: savedUri
        // The download's first item is its card's picture, and only that one: a
        // video saved with its thumbnail counts as a single item, and each of its
        // files set the picture in turn, the thumbnail (saved last) winning, so the
        // card showed it while a tap played the video (reported). A run fetching
        // missing items again leaves it too, unless the first item is what came back.
        // A file's picture is in: the cover isn't needed any more.
        coverJob?.cancel()
        if (position <= 1 && (run.singleItemDownload || firstOfDownload)) {
            run.dao.setThumbnail(run.downloadId, thumbnailUri.toString())
            if (artworkUri != null) run.dao.setMediaUri(run.downloadId, savedUri.toString())
        } else {
            run.dao.setThumbnailIfAbsentOrRemote(run.downloadId, thumbnailUri.toString())
            if (artworkUri != null) run.dao.setMediaUriIfAbsent(run.downloadId, savedUri.toString())
        }
        // Atomically move saved bytes into totalBytes and drop them from liveBytes
        // so totalBytes + liveBytes never briefly double-counts or dips on save.
        com.comfort.app.data.LiveProgress.commitSaved(
            run.dao, run.liveRun,
            addedBytes = fileSize,
            newTotalBytes = totalBytes,
            remainingLiveBytes = run.heldBytes.get() + run.pendingStreamBytes.get() + run.currentFileBytesRef.get(),
            speedMbs = speedMbs,
        )
        if (run.hasPlaceholderTitle && !run.engineNamedTitle.get()) {
            derivePosterCaptionTitle(candidate.name)?.let { run.updateTitle(it) }
        }
        // The merged file is the video: show its tags again, and stop
        // saying "downloading audio". (Audio-only downloads have no
        // video tags and keep their own.)
        run.videoFormatTags.get()?.let { run.dao.setFormatTags(run.downloadId, it) }
        if (run.downloadingAudio.getAndSet(false)) run.dao.setDownloadingAudioTrack(run.downloadId, false)
        // The song preview sheet's editable title/artist — applied
        // last, unconditionally, so the user's edit always wins in the
        // Library, matching what the wrappers embedded in the file's tags.
        if (run.overrideTitle.isNotBlank()) run.updateTitle(run.overrideTitle)
        if (run.overrideArtist.isNotBlank()) run.dao.setArtist(run.downloadId, run.overrideArtist)
        DownloadNotifications.updateProgress(
            applicationContext, run.downloadId, run.liveTitle.get(), count + run.countAhead.get(), run.computeProgressPercent(),
            speedMbs = speedMbs, currentBytes = totalBytes, expectedBytes = run.expectedBytesRef.get(),
        )
        return true
    }
}

/** Computes `(size, sha256)` for duplicate detection without mutating [run.savedMediaHashes].
 * Always checks images; checks videos too when multiple engines ran on the same post. */
private fun mediaHashKey(run: DownloadRunContext, file: File): Pair<Long, String>? {
    val ext = file.extension.lowercase()
    val checkable = ext in SWEEP_IMAGE_EXTENSIONS ||
        (run.attemptedEngines.size > 1 && ext in SWEEP_MEDIA_EXTENSIONS && ext !in AUDIO_EXTENSIONS)
    if (!checkable) return null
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
    }.getOrNull() ?: return null
    return file.length() to hash
}

internal suspend fun DownloadWorker.saveHeldFiles(run: DownloadRunContext) {
    val batch = synchronized(run.heldFiles) { run.heldFiles.toList().also { run.heldFiles.clear() } }
    if (batch.isEmpty()) return
    val firstBatch = !run.firstBatchSaved.getAndSet(true)
    // Under the staging lock: a cancel waits for these copies to finish before it
    // deletes the staging dir (DownloadDispatcher.withStagingLock).
    DownloadDispatcher.withStagingLock(run.downloadId) {
        // A second engine's copy of a file already saved: worked out in the files'
        // own order, so the later copy is the one dropped. Saved last-first, the check
        // dropped the first file, and with it the download's link to its file
        // (mediaUri): the finished notification shared its cover's path instead, which
        // Android refuses (FileUriExposedException). Read-only here: hashes are only
        // committed to run.savedMediaHashes after saveFile() actually succeeds, so a
        // mid-batch pause/cancel or retry pass never deletes unsaved files as duplicates.
        val seenInBatch = HashSet<Pair<Long, String>>()
        val fileHashes = java.util.IdentityHashMap<Triple<File, Boolean, Int>, Pair<Long, String>>()
        val repeats = HashSet<Triple<File, Boolean, Int>>()
        for (entry in batch) {
            val (f, isAudio, _) = entry
            if (!f.isFile || isAudio) continue
            val key = mediaHashKey(run, f) ?: continue
            if (key in run.savedMediaHashes || !seenInBatch.add(key)) {
                repeats += entry
            } else {
                fileHashes[entry] = key
            }
        }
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
                synchronized(run.heldFiles) { run.heldFiles.addAll(rest) }
                throw CancellationException("stopped while saving")
            }
            val (file, isAudio, position) = held
            val recordedName = run.recordedNames[file.name] ?: file.name
            if (held in webPages) {
                DownloadLog.line(applicationContext, run.downloadId, "a web page, not the file, skipped: ${file.name}")
                val skippedSize = file.length()
                run.savedCount.decrementAndGet()
                countDecremented = true
                if (run.heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(run.downloadId, run.heldBytes.updateAndGet { (it - skippedSize).coerceAtLeast(0L) })
                runCatching { run.dao.forgetDownloadedFile(run.downloadId, recordedName) }
                run.lastErrorLine.compareAndSet(null, "No video formats found: the site sent a web page instead of the file")
                file.delete()
                continue
            }
            if (held in repeats) {
                DownloadLog.line(applicationContext, run.downloadId, "same file already saved, skipped: ${file.name}")
                val skippedSize = file.length()
                run.savedCount.decrementAndGet()
                countDecremented = true
                if (run.heldBytes.get() > 0L) com.comfort.app.data.DownloadNotes.setHeld(run.downloadId, run.heldBytes.updateAndGet { (it - skippedSize).coerceAtLeast(0L) })
                runCatching { run.dao.forgetDownloadedFile(run.downloadId, recordedName) }
                file.delete()
                continue
            }
            try {
                // One file is saved whole (gallery copy and its record together): a
                // stop part-way left a file in the gallery with no record of it.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    if (file.isFile) {
                        val savedOk = saveFile(run, file, isAudio, firstOfDownload = firstBatch && index == 0, position = position)
                        if (savedOk) {
                            fileHashes[held]?.let { run.savedMediaHashes.add(it) }
                        }
                    } else {
                        run.savedCount.decrementAndGet()
                        countDecremented = true
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                run.savedCount.decrementAndGet()
                countDecremented = true
                run.saveFailures[file.name] = position
                run.lastErrorLine.compareAndSet(null, "Couldn't save ${file.name} to the gallery")
                runCatching { run.dao.forgetDownloadedFile(run.downloadId, recordedName) }
                if (run.incognito || run.isPrivate) {
                    android.util.Log.e("DownloadEngine", "Failed to save private/incognito file", e)
                } else {
                    android.util.Log.e("DownloadEngine", "Failed to save ${file.name}", e)
                }
            }
        }
        // Always sync the DB count if any held file was skipped or failed to save,
        // even if it was the last file in the batch.
        if (countDecremented) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                run.dao.setDownloadedItems(run.downloadId, run.savedCount.get() + run.countAhead.get())
            }
        }
    }
}

/** A comic chapter's held pages, in their order, zipped into "<title>.cbz" (stored, not
 * compressed: pictures don't shrink, and a reader opens stored entries fastest) and
 * saved as the download's one file, its first page kept as the Library's cover. */
private suspend fun DownloadWorker.packComicPages(run: DownloadRunContext) {
    val held = synchronized(run.heldFiles) { run.heldFiles.toList().also { run.heldFiles.clear() } }
    val pages = held.filter { (f, isAudio, _) -> !isAudio && f.isFile && f.extension.lowercase() in SWEEP_IMAGE_EXTENSIONS }
        .sortedWith(compareBy<Triple<File, Boolean, Int>> { it.third }.thenBy { it.first.name })
    val others = held - pages.toSet()
    if (pages.isEmpty()) {
        synchronized(run.heldFiles) { run.heldFiles.addAll(others) }
        saveHeldFiles(run)
        return
    }
    // Named after the chapter ("<manga> c001", from COMIC_FILENAME_FORMAT's page names).
    val chapterName = pages.first().first.nameWithoutExtension.substringBeforeLast(" - p", "").takeIf { it.isNotBlank() }
    val safeTitle = (chapterName ?: run.liveTitle.get()).replace(Regex("""[\\/:*?"<>|\n\r\t]"""), " ").trim().take(120).ifBlank { "Comic" }
    val cbz = File(run.stagingDir, "$safeTitle.cbz")
    DownloadDispatcher.withStagingLock(run.downloadId) {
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
    // Private comic covers live inside PrivateVault so they are never exposed or orphaned outside it.
    val coverDir = if (run.isPrivate) {
        File(com.comfort.app.data.PrivateVault.dir(applicationContext), ".covers").apply { mkdirs() }
    } else {
        File(applicationContext.filesDir, "comic_covers").apply { mkdirs() }
    }
    val cover = File(coverDir, "${run.downloadId}.${pages.first().first.extension.lowercase()}")
    runCatching { pages.first().first.copyTo(cover, overwrite = true) }
    pages.forEach { (f, _, _) -> f.delete() }
    DownloadLog.line(applicationContext, run.downloadId, "packed ${pages.size} pages into ${cbz.name}")
    run.savedCount.set(run.savedCount.get() - pages.size + 1)
    // The .cbz first in the batch: it's the download's first item (its picture).
    synchronized(run.heldFiles) { run.heldFiles.add(Triple(cbz, false, 1)); run.heldFiles.addAll(others) }
    saveHeldFiles(run)
    // One item now: the comic. Its picture is the cover; its file the .cbz.
    run.dao.setDownloadedItems(run.downloadId, run.savedCount.get())
    run.dao.setTotalItems(run.downloadId, 0)
    // The Library shows the chapter's name, not "Downloading from …".
    if (chapterName != null) run.dao.updateTitle(run.downloadId, chapterName)
    val saved = run.dao.savedFiles(run.downloadId).firstOrNull { it.path == cbz.name }
    if (saved != null) {
        run.dao.setMediaUri(run.downloadId, saved.uri)
        if (cover.isFile) {
            val coverUri = if (run.isPrivate) {
                com.comfort.app.data.PrivateVault.uriFor(applicationContext, cover).toString()
            } else {
                android.net.Uri.fromFile(cover).toString()
            }
            run.dao.setThumbnail(run.downloadId, coverUri)
        }
    }
}

// The card says it's converting while the pages are packed.
internal suspend fun DownloadWorker.packComic(run: DownloadRunContext) {
    com.comfort.app.data.DownloadNotes.set(run.downloadId, applicationContext.getString(R.string.comic_converting))
    try { packComicPages(run) } finally {
        com.comfort.app.data.DownloadNotes.clear(run.downloadId)
        com.comfort.app.data.ComicFinish.clear(run.downloadId)
    }
}

// Finished files whose "file" line was never read: a stop came while a batch save
// held up the reading (it runs inside it), the engine had already finished the next
// file and put it in its archive, and the run that picked up again skipped it as
// done — it sat in staging unseen and went with the folder below (seen: image 3 of
// 9 lost after a pause). Saved here like any other, unless already recorded.
internal suspend fun DownloadWorker.sweepStagingLeftovers(run: DownloadRunContext) {
    // yt-dlp's (and Spotify's) pictures are its thumbnails: by the engines that
    // actually ran, not the link's first engine. An x.com video is routed to
    // gallery-dl and downloaded by yt-dlp: its "Save thumbnail" picture was swept
    // up here as a second item of a one-video download.
    val ytDlpRan = "yt-dlp" in run.attemptedEngines || "Spotify" in run.attemptedEngines
    val galleryDlRan = "gallery-dl" in run.attemptedEngines
    // With gallery-dl's pictures beside them (a mixed post), exclude thumbnails
    // named after any downloaded video/audio (including videos converted to GIF or
    // renamed via savedNames, or sharing the same bracketed [id] token).
    val recordedNames = run.dao.downloadedFileNames(run.downloadId)
    val nonImageNames = recordedNames.filter {
        val ext = it.substringAfterLast('.', "").lowercase()
        ext !in SWEEP_IMAGE_EXTENSIONS || ext == "gif"
    }
    val nonImageStems = nonImageNames.map { it.substringBeforeLast('.') }.toSet()
    val mediaStems = buildSet {
        addAll(nonImageStems)
        nonImageStems.forEach { stem -> run.savedNames[stem]?.let(::add) }
    }
    val bracketIdRe = Regex("""\[([^\]\s]{4,})]""")
    val mediaIds = nonImageNames.flatMap { name -> bracketIdRe.findAll(name).map { it.groupValues[1] } }.toSet()
    val alreadyHeldPaths = synchronized(run.heldFiles) { run.heldFiles.mapTo(HashSet()) { it.first.absolutePath } }
    val alreadySavedNames = run.dao.savedFiles(run.downloadId).mapTo(HashSet()) { it.path }
    val leftovers = run.stagingDir.walkTopDown().filter { f ->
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
            !((run.engine == DownloadEngine.YT_DLP || run.engine == DownloadEngine.SPOTIFY) && ext in SWEEP_IMAGE_EXTENSIONS) &&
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
        val newlyRecorded = run.dao.recordDownloadedFile(DownloadedFileRecord(run.downloadId, f.name)) != -1L
        val ext = f.extension.lowercase()
        val isAudio = ext in AUDIO_EXTENSIONS || run.engine == DownloadEngine.SPOTIFY ||
            (ext in AUDIO_OR_VIDEO_EXTENSIONS && isAudioOnlyContainer(f))
        if (newlyRecorded && !com.comfort.app.data.DeletedFiles.isSidecarName(f.name)) {
            run.savedCount.incrementAndGet()
        }
        // Earlier-run files get negative positions in natural filename order so they
        // precede this run's pages when packComicPages() sorts by position.
        val pos = run.saveFailures[f.name] ?: if (run.comicMode) (-leftovers.size + idx) else run.nextPosition()
        synchronized(run.heldFiles) { run.heldFiles += Triple(f, isAudio, pos) }
        swept++
    }
    if (swept > 0 && !run.comicMode) {
        DownloadLog.line(applicationContext, run.downloadId, "saved $swept file(s) left in staging by an earlier run")
        withContext(NonCancellable) { saveHeldFiles(run) }
        run.dao.setDownloadedItems(run.downloadId, run.savedCount.get())
    } else if (swept > 0) {
        DownloadLog.line(applicationContext, run.downloadId, "recovered $swept page(s) left in staging by an earlier run")
    }
}

internal fun DownloadWorker.sweepSidecarFiles(run: DownloadRunContext, commands: EngineCommands) {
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
        run.stagingDir.walkTopDown()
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
                val renamed = run.savedNames.entries
                    .filter { sidecarFile.name.startsWith(it.key) }
                    .maxByOrNull { it.key.length }
                    ?.let { (short, long) -> File(sidecarFile.parentFile, long + sidecarFile.name.substring(short.length)) }
                    ?.takeIf { it.name.toByteArray().size <= 235 && !it.exists() && sidecarFile.renameTo(it) }
                    ?: sidecarFile
                // And after the name its file was saved under, when the gallery changed it.
                val following = run.galleryStems.entries
                    .filter { renamed.name.startsWith(it.key + ".") }
                    .maxByOrNull { it.key.length }
                    ?.let { (stem, saved) -> File(renamed.parentFile, saved + renamed.name.substring(stem.length)) }
                    ?.takeIf { it.name.toByteArray().size <= 235 && !it.exists() && renamed.renameTo(it) }
                    ?: renamed
                runCatching { MediaStoreHelper.saveMediaToGallery(applicationContext, following, subPath = run.saveSubPath(), private = run.isPrivate) }
            }
    }
}
