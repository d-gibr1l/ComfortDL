package com.comfort.app.data

import android.content.Context
import android.net.Uri

// Download/engine option enums (VideoQuality, OutputFormat, AudioFormat, ImageSaveFormat,
// ShareMode, EngineUpdateChannel) live in DownloadOptions.kt; browser enums and helpers live in
// BrowserOptions.kt; user-agent & cookie-domain filtering helpers live in UserAgentPreferences.kt.

object GalleryDlPreferences {
    const val PREFS_NAME = "GalleryDlPrefs"
    const val KEY_COOKIES = "cookies"
    const val KEY_FILENAME_FORMAT = "filename_format"
    const val KEY_EXTRA_ARGS = "extra_args"
    const val KEY_EXTRA_ARGS_YT_DLP = "extra_args_yt_dlp"
    const val KEY_EXTRA_ARGS_GALLERY_DL = "extra_args_gallery_dl"
    const val KEY_EXTRA_ARGS_ENABLED = "extra_args_enabled"
    const val KEY_CONCURRENT_DOWNLOADS = "concurrent_downloads"
    const val KEY_WIFI_ONLY = "wifi_only"
    const val KEY_SCHEDULE_ENABLED = "schedule_enabled"
    const val KEY_ALARM_SCHEDULING_ENABLED = "alarm_scheduling_enabled"
    const val KEY_SCHEDULE_START_MIN = "schedule_start_min"
    const val KEY_SCHEDULE_END_MIN = "schedule_end_min"
    const val KEY_SPEED_LIMIT = "speed_limit"
    const val KEY_MAX_FILESIZE_ENABLED = "max_filesize_enabled"
    const val KEY_MAX_FILESIZE = "max_filesize"
    const val KEY_PROXY_URL = "proxy_url"
    const val KEY_EXTRACTOR_ARGS = "extractor_args"
    const val KEY_FILENAME_TEMPLATES = "filename_templates"
    const val KEY_DOWNLOAD_LOCATION_URI = "download_location_uri"
    const val KEY_GLOBAL_PAUSE = "global_pause"
    const val KEY_INSTANT_SHARE = "instant_share"
    const val KEY_SHARE_MODE = "share_mode"
    const val KEY_LIBRARY_GRID_VIEW = "library_grid_view"
    const val KEY_LIBRARY_GRID_SIZE = "library_grid_size"
    const val KEY_ENGINE_ENABLED_PREFIX = "engine_enabled_"
    const val KEY_ENGINE_ORDER = "engine_order"
    const val KEY_SITES_YT_DLP = "sites_yt_dlp"
    const val KEY_SITES_GALLERY_DL = "sites_gallery_dl"
    const val KEY_SITES_YT_DLP_REMOVED = "sites_yt_dlp_removed"
    const val KEY_SITES_BOTH = "sites_both"
    const val KEY_SITES_DELETED = "sites_deleted"
    const val KEY_SITES_BLOCKED = "sites_blocked"
    const val KEY_VIDEO_QUALITY = "video_quality"
    const val KEY_DOWNLOAD_SUBTITLES = "download_subtitles"
    const val KEY_SUBTITLE_LANGUAGES = "subtitle_languages"
    const val KEY_SUBTITLE_AUTO = "subtitle_auto"
    const val KEY_DISABLED_COOKIE_DOMAINS = "disabled_cookie_domains"
    const val KEY_EMBED_THUMBNAIL = "embed_thumbnail"
    const val KEY_EMBED_METADATA = "embed_metadata"
    const val KEY_LYRICS = "lyrics"
    const val KEY_LYRICS_LRC = "lyrics_lrc"
    const val KEY_LYRICS_PLAIN_LRC = "lyrics_plain_lrc"
    const val KEY_LYRICS_SPONSORBLOCK = "lyrics_sponsorblock"
    const val KEY_WRITE_INFO_FILES = "write_info_files"
    const val KEY_NO_PLAYLIST = "no_playlist"
    const val KEY_LIVE_FROM_START = "live_from_start"
    const val KEY_ENGINE_UPDATE_LAST_CHECK_MS = "engine_update_last_check_ms"
    const val KEY_ENGINE_UPDATE_AVAILABLE = "engine_update_available"
    const val KEY_APP_UPDATE_LAST_CHECK_MS = "app_update_last_check_ms"
    const val KEY_APP_UPDATE_AVAILABLE = "app_update_available"
    const val KEY_OUTPUT_FORMAT = "output_format"
    const val KEY_AUDIO_FORMAT = "audio_format"
    const val KEY_AUDIO_LANGUAGE = "audio_language"
    const val KEY_NORMALIZE_AUDIO = "normalize_audio"
    /** A downloaded song tagged from MusicBrainz (or Apple Music): music_tags.py. */
    const val KEY_MUSIC_TAGS = "music_tags"
    const val KEY_WEBP_TO_JPG = "webp_to_jpg"
    const val KEY_VIEWER_SOUND = "viewer_sound"
    const val KEY_NETWORK_RETRIES = "network_retries"
    const val KEY_AUTO_UPDATE_ENGINES = "auto_update_engines"
    const val KEY_YTDLP_UPDATE_CHANNEL = "ytdlp_update_channel"
    const val KEY_GALLERYDL_UPDATE_CHANNEL = "gallerydl_update_channel"
    const val KEY_INSTALOADER_UPDATE_CHANNEL = "instaloader_update_channel"
    const val KEY_FORCE_IPV4 = "force_ipv4"
    const val KEY_CONCURRENT_FRAGMENTS = "concurrent_fragments"
    const val KEY_NO_CHECK_CERTIFICATES = "no_check_certificates"
    const val KEY_SLEEP_INTERVAL_SECONDS = "sleep_interval_seconds"
    const val MAX_SLEEP_INTERVAL_SECONDS = 20
    const val KEY_CUSTOM_HEADERS = "custom_headers"
    const val KEY_FORMAT_SORT = "format_sort"
    const val KEY_VERBOSE_LOGGING = "verbose_logging"
    const val KEY_DOWNLOAD_DELAY_SECONDS = "download_delay_seconds"
    const val KEY_INCOGNITO_DEFAULT = "incognito_default"
    const val DEFAULT_CONCURRENT_FRAGMENTS = 4
    const val MAX_CONCURRENT_FRAGMENTS = 16
    const val KEY_EMBED_CHAPTERS = "embed_chapters"
    const val KEY_SPLIT_CHAPTERS = "split_chapters"
    const val KEY_SPONSORBLOCK_MODE = "sponsorblock_mode"
    const val KEY_SPONSORBLOCK_CATEGORIES = "sponsorblock_categories"
    const val SPONSORBLOCK_OFF = "off"
    const val SPONSORBLOCK_MARK = "mark"
    const val SPONSORBLOCK_REMOVE = "remove"
    const val KEY_SAVE_SUBTITLE_FILES = "save_subtitle_files"
    const val KEY_DELETE_LEFTOVER_ON_FAILURE = "delete_leftover_on_failure"
    const val KEY_CLEANUP_LEFTOVER_INTERVAL = "cleanup_leftover_interval"
    const val KEY_PREVENT_DUPLICATE_DOWNLOADS = "prevent_duplicate_downloads"
    const val KEY_CLEAN_LINKS = "clean_links"
    const val KEY_AUTO_TRANSLATE_TITLES = "auto_translate_titles"
    const val KEY_BROWSER_ADBLOCK = "browser_adblock"
    const val KEY_BROWSER_SEARCH_ENGINE = "browser_search_engine"
    const val KEY_BROWSER_START_MODE = "browser_start_mode"
    const val KEY_BROWSER_DESKTOP_DEFAULT = "browser_desktop_default"
    const val KEY_BROWSER_FAB_MODE = "browser_fab_mode"
    const val KEY_BROWSER_FAB_LEFT = "browser_fab_left"
    const val KEY_BROWSER_FAB_Y = "browser_fab_y"
    const val KEY_BROWSER_MEDIA_SNIFFER = "browser_media_sniffer"
    const val KEY_BROWSER_ROUTE_INSTAGRAM = "browser_route_instagram"
    const val KEY_BROWSER_BLOCK_POPUPS = "browser_block_popups"
    const val KEY_BROWSER_BLOCK_3P_COOKIES = "browser_block_3p_cookies"
    const val KEY_BROWSER_CLEAR_ON_EXIT = "browser_clear_on_exit"
    const val KEY_BROWSER_FORCE_DARK = "browser_force_dark"
    const val KEY_BROWSER_TEXT_ZOOM = "browser_text_zoom"
    const val KEY_BROWSER_DESKTOP_SIZE = "browser_desktop_size"
    const val KEY_UPLOAD_DATE_AS_FILE_DATE = "upload_date_as_file_date"
    const val KEY_FOLDER_PER_SITE = "folder_per_site"
    const val KEY_FOLDER_PER_PLAYLIST = "folder_per_playlist"
    const val KEY_ADBLOCK_ALLOWED_SITES = "adblock_allowed_sites"
    const val KEY_REMEMBER_DOWNLOAD_TYPE = "remember_download_type"
    const val KEY_AUDIO_LOCATION_URI = "audio_location_uri"
    const val KEY_VIDEO_LOCATION_URI = "video_location_uri"
    const val KEY_PICTURES_LOCATION_URI = "pictures_location_uri"
    const val KEY_RESTRICT_FILENAMES = "restrict_filenames"
    const val KEY_TRIM_FILENAMES = "trim_filenames"
    const val KEY_DOWNLOAD_DELAY_ENABLED = "download_delay_enabled"
    const val KEY_CONCURRENT_DOWNLOADS_ENABLED = "concurrent_downloads_enabled"
    const val KEY_SPEED_LIMIT_ENABLED = "speed_limit_enabled"
    const val KEY_NETWORK_RETRIES_ENABLED = "network_retries_enabled"
    const val KEY_PROXY_ENABLED = "proxy_enabled"
    const val KEY_CONCURRENT_FRAGMENTS_ENABLED = "concurrent_fragments_enabled"
    const val KEY_SLEEP_INTERVAL_ENABLED = "sleep_interval_enabled"
    const val KEY_FRAGMENT_RETRIES = "fragment_retries"
    const val KEY_FRAGMENT_RETRIES_ENABLED = "fragment_retries_enabled"
    const val KEY_SOCKET_TIMEOUT_SECONDS = "socket_timeout_seconds"
    const val KEY_SOCKET_TIMEOUT_ENABLED = "socket_timeout_enabled"
    const val KEY_BUFFER_SIZE_KB = "buffer_size_kb"
    const val KEY_BUFFER_SIZE_ENABLED = "buffer_size_enabled"
    const val KEY_FORMAT_ID_OVERRIDE = "format_id_override"
    const val KEY_YOUTUBE_CLIENT_ROTATION_ENABLED = "youtube_client_rotation_enabled"
    const val KEY_PLAYLIST_LOOK_AHEAD = "playlist_look_ahead"
    const val KEY_IMPERSONATE_ENABLED = "impersonate_enabled"
    const val KEY_INSTALOADER_FOR_INSTAGRAM = "instaloader_for_instagram"
    const val KEY_ARIA2_ENABLED = "aria2_enabled"
    // yt-dlp's own built-in default for --fragment-retries, kept separate from
    // DEFAULT_NETWORK_RETRIES below (see getEffectiveFragmentRetries) so a merge download's
    // per-fragment retry budget can be tuned independently of whole-request retries.
    const val DEFAULT_FRAGMENT_RETRIES = 10
    const val MAX_FRAGMENT_RETRIES = 50
    // yt-dlp's own built-in default (used whenever this preference hasn't been touched) — chosen
    // to match rather than invent a different "app default", so leaving the setting alone behaves
    // exactly like it always did before this preference existed.
    const val DEFAULT_NETWORK_RETRIES = 10
    const val MAX_NETWORK_RETRIES = 50
    // How often MainScreen's auto-check (see its own LaunchedEffect) is allowed to actually hit
    // PyPI on app launch — not on literally every launch, so relaunching the app repeatedly in a
    // short span doesn't spam it. 6h is frequent enough to catch a same-day extractor fix without
    // being effectively "every launch" for typical usage.
    const val ENGINE_UPDATE_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    // Same idea as ENGINE_UPDATE_CHECK_INTERVAL_MS above, just longer — an app release (a whole new
    // APK to build/sign/publish) happens far less often than an extractor fix, so checking GitHub
    // Releases this rarely on launch is already generous, not a compromise.
    const val APP_UPDATE_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
    /** Re-offer an available app update popup at most once a week if the user tapped Later. */
    const val APP_UPDATE_REMINDER_INTERVAL_MS = 7 * 24 * 60 * 60 * 1000L
    /** Maximum number of times the same app version is prompted/notified before staying quiet. */
    const val APP_UPDATE_MAX_REMINDERS = 6
    // The naive "{uploader} - {title} - {id}" pattern collapses to the literal string
    // "None - None - None" on sources that don't expose that metadata, which makes every item
    // in the gallery resolve to the same filename — only the first survives, the rest are
    // silently skipped as duplicates. {filename} is a field gallery-dl always populates (it's
    // what the default naming scheme is built from), so anchoring on it guarantees uniqueness
    // even when the human-readable fields are missing.
    private const val LEGACY_DEFAULT_FILENAME_FORMAT = "{uploader} - {title} - {id}.{extension}"
    // {id}-anchored uniqueness worked but read as noise ("uploader - title - id.ext" for every
    // single item); {filename} is gallery-dl's own always-populated per-item field, so anchoring
    // on that instead — bracketed, matching yt-dlp's own "[id]" convention in yt_dlp_wrapper.py —
    // keeps the same guaranteed-unique-even-when-metadata's-missing property while reading as
    // "poster - caption" first. DownloadWorker derives the entity's own display title by
    // stripping that trailing bracket, so the two need to keep matching.
    private const val LEGACY_DEFAULT_FILENAME_FORMAT_2 = "{uploader|category} - {title|id} - {filename}.{extension}"
    private const val LEGACY_DEFAULT_FILENAME_FORMAT_3 = "{uploader|category} - {title|category} [{filename}].{extension}"
    private const val LEGACY_DEFAULT_FILENAME_FORMAT_4 = "{uploader|author[name]|category}{title|content[:150]!W:? - //} [{filename}].{extension}"
    // poster_name is the wrapper's pick of the site's poster field (gallery_dl_wrapper.py) — sites
    // name it differently, and only "uploader" used to count, so X files were "twitter - twitter"
    // and Reddit's "reddit - <title>". X posts' text is "content", not "title". ":? - //" adds
    // " - <text>" only when there is text; it's capped at 150 characters and "!W" folds its
    // line breaks.
    // short_id: the file's id as a 6-character code when it's long (see gallery_dl_wrapper.py).
    // [{category}]: the site it came from, last ("<poster> - <caption> [<id>] [instagram].jpg").
    // yt-dlp and Instaloader fill this same format in too (custom_names.py).
    const val DEFAULT_FILENAME_FORMAT = "{poster_name|category}{title|content!W:? - //} [{short_id|filename}] [{category}].{extension}"
    // The same default with the caption cut at 150 characters, used while Trim filenames is on
    // (EngineCommands). Names are still kept within 225 bytes either way (custom_names).
    const val DEFAULT_FILENAME_FORMAT_CAPPED = "{poster_name|category}{title|content[:150]!W:? - //} [{short_id|filename}] [{category}].{extension}"
    private const val LEGACY_DEFAULT_FILENAME_FORMAT_7 = DEFAULT_FILENAME_FORMAT_CAPPED
    private const val LEGACY_DEFAULT_FILENAME_FORMAT_6 = "{poster_name|category}{title|content[:150]!W:? - //} [{short_id|filename}].{extension}"
    private const val LEGACY_DEFAULT_FILENAME_FORMAT_5 = "{poster_name|category}{title|content[:150]!W:? - //} [{filename}].{extension}"
    private const val DEFAULT_FILENAME_TEMPLATES = """%(title)s.%(ext)s
%(uploader)s - %(title)s [%(id)s].%(ext)s
%(playlist_index)s - %(title)s.%(ext)s
{category} - {filename}.{extension}
{uploader} - {title}.{extension}"""

    const val DEFAULT_CONCURRENT_DOWNLOADS = 2
    const val MAX_CONCURRENT_DOWNLOADS = 10

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getFilenameFormat(context: Context): String {
        val stored = prefs(context).getString(KEY_FILENAME_FORMAT, null)?.takeIf { it.isNotBlank() }
        if (stored == null || stored == LEGACY_DEFAULT_FILENAME_FORMAT || stored == LEGACY_DEFAULT_FILENAME_FORMAT_2 ||
            stored == LEGACY_DEFAULT_FILENAME_FORMAT_3 || stored == LEGACY_DEFAULT_FILENAME_FORMAT_4 ||
            stored == LEGACY_DEFAULT_FILENAME_FORMAT_5 || stored == LEGACY_DEFAULT_FILENAME_FORMAT_6 ||
            stored == LEGACY_DEFAULT_FILENAME_FORMAT_7) return DEFAULT_FILENAME_FORMAT
        return stored
    }

    fun setFilenameFormat(context: Context, format: String) {
        prefs(context).edit().putString(KEY_FILENAME_FORMAT, format).apply()
    }

    fun getExtraArgs(context: Context): String {
        return prefs(context).getString(KEY_EXTRA_ARGS, "") ?: ""
    }

    fun setExtraArgs(context: Context, args: String) {
        prefs(context).edit().putString(KEY_EXTRA_ARGS, args).apply()
    }

    // Each engine's extra arguments (its page): these two. [getExtraArgs] (KEY_EXTRA_ARGS) was a
    // set for both engines; migrateSharedExtraArgs moves a saved one into each of these.
    fun getYtDlpExtraArgs(context: Context): String = prefs(context).getString(KEY_EXTRA_ARGS_YT_DLP, "") ?: ""

    fun setYtDlpExtraArgs(context: Context, args: String) {
        prefs(context).edit().putString(KEY_EXTRA_ARGS_YT_DLP, args).apply()
    }

    fun getGalleryDlExtraArgs(context: Context): String = prefs(context).getString(KEY_EXTRA_ARGS_GALLERY_DL, "") ?: ""

    fun setGalleryDlExtraArgs(context: Context, args: String) {
        prefs(context).edit().putString(KEY_EXTRA_ARGS_GALLERY_DL, args).apply()
    }

    /** Whether [engine]'s extra arguments apply (its page's switch), each engine on its own: off
     * keeps them saved. Starts from the switch they shared before (KEY_EXTRA_ARGS_ENABLED). */
    fun isExtraArgsEnabled(context: Context, engine: DownloadEngine): Boolean =
        prefs(context).getBoolean(
            "${KEY_EXTRA_ARGS_ENABLED}_${extraArgsEngine(engine)}",
            prefs(context).getBoolean(KEY_EXTRA_ARGS_ENABLED, true),
        )

    fun setExtraArgsEnabled(context: Context, engine: DownloadEngine, enabled: Boolean) {
        prefs(context).edit().putBoolean("${KEY_EXTRA_ARGS_ENABLED}_${extraArgsEngine(engine)}", enabled).apply()
    }

    // Spotify downloads through yt-dlp: yt-dlp's.
    private fun extraArgsEngine(engine: DownloadEngine) = if (engine == DownloadEngine.SPOTIFY) DownloadEngine.YT_DLP.name else engine.name

    /** The set both engines shared ([getExtraArgs], "Both") is gone: each engine's are its own. A
     * saved one is copied in front of yt-dlp's own set once. Not gallery-dl's: the wrappers used to
     * leave out of the shared set what an engine reads another way, and gallery-dl reads yt-dlp's
     * -f as its filename format (every file of a gallery saved over the last), -o as an option.
     * One call at a time: downloads starting together all read the sets, and two at once each
     * copied it in, leaving it twice in front. */
    @Synchronized
    fun migrateSharedExtraArgs(context: Context) {
        val both = getExtraArgs(context).trim()
        if (both.isEmpty()) return
        val join = { own: String -> listOf(both, own.trim()).filter { it.isNotEmpty() }.joinToString(" ") }
        setYtDlpExtraArgs(context, join(getYtDlpExtraArgs(context)))
        setExtraArgs(context, "")
    }

    /** What one engine gets: its own set, or nothing while its switch is off. Spotify downloads
     * through yt-dlp, so it gets yt-dlp's; Instaloader runs as a Python library here, not a
     * command line, so it never gets any. */
    fun getExtraArgsFor(context: Context, engine: DownloadEngine): String {
        migrateSharedExtraArgs(context)
        if (!isExtraArgsEnabled(context, engine)) return ""
        return when (engine) {
            DownloadEngine.GALLERY_DL -> getGalleryDlExtraArgs(context)
            DownloadEngine.YT_DLP, DownloadEngine.SPOTIFY -> getYtDlpExtraArgs(context)
            DownloadEngine.INSTALOADER -> ""
        }
    }

    /** Only [engine]'s own set (typed for that engine on purpose), for the wrappers that take it
     * apart from this download's own extra commands. */
    fun getOwnExtraArgs(context: Context, engine: DownloadEngine, url: String? = null): String {
        // The engine's page's user agent for [url]'s site, when it isn't the engine's own;
        // Instaloader takes its own way (instaloader_wrapper's _USER_AGENT).
        val agent = userAgent(context, engine, url).takeIf { it.isNotEmpty() && engine != DownloadEngine.INSTALOADER }
            ?.let { "--user-agent '" + it.replace("'", "") + "'" }
        val own = getExtraArgsFor(context, engine)
        return listOfNotNull(agent, own.takeIf { it.isNotBlank() }).joinToString(" ")
    }

    /** yt-dlp CLI-syntax --extractor-args string(s), e.g. "youtube:player_client=android,web".
     * Multiple IE_KEY:ARGS blocks can be whitespace-separated, mirroring how --extractor-args can
     * be repeated on the real CLI for different extractors. gallery-dl isn't wired to this — its
     * own "Extra arguments" field already accepts arbitrary CLI flags including per-extractor
     * config, so there's no separate mechanism needed there the way there is for yt-dlp's more
     * restrictive extra_args field (only flat "key=value" pairs, not this nested syntax). */
    fun getExtractorArgs(context: Context): String {
        return prefs(context).getString(KEY_EXTRACTOR_ARGS, "") ?: ""
    }

    fun setExtractorArgs(context: Context, args: String) {
        prefs(context).edit().putString(KEY_EXTRACTOR_ARGS, args).apply()
    }

    /** The user's saved filename templates, as offered by the download preview sheet's
     * "Filename Templates" screen. Stored newline-separated rather than as JSON: a template is a
     * single-line format string (see DEFAULT_FILENAME_FORMAT) and can't itself contain a newline,
     * so there's nothing to escape and nothing to parse wrongly. Empty until the user saves one —
     * the sheet shows its own empty state rather than shipping sample templates. */
    fun getFilenameTemplates(context: Context): List<String> {
        val stored = prefs(context).getString(KEY_FILENAME_TEMPLATES, null)
        val raw = if (stored == null) DEFAULT_FILENAME_TEMPLATES else stored
        return raw
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun setFilenameTemplates(context: Context, templates: List<String>) {
        prefs(context).edit().putString(KEY_FILENAME_TEMPLATES, templates.joinToString("\n")).apply()
    }

    /** Returns false when [template] is blank or already saved, so the caller can report that
     * rather than silently appearing to succeed while the list is unchanged. */
    fun addFilenameTemplate(context: Context, template: String): Boolean {
        val trimmed = template.trim().replace("\n", " ")
        if (trimmed.isEmpty()) return false
        val existing = getFilenameTemplates(context)
        if (trimmed in existing) return false
        setFilenameTemplates(context, existing + trimmed)
        return true
    }

    fun removeFilenameTemplate(context: Context, template: String) {
        setFilenameTemplates(context, getFilenameTemplates(context).filterNot { it == template })
    }

    fun getCookies(context: Context): String {
        return CookieStore.read(context)
    }

    fun getConcurrentDownloads(context: Context): Int {
        return prefs(context).getInt(KEY_CONCURRENT_DOWNLOADS, DEFAULT_CONCURRENT_DOWNLOADS)
            .coerceIn(1, MAX_CONCURRENT_DOWNLOADS)
    }

    fun setConcurrentDownloads(context: Context, count: Int) {
        prefs(context).edit().putInt(KEY_CONCURRENT_DOWNLOADS, count.coerceIn(1, MAX_CONCURRENT_DOWNLOADS)).apply()
    }

    /** Whether [getConcurrentDownloads]'s own slider value actually applies — same on/off-plus-
     * value shape as [isMaxFilesizeEnabled]/[isDownloadDelayEnabled]. Defaults to true so an
     * existing install (already running [DEFAULT_CONCURRENT_DOWNLOADS] = 2 at once) sees no
     * behavior change until the user actually touches this toggle; off means exactly one download
     * runs at a time regardless of whatever the slider is set to underneath. */
    fun isConcurrentDownloadsEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_CONCURRENT_DOWNLOADS_ENABLED, true)
    }

    fun setConcurrentDownloadsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CONCURRENT_DOWNLOADS_ENABLED, enabled).apply()
    }

    /** The value to actually apply — 1 whenever the toggle is off, so call sites don't need to
     * re-check [isConcurrentDownloadsEnabled] themselves (same shape as [getEffectiveMaxFilesize]/
     * [getEffectiveDownloadDelaySeconds]). */
    fun getEffectiveConcurrentDownloads(context: Context): Int {
        if (!isConcurrentDownloadsEnabled(context)) return 1
        return getConcurrentDownloads(context)
    }

    fun isWifiOnly(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_WIFI_ONLY, false)
    }

    fun setWifiOnly(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
    }

    fun isScheduleEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_SCHEDULE_ENABLED, false)
    }

    fun setScheduleEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SCHEDULE_ENABLED, enabled).apply()
    }

    /** Ported from YTDLnis's own "Use alarm for scheduling" — an AlarmManager backstop
     * (DownloadDispatcher.scheduleWindowAlarm) that wakes the device near the Schedule window's
     * real open time, since a long WorkManager setInitialDelay() alone has no absolute wall-clock
     * target and Doze/App Standby can defer it well past the intended moment. On by default —
     * scheduleWindowAlarm() only ever actually arms an alarm when isScheduleEnabled is *also*
     * true, so this has zero effect on anyone not using the Schedule window at all; for anyone who
     * does turn it on, this backstop should just come along automatically rather than needing a
     * second, easy-to-miss toggle to get scheduling that actually fires on time. Still its own
     * separate toggle underneath "Restrict to time window" for turning it back off specifically. */
    fun isAlarmSchedulingEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_ALARM_SCHEDULING_ENABLED, true)
    }

    fun setAlarmSchedulingEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ALARM_SCHEDULING_ENABLED, enabled).apply()
    }

    /** Minutes since midnight (0-1439). */
    fun getScheduleStartMinutes(context: Context): Int {
        return prefs(context).getInt(KEY_SCHEDULE_START_MIN, 0)
    }

    fun getScheduleEndMinutes(context: Context): Int {
        return prefs(context).getInt(KEY_SCHEDULE_END_MIN, 23 * 60 + 59)
    }

    fun setScheduleWindow(context: Context, startMinutes: Int, endMinutes: Int) {
        prefs(context).edit()
            .putInt(KEY_SCHEDULE_START_MIN, startMinutes)
            .putInt(KEY_SCHEDULE_END_MIN, endMinutes)
            .apply()
    }

    /** gallery-dl --limit-rate syntax, e.g. "500k" or "2M". Blank means unlimited. */
    fun getSpeedLimit(context: Context): String {
        return prefs(context).getString(KEY_SPEED_LIMIT, "") ?: ""
    }

    fun setSpeedLimit(context: Context, limit: String) {
        // Both engines' parsers are strict about the unit suffix being a single letter (k/M/G) —
        // gallery-dl's own --limit-rate parser raises outright on "500kb"/"2MB", and yt_dlp_
        // wrapper.py's own _parse_rate() regex (^\s*([\d.]+)\s*([kKmMgG]?)\s*$) just as strictly
        // fails to match, silently dropping the limit instead. The UI hint says "500k"/"2M", but
        // typing the trailing "B" out of habit (a very natural thing to type for a byte unit) used
        // to fatally break gallery-dl's own downloads and silently no-op yt-dlp's. Stripping one
        // trailing b/B here (not deeper validation — this is the one specific, reported failure
        // shape) shields both engines from it before it's ever persisted or handed to either.
        val sanitized = limit.trim().replace(Regex("(?i)b$"), "")
        prefs(context).edit().putString(KEY_SPEED_LIMIT, sanitized).apply()
    }

    /** Whether [getSpeedLimit] actually applies — defaults true so an existing install (where a
     * blank value already meant "unlimited" either way) sees no behavior change; off forces
     * unlimited even if a real limit is still saved underneath, without erasing it. */
    fun isSpeedLimitEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_SPEED_LIMIT_ENABLED, true)
    }

    fun setSpeedLimitEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SPEED_LIMIT_ENABLED, enabled).apply()
    }

    fun getEffectiveSpeedLimit(context: Context): String {
        if (!isSpeedLimitEnabled(context)) return ""
        return getSpeedLimit(context)
    }

    fun isMaxFilesizeEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_MAX_FILESIZE_ENABLED, false)
    }

    fun setMaxFilesizeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MAX_FILESIZE_ENABLED, enabled).apply()
    }

    /** gallery-dl/yt-dlp size syntax, e.g. "500k" or "2M" or "1G". Blank means unlimited. Only
     * applied to downloads when [isMaxFilesizeEnabled] is also true. */
    fun getMaxFilesize(context: Context): String {
        return prefs(context).getString(KEY_MAX_FILESIZE, "") ?: ""
    }

    fun setMaxFilesize(context: Context, value: String) {
        // Same trailing b/B footgun as setSpeedLimit() above — see its comment.
        val sanitized = value.trim().replace(Regex("(?i)b$"), "")
        prefs(context).edit().putString(KEY_MAX_FILESIZE, sanitized).apply()
    }

    /** The value to actually hand to a download's engine call — null when the limit is off or
     * unset, so call sites don't need to re-check [isMaxFilesizeEnabled] themselves. */
    fun getEffectiveMaxFilesize(context: Context): String? {
        if (!isMaxFilesizeEnabled(context)) return null
        return getMaxFilesize(context).takeIf { it.isNotBlank() }
    }

    /** http(s):// or socks5:// proxy URL, e.g. "socks5://user:pass@127.0.0.1:1080". Blank means
     * no proxy — both engines' own default (env vars aside, which this app doesn't otherwise
     * touch). */
    fun getProxyUrl(context: Context): String {
        return prefs(context).getString(KEY_PROXY_URL, "") ?: ""
    }

    fun setProxyUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_PROXY_URL, url.trim()).apply()
    }

    /** Whether [getProxyUrl] actually applies — defaults true (an existing saved URL was already
     * being used; a blank one was already a no-op either way). Off forces no proxy without
     * erasing the saved URL, so it can be flipped back on later. */
    fun isProxyEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_PROXY_ENABLED, true)
    }

    fun setProxyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PROXY_ENABLED, enabled).apply()
    }

    fun getEffectiveProxyUrl(context: Context): String {
        if (!isProxyEnabled(context)) return ""
        return getProxyUrl(context)
    }

    /** A user-chosen SAF folder to save downloads into, or null to use the default
     * Download/Comfort location (the only option that's guaranteed to show up in Gallery apps). */
    fun getDownloadLocationUri(context: Context): Uri? {
        val stored = prefs(context).getString(KEY_DOWNLOAD_LOCATION_URI, null) ?: return null
        return runCatching { Uri.parse(stored) }.getOrNull()
    }

    fun setDownloadLocationUri(context: Context, uri: Uri?) {
        prefs(context).edit().putString(KEY_DOWNLOAD_LOCATION_URI, uri?.toString()).apply()
    }

    /** Global "pause all" toggle: while true, new downloads are queued but not dispatched to
     * WorkManager until the user resumes. */
    fun isGloballyPaused(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_GLOBAL_PAUSE, false)
    }

    fun setGloballyPaused(context: Context, paused: Boolean) {
        prefs(context).edit().putBoolean(KEY_GLOBAL_PAUSE, paused).apply()
    }

    /** Falls back to the old KEY_INSTANT_SHARE boolean (pre-dating this 3-way setting) on an
     * upgrade so an existing install's choice carries over unchanged; never chosen at all,
     * ALWAYS_ASK. */
    fun getShareMode(context: Context): ShareMode {
        val stored = prefs(context).getString(KEY_SHARE_MODE, null)
        if (stored != null) return runCatching { ShareMode.valueOf(stored) }.getOrDefault(ShareMode.ALWAYS_ASK)
        // Never chosen: Always ask (a share asks Configure or Instant each time).
        if (!prefs(context).contains(KEY_INSTANT_SHARE)) return ShareMode.ALWAYS_ASK
        return if (prefs(context).getBoolean(KEY_INSTANT_SHARE, false)) ShareMode.INSTANT else ShareMode.CONFIGURE
    }

    fun setShareMode(context: Context, mode: ShareMode) {
        prefs(context).edit().putString(KEY_SHARE_MODE, mode.name).apply()
    }

    fun isLibraryGridView(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_LIBRARY_GRID_VIEW, false)
    }

    /** The Library grid's tile size, set by pinching: 0 small, 1 default, 2 large. */
    fun getLibraryGridSize(context: Context): Int = prefs(context).getInt(KEY_LIBRARY_GRID_SIZE, 1)

    fun setLibraryGridSize(context: Context, size: Int) {
        prefs(context).edit().putInt(KEY_LIBRARY_GRID_SIZE, size).apply()
    }

    fun setLibraryGridView(context: Context, gridView: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIBRARY_GRID_VIEW, gridView).apply()
    }

    fun getVideoQuality(context: Context): VideoQuality {
        val stored = prefs(context).getString(KEY_VIDEO_QUALITY, VideoQuality.BEST.name)
        return runCatching { VideoQuality.valueOf(stored ?: VideoQuality.BEST.name) }.getOrDefault(VideoQuality.BEST)
    }

    fun setVideoQuality(context: Context, quality: VideoQuality) {
        prefs(context).edit().putString(KEY_VIDEO_QUALITY, quality.name).apply()
    }

    fun isDownloadSubtitles(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_DOWNLOAD_SUBTITLES, false)
    }

    fun setDownloadSubtitles(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DOWNLOAD_SUBTITLES, enabled).apply()
    }

    fun getSubtitleLanguages(context: Context): String {
        return prefs(context).getString(KEY_SUBTITLE_LANGUAGES, SubtitleLanguage.DEFAULT)?.takeIf { it.isNotBlank() } ?: SubtitleLanguage.DEFAULT
    }

    /** A requested language with no uploaded track gets the site's auto-generated one (YouTube
     * also translates them into any language). */
    fun isSubtitleAuto(context: Context): Boolean = prefs(context).getBoolean(KEY_SUBTITLE_AUTO, true)

    fun setSubtitleAuto(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SUBTITLE_AUTO, enabled).apply()
    }

    fun setSubtitleLanguages(context: Context, languages: String) {
        prefs(context).edit().putString(KEY_SUBTITLE_LANGUAGES, languages.trim()).apply()
    }

    /** Registrable domains (e.g. "reddit.com" — same grouping key the Cookies & Login screen's
     * own per-site rows use) whose saved cookies exist but shouldn't actually be sent — the
     * per-site toggle there. Comma-separated string, same convention as [getSubtitleLanguages],
     * rather than a StringSet (SharedPreferences' own StringSet requires a defensive copy before
     * every mutation or edits silently alias the same underlying Set — not worth it for a value
     * this small and infrequently changed). */
    fun getDisabledCookieDomains(context: Context): Set<String> {
        return (prefs(context).getString(KEY_DISABLED_COOKIE_DOMAINS, "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun setCookieDomainEnabled(context: Context, domain: String, enabled: Boolean) {
        val current = getDisabledCookieDomains(context).toMutableSet()
        if (enabled) current.remove(domain) else current.add(domain)
        prefs(context).edit().putString(KEY_DISABLED_COOKIE_DOMAINS, current.joinToString(",")).apply()
    }

    /** Filters raw Netscape cookies.txt content down to only the domains NOT in [disabledDomains]
     * — see [UserAgentPreferences.filterCookiesByDisabledDomains]. */
    fun filterCookiesByDisabledDomains(content: String, disabledDomains: Set<String>): String =
        UserAgentPreferences.filterCookiesByDisabledDomains(content, disabledDomains)

    fun isEmbedThumbnail(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_EMBED_THUMBNAIL, false)
    }

    fun setEmbedThumbnail(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EMBED_THUMBNAIL, enabled).apply()
    }

    fun isEmbedMetadata(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_EMBED_METADATA, false)
    }

    fun setEmbedMetadata(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EMBED_METADATA, enabled).apply()
    }

    /** Lyrics added to downloaded songs (from LRCLIB): "synced" (time-stamped, the default),
     * "plain", or "off". */
    fun getLyricsMode(context: Context): String =
        prefs(context).getString(KEY_LYRICS, LYRICS_SYNCED)?.takeIf { it in LYRICS_MODES } ?: LYRICS_SYNCED

    fun setLyricsMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_LYRICS, mode).apply()
    }

    /** Whether synced lyrics are also saved as a .lrc file beside the song. */
    fun isLyricsLrcFile(context: Context): Boolean = prefs(context).getBoolean(KEY_LYRICS_LRC, true)

    fun setLyricsLrcFile(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LYRICS_LRC, enabled).apply()
    }

    /** Whether synced lyrics strip inline word timestamps and duet markers for external players. */
    fun isLyricsPlainLrc(context: Context): Boolean = prefs(context).getBoolean(KEY_LYRICS_PLAIN_LRC, false)

    fun setLyricsPlainLrc(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LYRICS_PLAIN_LRC, enabled).apply()
    }

    /** Whether YouTube lyrics alignment may fall back to SponsorBlock (sponsor.ajay.app) intros. */
    fun isLyricsSponsorBlock(context: Context): Boolean = prefs(context).getBoolean(KEY_LYRICS_SPONSORBLOCK, false)

    fun setLyricsSponsorBlock(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LYRICS_SPONSORBLOCK, enabled).apply()
    }

    /** Whether downloads saved under the old Pictures/Movies/Music folders have been moved into
     * Download/Comfort's subfolders (MediaStoreHelper.organizeSavedFiles, once). */
    fun isSavedFilesOrganized(context: Context): Boolean = prefs(context).getBoolean(KEY_SAVED_FILES_ORGANIZED, false)

    fun setSavedFilesOrganized(context: Context) {
        prefs(context).edit().putBoolean(KEY_SAVED_FILES_ORGANIZED, true).apply()
    }

    private const val KEY_SAVED_FILES_ORGANIZED = "saved_files_organized"

    /** Whether files saved under the old naming have been renamed (MediaStoreHelper.tidyOldNames, once). */
    fun isOldNamesTidied(context: Context): Boolean = prefs(context).getBoolean(KEY_OLD_NAMES_TIDIED, false)

    fun setOldNamesTidied(context: Context) {
        prefs(context).edit().putBoolean(KEY_OLD_NAMES_TIDIED, true).apply()
    }

    // "_2": ids got shortened after the first rename ran.
    private const val KEY_OLD_NAMES_TIDIED = "old_names_tidied_2"

    /** Whether the files saved under a name starting with a dot were renamed
     * (MediaStoreHelper.unhideSavedFiles): once per install. */
    fun isSavedFilesUnhidden(context: Context): Boolean = prefs(context).getBoolean(KEY_SAVED_FILES_UNHIDDEN, false)

    fun setSavedFilesUnhidden(context: Context) {
        prefs(context).edit().putBoolean(KEY_SAVED_FILES_UNHIDDEN, true).apply()
    }

    private const val KEY_SAVED_FILES_UNHIDDEN = "saved_files_unhidden"

    /** The Queue page's chip row slides to its end and back to show there's more past the edge —
     * only the first few times the page opens; after that it's known and the motion just distracts.
     * Counts one more showing and says whether this one still gets it. */
    fun takeQueueChipsHint(context: Context): Boolean {
        val shown = prefs(context).getInt(KEY_QUEUE_CHIPS_HINTS, 0)
        if (shown >= QUEUE_CHIPS_HINT_TIMES) return false
        prefs(context).edit().putInt(KEY_QUEUE_CHIPS_HINTS, shown + 1).apply()
        return true
    }

    private const val KEY_QUEUE_CHIPS_HINTS = "queue_chips_hints_shown"
    private const val QUEUE_CHIPS_HINT_TIMES = 3

    const val LYRICS_SYNCED = "synced"
    const val LYRICS_PLAIN = "plain"
    const val LYRICS_OFF = "off"
    private val LYRICS_MODES = setOf(LYRICS_SYNCED, LYRICS_PLAIN, LYRICS_OFF)

    /** Saves a per-item JSON metadata sidecar alongside each download — gallery-dl's
     * --write-metadata, yt-dlp's --write-info-json plus --write-description. */
    fun isWriteInfoFiles(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_WRITE_INFO_FILES, false)
    }

    fun setWriteInfoFiles(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WRITE_INFO_FILES, enabled).apply()
    }

    /** Whether a link to a video inside a playlist (watch?v=…&list=…) downloads just that video
     * (true, the default) or the whole playlist. On by default since 2026-11-02: a video shared
     * from inside a playlist, with Sharing mode on Instant, downloaded every video in it without a
     * word. It was off because, with the then-broken YouTube challenge solver, it made extraction
     * take 60-250 s instead of ~6 s (see yt_dlp_wrapper.py); yt-dlp-ejs is bundled since. A plain
     * playlist or channel link isn't affected (there's no single video in it). */
    fun isNoPlaylist(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NO_PLAYLIST, true)
    }

    fun setNoPlaylist(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NO_PLAYLIST, enabled).apply()
    }

    /** Whether an in-progress live stream downloads from its actual start instead of from the
     * current moment (yt-dlp's own --live-from-start). A no-op for any URL that isn't currently
     * live, so safe to leave on as a global default unlike most other per-download choices. */
    fun isLiveFromStart(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_LIVE_FROM_START, false)
    }

    fun setLiveFromStart(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIVE_FROM_START, enabled).apply()
    }

    // Drives the small red badge on the Settings tab / About row — set by MainScreen's rate-limited
    // auto-check (see ENGINE_UPDATE_CHECK_INTERVAL_MS) so the badge survives without re-hitting
    // PyPI on every recomposition, and cleared once the user actually opens the Engines section
    // (which always does its own fresh check regardless of this cached flag).
    fun getEngineUpdateLastCheckMs(context: Context): Long = prefs(context).getLong(KEY_ENGINE_UPDATE_LAST_CHECK_MS, 0L)

    fun setEngineUpdateLastCheckMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(KEY_ENGINE_UPDATE_LAST_CHECK_MS, ms).apply()
    }

    fun isEngineUpdateAvailable(context: Context): Boolean = prefs(context).getBoolean(KEY_ENGINE_UPDATE_AVAILABLE, false)

    fun setEngineUpdateAvailable(context: Context, available: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENGINE_UPDATE_AVAILABLE, available).apply()
    }

    // Same "cached flag + rate-limited re-check" shape as the engine-update pair above, just for
    // AppUpdater's own GitHub Releases check instead of PyPI.
    fun getAppUpdateLastCheckMs(context: Context): Long = prefs(context).getLong(KEY_APP_UPDATE_LAST_CHECK_MS, 0L)

    fun setAppUpdateLastCheckMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(KEY_APP_UPDATE_LAST_CHECK_MS, ms).apply()
    }

    fun isAppUpdateAvailable(context: Context): Boolean = prefs(context).getBoolean(KEY_APP_UPDATE_AVAILABLE, false)

    fun setAppUpdateAvailable(context: Context, available: Boolean) {
        prefs(context).edit().putBoolean(KEY_APP_UPDATE_AVAILABLE, available).apply()
    }

    /** The container for yt-dlp video downloads; gallery-dl-sourced items keep whatever extension
     * the site actually served. MP4 biases format choice toward H.264/AAC and re-encodes anything
     * else (VP9/AV1/Opus) into an MP4 that plays everywhere — yt_dlp_wrapper.py's _Mp4ConvertPP.
     * MKV takes every stream as it is. */
    fun getOutputFormat(context: Context): OutputFormat {
        val stored = prefs(context).getString(KEY_OUTPUT_FORMAT, OutputFormat.MKV.name)
        return runCatching { OutputFormat.valueOf(stored ?: OutputFormat.MKV.name) }.getOrDefault(OutputFormat.MKV)
    }

    fun setOutputFormat(context: Context, format: OutputFormat) {
        prefs(context).edit().putString(KEY_OUTPUT_FORMAT, format.name).apply()
    }

    /** Which audio track a video with dubs downloads: AudioLanguage.ORIGINAL (default), .APP or a
     * language code. */
    fun getAudioLanguage(context: Context): String =
        prefs(context).getString(KEY_AUDIO_LANGUAGE, AudioLanguage.ORIGINAL) ?: AudioLanguage.ORIGINAL

    fun setAudioLanguage(context: Context, language: String) {
        prefs(context).edit().putString(KEY_AUDIO_LANGUAGE, language).apply()
    }

    fun getAudioFormat(context: Context): AudioFormat {
        val stored = prefs(context).getString(KEY_AUDIO_FORMAT, AudioFormat.ORIGINAL.name)
        return runCatching { AudioFormat.valueOf(stored ?: AudioFormat.ORIGINAL.name) }.getOrDefault(AudioFormat.ORIGINAL)
    }

    fun setAudioFormat(context: Context, format: AudioFormat) {
        prefs(context).edit().putString(KEY_AUDIO_FORMAT, format.name).apply()
    }

    /** Levels audio downloads to the same loudness (EBU R128, -16 LUFS) — a re-encode, so off by default. */
    fun isNormalizeAudio(context: Context): Boolean = prefs(context).getBoolean(KEY_NORMALIZE_AUDIO, false)

    fun isMusicTags(context: Context): Boolean = prefs(context).getBoolean(KEY_MUSIC_TAGS, true)

    fun setMusicTags(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MUSIC_TAGS, enabled).apply()
    }

    fun setNormalizeAudio(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NORMALIZE_AUDIO, enabled).apply()
    }

    /** Still WebP pictures are saved as JPG (ImageConverter) — off by default, WebP is smaller. */
    fun isWebpToJpg(context: Context): Boolean = prefs(context).getBoolean(KEY_WEBP_TO_JPG, false)

    fun setWebpToJpg(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEBP_TO_JPG, enabled).apply()
    }

    /** Videos in the media viewer start with sound (off: muted until unmuted or volume up). */
    fun isViewerSound(context: Context): Boolean = prefs(context).getBoolean(KEY_VIEWER_SOUND, true)

    fun setViewerSound(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIEWER_SOUND, enabled).apply()
    }

    // User-agent & cookie-domain user-agent preferences — delegated to UserAgentPreferences.
    fun getInstagramUserAgentMode(context: Context): String = UserAgentPreferences.getInstagramUserAgentMode(context)
    fun getInstagramUserAgentCustom(context: Context): String = UserAgentPreferences.getInstagramUserAgentCustom(context)
    fun setInstagramUserAgent(context: Context, mode: String, custom: String) = UserAgentPreferences.setInstagramUserAgent(context, mode, custom)
    fun instagramUserAgent(context: Context): String = userAgent(context, DownloadEngine.INSTALOADER)
    fun getUserAgentMode(context: Context, engine: DownloadEngine): String = UserAgentPreferences.getUserAgentMode(context, engine)
    fun getUserAgentCustom(context: Context, engine: DownloadEngine): String = UserAgentPreferences.getUserAgentCustom(context, engine)
    fun setUserAgent(context: Context, engine: DownloadEngine, mode: String, custom: String) = UserAgentPreferences.setUserAgent(context, engine, mode, custom)
    fun userAgent(context: Context, engine: DownloadEngine, url: String? = null): String = UserAgentPreferences.userAgent(context, engine, url)
    fun browserDesktopUserAgent(context: Context): String = UserAgentPreferences.browserDesktopUserAgent(context)
    fun getCookieUserAgent(context: Context, domain: String): String? = UserAgentPreferences.getCookieUserAgent(context, domain)
    fun setCookieUserAgent(context: Context, domain: String, userAgent: String) = UserAgentPreferences.setCookieUserAgent(context, domain, userAgent)

    // Engine forks & update channels — delegated to EnginePreferences.
    fun getEngineFork(context: Context, packageName: String): String = EnginePreferences.getEngineFork(context, packageName)
    fun getEngineForkBranch(context: Context, packageName: String): String = EnginePreferences.getEngineForkBranch(context, packageName)
    fun setEngineFork(context: Context, packageName: String, repo: String, branch: String) = EnginePreferences.setEngineFork(context, packageName, repo, branch)
    fun getYtDlpUpdateChannel(context: Context): EngineUpdateChannel = EnginePreferences.getYtDlpUpdateChannel(context)
    fun setYtDlpUpdateChannel(context: Context, channel: EngineUpdateChannel) = EnginePreferences.setYtDlpUpdateChannel(context, channel)
    fun getGalleryDlUpdateChannel(context: Context): EngineUpdateChannel = EnginePreferences.getGalleryDlUpdateChannel(context)
    fun setGalleryDlUpdateChannel(context: Context, channel: EngineUpdateChannel) = EnginePreferences.setGalleryDlUpdateChannel(context, channel)
    fun getInstaloaderUpdateChannel(context: Context): EngineUpdateChannel = EnginePreferences.getInstaloaderUpdateChannel(context)
    fun setInstaloaderUpdateChannel(context: Context, channel: EngineUpdateChannel) = EnginePreferences.setInstaloaderUpdateChannel(context, channel)

    /** How many times a failed request (extraction, or an individual file/fragment fetch) gets
     * retried before the download actually fails. Shared by both engines — see
     * yt_dlp_wrapper.py's retries/fragment_retries and gallery_dl_wrapper.py's
     * extractor.retries/downloader.retries. */
    fun getNetworkRetries(context: Context): Int {
        return prefs(context).getInt(KEY_NETWORK_RETRIES, DEFAULT_NETWORK_RETRIES).coerceIn(1, MAX_NETWORK_RETRIES)
    }

    fun setNetworkRetries(context: Context, retries: Int) {
        prefs(context).edit().putInt(KEY_NETWORK_RETRIES, retries.coerceIn(1, MAX_NETWORK_RETRIES)).apply()
    }

    /** Whether [getNetworkRetries] actually applies — defaults true so an existing install (which
     * always applied [DEFAULT_NETWORK_RETRIES] regardless) sees no behavior change; off means
     * "" — neither engine gets an explicit --retries, falling back to its own built-in default
     * instead of this app's chosen one. */
    fun isNetworkRetriesEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NETWORK_RETRIES_ENABLED, true)
    }

    fun setNetworkRetriesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NETWORK_RETRIES_ENABLED, enabled).apply()
    }

    /** String form (empty when disabled) — matches the shape DownloadWorker already hands both
     * engines' own CLI-arg lists as. */
    fun getEffectiveNetworkRetries(context: Context): String {
        if (!isNetworkRetriesEnabled(context)) return ""
        return getNetworkRetries(context).toString()
    }

    /** How many times a failed fragment fetch (one piece of an HLS/DASH merge download) is
     * retried, independent of [getNetworkRetries]'s whole-request budget — yt-dlp only, via
     * yt_dlp_wrapper.py's own fragment_retries kwarg (gallery-dl has no fragment concept). */
    fun getFragmentRetries(context: Context): Int {
        return prefs(context).getInt(KEY_FRAGMENT_RETRIES, DEFAULT_FRAGMENT_RETRIES).coerceIn(1, MAX_FRAGMENT_RETRIES)
    }

    fun setFragmentRetries(context: Context, retries: Int) {
        prefs(context).edit().putInt(KEY_FRAGMENT_RETRIES, retries.coerceIn(1, MAX_FRAGMENT_RETRIES)).apply()
    }

    /** Whether [getFragmentRetries] actually applies — defaults false, since before this setting
     * existed a fragment's retry budget silently rode along with [getNetworkRetries] instead
     * (yt_dlp_wrapper.py's "retries" sets both retries and fragment_retries to the same count);
     * off means yt_dlp_wrapper.py leaves fragment_retries to fall back to that shared value. */
    fun isFragmentRetriesEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_FRAGMENT_RETRIES_ENABLED, false)
    }

    fun setFragmentRetriesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FRAGMENT_RETRIES_ENABLED, enabled).apply()
    }

    /** String form (empty when disabled) — matches the shape DownloadWorker already hands both
     * engines' own CLI-arg lists as. */
    fun getEffectiveFragmentRetries(context: Context): String {
        if (!isFragmentRetriesEnabled(context)) return ""
        return getFragmentRetries(context).toString()
    }

    /** How long a single stalled read/connect is allowed before the engine gives up on it (and
     * falls back to its own retry handling). Shared by both engines — yt_dlp_wrapper.py's
     * socket_timeout and gallery_dl_wrapper.py's extractor.timeout/downloader.timeout. Off means
     * each engine's own built-in default (yt-dlp: 20s, gallery-dl: 30s). */
    fun getSocketTimeoutSeconds(context: Context): Int {
        return prefs(context).getInt(KEY_SOCKET_TIMEOUT_SECONDS, 20).coerceIn(1, 300)
    }

    fun setSocketTimeoutSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_SOCKET_TIMEOUT_SECONDS, seconds.coerceIn(1, 300)).apply()
    }

    fun isSocketTimeoutEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_SOCKET_TIMEOUT_ENABLED, false)
    }

    fun setSocketTimeoutEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SOCKET_TIMEOUT_ENABLED, enabled).apply()
    }

    fun getEffectiveSocketTimeoutSeconds(context: Context): String {
        if (!isSocketTimeoutEnabled(context)) return ""
        return getSocketTimeoutSeconds(context).toString()
    }

    /** yt-dlp only (--buffer-size has no gallery-dl equivalent) — the download-stream read chunk
     * size, in KB. yt-dlp's own default is 1024 KB; off leaves it at that. */
    fun getBufferSizeKb(context: Context): Int {
        return prefs(context).getInt(KEY_BUFFER_SIZE_KB, 1024).coerceIn(1, 65536)
    }

    fun setBufferSizeKb(context: Context, kb: Int) {
        prefs(context).edit().putInt(KEY_BUFFER_SIZE_KB, kb.coerceIn(1, 65536)).apply()
    }

    fun isBufferSizeEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_BUFFER_SIZE_ENABLED, false)
    }

    fun setBufferSizeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BUFFER_SIZE_ENABLED, enabled).apply()
    }

    fun getEffectiveBufferSizeKb(context: Context): String {
        if (!isBufferSizeEnabled(context)) return ""
        return getBufferSizeKb(context).toString()
    }

    /** yt-dlp only — a raw format selector (e.g. "137+140", or any of yt-dlp's own -f expression
     * syntax) that fully replaces the app's own quality-cap-derived selector for every download,
     * for power users who want exact control. Empty (the default) leaves the normal quality
     * picker in charge — this is yt_dlp_wrapper.py's own pre-existing format_selector kwarg,
     * previously never actually wired up to a Settings field. */
    fun getFormatIdOverride(context: Context): String {
        return prefs(context).getString(KEY_FORMAT_ID_OVERRIDE, "") ?: ""
    }

    fun setFormatIdOverride(context: Context, formatId: String) {
        prefs(context).edit().putString(KEY_FORMAT_ID_OVERRIDE, formatId).apply()
    }

    /** yt-dlp only — rotates through multiple internal YouTube API clients (android/web/ios)
     * instead of just "web", so a throttled or degraded endpoint on one client falls back to
     * another rather than failing the whole download. A default only: an explicit
     * "youtube:player_client=..." already present in the free-text Extractor arguments field
     * (Settings > Advanced) still wins. On by default — free resilience with no real downside: if
     * one client's endpoint is throttled, yt-dlp falls back to another instead of failing outright. */
    fun isYoutubeClientRotationEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_YOUTUBE_CLIENT_ROTATION_ENABLED, true)
    }

    fun setYoutubeClientRotationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_YOUTUBE_CLIENT_ROTATION_ENABLED, enabled).apply()
    }

    /** A YouTube playlist's next songs (or videos) looked up while one downloads (yt_dlp_wrapper's
     * _PlaylistPrefetch). On by default: a playlist came down in about half the time on the phone;
     * off, one entry at a time as yt-dlp does it, for a slow or metered connection. */
    fun isPlaylistLookAhead(context: Context): Boolean = prefs(context).getBoolean(KEY_PLAYLIST_LOOK_AHEAD, true)

    fun setPlaylistLookAhead(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PLAYLIST_LOOK_AHEAD, enabled).apply()
    }

    /** yt-dlp, gallery-dl, and Instaloader: a real browser's TLS handshake (via curl_cffi, arm64-v8a and armeabi-v7a) for every
     * request and download, so the site sees a genuine browser fingerprint instead of a
     * recognizable script signature. yt_dlp_wrapper.py also does this unconditionally for one
     * specific, reproduced case (a Reddit share-link redirect getting WAF-blocked). On by default
     * since 2026-12-09 (the user's choice): Instagram's requests looked like a script's without it
     * (instaloader_wrapper's _ChromeTlsAdapter). Was off by default: curl_cffi's profiles track
     * real browser versions and can go stale. */
    fun isImpersonateEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_IMPERSONATE_ENABLED, true)
    }

    fun setImpersonateEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_IMPERSONATE_ENABLED, enabled).apply()
    }

    // Engine enablement, site host rules, engine ordering, aria2, and update prompt state — delegated to EnginePreferences.
    fun isEngineEnabled(context: Context, engine: DownloadEngine): Boolean = EnginePreferences.isEngineEnabled(context, engine)
    fun setEngineEnabled(context: Context, engine: DownloadEngine, enabled: Boolean) = EnginePreferences.setEngineEnabled(context, engine, enabled)
    fun getSiteHosts(context: Context, key: String): Set<String> = EnginePreferences.getSiteHosts(context, key)
    fun setSiteHosts(context: Context, key: String, hosts: Set<String>) = EnginePreferences.setSiteHosts(context, key, hosts)
    fun setAllSiteHostSets(context: Context, yt: Set<String>, gdl: Set<String>, removed: Set<String>, both: Set<String>, deleted: Set<String>) =
        EnginePreferences.setAllSiteHostSets(context, yt, gdl, removed, both, deleted)
    fun getEngineOrder(context: Context): List<String>? = EnginePreferences.getEngineOrder(context)
    fun setEngineOrder(context: Context, order: List<String>) = EnginePreferences.setEngineOrder(context, order)
    fun isInstaloaderForInstagram(context: Context): Boolean = EnginePreferences.isInstaloaderForInstagram(context)
    fun setInstaloaderForInstagram(context: Context, enabled: Boolean) = EnginePreferences.setInstaloaderForInstagram(context, enabled)
    fun isAria2Enabled(context: Context): Boolean = EnginePreferences.isAria2Enabled(context)
    fun setAria2Enabled(context: Context, enabled: Boolean) = EnginePreferences.setAria2Enabled(context, enabled)

    const val KEY_ARIA2_OFF_SINCE = "aria2_off_since_ms"

    fun getAria2OffSinceMs(context: Context): Long = EnginePreferences.getAria2OffSinceMs(context)
    fun setAria2OffSinceMs(context: Context, ms: Long) = EnginePreferences.setAria2OffSinceMs(context, ms)
    fun getPromptedAppVersion(context: Context): String? = EnginePreferences.getPromptedAppVersion(context)
    fun setPromptedAppVersion(context: Context, version: String) = EnginePreferences.setPromptedAppVersion(context, version)
    fun getPromptedAppAtMs(context: Context): Long = EnginePreferences.getPromptedAppAtMs(context)
    fun setPromptedAppAtMs(context: Context, ms: Long) = EnginePreferences.setPromptedAppAtMs(context, ms)
    fun getPromptedAppCount(context: Context): Int = EnginePreferences.getPromptedAppCount(context)
    fun setPromptedAppCount(context: Context, count: Int) = EnginePreferences.setPromptedAppCount(context, count)
    fun getNotifiedAppVersion(context: Context): String? = EnginePreferences.getNotifiedAppVersion(context)
    fun setNotifiedAppVersion(context: Context, version: String) = EnginePreferences.setNotifiedAppVersion(context, version)
    fun getNotifiedAppAtMs(context: Context): Long = EnginePreferences.getNotifiedAppAtMs(context)
    fun setNotifiedAppAtMs(context: Context, ms: Long) = EnginePreferences.setNotifiedAppAtMs(context, ms)
    fun getNotifiedAppCount(context: Context): Int = EnginePreferences.getNotifiedAppCount(context)
    fun setNotifiedAppCount(context: Context, count: Int) = EnginePreferences.setNotifiedAppCount(context, count)
    fun getPromptedEngineVersions(context: Context): String? = EnginePreferences.getPromptedEngineVersions(context)
    fun setPromptedEngineVersions(context: Context, versions: String) = EnginePreferences.setPromptedEngineVersions(context, versions)
    fun getEngineUpdatesPutOff(context: Context): Set<String> = EnginePreferences.getEngineUpdatesPutOff(context)
    fun setEngineUpdatePutOff(context: Context, engine: String, putOff: Boolean) = EnginePreferences.setEngineUpdatePutOff(context, engine, putOff)
    fun isAutoUpdateEnginesEnabled(context: Context): Boolean = EnginePreferences.isAutoUpdateEnginesEnabled(context)
    fun setAutoUpdateEnginesEnabled(context: Context, enabled: Boolean) = EnginePreferences.setAutoUpdateEnginesEnabled(context, enabled)

    // --- Imported from YTDLnis's own settings screens (see gallery-dl.md's "YTDLnis settings
    // import" entry). Mostly yt-dlp only. Force IPv4, skipping certificate checks, restricted
    // filenames and the sleep interval reach every engine (EngineCommands): gallery-dl through
    // its own equivalents, Instaloader through instaloader_wrapper.py. ---

    /** yt-dlp's and gallery-dl's -4/--force-ipv4 (binds outgoing connections to 0.0.0.0, forcing
     * IPv4 resolution; Instaloader: net_resilience.force_ipv4) — useful on networks where IPv6 routing to a given site is broken/blocked but
     * IPv4 works fine. */
    fun isForceIpv4(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_FORCE_IPV4, false)
    }

    fun setForceIpv4(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FORCE_IPV4, enabled).apply()
    }

    /** How many fragments (pieces of a single format — HLS/DASH segments, not separate
     * video+audio tracks) download in parallel. Separate from [getConcurrentDownloads], which
     * controls how many *whole downloads* run at once — this is yt-dlp's own
     * --concurrent-fragments, one format's own internal parallelism. Defaults to 4, not yt-dlp's
     * own 1: fetching a split stream's pieces one at a time pays a full request round trip per
     * piece, which dominated Reddit/HLS downloads on a slow connection. Only an install that never
     * set this gets the new default; a stored value is kept. */
    fun getConcurrentFragments(context: Context): Int {
        return prefs(context).getInt(KEY_CONCURRENT_FRAGMENTS, DEFAULT_CONCURRENT_FRAGMENTS)
            .coerceIn(1, MAX_CONCURRENT_FRAGMENTS)
    }

    fun setConcurrentFragments(context: Context, count: Int) {
        prefs(context).edit().putInt(KEY_CONCURRENT_FRAGMENTS, count.coerceIn(1, MAX_CONCURRENT_FRAGMENTS)).apply()
    }

    /** Whether [getConcurrentFragments] actually applies — defaults true. Off means one piece at a
     * time (yt-dlp's own default) regardless of the stored slider value. */
    fun isConcurrentFragmentsEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_CONCURRENT_FRAGMENTS_ENABLED, true)
    }

    fun setConcurrentFragmentsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CONCURRENT_FRAGMENTS_ENABLED, enabled).apply()
    }

    fun getEffectiveConcurrentFragments(context: Context): Int {
        if (!isConcurrentFragmentsEnabled(context)) return 1
        return getConcurrentFragments(context)
    }

    /** --no-check-certificate (yt-dlp, gallery-dl; Instaloader's requests too) — skips TLS
     * certificate validation. Only useful against
     * a self-signed/misconfigured server; off by default since it's a real security downgrade. */
    fun isNoCheckCertificates(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NO_CHECK_CERTIFICATES, false)
    }

    fun setNoCheckCertificates(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NO_CHECK_CERTIFICATES, enabled).apply()
    }

    /** The *ceiling* of a random 2-to-this-many-second pause before each yt-dlp request (the
     * floor is fixed at 2s in yt_dlp_wrapper.py, not user-configurable) — a real range, like
     * yt-dlp's own --min-sleep-interval/--max-sleep-interval pair is meant to be used, rather
     * than a fixed per-request delay a site's rate-limit/bot-detection could fingerprint as a
     * clockwork pattern. Eases the same pressure a lower concurrent-downloads count does, just
     * per-request instead of per-download-slot. */
    fun getSleepIntervalSeconds(context: Context): Int {
        return prefs(context).getInt(KEY_SLEEP_INTERVAL_SECONDS, MAX_SLEEP_INTERVAL_SECONDS / 2).coerceIn(2, MAX_SLEEP_INTERVAL_SECONDS)
    }

    fun setSleepIntervalSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_SLEEP_INTERVAL_SECONDS, seconds.coerceIn(2, MAX_SLEEP_INTERVAL_SECONDS)).apply()
    }

    /** Whether [getSleepIntervalSeconds] actually applies. Defaults false — unlike before this
     * became a real range, the "off" value (0, no delay) is no longer reachable within the
     * slider's own 2-20 range, so the toggle itself has to carry that no-op instead for a fresh
     * or never-touched install to see the same no-throttling behavior as always. */
    fun isSleepIntervalEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_SLEEP_INTERVAL_ENABLED, false)
    }

    fun setSleepIntervalEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SLEEP_INTERVAL_ENABLED, enabled).apply()
    }

    fun getEffectiveSleepIntervalSeconds(context: Context): Int {
        if (!isSleepIntervalEnabled(context)) return 0
        return getSleepIntervalSeconds(context)
    }

    /** Raw "Header-Name: value" lines (one per header), merged into yt-dlp's own http_headers dict
     * — its --add-header equivalent. A header here overrides yt-dlp's own default for the same
     * name (including User-Agent/Referer) rather than only adding new ones. */
    fun getCustomHeaders(context: Context): String {
        return prefs(context).getString(KEY_CUSTOM_HEADERS, "") ?: ""
    }

    fun setCustomHeaders(context: Context, headers: String) {
        prefs(context).edit().putString(KEY_CUSTOM_HEADERS, headers).apply()
    }

    /** Raw comma-separated yt-dlp format_sort terms (e.g. "codec:vp9,fps"), the same syntax
     * --format-sort takes on the real CLI — merged after (so it can still be overridden by) the
     * quality-cap/MP4-compatibility terms yt_dlp_wrapper.py already builds internally. Matches the
     * existing "yt-dlp extractor arguments" field's raw-CLI-syntax precedent rather than a
     * per-codec dropdown UI. */
    fun getFormatSort(context: Context): String {
        return prefs(context).getString(KEY_FORMAT_SORT, "") ?: ""
    }

    fun setFormatSort(context: Context, formatSort: String) {
        prefs(context).edit().putString(KEY_FORMAT_SORT, formatSort.trim()).apply()
    }

    /** yt-dlp's own --verbose — every internal debug line (format selection, extractor traces,
     * ...), not just the [title]/[progress]/[error] lines this app's own UI already parses. Off by
     * default; meant for troubleshooting a failure with the log around it, not everyday use. */
    fun isVerboseLogging(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_VERBOSE_LOGGING, false)
    }

    fun setVerboseLogging(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VERBOSE_LOGGING, enabled).apply()
    }

    /** Whether [getDownloadDelaySeconds] actually applies — same on/off-plus-value shape as
     * [isMaxFilesizeEnabled]/[getMaxFilesize], rather than overloading 0 seconds as "off": leaves
     * the last-typed value in place so re-enabling doesn't lose it. */
    fun isDownloadDelayEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_DOWNLOAD_DELAY_ENABLED, false)
    }

    fun setDownloadDelayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DOWNLOAD_DELAY_ENABLED, enabled).apply()
    }

    /** Seconds to wait after one queued download finishes before the next one in the same
     * concurrency lane starts — DownloadDispatcher applies this as each dispatched WorkRequest's
     * own initial delay, which (since a lane is a real WorkManager dependency chain — see
     * DownloadDispatcher's own comment on that) means "wait N seconds after the previous item in
     * this lane" exactly, not merely "wait N seconds after being enqueued." Only takes effect when
     * [isDownloadDelayEnabled] is also true — see [getEffectiveDownloadDelaySeconds]. */
    fun getDownloadDelaySeconds(context: Context): Int {
        return prefs(context).getInt(KEY_DOWNLOAD_DELAY_SECONDS, 0).coerceIn(0, 3600)
    }

    fun setDownloadDelaySeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_DOWNLOAD_DELAY_SECONDS, seconds.coerceIn(0, 3600)).apply()
    }

    /** The value to actually apply — 0 whenever the toggle is off, so call sites don't need to
     * re-check [isDownloadDelayEnabled] themselves (same shape as [getEffectiveMaxFilesize]). */
    fun getEffectiveDownloadDelaySeconds(context: Context): Int {
        if (!isDownloadDelayEnabled(context)) return 0
        return getDownloadDelaySeconds(context)
    }

    /** Default for a new download's own DownloadEntity.incognito flag (still overridable per-
     * download, same relationship as every other "global default, per-download override" setting
     * in this file). An incognito download still saves its real file to the gallery/Downloads
     * folder like normal — only its own row in this app's Library/queue history is removed once it
     * finishes, so nothing about *what got downloaded* is retained here afterward. */
    fun isIncognitoDefault(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_INCOGNITO_DEFAULT, false)
    }

    fun setIncognitoDefault(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_INCOGNITO_DEFAULT, enabled).apply()
    }

    // --- Second YTDLnis settings-import batch (see gallery-dl.md's "YTDLnis settings import,
    // round 2" entry) — genuine gaps found by reading every one of YTDLnis's own settings XML
    // files directly, not just the subset already covered by the first batch. ---

    /** yt-dlp's own --embed-chapters (FFmpegMetadata's add_chapters kwarg) — muxes the source's
     * chapter markers into the file, independent of [isEmbedMetadata]. */
    fun isEmbedChapters(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_EMBED_CHAPTERS, false)
    }

    fun setEmbedChapters(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EMBED_CHAPTERS, enabled).apply()
    }

    /** yt-dlp's --split-chapters: a video with chapters is saved as one file per chapter (the
     * whole one isn't kept). Skipped for a clipped download. */
    fun isSplitChapters(context: Context): Boolean = prefs(context).getBoolean(KEY_SPLIT_CHAPTERS, false)

    fun setSplitChapters(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SPLIT_CHAPTERS, enabled).apply()
    }

    /** SponsorBlock (YouTube): [SPONSORBLOCK_OFF], [SPONSORBLOCK_MARK] (the segments become
     * chapters) or [SPONSORBLOCK_REMOVE] (they're cut out of the file). */
    fun getSponsorBlockMode(context: Context): String =
        prefs(context).getString(KEY_SPONSORBLOCK_MODE, SPONSORBLOCK_OFF) ?: SPONSORBLOCK_OFF

    fun setSponsorBlockMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_SPONSORBLOCK_MODE, mode).apply()
    }

    /** The SponsorBlock categories acted on — its own ids ("sponsor", "selfpromo", ...). */
    fun getSponsorBlockCategories(context: Context): Set<String> =
        prefs(context).getString(KEY_SPONSORBLOCK_CATEGORIES, null)
            ?.split(',')?.filter { it.isNotBlank() }?.toSet()
            ?: DEFAULT_SPONSORBLOCK_CATEGORIES

    fun setSponsorBlockCategories(context: Context, categories: Set<String>) {
        prefs(context).edit().putString(KEY_SPONSORBLOCK_CATEGORIES, categories.joinToString(",")).apply()
    }

    /** SponsorBlock's categories, with the names shown for them; the first three are on by default. */
    val SPONSORBLOCK_CATEGORIES = listOf(
        "sponsor" to com.comfort.app.R.string.sponsorblock_cat_sponsor,
        "selfpromo" to com.comfort.app.R.string.sponsorblock_cat_selfpromo,
        "interaction" to com.comfort.app.R.string.sponsorblock_cat_interaction,
        "intro" to com.comfort.app.R.string.sponsorblock_cat_intro,
        "outro" to com.comfort.app.R.string.sponsorblock_cat_outro,
        "preview" to com.comfort.app.R.string.sponsorblock_cat_preview,
        "hook" to com.comfort.app.R.string.sponsorblock_cat_hook,
        "filler" to com.comfort.app.R.string.sponsorblock_cat_filler,
        "music_offtopic" to com.comfort.app.R.string.sponsorblock_cat_music_offtopic,
    )
    val DEFAULT_SPONSORBLOCK_CATEGORIES = setOf("sponsor", "selfpromo", "interaction")

    /** Saves the subtitle track as its own sidecar file (.srt/.vtt) alongside the video — a
     * separate choice from [isDownloadSubtitles], which only ever muxes the track into the video
     * itself. Both can be on at once (embed AND keep the sidecar). */
    fun isSaveSubtitleFiles(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_SAVE_SUBTITLE_FILES, false)
    }

    fun setSaveSubtitleFiles(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SAVE_SUBTITLE_FILES, enabled).apply()
    }

    /** Whether a failed/errored download's staging directory (partially-fetched fragments, etc.)
     * is deleted automatically (the default, matching this app's existing behavior) or left in
     * place for manual inspection/resume. */
    fun isDeleteLeftoverOnFailure(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_DELETE_LEFTOVER_ON_FAILURE, true)
    }

    fun setDeleteLeftoverOnFailure(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DELETE_LEFTOVER_ON_FAILURE, enabled).apply()
    }

    /** Periodic sweep (ported from YTDLnis's own "Clean-up leftover downloads (cancelled,
     * errored)") that catches what [isDeleteLeftoverOnFailure] can't: a staging directory left
     * behind because the process was killed outright (OS out-of-memory kill, force-stop, a crash)
     * before that per-download cleanup code ever got to run, or because the setting was off at the
     * time. "" means disabled (the default — matches YTDLnis's own default of unset/disabled). See
     * StagingCleanupWorker. */
    fun getCleanupLeftoverInterval(context: Context): String {
        return prefs(context).getString(KEY_CLEANUP_LEFTOVER_INTERVAL, "weekly") ?: "weekly"
    }

    fun setCleanupLeftoverInterval(context: Context, interval: String) {
        prefs(context).edit().putString(KEY_CLEANUP_LEFTOVER_INTERVAL, interval).apply()
    }

    /** When enabled, a new download whose URL exactly matches an existing non-terminal
     * (QUEUED/RUNNING/PAUSED) or already-FINISHED entry is skipped instead of creating a second,
     * redundant row — see DownloadDispatcher.enqueueDownload's own use of this. */
    fun isPreventDuplicateDownloads(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_PREVENT_DUPLICATE_DOWNLOADS, false)
    }

    fun setPreventDuplicateDownloads(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PREVENT_DUPLICATE_DOWNLOADS, enabled).apply()
    }

    /** "Clean links": share-tracking parameters are cut from links as they come in and as they're
     * copied or shared (LinkCleaner). Off by default. */
    fun isCleanLinks(context: Context): Boolean = prefs(context).getBoolean(KEY_CLEAN_LINKS, false)

    fun setCleanLinks(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLEAN_LINKS, enabled).apply()
    }

    /** "Auto-translate post titles": translates foreign-language post captions into the active
     * language automatically when previewing or finishing downloads. Off by default. */
    fun isAutoTranslateTitles(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_TRANSLATE_TITLES, false)

    fun setAutoTranslateTitles(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_TRANSLATE_TITLES, enabled).apply()
    }

    /** "Use upload date as file date": a download is saved dated when it was published, not when it
     * was downloaded, where the engine reports it. Off by default (the gallery shows downloads as new). */
    fun isUploadDateAsFileDate(context: Context): Boolean = prefs(context).getBoolean(KEY_UPLOAD_DATE_AS_FILE_DATE, false)

    fun setUploadDateAsFileDate(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_UPLOAD_DATE_AS_FILE_DATE, enabled).apply()
    }

    /** "A folder per site": downloads saved in a folder named after the site inside their usual
     * one (Download/Comfort/Videos/YouTube). Off by default. */
    fun isFolderPerSite(context: Context): Boolean = prefs(context).getBoolean(KEY_FOLDER_PER_SITE, false)

    fun setFolderPerSite(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FOLDER_PER_SITE, enabled).apply()
    }

    /** "A folder per playlist or album": a playlist's or album's files saved together in a folder
     * named after it (after the site's folder when that's on too). Off by default. */
    fun isFolderPerPlaylist(context: Context): Boolean = prefs(context).getBoolean(KEY_FOLDER_PER_PLAYLIST, false)

    fun setFolderPerPlaylist(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FOLDER_PER_PLAYLIST, enabled).apply()
    }

    // In-app browser preferences — delegated to BrowserPreferences (BrowserOptions.kt).
    fun isBrowserAdblock(context: Context): Boolean = BrowserPreferences.isAdblock(context)
    fun setBrowserAdblock(context: Context, enabled: Boolean) = BrowserPreferences.setAdblock(context, enabled)
    fun adblockAllowedSites(context: Context): Set<String> = BrowserPreferences.adblockAllowedSites(context)
    fun setAdblockAllowed(context: Context, host: String, allowed: Boolean) = BrowserPreferences.setAdblockAllowed(context, host, allowed)
    fun getBrowserSearchEngine(context: Context): BrowserSearchEngine = BrowserPreferences.getSearchEngine(context)
    fun setBrowserSearchEngine(context: Context, engine: BrowserSearchEngine) = BrowserPreferences.setSearchEngine(context, engine)
    fun getBrowserStartMode(context: Context): BrowserStartMode = BrowserPreferences.getStartMode(context)
    fun setBrowserStartMode(context: Context, mode: BrowserStartMode) = BrowserPreferences.setStartMode(context, mode)
    fun isBrowserDesktopDefault(context: Context): Boolean = BrowserPreferences.isDesktopDefault(context)
    fun setBrowserDesktopDefault(context: Context, enabled: Boolean) = BrowserPreferences.setDesktopDefault(context, enabled)
    fun getBrowserFabMode(context: Context): BrowserFabMode = BrowserPreferences.getFabMode(context)
    fun isBrowserFabOnLeft(context: Context): Boolean = BrowserPreferences.isFabOnLeft(context)
    fun getBrowserFabY(context: Context): Float = BrowserPreferences.getFabY(context)
    fun setBrowserFabPlace(context: Context, onLeft: Boolean, y: Float) = BrowserPreferences.setFabPlace(context, onLeft, y)
    fun setBrowserFabMode(context: Context, mode: BrowserFabMode) = BrowserPreferences.setFabMode(context, mode)
    fun isBrowserMediaSniffer(context: Context): Boolean = BrowserPreferences.isMediaSniffer(context)
    fun setBrowserMediaSniffer(context: Context, enabled: Boolean) = BrowserPreferences.setMediaSniffer(context, enabled)

    fun isDebugBuild(context: Context): Boolean =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Features still being tried out: debug builds, and the side-by-side release build
     * (releaseSideBySide's dev_features); never the release everyone gets. */
    fun hasDevFeatures(context: Context): Boolean =
        isDebugBuild(context) || context.resources.getBoolean(com.comfort.app.R.bool.dev_features)

    fun isBrowserRouteInstagram(context: Context): Boolean = BrowserPreferences.isRouteInstagram(context)
    fun setBrowserRouteInstagram(context: Context, enabled: Boolean) = BrowserPreferences.setRouteInstagram(context, enabled)
    fun isBrowserBlockPopups(context: Context): Boolean = BrowserPreferences.isBlockPopups(context)
    fun setBrowserBlockPopups(context: Context, enabled: Boolean) = BrowserPreferences.setBlockPopups(context, enabled)
    fun isBrowserBlockThirdPartyCookies(context: Context): Boolean = BrowserPreferences.isBlockThirdPartyCookies(context)
    fun setBrowserBlockThirdPartyCookies(context: Context, enabled: Boolean) = BrowserPreferences.setBlockThirdPartyCookies(context, enabled)
    fun isBrowserClearOnExit(context: Context): Boolean = BrowserPreferences.isClearOnExit(context)
    fun setBrowserClearOnExit(context: Context, enabled: Boolean) = BrowserPreferences.setClearOnExit(context, enabled)
    fun isBrowserForceDark(context: Context): Boolean = BrowserPreferences.isForceDark(context)
    fun setBrowserForceDark(context: Context, enabled: Boolean) = BrowserPreferences.setForceDark(context, enabled)
    fun getBrowserTextZoom(context: Context): Int = BrowserPreferences.getTextZoom(context)
    fun setBrowserTextZoom(context: Context, percent: Int) = BrowserPreferences.setTextZoom(context, percent)
    fun getBrowserDesktopSize(context: Context): Int = BrowserPreferences.getDesktopSize(context)
    fun setBrowserDesktopSize(context: Context, percent: Int) = BrowserPreferences.setDesktopSize(context, percent)
    fun browserDesktopWidth(sizePercent: Int): Int = BrowserPreferences.desktopWidth(sizePercent)

    /** When enabled, changing the quality chip on the download preview sheet also updates the
     * global default (same relationship as every other "global default, per-download override"
     * setting in this file) — the next download starts pre-selected at whatever was last picked,
     * instead of always resetting to the stored global default. */
    fun isRememberDownloadType(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_REMEMBER_DOWNLOAD_TYPE, false)
    }

    fun setRememberDownloadType(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REMEMBER_DOWNLOAD_TYPE, enabled).apply()
    }

    /** A user-chosen SAF folder for audio-only downloads specifically — falls back to
     * [getDownloadLocationUri] (the shared default), then the built-in Download/Comfort
     * location, when unset. Mirrors [getVideoLocationUri] for the video side. */
    fun getAudioLocationUri(context: Context): Uri? {
        val stored = prefs(context).getString(KEY_AUDIO_LOCATION_URI, null) ?: return null
        return runCatching { Uri.parse(stored) }.getOrNull()
    }

    fun setAudioLocationUri(context: Context, uri: Uri?) {
        prefs(context).edit().putString(KEY_AUDIO_LOCATION_URI, uri?.toString()).apply()
    }

    /** A user-chosen SAF folder for video downloads specifically — see [getAudioLocationUri]. */
    fun getVideoLocationUri(context: Context): Uri? {
        val stored = prefs(context).getString(KEY_VIDEO_LOCATION_URI, null) ?: return null
        return runCatching { Uri.parse(stored) }.getOrNull()
    }

    fun setVideoLocationUri(context: Context, uri: Uri?) {
        prefs(context).edit().putString(KEY_VIDEO_LOCATION_URI, uri?.toString()).apply()
    }

    /** A user-chosen SAF folder for pictures (gallery and image downloads) — see [getAudioLocationUri]. */
    fun getPicturesLocationUri(context: Context): Uri? {
        val stored = prefs(context).getString(KEY_PICTURES_LOCATION_URI, null) ?: return null
        return runCatching { Uri.parse(stored) }.getOrNull()
    }

    fun setPicturesLocationUri(context: Context, uri: Uri?) {
        prefs(context).edit().putString(KEY_PICTURES_LOCATION_URI, uri?.toString()).apply()
    }

    /** yt-dlp's --restrict-filenames (ASCII-only, no spaces/special characters in the output
     * filename); gallery-dl's path-restrict=ascii and Instaloader's wrapper do the same. Off by
     * default: names keep their spaces and punctuation. */
    fun isRestrictFilenames(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_RESTRICT_FILENAMES, false)
    }

    fun setRestrictFilenames(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_RESTRICT_FILENAMES, enabled).apply()
    }

    /** Whether the *default* template's caption is capped at 150 characters
     * ([DEFAULT_FILENAME_FORMAT_CAPPED]) or left uncapped ([DEFAULT_FILENAME_FORMAT], the default —
     * names are still kept within 225 bytes by custom_names.LONG_NAME_MAX_BYTES). A custom saved
     * template's own length is never touched. */
    fun isTrimFilenames(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_TRIM_FILENAMES, false)
    }

    fun setTrimFilenames(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TRIM_FILENAMES, enabled).apply()
    }
}
