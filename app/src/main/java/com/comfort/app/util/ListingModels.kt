package com.comfort.app.util

import com.comfort.app.data.AudioTrack
import com.comfort.app.data.SubtitleTrack
import com.comfort.app.data.VideoSiteRouter

/** One file discovered while enumerating a URL, without downloading it. [num] is gallery-dl's own
 * "num" keyword (or, for the yt-dlp path, a locally synthesized 1-based sequence) — real download
 * selection depends on it matching gallery-dl's own numbering exactly (see SharePickerScreen's
 * "num in {...}" --filter string), so it's NOT safe to use as a Compose list key on its own: it's
 * only guaranteed unique *within one source's own file sequence*, not across a combined listing
 * that spans several separate posts (a subreddit-index URL like reddit.com/r/pics/top/, for
 * instance) — reproduced live as a hard crash ("Key "0" was already used") the moment two different
 * posts' items both happened to be numbered 0. [listIndex] is this item's actual position in the
 * combined list — always unique regardless of what gallery-dl's own numbering does — kept as a
 * separate field precisely so nothing downstream is tempted to reuse [num] for identity again. */
/** [sizeBytes]: the file's size when the listing reported one — gallery-dl and Instaloader listings
 * get it from the media server (the wrappers' "filesize"); null when it didn't answer. */
data class GalleryItem(
    val num: Int, val url: String, val filename: String?, val title: String?, val listIndex: Int, val sizeBytes: Long? = null,
    /** A video item's size per quality chip ("P720|mkv" — see PreviewInfo.sizesByQuality), from the
     * yt-dlp lookup that also fetches its thumbnail (enrichVideoThumbnails); empty otherwise. */
    val sizesByQuality: Map<String, Long> = emptyMap(),
    /** Who posted it — the preview card's line under the title. */
    val uploader: String? = null,
    /** A video item's own stream and length, from the same yt-dlp lookup: what the Trim screen
     * plays. [url] can't be: for a video it's swapped for the thumbnail (enrichVideoThumbnails),
     * and the Trim player was handed that picture, so it never played. */
    val streamUrls: List<String> = emptyList(),
    val durationMs: Long? = null,
)

/** What the download preview sheet shows about a link before committing to downloading it. Every
 * field is independently optional — extractors vary a lot in what they populate, and a missing
 * title or thumbnail is a cosmetic gap in the card, not a reason to refuse the download. */
data class PreviewInfo(
    val title: String?,
    val uploader: String?,
    val thumbnail: String?,
    /** Bytes, from yt-dlp's own filesize/filesize_approx. Null when the extractor doesn't report
     * either - common enough that the preview card just omits the size rather than guessing. */
    val filesizeBytes: Long?,
    /** What each quality chip would download, keyed "<VideoQuality name>|<extension>" ("P720|mkv")
     * — yt_dlp_wrapper.py list_info's sizes_by_quality. Empty when yt-dlp didn't report sizes
     * (or for anything it didn't list); [filesizeBytes] is the best format's size. */
    val sizesByQuality: Map<String, Long> = emptyMap(),
    val durationMs: Long?,
    val streamUrls: List<String>,
    /** Real track artist/album, for the download preview sheet's own song-styled card — populated
     * by both yt_dlp_wrapper.py's and spotify_wrapper.py's list_info() (see their own doc
     * comments). Null for anything that isn't a song, and often null for [album] even on a real
     * song (a plain YouTube video, or a bare Spotify track link — see spotify_wrapper.py's own
     * top comment on that specific gap). */
    val artist: String? = null,
    val album: String? = null,
    /** Every track of a Spotify album/playlist link, in resolution order — empty for a single-item
     * link. [TrackPreview.num] is the same 1-based position the rest of the app's
     * "num in {...}" item-filter format already means (see DownloadEntity.itemFilter's own doc
     * comment) and the same order spotify_wrapper.py's download() resolves its own track_ids in,
     * so a UI-built filter string from these nums lines up with the real download without any
     * translation. */
    val tracks: List<TrackPreview> = emptyList(),
    /** The album/playlist itself (not any one track) — from spotify_wrapper.py's own
     * "collection_*" fields, null for a single-item link. */
    val collectionTitle: String? = null,
    val collectionArtist: String? = null,
    val collectionThumbnail: String? = null,
    /** The listing stopped at the limit it was asked for: there's more of it to load. */
    val hasMore: Boolean = false,
    /** A video's audio tracks when it has dubs (original first); empty for one track. */
    val audioTracks: List<AudioTrack> = emptyList(),
    /** The video's subtitle tracks (uploaded first, then its auto-generated captions). */
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    /** The video's own language, when the site says (what "orig" in the subtitle setting means). */
    val language: String? = null,
    /** The site can machine-translate its captions into other languages (YouTube). */
    val subtitleTranslations: Boolean = false,
    /** Set when preview extraction failed or timed out so callers can show the error state. */
    val errorMessage: String? = null,
    /** True when preview extraction exceeded `GalleryDlListing.SHEET_LISTING_CAP_MS`. */
    val timedOut: Boolean = false,
) {
    companion object {
        fun error(message: String, timedOut: Boolean = false) = PreviewInfo(
            title = null,
            uploader = null,
            thumbnail = null,
            filesizeBytes = null,
            durationMs = null,
            streamUrls = emptyList(),
            errorMessage = message,
            timedOut = timedOut,
        )
    }
}

/** One track of a multi-item song listing (Spotify album/playlist today — see [PreviewInfo.tracks]
 * doc comment for why [num] is load-bearing beyond just display). [thumbnail] is the track's own
 * cover art when the source engine actually provides one per-item (YouTube Music playlists do);
 * for Spotify, which has no per-track art at all (confirmed live against its own embed-page JSON
 * — every track entry carries only title/subtitle/duration, never an image), this is left null
 * here and the UI falls back to the whole collection's own cover art instead (see
 * [PreviewInfo.collectionThumbnail]) rather than fetching one image per track, which doesn't
 * scale to a long playlist. [isVideo] marks a picture vs a video in a mixed listing (an
 * Instagram carousel, say) for the row's badge; null when the listing doesn't say (a song, or a
 * flat playlist entry with no extension), which shows no badge rather than a guess. [key] is the
 * entry's own link when the listing gives one: what a selection follows when the list is fetched
 * again and the numbers move (PreviewSheetViewModel.loadMore). */
data class TrackPreview(
    val num: Int, val title: String?, val artist: String?, val durationMs: Long?, val thumbnail: String? = null,
    val isVideo: Boolean? = null, val sizeBytes: Long? = null, val key: String? = null,
    /** A video's direct file, when the listing has one: its length is read from it when unknown
     * (PreviewSheetViewModel), for the sheet's GIF. */
    val streamUrl: String? = null,
    /** Its size per quality chip ("P720|mkv", as PreviewInfo.sizesByQuality), when looked up for
     * the selected items of a list that gave none (PreviewSheetViewModel.lookUpSizes). */
    val sizesByQuality: Map<String, Long> = emptyMap(),
)

/** [items] is only ever non-empty when [errorMessage] is null and vice versa — a genuinely empty
 * gallery (no error, nothing found) and a real failure (login required, network error, ...) are
 * different situations for the picker: the former falls back to a normal whole-gallery download
 * silently, the latter should tell the user why before doing anything. */
/** [timedOut]: gallery-dl didn't answer — it ran out of time (listItemsForSheet) or is turned
 * off — not a real failure of the link, so a sheet can still try yt-dlp. */
data class ListingResult(val items: List<GalleryItem>, val errorMessage: String? = null, val timedOut: Boolean = false)

/** Whether a listing should land on DownloadPreviewSheet (quality/trim/format/commands controls)
 * rather than SharePickerScreen's picker grid — a single detected video, or four or more videos
 * anywhere in the listing regardless of how many non-video items sit alongside them (fewer, among
 * pictures, keep the picker's grid, which has its own quality chips: with two, a carousel of
 * mostly pictures opened as a list; a listing of only videos gets the sheet from one). Shared by
 * every caller that has to make this same "which sheet does this link deserve" call before it even
 * knows what's in the link (ShareActivity's own share-sheet flow, MainScreen's paste-a-link flow)
 * so the two never quietly drift into deciding it differently. A single video mixed with photos
 * still goes to the picker: there's exactly one video either way, but excluding the photos needs
 * the picker's own per-item selection, which DownloadPreviewSheet's single-video card has no UI
 * for.
 *
 * A song source ([VideoSiteRouter.isSongSource]: Spotify, known music hosts) always gets the preview
 * sheet too, which has its own song layout and track checklist — its listing holds audio, not video,
 * so the video count alone sent it to the picker grid, where a track showed up as a lone picture
 * tile (reported live). Unless the listing failed: the picker is what explains that. */
fun ListingResult.shouldUsePreviewSheet(url: String): Boolean {
    if (VideoSiteRouter.isSongSource(url) && errorMessage == null) return true
    if (items.isEmpty()) return false
    val videoItemCount = items.count { it.filename?.let(VideoSiteRouter::isVideoFilename) == true }
    val imageItemCount = items.size - videoItemCount
    // Photos at or above half (including exact 50/50 ties like 4+4) open the multiple-picture
    // picker grid; the video configure sheet only wins when videos are the strict majority (4+)
    // or the entire post is video.
    if (imageItemCount * 2 >= items.size) return false
    // Only videos: the preview from one up, as before the four. Four was meant for videos among
    // pictures; two or three videos alone went to the grid too, without the trim and format controls.
    val onlyVideos = videoItemCount == items.size
    return (onlyVideos && videoItemCount >= 1) || videoItemCount >= 4
}

/** True when this listing contains at least one photo and at least one video — the posts where
 * both configure sheets offer a one-tap switch between the photo grid and the video sheet. */
fun ListingResult.isMixedPhotoVideo(): Boolean {
    if (items.size < 2) return false
    val videoItemCount = items.count { it.filename?.let(VideoSiteRouter::isVideoFilename) == true }
    return videoItemCount in 1 until items.size
}

/** Builds a [PreviewInfo] synchronously from an already-fetched [ListingResult] so switching from
 * the photo picker to the video configure sheet needs no extra network or engine round trip. */
fun ListingResult.toPreviewInfo(): PreviewInfo? {
    if (items.isEmpty()) return null
    if (items.size == 1) {
        val only = items[0]
        return PreviewInfo(
            title = only.title, uploader = only.uploader, thumbnail = only.url, filesizeBytes = only.sizeBytes,
            sizesByQuality = only.sizesByQuality, durationMs = only.durationMs, streamUrls = only.streamUrls,
        )
    }
    val tracks = items.map { item ->
        TrackPreview(
            num = item.num,
            title = item.title,
            artist = null,
            durationMs = item.durationMs,
            streamUrl = item.streamUrls.singleOrNull(),
            thumbnail = item.url,
            isVideo = item.filename?.let(VideoSiteRouter::isVideoFilename),
            sizeBytes = item.sizeBytes,
        )
    }
    val first = items.first()
    return PreviewInfo(
        title = first.title,
        uploader = first.uploader,
        thumbnail = first.url,
        // The whole post, only when every item's size is known (a partial sum would read as the total).
        filesizeBytes = items.takeIf { all -> all.all { it.sizeBytes != null } }?.sumOf { it.sizeBytes!! },
        durationMs = null,
        streamUrls = emptyList(),
        tracks = tracks,
    )
}
