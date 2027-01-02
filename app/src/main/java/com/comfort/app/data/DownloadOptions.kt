package com.comfort.app.data

enum class VideoQuality(val label: String) {
    BEST("Best available"),
    // Stored by name (see getVideoQuality), so adding entries leaves saved choices intact.
    P2160("4K"),
    P1440("1440p"),
    P1080("1080p"),
    P720("720p"),
    P480("480p"),
    P360("360p"),
    // The smallest the site has: res:1 sorts the lowest resolution first (yt-dlp takes the
    // smallest above a cap nothing fits under), with its audio, not "worst", which can be audio only.
    LOWEST("Lowest"),
    AUDIO_ONLY("Audio only");

    /** null means "no cap" (BEST) or "meaningless" (AUDIO_ONLY, which overrides the format
     * entirely). Passed to yt_dlp_wrapper.py as a `format_sort: ["res:N"]` entry rather than a
     * manual "[height<=?N]" filter on the format string — a first attempt used the latter and
     * broke on portrait video (Instagram reels etc.): yt-dlp's `height` field is the raw pixel
     * height, which for a portrait video is the *long* side (e.g. ~1920 for a "1080p" reel, since
     * 1080 there means 1080px wide), so a height<=1080 filter wrongly excluded the very format the
     * cap was supposed to allow and silently fell back to a lower quality. `res:N` sorts by
     * min(height, width) instead — the conventional quality number regardless of orientation —
     * which is yt-dlp's own documented idiom for "best available at or under N, gracefully
     * degrading if nothing fits" (see their README's "Sorting Formats" section). */
    fun resolutionCap(): Int? = when (this) {
        BEST, AUDIO_ONLY -> null
        P2160 -> 2160
        P1440 -> 1440
        P1080 -> 1080
        P720 -> 720
        P480 -> 480
        P360 -> 360
        LOWEST -> 1
    }
}

enum class OutputFormat(val label: String, val extension: String) {
    MKV("MKV", "mkv"),
    MP4("MP4", "mp4"),
    /** Only in the Configure sheet, for a video up to GifMaker.MAX_LENGTH_MS long (or trimmed to
     * that): downloaded as [container], then made into a GIF and the video dropped. */
    GIF("GIF", "gif");

    /** The format the engine downloads into. */
    val container: OutputFormat get() = if (this == GIF) MKV else this

    companion object {
        /** The formats Settings, the welcome screen, bulk edit and subscriptions offer. */
        val VIDEO = listOf(MKV, MP4)
    }
}

/** The format audio downloads (and Spotify songs) are saved in. ORIGINAL keeps the site's own
 * stream without re-encoding (YouTube: AAC .m4a when there is one, else Opus); the others convert
 * unless the stream already is that codec — see yt_dlp_wrapper.py's ExtractAudio setup. */
enum class AudioFormat(val label: String, val codec: String) {
    ORIGINAL("Original", ""),
    MP3("MP3", "mp3"),
    M4A("M4A", "m4a"),
    OPUS("Opus", "opus"),
    FLAC("FLAC", "flac"),
}

/** Per-download "Save as" choice on the multiple-picture Configure sheet. Stored in
 * [DownloadEntity.outputFormat] using a distinct prefix (`IMAGE_*`) so [EngineCommands] ignores it
 * and keeps the user's normal video container on mixed photo+video posts while [DownloadWorker]
 * converts still pictures or packs them into a `.cbz` comic archive. */
enum class ImageSaveFormat(val label: String, val storedValue: String?) {
    ORIGINAL("Original", null),
    JPG("JPG", "IMAGE_JPG"),
    PNG("PNG", "IMAGE_PNG"),
    WEBP("WebP", "IMAGE_WEBP"),
    CBZ("CBZ", "IMAGE_CBZ");

    companion object {
        fun fromStored(value: String?): ImageSaveFormat =
            entries.firstOrNull { it.storedValue != null && it.storedValue == value } ?: ORIGINAL
    }
}

/** What a link shared to Comfort does: open the picker/preview sheet, download right away, or ask
 * which in a small sheet (ShareActivity's AskShareModeHandler). */
enum class ShareMode(val label: String) {
    CONFIGURE("Configure"),
    INSTANT("Instant"),
    ALWAYS_ASK("Always ask"),
}

/** Which upstream source EngineUpdater checks/installs an engine from. Applies independently per
 * engine (yt-dlp and gallery-dl each have their own stored channel) since what "the bleeding-edge
 * option" even means differs between them — see EngineUpdater's own fetchLatestYtDlpNightly/
 * fetchLatestGalleryDlMaster doc comments for the actual mechanics of each. */
enum class EngineUpdateChannel {
    // The official tagged/versioned release — PyPI for both engines, same source `pip install
    // --upgrade` itself resolves against.
    STABLE,
    // yt-dlp: yt-dlp/yt-dlp-nightly-builds' own dated GitHub Releases, rebuilt from master
    // roughly daily. gallery-dl: its live, unreleased Master branch source directly (gallery-dl
    // has no separate nightly build — this is the closest equivalent).
    BLEEDING_EDGE,
    // yt-dlp only: yt-dlp/yt-dlp-master-builds, built from every commit to master, so newer than
    // Nightly by up to a day. The other engines' BLEEDING_EDGE is already their master branch.
    MASTER,
    // A fork the user named (GalleryDlPreferences.getEngineFork): its branch's newest commit, from
    // GitHub or Codeberg, installed from that commit's source zip like the Master channels.
    CUSTOM,
}
