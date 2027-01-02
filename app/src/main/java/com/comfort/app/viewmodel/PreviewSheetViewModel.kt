package com.comfort.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.ui.main.cleanArtistName
import com.comfort.app.ui.main.cleanTrackTitle
import com.comfort.app.util.GalleryDlListing
import com.comfort.app.util.PreviewInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit

/** The download preview sheet's data for one link: the listing pass's [preview], its live
 * [status] text, which items are selected, the editable song title/artist, and whether the
 * current selection was already downloaded. Created per sheet (DownloadPreviewSheet scopes it to
 * its own composition), so every opening starts fresh, as before. The sheet's own UI state — its
 * slide-in state, which sub-screen is showing — stays in the composable. */
class PreviewSheetViewModel(
    application: Application,
    val url: String,
    /** Already fetched by whoever opened the sheet (LinkRouterViewModel's yt-dlp fallback). */
    preloaded: PreviewInfo? = null,
) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()

    private val _preview = MutableStateFlow<PreviewInfo?>(null)
    /** Everything the listing pass found — the same pass the share picker uses. */
    val preview: StateFlow<PreviewInfo?> = _preview.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Live text from the listing ("Fetching info…", "Found 40 tracks…") while [loading]; null
     * falls back to "Loading…". */
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    /** Selected items of a multi-item listing — 1-based TrackPreview.num, seeded to every item
     * when the listing arrives. */
    private val _selectedNums = MutableStateFlow<Set<Int>>(emptySet())
    val selectedNums: StateFlow<Set<Int>> = _selectedNums.asStateFlow()

    /** A YouTube channel: listed a page at a time, newest first, with nothing checked to start —
     * a channel has hundreds of videos, and one tap on Download queued all of them. */
    val isChannel: Boolean = com.comfort.app.data.VideoSiteRouter.isYouTubeChannel(url)

    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    /** "num in {1,3,4}" (the app-wide item-filter syntax), or null for "everything" — no list, or
     * nothing deselected. Never "everything" for a channel: only part of it is listed, and
     * "everything" would download the whole channel, not the checked videos. */
    val itemFilter: StateFlow<String?> = combine(_preview, _selectedNums) { preview, selected ->
        val tracks = preview?.tracks.orEmpty()
        if (tracks.isEmpty() || (!isChannel && selected.size == tracks.size)) null
        else "num in {${selected.sorted().joinToString(",")}}"
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Whether this link — with the current selection — is already queued, running or finished:
     * the Download button reads "Redownload" then. Re-checked when the selection changes, since a
     * subset and the whole album are different downloads. */
    private val _isDuplicate = MutableStateFlow(false)
    val isDuplicate: StateFlow<Boolean> = _isDuplicate.asStateFlow()

    // A song's editable title/artist, seeded once from the listing (cleaned of upload clutter), so a
    // user's edit is never overwritten by a later preview update.
    private val _editedTitle = MutableStateFlow<String?>(null)
    val editedTitle: StateFlow<String?> = _editedTitle.asStateFlow()
    private val _editedArtist = MutableStateFlow<String?>(null)
    val editedArtist: StateFlow<String?> = _editedArtist.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                val result = preloaded ?: GalleryDlListing.fetchPreviewInfo(
                    context, url, onStatus = { _status.value = it },
                    limit = if (isChannel) CHANNEL_PAGE else null,
                )
                _preview.value = result
                // One video whose length the listing didn't give (an Instagram post from the app's
                // browser): read from the file's own header, so the sheet can offer a GIF.
                result?.takeIf { it.durationMs == null && it.tracks.isEmpty() }?.streamUrls?.singleOrNull()
                    ?.takeIf { it.startsWith("http") && !it.contains(".m3u8") && !it.contains(".mpd") }
                    ?.let { stream ->
                        launch {
                            streamDurationMs(stream)?.let { d -> _preview.update { it?.copy(durationMs = it.durationMs ?: d) } }
                        }
                    }
                // The same for a short list's videos (an Instagram carousel's give none): a few at a time.
                result?.tracks?.takeIf { it.size in 2..MAX_LENGTH_LOOKUPS }
                    ?.filter { it.durationMs == null && it.isVideo == true && it.streamUrl?.startsWith("http") == true }
                    ?.let { unknown ->
                        val slots = kotlinx.coroutines.sync.Semaphore(3)
                        unknown.forEach { track ->
                            launch {
                                val d = slots.withPermit { streamDurationMs(track.streamUrl!!) } ?: return@launch
                                _preview.update { p ->
                                    p?.copy(tracks = p.tracks.map { if (it.num == track.num && it.durationMs == null) it.copy(durationMs = d) else it })
                                }
                            }
                        }
                    }
                if (!isChannel) {
                    result?.tracks?.takeIf { it.isNotEmpty() }?.let { tracks -> _selectedNums.value = tracks.map { it.num }.toSet() }
                }
                if (_editedTitle.value == null) result?.title?.let { _editedTitle.value = cleanTrackTitle(it).trim() }
                if (_editedArtist.value == null) result?.artist?.let { _editedArtist.value = cleanArtistName(it).trim() }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _status.value = context.getString(com.comfort.app.R.string.failed_to_load_preview)
            } finally {
                _loading.value = false
            }
        }
        viewModelScope.launch {
            itemFilter.collectLatest { filter ->
                try {
                    _isDuplicate.value = DownloadDispatcher.isDuplicate(context, url, filter)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _isDuplicate.value = false
                }
            }
        }
    }

    /** The next [CHANNEL_PAGE] of a channel's videos, or all the rest ([all]). The list is fetched
     * again from the top (a flat listing, so mostly paging through YouTube's list); what's checked
     * stays checked by each video's link, and the new ones come in unchecked. By number, a video
     * uploaded in between moved every number by one, and the checks onto the videos next to them. */
    fun loadMore(all: Boolean) {
        val current = _preview.value ?: return
        if (_loadingMore.value || !current.hasMore) return
        _loadingMore.value = true
        viewModelScope.launch {
            try {
                val more = GalleryDlListing.fetchPreviewInfo(
                    context, url,
                    limit = if (all) null else current.tracks.size + CHANNEL_PAGE,
                )
                // A failed fetch keeps what's shown (and the button, to try again).
                if (more != null && more.errorMessage == null && more.tracks.size >= current.tracks.size) {
                    val oldKeys = current.tracks.associate { it.num to it.key }
                    if (current.tracks.all { it.key != null } && more.tracks.all { it.key != null }) {
                        val checked = _selectedNums.value.mapNotNullTo(HashSet()) { oldKeys[it] }
                        _selectedNums.value = more.tracks.filter { it.key in checked }.mapTo(HashSet()) { it.num }
                    }
                    _preview.value = more.copy(hasMore = if (all) false else more.hasMore && more.tracks.size > current.tracks.size)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                _loadingMore.value = false
            }
        }
    }

    /** Each of [nums]' sizes per quality (and its length, when the list gave none), looked up from
     * its own page when the list didn't give them (a YouTube list), a few at a time, each once:
     * for the Queue card's "10 MB of 30 MB". Only for a short selection: a whole channel would be
     * a lookup per video. */
    fun lookUpSizes(nums: Set<Int>) {
        if (nums.size !in 2..MAX_LENGTH_LOOKUPS) return
        val tracks = _preview.value?.tracks ?: return
        tracks.filter { it.num in nums && it.num !in sizesLookedUp && it.sizesByQuality.isEmpty() && it.key?.startsWith("http") == true }
            .forEach { track ->
                sizesLookedUp += track.num
                viewModelScope.launch {
                    val info = sizeSlots.withPermit {
                        runCatching {
                            kotlinx.coroutines.withTimeoutOrNull(45_000L) { GalleryDlListing.fetchPreviewInfo(context, track.key!!, ytDlpOnly = true) }
                        }.getOrNull()
                    } ?: return@launch
                    if (info.sizesByQuality.isEmpty()) return@launch
                    _preview.update { p ->
                        p?.copy(tracks = p.tracks.map {
                            if (it.num == track.num) it.copy(sizesByQuality = info.sizesByQuality, durationMs = it.durationMs ?: info.durationMs) else it
                        })
                    }
                }
            }
    }
    private val sizesLookedUp = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
    private val sizeSlots = kotlinx.coroutines.sync.Semaphore(3)

    fun toggleItem(num: Int) {
        if (num <= 0) return
        _selectedNums.update { current -> if (num in current) current - num else current + num }
    }

    fun toggleAll() {
        val tracks = _preview.value?.tracks.orEmpty()
        _selectedNums.update { current -> if (current.size == tracks.size) emptySet() else tracks.map { it.num }.toSet() }
    }

    private companion object {
        /** How many of a channel's videos a page lists. */
        const val CHANNEL_PAGE = 50
        /** The longest list whose videos' lengths are looked up from their files. */
        private const val MAX_LENGTH_LOOKUPS = 20
    }

    fun setEditedTitle(title: String) { _editedTitle.value = title }
    fun setEditedArtist(artist: String) { _editedArtist.value = artist }

    /** [url]'s video length from its header, or null in 8 seconds or on failure. Android's reader
     * first; for a file it returns nothing for (X's GIFs), the MP4 header read directly. */
    private suspend fun streamDurationMs(url: String): Long? = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
        kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<Application>()
            val hasProxy = com.comfort.app.data.GalleryDlPreferences.getEffectiveProxyUrl(app).isNotBlank()
            val fromRetriever = if (hasProxy) {
                // MediaMetadataRetriever bypasses app-configured proxies, so skip it when a proxy is active.
                null
            } else {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(url, emptyMap())
                    retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }
                } catch (e: Exception) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
            }
            fromRetriever ?: com.comfort.app.util.Mp4Duration.fromUrl(app, url)
        }
    }
}
