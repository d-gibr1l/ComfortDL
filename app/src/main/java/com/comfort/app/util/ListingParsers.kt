package com.comfort.app.util

import android.content.Context
import android.content.res.Resources
import android.util.Log
import com.comfort.app.R
import com.comfort.app.data.AudioLanguage
import com.comfort.app.data.AudioTrack
import com.comfort.app.data.SubtitleLanguage
import com.comfort.app.data.SubtitleTrack
import com.comfort.app.data.VideoSiteRouter
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON/error/media parsing and enrichment helpers used by [GalleryDlListing] across
 * gallery-dl, yt-dlp, Instaloader, Spotify, and [BackgroundBrowserExtractor] outputs.
 */
internal object ListingParsers {

    // gallery-dl's own Message.Url constant — stable across extractors, see gallery_dl/job.py.
    private const val MESSAGE_URL = 3
    // Message.Queue: "go list/download this other URL instead" — what a share link's extractor yields.
    private const val MESSAGE_QUEUE = 6

    private val MARKUP_LIKE_REGEX = Regex("""[{}<>]|--[a-zA-Z-]+:""")

    /** [resources]: the language its explanations (EngineErrors) and generic "not usable" line are
     * in; without, the engine's own text or English (enough for callers that only check whether
     * the message changed). */
    fun sanitizeErrorMessage(raw: String, resources: Resources? = null): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // A known engine error gets the app's own explanation, in the app's language.
        resources?.let { EngineErrors.explain(trimmed, it) }?.let { return it }
        if (MARKUP_LIKE_REGEX.containsMatchIn(trimmed.take(200))) {
            return resources?.getString(R.string.listing_no_usable_response)
                ?: "This site didn't return a usable response for this link — it may require login, or this URL might not be supported."
        }
        return if (trimmed.length > 400) trimmed.take(400).trimEnd() + "…" else trimmed
    }

    /** [media] as the picker's items: each slide (a single post: itself), shown by a small
     * picture of it (the full one's fetched once, by the download). */
    fun browserListing(media: BackgroundBrowserExtractor.ExtractedMedia): ListingResult {
        val slides = media.carouselSlides.ifEmpty {
            listOf(BackgroundBrowserExtractor.Slide(media.primaryUrl, media.isVideo, durationMs = media.durationMs))
        }
        val title = media.pageTitle.ifBlank { null }
        return ListingResult(slides.mapIndexed { i, slide ->
            GalleryItem(
                num = i + 1,
                url = slide.thumb
                    ?: media.coverUrl?.takeIf { media.carouselSlides.isEmpty() || (slide.isVideo && i == 0) }
                    ?: slide.url,
                filename = "${i + 1}.${if (slide.isVideo) "mp4" else "jpg"}",
                durationMs = slide.durationMs,
                title = title,
                listIndex = i,
                uploader = media.uploader.ifBlank { null },
                streamUrls = if (slide.isVideo) listOf(slide.url) else emptyList(),
            )
        })
    }

    /** The URL of gallery-dl's redirect (Message.Queue) entry, when that's what a listing is. */
    fun redirectTarget(jsonText: String): String? = runCatching {
        val root = JSONArray(jsonText.trim())
        (0 until root.length()).mapNotNull { root.optJSONArray(it) }
            .firstOrNull { it.optInt(0) == MESSAGE_QUEUE }
            ?.optString(1)?.takeIf { it.startsWith("http") }
    }.getOrNull()

    fun parseGalleryDlItems(jsonText: String, url: String, resources: Resources): ListingResult {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return ListingResult(emptyList())

        return runCatching {
            val root = JSONArray(trimmed)
            val items = mutableListOf<GalleryItem>()
            var errorMessage: String? = null
            for (i in 0 until root.length()) {
                if (items.size >= GalleryDlListing.MAX_ITEMS) break
                val entry = root.optJSONArray(i) ?: continue
                val messageType = entry.optInt(0, MESSAGE_URL)
                if (messageType < 0 && errorMessage == null && entry.length() >= 2) {
                    val errorObj = entry.optJSONObject(1)
                    errorMessage = errorObj?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: errorObj?.optString("error")?.takeIf { it.isNotBlank() }
                    continue
                }
                if (entry.length() < 2 || messageType != MESSAGE_URL) continue
                val fileUrl = entry.optString(1, "").ifBlank { null } ?: continue
                val keywords = entry.optJSONObject(2)
                val num = keywords?.optInt("num", items.size + 1) ?: (items.size + 1)
                // gallery-dl reports these as two separate keywords — "filename" never has a
                // dot-extension suffix on its own — so a bare filename check (isVideoFilename)
                // always misses every item unless the extension is folded back in here.
                val rawFilename = keywords?.optString("filename")?.takeIf { it.isNotBlank() }
                val extension = keywords?.optString("extension")?.takeIf { it.isNotBlank() }
                val filename = when {
                    rawFilename == null -> null
                    extension == null || rawFilename.endsWith(".$extension", ignoreCase = true) -> rawFilename
                    else -> "$rawFilename.$extension"
                }
                // Which keyword actually holds a human-readable title varies a lot by extractor
                // (Reddit posts use "title", Instagram/Twitter only have a caption-style
                // "description"/"content") — tried in priority order, first non-blank wins. Kept
                // short: this renders as a caption under a picker thumbnail, not a headline.
                val title = listOf("title", "content", "description")
                    .firstNotNullOfOrNull { key -> keywords?.optString(key)?.trim()?.takeIf { it.isNotBlank() } }
                    ?.let { if (it.length > 120) it.take(120).trimEnd() + "…" else it }
                val sizeBytes = keywords?.optLong("filesize", 0L)?.takeIf { it > 0L }
                // Instaloader's listing gives a single video's length (instaloader_wrapper.py).
                val durationMs = keywords?.optDouble("duration", 0.0)?.takeIf { it > 0.0 }?.let { (it * 1000).toLong() }
                items.add(
                    GalleryItem(
                        num, fileUrl, filename, title, listIndex = items.size,
                        sizeBytes = sizeBytes, uploader = keywords?.let(::uploaderOf), durationMs = durationMs,
                    ),
                )
            }
            // Real items found despite an error entry also being present (a partial failure) still
            // count as a usable listing — only surface the error when there's nothing else to show.
            if (items.isEmpty() && errorMessage != null) {
                Log.w("GalleryDlListing", "gallery-dl Message.Error while listing $url:\n$errorMessage")
            }
            ListingResult(items, errorMessage = errorMessage?.takeIf { items.isEmpty() }?.let { sanitizeErrorMessage(it, resources) })
        }.getOrElse {
            Log.w("GalleryDlListing", "Failed to parse gallery-dl JSON while listing $url:\n$trimmed", it)
            ListingResult(emptyList())
        }
    }

    fun parseYtDlpListing(context: Context, info: JSONObject?): ListingResult {
        if (info == null) {
            return ListingResult(emptyList(), errorMessage = context.getString(R.string.listing_couldnt_check))
        }
        val entries = info.optJSONArray("entries")
        if (entries != null) {
            val items = mutableListOf<GalleryItem>()
            for (i in 0 until entries.length()) {
                if (items.size >= GalleryDlListing.MAX_ITEMS) break
                val entry = entries.optJSONObject(i) ?: continue
                items.add(entryToGalleryItem(entry, items.size + 1, listIndex = items.size))
            }
            return ListingResult(items)
        }
        val error = info.optString("error", "").takeIf { it.isNotBlank() }
        if (error != null) return ListingResult(emptyList(), errorMessage = sanitizeErrorMessage(error, context.resources))
        return ListingResult(listOf(entryToGalleryItem(info, 1, listIndex = 0)))
    }

    fun spotifyEntryToGalleryItem(entry: JSONObject, num: Int, listIndex: Int): GalleryItem {
        val thumbnail = entry.optString("thumbnail", "").ifBlank { null } ?: ""
        val title = entry.optString("title", "").trim().ifBlank { null }
            ?.let { if (it.length > 120) it.take(120).trimEnd() + "…" else it }
        return GalleryItem(num, thumbnail, "$num.m4a", title, listIndex = listIndex)
    }

    fun entryToGalleryItem(entry: JSONObject, num: Int, listIndex: Int): GalleryItem {
        val thumbnail = entry.optString("thumbnail", "").ifBlank { null } ?: ""
        val title = entry.optString("title", "").trim().ifBlank { null }
            ?.let { if (it.length > 120) it.take(120).trimEnd() + "…" else it }
        // Synthetic filename purely so the existing isVideoFilename() extension check (shared with
        // the gallery-dl path below, and with SharePickerScreen's own video/quality-picker gating)
        // recognizes this as a video — the real download never uses this filename, only the
        // picker's video detection does.
        return GalleryItem(
            num, thumbnail, "$num.mp4", title, listIndex = listIndex,
            sizeBytes = entry.optLong("filesize", 0L).takeIf { it > 0L } ?: entry.optLong("filesize_approx", 0L).takeIf { it > 0L },
            sizesByQuality = sizesByQualityOf(entry),
            uploader = entry.optString("uploader").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    /** An extracted entry's playable stream(s): its chosen formats' URLs, else its own URL (only
     * when it was fully extracted — a flat entry's "url" is its page). */
    fun streamUrlsOf(entry: JSONObject): List<String> {
        val requested = entry.optJSONArray("requested_formats")
        if (requested != null && requested.length() > 0) {
            return (0 until requested.length()).mapNotNull { requested.optJSONObject(it)?.optString("url")?.takeIf { u -> u.isNotBlank() } }
        }
        if (!entry.optBoolean("url_is_media", false) && !entry.has("formats") && !entry.has("format_id")) return emptyList()
        return listOfNotNull(entry.optString("url").takeIf { it.isNotBlank() })
    }

    fun enrichVideoThumbnails(items: List<GalleryItem>, info: JSONObject?): List<GalleryItem> {
        info ?: return items
        val ytEntries = info.optJSONArray("entries")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        } ?: listOfNotNull(info.takeIf { !it.has("error") })
        val ytThumbnails = ytEntries.mapNotNull { entry -> entry.optString("thumbnail", "").ifBlank { null } }
        if (ytThumbnails.isEmpty()) return items

        var videoIndex = 0
        return items.map { item ->
            val isVideo = item.filename?.let(VideoSiteRouter::isVideoFilename) == true
            if (!isVideo) return@map item
            val thumbnail = ytThumbnails.getOrNull(videoIndex)
            // The same entry also carries the video's size — a gallery-dl video item is a "ytdl:"
            // hand-off the media-server size check can't ask about, so Reddit videos showed none.
            val entry = ytEntries.getOrNull(videoIndex)
            videoIndex++
            val size = entry?.let { e -> e.optLong("filesize", 0L).takeIf { it > 0L } ?: e.optLong("filesize_approx", 0L).takeIf { it > 0L } }
            item.copy(
                url = thumbnail ?: item.url,
                streamUrls = entry?.let(::streamUrlsOf).orEmpty(),
                durationMs = entry?.optDouble("duration", 0.0)?.takeIf { it > 0.0 }?.let { (it * 1000).toLong() },
                sizeBytes = item.sizeBytes ?: size,
                sizesByQuality = entry?.let(::sizesByQualityOf).orEmpty(),
                uploader = item.uploader ?: entry?.optString("uploader")?.takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }

    /** The poster's name from a gallery-dl item's keywords. Extractors name it differently —
     * Reddit "author", Instagram "username", others "uploader"/"user"/"owner" — and some (Twitter/X)
     * make it an object, whose display name is used. The preview card showed none at all. */
    fun uploaderOf(keywords: JSONObject): String? {
        for (key in listOf("author", "username", "uploader", "owner", "user", "artist")) {
            val name = when (val value = keywords.opt(key)) {
                is String -> value
                is JSONObject -> listOf("name", "nick", "username").firstNotNullOfOrNull { value.optString(it).takeIf { n -> n.isNotBlank() } }
                else -> null
            }?.trim()
            if (!name.isNullOrBlank() && name != "null" && name != "[deleted]") return name
        }
        return null
    }

    fun sizesByQualityOf(entry: JSONObject): Map<String, Long> =
        entry.optJSONObject("sizes_by_quality")?.let { sizes ->
            sizes.keys().asSequence().mapNotNull { key -> sizes.optLong(key, 0L).takeIf { it > 0L }?.let { key to it } }.toMap()
        } ?: emptyMap()

    private fun String?.blankToNull(): String? = this?.takeIf { it.isNotBlank() && it != "null" }

    /** Parses yt-dlp or Spotify `list_info` JSON into [PreviewInfo] for the Configure sheet. */
    fun parsePreviewInfo(json: JSONObject, resources: Resources): PreviewInfo {
        // A multi-item source comes back as {"entries": [...]} — the sheet previews one download,
        // so the first entry that actually resolved stands in for it.
        val entriesArray = json.optJSONArray("entries")
        val error = json.optString("error", "").takeIf { it.isNotBlank() }
        if (entriesArray == null && error != null) {
            return PreviewInfo.error(sanitizeErrorMessage(error, resources) ?: error)
        }
        val entry = entriesArray?.let { entries ->
            (0 until entries.length())
                .mapNotNull { entries.optJSONObject(it) }
                .firstOrNull { !it.optString("title").isNullOrBlank() || !it.optString("thumbnail").isNullOrBlank() }
        } ?: json
        val requestedFormats = entry.optJSONArray("requested_formats")
        val streamUrls = if (requestedFormats != null && requestedFormats.length() > 0) {
            (0 until requestedFormats.length()).mapNotNull {
                requestedFormats.optJSONObject(it)?.optString("url")?.takeIf { u -> u.isNotBlank() }
            }
        } else {
            entry.optString("url").takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
        }

        val collectionThumbnail = json.optString("collection_thumbnail").blankToNull()
        val tracks = entriesArray?.let { entries ->
            // Numbered by place in the whole list, nulls (an entry yt-dlp couldn't read) included:
            // numbering only the readable ones put every later number one off yt-dlp's own.
            (0 until entries.length()).mapNotNull { i -> entries.optJSONObject(i)?.let { i to it } }.map { (i, e) ->
                TrackPreview(
                    num = i + 1,
                    key = e.optString("url").blankToNull(),
                    title = e.optString("title").blankToNull(),
                    artist = (e.optString("artist").blankToNull() ?: e.optString("uploader").blankToNull()),
                    durationMs = e.optDouble("duration", -1.0).takeIf { it > 0.0 }?.let { (it * 1000).toLong() },
                    thumbnail = e.optString("thumbnail").blankToNull() ?: collectionThumbnail,
                    isVideo = e.optString("ext").blankToNull()?.let { ext -> VideoSiteRouter.isVideoFilename("x.$ext") }
                        ?: if (e.optDouble("duration", -1.0) > 0.0) true else null,
                )
            }
        } ?: emptyList()

        return PreviewInfo(
            title = entry.optString("title").blankToNull(),
            uploader = entry.optString("uploader").blankToNull(),
            thumbnail = entry.optString("thumbnail").blankToNull(),
            filesizeBytes = entry.optLong("filesize", 0L).takeIf { it > 0L } ?: entry.optLong("filesize_approx", 0L).takeIf { it > 0L },
            sizesByQuality = sizesByQualityOf(entry),
            durationMs = entry.optDouble("duration", -1.0).takeIf { it > 0.0 }?.let { (it * 1000).toLong() },
            streamUrls = streamUrls,
            artist = (entry.optString("artist").blankToNull() ?: entry.optString("uploader").blankToNull()),
            album = entry.optString("album").blankToNull(),
            tracks = tracks,
            collectionTitle = json.optString("collection_title").blankToNull(),
            collectionArtist = json.optString("collection_artist").blankToNull(),
            collectionThumbnail = collectionThumbnail,
            hasMore = json.optBoolean("has_more", false),
            audioTracks = entry.optJSONArray("audio_languages")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { track ->
                    track.optString("code").blankToNull()?.let { AudioTrack(it, track.optBoolean("original")) }
                }
                // Original first, then by name in the app's language (the wrapper sorts by code,
                // which put "English" after "German").
            }.orEmpty().sortedWith(compareBy({ !it.original }, { AudioLanguage.displayName(it.code) })),
            subtitleTracks = entry.optJSONArray("subtitles")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { track ->
                    track.optString("code").blankToNull()?.let { SubtitleTrack(it, track.optBoolean("auto")) }
                }
                // Uploaded first, then by name in the app's language.
            }.orEmpty().sortedWith(compareBy({ it.auto }, { SubtitleLanguage.displayName(it.code) })),
            language = entry.optString("language").blankToNull(),
            subtitleTranslations = entry.optBoolean("subtitle_translations", false),
        )
    }
}
