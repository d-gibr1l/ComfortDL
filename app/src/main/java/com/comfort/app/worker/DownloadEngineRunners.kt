package com.comfort.app.worker

import com.comfort.app.R
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.DownloadEngine
import com.comfort.app.data.DownloadNotes
import com.comfort.app.data.DownloadedFileRecord
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.BackgroundBrowserExtractor
import com.comfort.app.util.DownloadLog
import com.comfort.app.util.EngineProbe
import com.comfort.app.util.GalleryDlListing
import com.comfort.app.util.PythonRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal suspend fun DownloadWorker.extractInstagramBrowserMedia(
    dao: com.comfort.app.data.DownloadDao,
    downloadId: String,
    url: String,
    entity: com.comfort.app.data.DownloadEntity?,
    engineOverride: DownloadEngine?,
): BackgroundBrowserExtractor.ExtractedMedia? {
    if (
        engineOverride != null ||
        (entity?.itemFilter != null && pickedSlides(entity.itemFilter) == null) ||
        !BackgroundBrowserExtractor.canExtractUrl(applicationContext, url) ||
        !GalleryDlPreferences.isBrowserRouteInstagram(applicationContext)
    ) {
        return null
    }
    DownloadLog.line(applicationContext, downloadId, "Instagram: trying passive background browser extraction")
    val effectiveQuality = entity?.videoQuality?.let { runCatching { com.comfort.app.data.VideoQuality.valueOf(it) }.getOrNull() }
        ?: GalleryDlPreferences.getVideoQuality(applicationContext)
    val rawExtracted = com.comfort.app.util.GalleryDlListing.recentBrowserExtraction(url, effectiveQuality)
        ?: try {
            BackgroundBrowserExtractor.extractInstagram(applicationContext, url, effectiveQuality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackgroundBrowserExtractor.PostUnavailable) {
            throw e
        } catch (e: Exception) {
            DownloadLog.line(applicationContext, downloadId, "Instagram: background browser failed (${e.message ?: e.javaClass.simpleName}), falling back to engines")
            null
        }
    // Audio-only on a DASH video: download the separate audio stream directly instead of feeding
    // a silent video-only MP4 to yt-dlp's ExtractAudio postprocessor.
    val resolved = if (
        rawExtracted != null &&
        effectiveQuality == com.comfort.app.data.VideoQuality.AUDIO_ONLY &&
        rawExtracted.carouselSlides.size <= 1 &&
        !rawExtracted.pairedAudioUrl.isNullOrBlank()
    ) {
        rawExtracted.copy(primaryUrl = rawExtracted.pairedAudioUrl, pairedAudioUrl = null)
    } else {
        rawExtracted
    }
    return resolved.also { got ->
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
}

internal suspend fun applyBrowserExtractedEntity(
    url: String,
    entity: com.comfort.app.data.DownloadEntity?,
    browserExtracted: BackgroundBrowserExtractor.ExtractedMedia?,
    canUpdateTitle: Boolean = true,
    updateTitle: suspend (String) -> Unit,
): com.comfort.app.data.DownloadEntity? {
    if (browserExtracted == null || entity == null) return entity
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
        val shortcode = BackgroundBrowserExtractor.postCode(browserExtracted.referer)
            ?: BackgroundBrowserExtractor.postCode(url)
        val story = BackgroundBrowserExtractor.storyTarget(url)
            ?: BackgroundBrowserExtractor.storyTarget(browserExtracted.referer)
        val cleanTitle = browserExtracted.description.replace(Regex("""\s+"""), " ").trim()
            .ifBlank {
                browserExtracted.pageTitle.replace(Regex("""\s+"""), " ").trim()
                    .removeSuffix("• Instagram").removeSuffix("| Instagram").trim()
            }
            .ifBlank {
                when {
                    shortcode != null -> "Instagram $shortcode"
                    story?.itemPk != null -> "Instagram story ${story.itemPk}"
                    story?.highlightId != null -> "Instagram highlight ${story.highlightId}"
                    story?.username != null -> "Instagram story ${story.username}"
                    else -> "Instagram"
                }
            }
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
    if (canUpdateTitle && browserExtracted.pageTitle.isNotBlank()) {
        val extractedTitle = browserExtracted.pageTitle.trim()
            .removeSuffix("• Instagram").removeSuffix("| Instagram").trim()
        if (extractedTitle.isNotBlank()) updateTitle(extractedTitle)
    }
    return entity.copy(extraCommands = extra)
}

internal suspend fun DownloadWorker.handleEngineOutputLine(run: DownloadRunContext, line: String) {
    // Never log private or incognito download output to logcat (Export logs bundles logcat).
    if (!run.incognito && !run.isPrivate) android.util.Log.d("DownloadEngine", "Python output: ${DownloadLog.redact(line)}")
    // The engine itself couldn't start (its program or libraries refused by the
    // device: an x86 emulator translating ARM, a broken install): said so at the
    // end, not "No downloadable content found", which blamed the link.
    if (ENGINE_START_FAILURE.containsMatchIn(line)) run.enginesCouldntStart.set(true)
    DownloadLog.line(applicationContext, run.downloadId, line)
    run.checkScheduleWindow()

    // What the line reports — see EngineEventParser for every shape it understands.
    when (val event = EngineEventParser.parse(line)) {
        // Sized as a whole already (the listing's sizes, or the carousel's): an
        // engine's size is one file's then, and taking it put the card at "81.7 MB
        // of 14.1 MB", 100%, with five files to go (recorded). The carousel sends
        // its whole size once it knows it, the only one then.
        is EngineEvent.Size -> {
            val alreadySizedWhole = run.listedWhole.get() > 0L && run.downloadId in com.comfort.app.data.DownloadNotes.sizedWhole.value
            val unknownMultiPastFirst = run.totalItemsRef.get() <= 1 && run.savedCount.get() >= 1 &&
                run.downloadId !in com.comfort.app.data.DownloadNotes.sizedWhole.value && run.engine != DownloadEngine.INSTALOADER
            if (!alreadySizedWhole && !unknownMultiPastFirst) {
                // Instaloader's size is the remaining (pending) files of the post:
                // on a resumed download, add bytesSoFar so expectedBytes is the
                // whole download rather than only what's left (which pinned the bar at 100%).
                val wholeBytes = if (run.engine == DownloadEngine.INSTALOADER) {
                    com.comfort.app.data.DownloadNotes.setSizedWhole(run.downloadId, true)
                    run.bytesSoFar.get() + event.bytes
                } else {
                    event.bytes
                }
                run.dao.setExpectedBytes(run.downloadId, wholeBytes)
                run.expectedBytesRef.set(wholeBytes)
            }
        }
        // Engine-reported item count (Instaloader, browser carousel, yt-dlp playlist).
        // Also replaces an earlier upfront listing count if that listing saw fewer
        // items than the engine actually found (e.g. gallery-dl saw 1 cover slide
        // of a 5-slide Instagram carousel).
        is EngineEvent.Total -> {
            val currentTotal = run.totalItemsRef.get()
            if (currentTotal <= 0 || (run.entity?.itemFilter == null && event.count > currentTotal)) {
                run.dao.setTotalItems(run.downloadId, event.count)
                run.totalItemsRef.set(event.count)
            }
        }
        // Sent once per sub-file (a merge's separate audio track, or an audio-only
        // download's sole file) — see DownloadEntity.downloadingAudioTrack.
        is EngineEvent.Phase -> {
            run.downloadingAudio.set(event.isAudio)
            run.dao.setDownloadingAudioTrack(run.downloadId, event.isAudio)
        }
        // Same per-sub-file timing — see DownloadEntity.formatTags.
        is EngineEvent.Format -> {
            if (!run.downloadingAudio.get()) run.videoFormatTags.set(event.tags)
            run.dao.setFormatTags(run.downloadId, event.tags)
        }
        is EngineEvent.Progress -> {
            DownloadNotes.clear(run.downloadId)
            val nowMs = System.currentTimeMillis()
            run.lastProgressLineAt.set(nowMs)
            val prevBytes = run.currentFileBytesRef.getAndSet(event.downloadedBytes)
            // Only mark data as arriving when downloadedBytes actually moved,
            // so a 0-byte startup event or stalled ticker doesn't look active.
            val bytesMoved = event.downloadedBytes > 0L && event.downloadedBytes != prevBytes
            if (bytesMoved) {
                run.lastDataAt.set(nowMs)
            }
            // In a whole-sized multi-item download, yt-dlp downloading a video's
            // audio stream after its video stream resets downloadedBytes to 0 before
            // emitting File. Keep the finished stream's bytes until File arrives.
            if (run.downloadId in com.comfort.app.data.DownloadNotes.sizedWhole.value &&
                run.parallelInFlightBytes.get() == 0L &&
                run.currentEngine.get() != "browser" &&
                event.downloadedBytes < prevBytes
            ) {
                run.pendingStreamBytes.addAndGet(prevBytes)
            }
            val liveNow = run.heldBytes.get() + run.pendingStreamBytes.get() + event.downloadedBytes
            val totalNow = run.bytesSoFar.get() + liveNow
            // Sample NetSpeed right as progress arrives so the progress bar and
            // speed update in lockstep (even on 0.5 s ticks and the very first chunk).
            val speedMbs = if (run.netCounted) {
                val receiving = run.lastDataAt.get() > 0L && nowMs - run.lastDataAt.get() <= STALL_AFTER_MS
                (com.comfort.app.data.NetSpeed.report(run.downloadId, totalNow, receiving)
                    ?: run.measuredSpeedMbs.get()).also { run.measuredSpeedMbs.set(it) }
            } else {
                event.speedBytesPerSecond / (1024f * 1024f)
            }
            com.comfort.app.data.LiveProgress.bytes(run.dao, run.liveRun, liveNow, speedMbs)
            // The wrappers already throttle these to about one a second. This is
            // what moves the notification's bar during a single large file (the
            // other updateProgress call only fires once per finished file).
            DownloadNotifications.updateProgress(
                applicationContext, run.downloadId, run.liveTitle.get(), run.savedCount.get() + run.countAhead.get(), run.computeProgressPercent(),
                speedMbs = speedMbs, currentBytes = totalNow, expectedBytes = run.expectedBytesRef.get(),
            )
        }
        // Sent as soon as extraction finishes, so the card shows a real preview for
        // the whole transfer. IfAbsent: a resumed download keeps its thumbnail, and
        // the real local file still replaces it once it lands (singleItemDownload).
        is EngineEvent.Thumbnail -> run.dao.setThumbnailIfAbsent(run.downloadId, event.url)
        // Also sent before the first byte lands, so the card stops showing the
        // "Downloading from X" placeholder. gallery-dl has no such early hook — its
        // downloads rely on derivePosterCaptionTitle once a file lands instead.
        is EngineEvent.Title -> if (run.hasPlaceholderTitle && run.engineNamedTitle.compareAndSet(false, true)) {
            run.updateTitle(event.title)
        }
        // yt-dlp's info_dict metadata or Spotify's scraped metadata — see
        // DownloadEntity.artist/album/track.
        // With the artist and track known, a song's details and lyrics are looked up
        // now, while it downloads: a shared link (Instant) knew neither when the
        // download began, so the lookups waited for the file, and a SoundCloud song
        // took 18 s more to save (reported). Each start does nothing till both are
        // known, and only once.
        is EngineEvent.Artist -> {
            run.dao.setArtistIfAbsent(run.downloadId, event.artist)
            startSongLookups(run, named = true)
        }
        is EngineEvent.Album -> run.dao.setAlbumIfAbsent(run.downloadId, event.album)
        is EngineEvent.Track -> {
            run.dao.setTrackIfAbsent(run.downloadId, event.track)
            startSongLookups(run, named = true)
        }
        is EngineEvent.Duration -> songSeconds.compareAndSet(0, event.seconds)
        is EngineEvent.Item -> DownloadNotes.setItem(run.downloadId, event.title)
        is EngineEvent.Collection -> run.collectionName.compareAndSet(null, event.name)
        // First error wins, unless it's unusable garbage — or only an engine saying
        // the post isn't its kind (isNotItsKind), which a later engine's real error
        // replaces. When gallery-dl and a
        // yt-dlp fallback both fail, gallery-dl's message is normally the real cause
        // and yt-dlp's a symptom — except gallery-dl's raw HTML/CSS-blob
        // AbortExtraction (reproduced on Reddit), where yt-dlp's message ("Account
        // authentication is required") is the useful one. sanitizeErrorMessage
        // changing the text is the signal that the kept error is that garbage.
        is EngineEvent.Error -> {
            LIMIT_RESETS_AT.find(event.message)?.let { run.siteLimited.set(it.groupValues[1]) }
            run.lastErrorLine.getAndUpdate { current ->
                if (current == null || GalleryDlListing.sanitizeErrorMessage(current) != current || (isNotItsKind(current) && !isNotItsKind(event.message))) event.message else current
            }
            run.recordEngineError(event.message)
        }
        // gallery-dl's "no results" outcome is an info line, not an error. Captured
        // so it wins (first-wins) over a less relevant yt-dlp fallback error — a
        // tweet gallery-dl couldn't see used to show yt-dlp's "No video could be
        // found in this tweet" for a picture carousel.
        is EngineEvent.NoResults -> {
            run.recordEngineError(applicationContext.getString(R.string.no_content_found_at_this_link))
            run.lastErrorLine.getAndUpdate { current ->
                if (current == null || GalleryDlListing.sanitizeErrorMessage(current) != current || isNotItsKind(current)) {
                    applicationContext.getString(R.string.no_content_found_at_this_link_2)
                } else current
            }
        }
        // Listing-only progress text, and the engines' warnings/debug/status lines.
        is EngineEvent.RateLimited -> DownloadNotes.set(run.downloadId, applicationContext.getString(R.string.rate_limited_by_x_waiting_until, event.site, event.until))
        EngineEvent.SiteLimited -> run.siteLimited.compareAndSet(null, "")
        is EngineEvent.Status, EngineEvent.Ignored -> Unit
        // An extra command left out: on the card while it runs, and in the finished
        // or failed notice (each said once, though both engines may report it).
        is EngineEvent.Note -> {
            val text = ExtraCommandNotes.text(applicationContext, event)
            if (run.extraNotes.add(text)) DownloadNotes.set(run.downloadId, text)
        }
        is EngineEvent.File -> {
            DownloadNotes.clear(run.downloadId)
            try {
                var candidate = File(event.path)
                if (candidate.isAbsolute && candidate.isFile &&
                    candidate.canonicalPath.startsWith(run.stagingDir.canonicalPath + File.separator)
                ) {
                    // gallery-dl's own --download-archive isn't reliably updated
                    // before a pause/cancel interrupt can land, so a file we've
                    // already moved and counted can still get re-announced as "fresh"
                    // on a later resume. This is the actual source of truth for
                    // whether we've handled this exact file for this download before
                    // — a duplicate announcement is dropped here instead of being
                    // recounted and saved as a second copy.
                    val recordedName = candidate.name
                    val isNewFile = run.dao.recordDownloadedFile(DownloadedFileRecord(run.downloadId, recordedName)) != -1L
                    if (!isNewFile) {
                        candidate.delete()
                        return
                    }
                    candidate = postProcessMediaFile(run, candidate)
                    if (candidate.name != recordedName) {
                        run.recordedNames[candidate.name] = recordedName
                    }
                    event.uploadedAt?.let { run.uploadDates[candidate.absolutePath] = it * 1000 }
                    event.fullName?.let { full ->
                        val dotExt = if (candidate.extension.isEmpty()) "" else ".${candidate.extension}"
                        run.savedNames[candidate.nameWithoutExtension] = if (dotExt.isNotEmpty() && full.endsWith(dotExt)) full.dropLast(dotExt.length) else full.substringBeforeLast('.', full)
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
                        run.engine == DownloadEngine.SPOTIFY ||
                        (ext in AUDIO_OR_VIDEO_EXTENSIONS && isAudioOnlyContainer(candidate))
                    // Held back and saved with the rest when the download ends (see
                    // saveHeldFiles), so a carousel lands in the gallery all at once.
                    // Counted now, so progress still moves file by file.
                    run.lastDataAt.set(System.currentTimeMillis())
                    // Lyrics and subtitles are saved but aren't items of their own.
                    val count = if (com.comfort.app.data.DeletedFiles.isSidecarName(candidate.name)) run.savedCount.get() else run.savedCount.incrementAndGet()
                    run.heldFiles += Triple(candidate, isAudioFile, run.nextPosition())
                    // An engine reporting its progress (one that doesn't is measured by
                    // what's in staging, held files included).
                    if (run.lastProgressLineAt.get() > 0L) {
                        com.comfort.app.data.DownloadNotes.setHeld(run.downloadId, run.heldBytes.addAndGet(candidate.length()))
                        run.pendingStreamBytes.set(0)
                        val remaining = run.parallelInFlightBytes.get()
                        run.currentFileBytesRef.set(remaining)
                        com.comfort.app.data.LiveProgress.bytes(run.dao, run.liveRun, run.heldBytes.get() + remaining, run.measuredSpeedMbs.get())
                    }
                    // An album's songs are looked up as they come in, not when it ends.
                    if (isAudioFile && run.engine != DownloadEngine.GALLERY_DL) songArrived(run.downloadId, candidate)
                    val doneNow = count + run.countAhead.get()
                    if (run.totalItemsRef.get() > 0 && doneNow > run.totalItemsRef.get()) {
                        run.dao.setTotalItems(run.downloadId, doneNow)
                        run.totalItemsRef.set(doneNow)
                    }
                    run.dao.setDownloadedItems(run.downloadId, doneNow)
                    // A list's video saved, more to come: the engine reads the next
                    // one's page and waits on its server, seconds the card sat on
                    // the last one's full bar in. Cleared by its first bytes, so only
                    // for a video from an engine that reports them: after a picture
                    // (a carousel's, from gallery-dl, which reports none) it named the
                    // wrong thing and stayed until the download ended.
                    if (!isAudioFile && VideoSiteRouter.isVideoFilename(candidate.name) &&
                        run.lastProgressLineAt.get() > 0L && run.totalItemsRef.get() > count + run.countAhead.get()
                    ) {
                        DownloadNotes.set(run.downloadId, applicationContext.getString(R.string.preparing_next_video))
                    }
                    com.comfort.app.data.LiveProgress.speed(run.liveRun, run.measuredSpeedMbs.get())
                    DownloadNotifications.updateProgress(
                        applicationContext, run.downloadId, run.liveTitle.get(), count + run.countAhead.get(), run.computeProgressPercent(),
                        speedMbs = run.measuredSpeedMbs.get(), expectedBytes = run.expectedBytesRef.get(),
                    )
                    // A big download (a whole profile) saves in batches rather than
                    // filling the phone's storage with all of it first.
                    // A comic's chapter is held whole: its pages go into one .cbz.
                    val shouldSave = !run.comicMode && synchronized(run.heldFiles) {
                        run.heldFiles.size >= HOLD_MAX_FILES || run.heldFiles.sumOf { it.first.length() } >= HOLD_MAX_BYTES
                    }
                    if (shouldSave) {
                        saveHeldFiles(run)
                    }
                }
            } catch (e: Exception) {
                // A stop is passed on, not logged away as a bad line.
                if (e is CancellationException) throw e
                if (run.incognito || run.isPrivate) {
                    android.util.Log.e("DownloadEngine", "Failed to process engine output line", e)
                } else {
                    android.util.Log.e("DownloadEngine", "Failed to process output line: ${DownloadLog.redact(line)}", e)
                }
            }
        }
    }
}

internal suspend fun DownloadWorker.runStallWatchdog(run: DownloadRunContext) {
    // Prime NetSpeed's baseline byte counter immediately so the very first
    // progress update (~0.5 s later) reports real speed instead of 0.
    com.comfort.app.data.NetSpeed.prime()
    // When the network went away (0: it's there), for the check below.
    var networkLostAt = 0L
    var previousTotal = run.bytesSoFar.get()
    var previousAt = System.currentTimeMillis()
    var smoothed = 0f
    var zeroed = false
    while (true) {
        kotlinx.coroutines.delay(1_000)
        run.checkScheduleWindow()
        val now = System.currentTimeMillis()
        // A blink in the connection used to stop the whole job (WorkManager's
        // network condition); now the engines ride it out with their retries.
        // Gone for longer than NETWORK_GRACE_MS, or Wi-Fi only on with mobile
        // data taking over (which would download over it), back to waiting.
        when (com.comfort.app.util.downloadNetwork(applicationContext)) {
            com.comfort.app.util.DownloadNetwork.OK -> networkLostAt = 0L
            com.comfort.app.util.DownloadNetwork.NONE -> {
                run.networkInterrupted.set(true)
                if (networkLostAt == 0L) networkLostAt = now
                if (now - networkLostAt > NETWORK_GRACE_MS && run.networkWaitRequested.compareAndSet(false, true)) {
                    DownloadLog.line(applicationContext, run.downloadId, "no network for ${NETWORK_GRACE_MS / 1000}s: waiting for it")
                    DownloadDispatcher.waitForNetwork(applicationContext, run.downloadId)
                }
            }
            com.comfort.app.util.DownloadNetwork.METERED_ONLY -> {
                run.networkInterrupted.set(true)
                if (run.networkWaitRequested.compareAndSet(false, true)) {
                    DownloadLog.line(applicationContext, run.downloadId, "Wi-Fi only, now on mobile data: waiting for Wi-Fi")
                    DownloadDispatcher.waitForNetwork(applicationContext, run.downloadId)
                }
            }
        }
        val engineReporting = run.lastProgressLineAt.get() > 0L
        // With the held files (as LiveProgress.bytes has them): left out, each one
        // saved (moved into bytesSoFar) counted as received in a moment, its
        // size the download's speed share with nothing coming in.
        val staged = if (engineReporting) run.heldBytes.get() + run.pendingStreamBytes.get() + run.currentFileBytesRef.get() else runCatching {
            run.stagingDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
        val total = run.bytesSoFar.get() + staged
        if (total > previousTotal) run.lastDataAt.set(now)
        // The real speed (NetSpeed): what the app is receiving, this download's
        // part of it. Null where Android doesn't count it: the engine's own
        // numbers then, as before. Only counts as receiving once this run has
        // actually seen new bytes (lastDataAt > 0), so a resumed download
        // doesn't borrow another download's speed while still fetching info.
        val lastData = run.lastDataAt.get()
        val receiving = lastData > 0L && now - lastData <= STALL_AFTER_MS
        val netSpeed = com.comfort.app.data.NetSpeed.report(run.downloadId, total, receiving)
        if (netSpeed != null) {
            run.measuredSpeedMbs.set(netSpeed)
            com.comfort.app.data.LiveProgress.speed(run.liveRun, netSpeed)
            if (!engineReporting && staged != run.currentFileBytesRef.get()) {
                // Progress for the engines that only announce finished files.
                run.currentFileBytesRef.set(staged)
                com.comfort.app.data.LiveProgress.bytes(run.dao, run.liveRun, staged, netSpeed)
            }
            if (receiving && !engineReporting) {
                DownloadNotifications.updateProgress(
                    applicationContext, run.downloadId, run.liveTitle.get(), run.savedCount.get() + run.countAhead.get(), run.computeProgressPercent(),
                    speedMbs = netSpeed, currentBytes = total, expectedBytes = run.expectedBytesRef.get(),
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
            if (staged != run.currentFileBytesRef.get()) {
                run.currentFileBytesRef.set(staged)
                com.comfort.app.data.LiveProgress.bytes(run.dao, run.liveRun, staged, smoothed)
            }
            if (lastData == 0L || now - lastData > STALL_AFTER_MS || smoothed <= 0f) {
                smoothed = 0f
                run.measuredSpeedMbs.set(0f)
                if (!zeroed) com.comfort.app.data.LiveProgress.speed(run.liveRun, 0f)
                zeroed = true
            } else {
                zeroed = false
                run.measuredSpeedMbs.set(smoothed)
                com.comfort.app.data.LiveProgress.speed(run.liveRun, smoothed)
                DownloadNotifications.updateProgress(
                    applicationContext, run.downloadId, run.liveTitle.get(), run.savedCount.get() + run.countAhead.get(), run.computeProgressPercent(),
                    speedMbs = smoothed, currentBytes = total, expectedBytes = run.expectedBytesRef.get(),
                )
            }
        } else if (engineReporting) {
            val stalled = lastData == 0L || now - lastData > STALL_AFTER_MS
            if (stalled && !zeroed) com.comfort.app.data.LiveProgress.speed(run.liveRun, 0f)
            zeroed = stalled
        }
        previousTotal = total
        previousAt = now
    }
}

private fun truncateUtf8Bytes(text: String, maxBytes: Int): String {
    if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
    val out = StringBuilder()
    var used = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val charCount = Character.charCount(cp)
        val bytes = when {
            cp <= 0x7F -> 1
            cp <= 0x7FF -> 2
            cp <= 0xFFFF -> 3
            else -> 4
        }
        if (used + bytes > maxBytes) break
        out.appendCodePoint(cp)
        used += bytes
        i += charCount
    }
    return out.toString().trimEnd(' ', '-', '_', '.')
}

internal suspend fun DownloadWorker.runInstagramBrowserCarousel(
    run: DownloadRunContext,
    browserExtracted: BackgroundBrowserExtractor.ExtractedMedia,
    cb: suspend (String) -> Unit,
) = kotlinx.coroutines.coroutineScope {
    fun emit(obj: org.json.JSONObject) = "${EngineEventParser.MARK}${obj}"
    // The ones picked in the preview's picker, if some were.
    val picked = pickedSlides(run.entity?.itemFilter)
    val slides = browserExtracted.carouselSlides.filterIndexed { i, _ -> picked == null || (i + 1) in picked }
    // Each one's number in the post, for its own settings (itemOwnSettings).
    val slideNums = browserExtracted.carouselSlides.indices.filter { picked == null || (it + 1) in picked }.map { it + 1 }
    // The card's bar goes by bytes against the slides' sizes (sent below):
    // by whole pictures, on a slow network it sat empty for minutes ("0 of
    // 4") with a slide or two well on their way.
    val uploader = browserExtracted.uploader.ifBlank { "instagram" }
    val rawTitle = browserExtracted.description.ifBlank { browserExtracted.pageTitle }.ifBlank { "Instagram" }
    val displayTitle = browserExtracted.pageTitle.ifBlank { rawTitle.replace(Regex("""\s+"""), " ").trim().take(120) }
    if (browserExtracted.uploader.isNotBlank()) {
        cb(emit(org.json.JSONObject().put("type", "artist").put("artist", uploader)))
    }
    if (displayTitle.isNotBlank()) {
        cb(emit(org.json.JSONObject().put("type", "title").put("title", "$uploader - $displayTitle")))
    }
    val maxBaseBytes = if (GalleryDlPreferences.isTrimFilenames(applicationContext)) 140 else 150
    val safeBase = truncateUtf8Bytes(
        "$uploader - $rawTitle"
            .replace(Regex("""[\\/:*?"<>|\r\n]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim(),
        maxBaseBytes,
    ).ifBlank { "instagram" }
    val cm = android.webkit.CookieManager.getInstance()
    val proxy = EngineProbe.proxyFor(GalleryDlPreferences.getEffectiveProxyUrl(applicationContext))
        ?: throw java.io.IOException("Proxy unsupported for direct HTTP carousel download")
    fun open(url: String, isVideo: Boolean = false, method: String = "GET", connectMs: Int = 15_000, readMs: Int = 30_000): java.net.HttpURLConnection {
        var current = java.net.URL(url)
        repeat(6) {
            if (!current.protocol.equals("https", ignoreCase = true) && !current.protocol.equals("http", ignoreCase = true)) {
                throw java.io.IOException("Unsupported scheme")
            }
            val conn = (current.openConnection(proxy) as java.net.HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectMs
                readTimeout = readMs
                instanceFollowRedirects = false
                if (browserExtracted.userAgent.isNotBlank()) setRequestProperty("User-Agent", browserExtracted.userAgent)
                setRequestProperty("Accept", if (isVideo) "*/*" else "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                setRequestProperty("Referer", "https://www.instagram.com/")
                setRequestProperty("Sec-Fetch-Site", "cross-site")
                setRequestProperty("Sec-Fetch-Mode", "no-cors")
                setRequestProperty("Sec-Fetch-Dest", if (isVideo) "video" else "image")
                val host = current.host.lowercase()
                val isSignedCdn = host.endsWith("cdninstagram.com") || host.endsWith("fbcdn.net")
                val isInstagramHost = host == "instagram.com" || host.endsWith(".instagram.com")
                if (!isSignedCdn && isInstagramHost) {
                    cm.getCookie(current.toString())?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Cookie", it) }
                }
            }
            if (conn.responseCode !in 300..399) return conn
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            val next = location?.let { runCatching { java.net.URL(current, it) }.getOrNull() }
                ?.takeIf { it.protocol.equals("https", ignoreCase = true) }
                ?: throw java.io.IOException("Bad redirect")
            current = next
        }
        throw java.io.IOException("Too many redirects")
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
            val doneCount = run.savedCount.get() + run.countAhead.get()
            val itemFraction = if (slides.size > 1) doneCount.toFloat() / slides.size else 0f
            val byteFraction = if (totalBytes > 0L) {
                (run.bytesSoFar.get() + run.heldBytes.get() + unsaved()).toFloat() / totalBytes
            } else 0f
            // Only switch from item-count mode to whole-bytes mode if it
            // won't yank the bar backwards mid-carousel.
            if (doneCount == 0 || byteFraction >= itemFraction) {
                com.comfort.app.data.DownloadNotes.setSizedWhole(run.downloadId, true)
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
    // have been the cover). All reads/writes of saved[], finished[], and
    // reported are guarded by reportLock so concurrent slide coroutines
    // never race on array visibility.
    val saved = arrayOfNulls<File>(slides.size)
    val finished = BooleanArray(slides.size)
    var reported = 0
    val reportLock = kotlinx.coroutines.sync.Mutex()
    suspend fun reportReadyLocked() {
        while (reported < slides.size && finished[reported]) {
            saved[reported]?.let { outFile ->
                slideNums.getOrNull(reported)?.let { run.slideOfFile[outFile.absolutePath] = it }
                run.countAhead.decrementAndGet()
                // Capture size and move it out of inFlight BEFORE cb(file):
                // cb(file) may trim/GIF/save and delete outFile (so
                // outFile.length() would read 0 afterward), and needs the
                // remaining parallel slide bytes to avoid dipping the bar.
                val slideSize = outFile.length()
                val remainingInFlight = inFlight.addAndGet(-slideSize).coerceAtLeast(0L)
                run.parallelInFlightBytes.set(remainingInFlight)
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
    try {
        kotlinx.coroutines.coroutineScope {
            slides.forEachIndexed { idx, slide ->
                launch(kotlinx.coroutines.Dispatchers.IO) {
                    val bytes = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                        runCatching {
                            val conn = open(slide.url, isVideo = slide.isVideo, method = "HEAD", connectMs = 15_000, readMs = 15_000)
                            try { if (conn.responseCode in 200..299) conn.contentLengthLong else -1L } finally { conn.disconnect() }
                        }.getOrDefault(-1L)
                    } ?: -1L
                    reportLock.withLock { sizeKnown(idx, bytes) }
                }
            }
            val alreadyDownloaded = run.dao.downloadedFileNames(run.downloadId).toSet()
            slides.forEachIndexed { idx, slide ->
                launch {
                    gate.withPermit {
                        CAROUSEL_SLOTS.withPermit {
                            if (isStopped) return@withPermit
                            val ext = if (slide.isVideo) "mp4" else {
                                val path = android.net.Uri.parse(slide.url).path.orEmpty().lowercase()
                                when {
                                    path.endsWith(".png") -> "png"
                                    path.endsWith(".webp") -> "webp"
                                    else -> "jpg"
                                }
                            }
                            val outFile = File(run.stagingDir, "${safeBase}_${String.format(java.util.Locale.US, "%02d", idx + 1)}.$ext")
                            // On resume, skip slides already saved by an earlier run so
                            // they aren't re-downloaded or temporarily double-counted.
                            if (outFile.name in alreadyDownloaded) {
                                reportLock.withLock {
                                    finished[idx] = true
                                    reportReadyLocked()
                                }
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
                                        val conn = open(slide.url, isVideo = slide.isVideo, method = "GET", connectMs = 15_000, readMs = 30_000)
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
                                DownloadLog.line(applicationContext, run.downloadId, "Instagram: slide ${idx + 1} of ${slides.size}, try $attempt failed (${why.ifBlank { "empty" }}) after ${(android.os.SystemClock.elapsedRealtime() - slideStart) / 1000}s")
                                outFile.delete()
                                if (attempt < 3) kotlinx.coroutines.delay(attempt * 1_000L)
                            }
                            val savedBytes = if (ok) outFile.length() else 0L
                            reportLock.withLock {
                                if (ok) {
                                    run.countAhead.incrementAndGet()
                                    saved[idx] = outFile
                                } else {
                                    inFlight.addAndGet(-outFile.length().coerceAtLeast(0L))
                                    outFile.delete()
                                    // An error, so the download ends as "N of M couldn't be
                                    // downloaded" (with Download missing), not as all of it.
                                    if (!isStopped) {
                                        cb(emit(org.json.JSONObject().put("type", "error").put("message", "Slide ${idx + 1} of ${slides.size} couldn't be downloaded ($lastWhy)")))
                                    }
                                }
                                finished[idx] = true
                                reportReadyLocked()
                                if (ok) {
                                    val done = run.savedCount.get() + run.countAhead.get()
                                    run.dao.setDownloadedItems(run.downloadId, done)
                                    DownloadNotifications.updateProgress(
                                        applicationContext, run.downloadId, run.liveTitle.get(), done, run.computeProgressPercent(),
                                        speedMbs = run.measuredSpeedMbs.get(), expectedBytes = run.expectedBytesRef.get(),
                                    )
                                }
                            }
                            DownloadLog.line(applicationContext, run.downloadId, "Instagram: slide ${idx + 1} of ${slides.size} ${if (ok) "saved (${savedBytes / 1024} KB)" else "not saved"} in ${(android.os.SystemClock.elapsedRealtime() - slideStart) / 1000}s")
                        }
                    }
                }
            }
        }
    } finally {
        ticker.cancel()
        run.parallelInFlightBytes.set(0L)
        // If paused/cancelled while out-of-order slides were still
        // waiting in countAhead (never handed over or saved), roll
        // the DB count back to what was actually saved.
        if (run.countAhead.getAndSet(0) > 0) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                run.dao.setDownloadedItems(run.downloadId, run.savedCount.get())
            }
        }
    }
    cb(emit(org.json.JSONObject().put("type", "exit").put("status", "Done")))
}

internal suspend fun DownloadWorker.runDownloadEngines(
    run: DownloadRunContext,
    effectiveUrl: String,
    effectiveEntity: com.comfort.app.data.DownloadEntity?,
    cookiesArg: String,
    browserExtracted: BackgroundBrowserExtractor.ExtractedMedia?,
    instaloaderOnly: Boolean,
    engineOverride: DownloadEngine?,
    engineChoice: EngineChoice,
    hasVideoItem: Boolean,
    onlyVideos: Boolean,
    listingTimedOut: Boolean,
    hasImageItem: Boolean,
    listingAlongside: Boolean,
    fromListing: suspend (List<com.comfort.app.util.GalleryItem>) -> Unit,
): EngineCommands {
    // Set when that listing starts (inside the engines' scope below); the plan asks it.
    val alongsideListing = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Deferred<Boolean>?>(null)

    // Each engine's command line, from this download's own choices and the Settings.
    fun commandsFor(forEntity: com.comfort.app.data.DownloadEntity?) = EngineCommands(
        applicationContext, forEntity, effectiveUrl, run.downloadId,
        if (browserExtracted != null) DownloadEngine.YT_DLP else run.engine,
        run.stagingDir, cookiesArg, run.overrideTitle, run.overrideArtist,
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
        run.attemptedEngines.add(engine)
        return { line ->
            run.currentEngine.set(engine)
            handleEngineOutputLine(run, line)
        }
    }

    val savedSoFar = run.savedCount
    val executor = object : EngineExecutor {
        override suspend fun run(engine: DownloadEngine, excludeVideo: Boolean) {
            // Reset per-engine progress flags so a second engine (e.g. Instaloader
            // after yt-dlp) is measured properly instead of inheriting yt-dlp's flag.
            run.lastProgressLineAt.set(0L)
            run.pendingStreamBytes.set(0L)
            val command = commands.forEngine(engine, excludeVideo)
            if (!run.comicMode) {
                PythonRuntime.run(applicationContext, command.script, command.args, callbackFor(command.label))
                return
            }
            // A comic: its Cancel stops the engine here, and the pages so far are packed.
            kotlinx.coroutines.coroutineScope {
                val job = launch { PythonRuntime.run(applicationContext, command.script, command.args, callbackFor(command.label)) }
                val watch = launch {
                    com.comfort.app.data.ComicFinish.requested.first { run.downloadId in it }
                    DownloadLog.line(applicationContext, run.downloadId, "cancelled: packing the pages so far")
                    job.cancel()
                }
                job.join()
                watch.cancel()
            }
        }
        // A live, no-network check against the bundled engines (EngineProbe) — only a
        // gallery-dl-routed plan asks, to skip a gallery-dl attempt that can't work.
        override suspend fun probe() = EngineProbe.probeBoth(applicationContext, run.url)
        override val savedCount: Int get() = savedSoFar.get() - savedBeforeRun
        // A comic asked to finish early runs no further engine either.
        override val isStopped: Boolean get() = this@runDownloadEngines.isStopped || com.comfort.app.data.ComicFinish.isRequested(run.downloadId)
        override fun fail(message: Int) {
            val text = applicationContext.getString(message)
            run.lastErrorLine.compareAndSet(null, text)
            run.recordEngineError(text)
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
        run.engine,
        classicEngine = VideoSiteRouter.classify(run.url),
        supplementVideo = hasVideoItem || VideoSiteRouter.alwaysSupplementsVideo(run.url),
        onlyVideos = onlyVideos,
        listingTimedOut = listingTimedOut,
        choice = engineChoice,
        hasImageItem = hasImageItem,
        galleryDlOnly = VideoSiteRouter.isGalleryDlOnly(run.url),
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
        if (listingAlongside && browserExtracted == null) {
            alongsideListing.set(async {
                val listed = withTimeoutOrNull(LISTING_CAP_MS) { GalleryDlListing.listItems(applicationContext, run.url) }
                    ?.items.orEmpty()
                if ((run.entity?.totalItems ?: 0) <= 0 && listed.isNotEmpty() && listed.size < GalleryDlListing.MAX_ITEMS) {
                    run.dao.setTotalItems(run.downloadId, listed.size)
                    run.totalItemsRef.set(listed.size)
                }
                fromListing(listed)
                if (run.listedWhole.get() > 0L) run.expectedBytesRef.set(run.listedWhole.get())
                listed.any { item -> item.filename?.let(VideoSiteRouter::isVideoFilename) != true }
            })
        }
        val stallWatchdog = launch { runStallWatchdog(run) }
        try {
            var executeCompleted = false
            try {
                val carouselProxy = EngineProbe.proxyFor(GalleryDlPreferences.getEffectiveProxyUrl(applicationContext))
                if (browserExtracted != null && browserExtracted.carouselSlides.size > 1 && carouselProxy != null) {
                    runInstagramBrowserCarousel(run, browserExtracted, callbackFor("browser"))
                } else {
                    // Items with settings of their own each run alone, after the rest
                    // (ItemOverrides.passes); otherwise one run, as always.
                    val runs = effectiveEntity?.let { com.comfort.app.data.ItemOverrides.passes(it) }
                    if (runs == null) {
                        plan.execute(executor)
                    } else {
                        for ((i, pass) in runs.withIndex()) {
                            if (isStopped) break
                            DownloadLog.line(applicationContext, run.downloadId, "run ${i + 1} of ${runs.size}: ${pass.itemFilter} (${pass.videoQuality ?: "quality from Settings"}, ${pass.outputFormat ?: "format from Settings"})")
                            commands = commandsFor(pass)
                            run.passGif.set(pass.outputFormat == com.comfort.app.data.OutputFormat.GIF.name)
                            savedBeforeRun = savedSoFar.get()
                            plan.execute(executor)
                        }
                    }
                }
                executeCompleted = true
            } finally {
                DownloadNotes.clear(run.downloadId)
                // A comic that ran to the end is packed below, after the staging sweep;
                // stopped part-way (a pause, a cancel, or an unexpected error), its pages
                // are saved as they are so they aren't lost on retry.
                if (!(run.comicMode && !isStopped && executeCompleted)) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { saveHeldFiles(run) }
                }
            }
        } finally {
            alongsideListing.get()?.cancel()
            stallWatchdog.cancel()
            com.comfort.app.data.NetSpeed.leave(run.downloadId)
            // How far it got, for the paused card and the next run (see LiveProgress).
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { com.comfort.app.data.LiveProgress.flush(run.dao, run.liveRun) }
            }
        }
    }
    return commands
}
