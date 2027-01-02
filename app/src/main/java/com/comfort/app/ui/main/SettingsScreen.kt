package com.comfort.app.ui.main

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import compose.icons.feathericons.Instagram
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.theme.LocalThemeState
import com.comfort.app.theme.ThemeMode
import kotlinx.coroutines.delay
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*

// Settings: the root list, its search, and the route each subpage is reached by.

enum class SettingsRoute { ROOT, APPEARANCE, LIBRARY, FILES, DOWNLOADS, PROCESSING, ADVANCED, COOKIES, UPDATES, BACKUP, SUBSCRIPTIONS, BROWSER, ABOUT }

/** The page's name, as a string resource. */
@androidx.annotation.StringRes
private fun SettingsRoute.displayName(): Int = when (this) {
    SettingsRoute.ROOT -> R.string.backup_part_settings
    SettingsRoute.APPEARANCE -> R.string.look_and_feel
    SettingsRoute.LIBRARY -> R.string.library_settings
    SettingsRoute.FILES -> R.string.files_and_folders
    SettingsRoute.DOWNLOADS -> R.string.downloads
    SettingsRoute.PROCESSING -> R.string.processing
    SettingsRoute.ADVANCED -> R.string.advanced
    SettingsRoute.COOKIES -> R.string.cookies_login
    SettingsRoute.UPDATES -> R.string.updates_and_engines
    SettingsRoute.BACKUP -> R.string.backup_title
    SettingsRoute.SUBSCRIPTIONS -> R.string.subscriptions_title
    SettingsRoute.BROWSER -> R.string.browser
    SettingsRoute.ABOUT -> R.string.about
}

private fun SettingsRoute.icon(): ImageVector = when (this) {
    SettingsRoute.ROOT -> Icons.Outlined.Settings
    SettingsRoute.APPEARANCE -> Icons.Outlined.WbSunny
    SettingsRoute.LIBRARY -> Icons.Outlined.VideoLibrary
    SettingsRoute.FILES -> Icons.Outlined.Folder
    SettingsRoute.DOWNLOADS -> Icons.Outlined.Download
    SettingsRoute.PROCESSING -> Icons.Outlined.Movie
    SettingsRoute.ADVANCED -> Icons.Outlined.Terminal
    SettingsRoute.COOKIES -> Icons.Outlined.Lock
    SettingsRoute.UPDATES -> Icons.Outlined.Update
    SettingsRoute.BACKUP -> Icons.Outlined.SettingsBackupRestore
    SettingsRoute.SUBSCRIPTIONS -> Icons.Outlined.Subscriptions
    SettingsRoute.BROWSER -> Icons.Outlined.Language
    SettingsRoute.ABOUT -> Icons.Outlined.Info
}

/** One individual row from inside a settings sub-screen — as opposed to SettingsItemSpec below,
 * which only covers the handful of top-level nav entries on the Settings root. Lets the search bar
 * match something like "TLS" or "aria2c" against a row buried three screens deep without that
 * screen's own composable ever running. */
internal data class SubpageSearchEntry(
    @param:androidx.annotation.StringRes val title: Int,
    // 0 for a row with no subtitle of its own (it shows its value instead).
    @param:androidx.annotation.StringRes val subtitle: Int,
    val route: SettingsRoute,
) {
    /** Matched in the language shown (the same strings the rows themselves use), plus the row's
     * [SEARCH_CLUES] in English and [SEARCH_CLUES_LOCAL] in the language shown: every word of the
     * query, in any order, somewhere in them. */
    fun matches(resources: android.content.res.Resources, query: String): Boolean =
        searchHit(
            query, resources.getString(title), if (subtitle != 0) resources.getString(subtitle) else "",
            SEARCH_CLUES[title].orEmpty(), SEARCH_CLUES_LOCAL[title]?.let { resources.getString(it) }.orEmpty(),
        )
}

private val SEARCH_WS_RE = Regex("\\s+")

/** Every word of [query] is found in one of [texts], in any order: "dark black" finds "Pure black
 * dark mode", and "mp3" finds Audio format through its clues. */
internal fun searchHit(query: String, vararg texts: String): Boolean {
    val words = query.trim().split(SEARCH_WS_RE).filter { it.isNotEmpty() }
    return words.all { word -> texts.any { it.contains(word, ignoreCase = true) } }
}

// Other words people search a setting by, besides its title and subtitle: what it's called
// elsewhere, the formats, sites and tools it's about, and the problem it fixes. In English, and
// matched in every language (the technical terms are the same); each language adds its own words
// (SEARCH_CLUES_LOCAL). Keyed by the row's title.
internal val SEARCH_CLUES: Map<Int, String> = mapOf(
    // Downloads
    R.string.sharing_mode to "share sheet instant ask popup dialog",
    R.string.multiple_concurrent_downloads to "parallel simultaneous at once queue several",
    R.string.playlist_look_ahead to "prefetch next video playlist preload",
    R.string.wi_fi_only to "wifi wlan mobile data cellular metered network",
    R.string.speed_limit to "bandwidth throttle rate slow cap",
    R.string.retries to "retry failed error attempts",
    R.string.fragment_retries to "retry fragment hls dash segments",
    R.string.proxy to "vpn socks http tor network ip",
    R.string.force_ipv4 to "ipv6 ip network connection",
    R.string.skip_certificate_checks to "ssl tls https certificate insecure",
    R.string.concurrent_fragments to "parallel speed faster hls segments",
    R.string.sleep_interval to "delay wait rate limit ban 429 too many requests",
    R.string.socket_timeout to "timeout network slow connection",
    R.string.buffer_size to "chunk memory",
    R.string.multi_connection_downloads_aria2c to "aria2 aria2c faster speed parallel connections",
    R.string.restrict_to_time_window to "schedule night hours time window",
    R.string.use_alarm_for_scheduling to "exact alarm schedule timer",
    R.string.limit_max_file_size to "size big large skip megabytes mb gb",
    R.string.download_delay to "wait pause between",
    R.string.incognito_by_default to "private history incognito",
    R.string.prevent_duplicate_downloads to "duplicate twice again redownload already downloaded",
    R.string.clean_links to "tracking utm share id parameters",
    R.string.remember_last_quality to "resolution 1080p 720p 4k quality default",
    R.string.clean_up_leftover_downloads to "partial part temp cache leftover junk",
    // Files
    R.string.filename_format to "name template rename output title",
    R.string.restrict_filenames to "ascii special characters spaces emoji",
    R.string.trim_filenames to "long name length",
    R.string.download_location to "folder save path directory sd card storage where",
    R.string.folder_per_site to "organize subfolder site",
    R.string.folder_per_playlist to "organize subfolder album playlist",
    R.string.storage to "space disk usage free full",
    // Processing
    R.string.quality to "video quality resolution 1080p 720p 1440p 4k 2160p best hd",
    R.string.audio_language to "dub dubbed audio track language voice",
    R.string.output_format to "video format mkv mp4 webm container",
    R.string.subtitle_languages to "captions subs languages",
    R.string.subtitle_auto_title to "automatic captions translated subs",
    R.string.format_id_override to "video format code itag selector",
    R.string.music_tags to "musicbrainz tags album artist genre cover year",
    R.string.save_chapters_as_cbz to "comics manga cbz chapters",
    R.string.random_start_times to "random schedule start times",
    R.string.bot_detection to "captcha blocked 403 not a bot sign in",
    R.string.sites to "engine per site route",
    R.string.auto_update to "automatic update engines yt-dlp",
    R.string.ig_user_agent to "user agent browser",
    R.string.navigation_bar to "tabs bottom bar",
    R.string.queue_in_nav_bar to "navigation bar tabs queue",
    R.string.gestures to "swipe gesture",
    R.string.swipe_between_pages to "swipe gesture pages tabs",
    R.string.single_video_only to "playlist no-playlist one",
    R.string.live_streams_from_the_start to "livestream live stream start",
    R.string.embed_thumbnail to "cover art album art thumbnail image picture",
    R.string.embed_metadata to "tags title artist id3",
    R.string.upload_date_as_file_date to "date modified timestamp time",
    R.string.embed_chapters to "chapters markers",
    R.string.split_chapters_title to "split chapters separate files",
    R.string.backup_section to "export save settings",
    R.string.restore_section to "import load settings",
    R.string.command_templates_section to "command arguments custom flags presets",
    R.string.sponsorblock_section to "sponsor skip ads segments intro outro",
    R.string.audio_format to "mp3 m4a opus flac wav aac ogg music song",
    R.string.save_webp_pictures_as_jpg to "webp jpeg convert image picture",
    R.string.even_out_volume to "normalize loudness loud quiet replaygain",
    R.string.lyrics to "lyrics words karaoke synced song",
    R.string.save_lrc_file to "lrc lyrics file",
    R.string.lyrics_plain_lrc to "plain lrc strip word tags external player",
    R.string.lyrics_sponsorblock to "sponsorblock lyrics align offset music video intro sync",
    R.string.write_description_info_json_files to "json info metadata description",
    R.string.download_subtitles to "captions cc srt vtt subs",
    R.string.save_subtitle_files to "srt vtt captions subs file",
    // Advanced
    R.string.extra_arguments to "command line flags options args",
    R.string.rotate_player_clients to "youtube client 403 throttle",
    R.string.which_engines_run to "yt-dlp gallery-dl instaloader engine order",
    R.string.impersonate_a_browser to "curl cffi cloudflare 403 blocked user agent",
    R.string.yt_dlp_extractor_arguments to "extractor args youtube po token",
    R.string.format_sort to "codec resolution av1 vp9 h264 hdr format priority",
    R.string.custom_headers to "header user-agent referer cookie http",
    R.string.verbose_logging to "debug log verbose",
    R.string.logs_title to "debug log errors report bug",
    R.string.subscriptions_title to "channels follow automatic new uploads rss",
    // Browser
    R.string.browser_search_engine to "google duckduckgo bing search",
    R.string.browser_start_mode to "home page start tabs",
    R.string.browser_desktop_default to "desktop site mobile user agent",
    R.string.browser_fab_mode to "floating button download button",
    R.string.browser_media_sniffer to "detect media find videos sniff",
    R.string.block_ads to "adblock ads trackers",
    R.string.ads_allowed_on to "whitelist allowlist exceptions sites",
    R.string.browser_block_popups to "popup redirect new window",
    R.string.browser_block_3p_cookies to "third party cookies tracking privacy",
    R.string.browser_clear_on_exit to "clear history cookies data privacy",
    R.string.browser_force_dark to "dark mode websites night",
    R.string.browser_text_zoom to "font size zoom text bigger smaller",
    R.string.browser_desktop_size to "desktop site mode zoom page size bigger smaller width",
    // Cookies & Login
    R.string.cookies to "login log in sign in account password private",
    R.string.saved_cookies to "login accounts sign out logout",
    // Library
    R.string.when_you_delete to "remove delete trash files",
    R.string.ask_before_deleting_from_phone to "confirm delete remove",
    R.string.swipe_to_remove to "swipe gesture remove delete",
    R.string.show_deleted_section to "trash recently deleted bin",
    R.string.clear_deleted_after to "trash empty automatic days",
    R.string.show_duplicates_section to "duplicates copies same",
    R.string.videos_in_phone_player to "external player vlc mx open with",
    R.string.music_in_phone_player to "external player music app open with",
    R.string.show_compress_video to "compress video shrink size ffmpeg library",
    R.string.viewer_sound_title to "mute sound audio volume autoplay",
    R.string.private_settings to "hidden vault lock secret pin fingerprint",
    R.string.private_lock_after to "lock timeout automatic",
    R.string.private_block_screenshots to "screenshot screen record secure",
    R.string.private_chip_always to "private chip filter show",
    R.string.private_by_default to "hidden private new downloads",
    // Appearance
    R.string.follow_system_theme to "dark mode light mode night theme",
    R.string.language to "translate locale english",
    R.string.pure_black_dark_mode to "amoled oled black",
    R.string.app_size to "scale zoom text size font bigger smaller density",
    R.string.light_theme to "colors colours palette accent theme",
    R.string.dark_theme to "colors colours palette accent theme night",
    // About
    R.string.app_update_2 to "update new version upgrade apk",
    R.string.engines to "update yt-dlp gallery-dl instaloader ffmpeg",
    R.string.credits to "licenses open source thanks",
)

// SettingsSearchIndexTest checks this against the pages: every entry has a row to scroll to, and
// every toggle row and hand-built heading is here (or on that test's short list of exceptions).
// Hand-maintained index of every toggle/field across the settings sub-screens — title/subtitle
// text copied verbatim from each row's own composable further down (and AppearanceScreen.kt).
// Nothing generates this automatically (the screens are built ad hoc, not off one shared model
// those rows could be collected from), so keep it in sync by hand: add an entry here whenever a
// new settings row is added elsewhere, and update the text here if a row's own title/subtitle
// changes. Order doesn't matter — this is only ever filtered, never displayed as-is.
internal val SUBPAGE_SEARCH_INDEX = listOf(
    // Downloads
    SubpageSearchEntry(R.string.sharing_mode, R.string.configure_instant_or_always_ask_what, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.site_profiles_title, R.string.site_profiles_subtitle, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.download_archive_title, R.string.download_archive_subtitle, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.multiple_concurrent_downloads, R.string.run_more_than_one_download_at, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.playlist_look_ahead, R.string.playlist_look_ahead_subtitle, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.wi_fi_only, R.string.queued_downloads_wait_for_a_wi, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.speed_limit, R.string.caps_download_bandwidth_for_all_future, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.retries, R.string.how_many_times_a_failed_request, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.fragment_retries, R.string.how_many_times_a_failed_video, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.proxy, R.string.routes_all_future_downloads_through_this, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.force_ipv4, R.string.forces_connections_over_ipv4_try_this, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.skip_certificate_checks, R.string.disables_security_certificate_checks_only_enable, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.concurrent_fragments, R.string.how_many_fragments_of_a_single, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.sleep_interval, R.string.adds_a_random_delay_before_requests, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.socket_timeout, R.string.how_long_to_wait_on_a, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.buffer_size, R.string.the_size_of_each_read_chunk, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.multi_connection_downloads_aria2c, R.string.downloads_files_faster_by_splitting_them, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.restrict_to_time_window, R.string.new_downloads_wait_in_the_queue, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.random_start_times, R.string.random_start_times_summary, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.use_alarm_for_scheduling, R.string.ensures_scheduled_downloads_start_exactly_on, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.limit_max_file_size, R.string.files_larger_than_this_are_skipped, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.download_delay, R.string.adds_a_delay_between_a_finished, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.incognito_by_default, R.string.downloads_are_still_saved_to_your, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.prevent_duplicate_downloads, R.string.skips_downloading_a_link_if_it, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.clean_links, R.string.clean_links_subtitle, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.auto_translate_titles, R.string.auto_translate_titles_subtitle, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.remember_last_quality, R.string.makes_the_quality_chosen_on_the, SettingsRoute.DOWNLOADS),
    SubpageSearchEntry(R.string.clean_up_leftover_downloads, R.string.automatically_deletes_partial_files_when_a, SettingsRoute.DOWNLOADS),

    // Folders
    SubpageSearchEntry(R.string.filename_format, R.string.how_downloaded_files_are_named, SettingsRoute.FILES),
    SubpageSearchEntry(R.string.restrict_filenames, R.string.removes_special_characters_and_replaces_spaces, SettingsRoute.FILES),
    SubpageSearchEntry(R.string.trim_filenames, R.string.caps_long_titles_at_150_characters, SettingsRoute.FILES),
    SubpageSearchEntry(R.string.download_location, R.string.where_downloaded_files_are_saved, SettingsRoute.FILES),
    SubpageSearchEntry(R.string.folder_per_site, R.string.folder_per_site_subtitle, SettingsRoute.FILES),
    SubpageSearchEntry(R.string.folder_per_playlist, R.string.folder_per_playlist_subtitle, SettingsRoute.FILES),
    SubpageSearchEntry(R.string.storage, R.string.how_much_space_downloads_are_using, SettingsRoute.FILES),

    // Processing
    SubpageSearchEntry(R.string.quality, R.string.applies_to_video_links_handled_by, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.audio_language, R.string.audio_language_subtitle, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.output_format, R.string.for_videos_from_yt_dlp_sources, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.single_video_only, R.string.only_downloads_the_specific_video_from, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.live_streams_from_the_start, R.string.downloads_live_streams_from_the_beginning, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.embed_thumbnail, R.string.save_the_video_s_thumbnail_as, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.embed_metadata, R.string.tag_the_file_with_its_title, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.upload_date_as_file_date, R.string.upload_date_as_file_date_subtitle, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.embed_chapters, R.string.saves_chapter_markers_inside_the_video, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.split_chapters_title, R.string.saves_a_video_that_has_chapters, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.backup_section, R.string.save_your_settings_library_history_and, SettingsRoute.BACKUP),
    SubpageSearchEntry(R.string.auto_backup_toggle_title, R.string.auto_backup_subtitle, SettingsRoute.BACKUP),
    SubpageSearchEntry(R.string.restore_section, R.string.bring_back_settings_history_and_cookies, SettingsRoute.BACKUP),
    SubpageSearchEntry(R.string.command_templates_section, R.string.saved_sets_of_arguments_to_add, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.sponsorblock_section, R.string.marks_or_removes_sponsored_segments_in, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.audio_format, R.string.save_songs_and_audio_as_mp3, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.save_webp_pictures_as_jpg, R.string.converts_webp_pictures_to_jpg_as, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.even_out_volume, R.string.makes_every_song_play_at_the_2, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.lyrics, R.string.adds_synced_or_plain_lyrics_to, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.save_lrc_file, R.string.also_saves_synced_lyrics_as_a_2, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.lyrics_plain_lrc, R.string.lyrics_plain_lrc_subtitle, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.lyrics_sponsorblock, R.string.lyrics_sponsorblock_subtitle, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.write_description_info_json_files, R.string.save_a_separate_json_metadata_file, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.download_subtitles, R.string.fetch_and_embed_subtitles_when_they, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.save_subtitle_files, R.string.saves_subtitles_as_a_separate_file, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.subtitle_languages, 0, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.subtitle_auto_title, R.string.subtitle_auto_subtitle, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.format_id_override, R.string.yt_dlp_only_a_raw_format, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.music_tags, R.string.music_tags_subtitle, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.save_chapters_as_cbz, R.string.save_chapters_as_cbz_subtitle, SettingsRoute.PROCESSING),
    SubpageSearchEntry(R.string.post_rules_title, R.string.post_rules_subtitle, SettingsRoute.PROCESSING),

    // Advanced
    SubpageSearchEntry(R.string.extra_arguments, R.string.raw_gallery_dl_command_line_arguments, SettingsRoute.UPDATES),
    SubpageSearchEntry(R.string.rotate_player_clients, R.string.automatically_switches_between_android_ios_and, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.bot_detection, 0, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.sites, R.string.choose_which_engine_a_site_s, SettingsRoute.UPDATES),
    SubpageSearchEntry(R.string.auto_update, R.string.automatically_installs_newer_yt_dlp_gallery, SettingsRoute.UPDATES),
    SubpageSearchEntry(R.string.ig_user_agent, 0, SettingsRoute.UPDATES),
    SubpageSearchEntry(R.string.which_engines_run, R.string.turn_yt_dlp_gallery_dl_or, SettingsRoute.UPDATES),
    SubpageSearchEntry(R.string.impersonate_a_browser, R.string.makes_the_app_look_like_a, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.yt_dlp_extractor_arguments, R.string.site_specific_extractor_options_passed_straight, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.format_sort, R.string.custom_yt_dlp_format_selection_priority, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.custom_headers, R.string.extra_http_headers_sent_with_every, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.verbose_logging, R.string.logs_all_internal_yt_dlp_debug, SettingsRoute.ADVANCED),
    SubpageSearchEntry(R.string.logs_title, R.string.logs_description, SettingsRoute.ADVANCED),

    // Subscriptions
    SubpageSearchEntry(R.string.subscriptions_title, R.string.subscriptions_search_subtitle, SettingsRoute.SUBSCRIPTIONS),

    // Browser
    SubpageSearchEntry(R.string.browser_search_engine, R.string.browser_search_engine_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_start_mode, R.string.browser_start_mode_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_desktop_default, R.string.browser_desktop_default_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_fab_mode, R.string.browser_fab_mode_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_media_sniffer, R.string.browser_media_sniffer_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.block_ads, R.string.block_ads_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.ads_allowed_on, R.string.ads_allowed_on_empty, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_block_popups, R.string.browser_block_popups_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_block_3p_cookies, R.string.browser_block_3p_cookies_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_clear_on_exit, R.string.browser_clear_on_exit_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_force_dark, R.string.browser_force_dark_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_text_zoom, R.string.browser_text_zoom_subtitle, SettingsRoute.BROWSER),
    SubpageSearchEntry(R.string.browser_desktop_size, R.string.browser_desktop_size_subtitle, SettingsRoute.BROWSER),

    // Cookies & Login
    SubpageSearchEntry(R.string.cookies, R.string.sign_in_to_sites_that_require, SettingsRoute.COOKIES),
    SubpageSearchEntry(R.string.saved_cookies, R.string.sites_you_ve_already_signed_in, SettingsRoute.COOKIES),

    // Library
    SubpageSearchEntry(R.string.when_you_delete, R.string.when_you_delete_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.ask_before_deleting_from_phone, R.string.ask_before_deleting_from_phone_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.swipe_to_remove, R.string.swipe_to_remove_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.show_deleted_section, R.string.show_deleted_section_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.clear_deleted_after, R.string.clear_deleted_after_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.show_duplicates_section, R.string.show_duplicates_section_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.videos_in_phone_player, R.string.videos_in_phone_player_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.music_in_phone_player, R.string.music_in_phone_player_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.show_compress_video, R.string.show_compress_video_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.viewer_sound_title, R.string.viewer_sound_subtitle, SettingsRoute.LIBRARY),
    // Library › Private (a page inside Library's: these open Library, at its Private row)
    SubpageSearchEntry(R.string.private_settings, R.string.private_settings_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.private_lock_after, R.string.private_lock_after_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.private_block_screenshots, R.string.private_block_screenshots_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.private_hide_audio_notifications, R.string.private_hide_audio_notifications_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.private_chip_always, R.string.private_chip_always_subtitle, SettingsRoute.LIBRARY),
    SubpageSearchEntry(R.string.private_by_default, R.string.private_by_default_subtitle, SettingsRoute.LIBRARY),

    // Appearance
    SubpageSearchEntry(R.string.follow_system_theme, R.string.switch_between_your_light_and_dark, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.language, R.string.language_search_subtitle, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.pure_black_dark_mode, R.string.use_true_black_backgrounds_in_dark, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.app_size, R.string.app_size_subtitle, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.navigation_bar, 0, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.queue_in_nav_bar, R.string.queue_in_nav_bar_subtitle, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.gestures, 0, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.swipe_between_pages, R.string.swipe_between_pages_subtitle, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.light_theme, R.string.pick_this_app_s_light_mode, SettingsRoute.APPEARANCE),
    SubpageSearchEntry(R.string.dark_theme, R.string.pick_this_app_s_dark_mode, SettingsRoute.APPEARANCE),

    // About
    SubpageSearchEntry(R.string.app_update_2, R.string.check_for_a_newer_version_of, SettingsRoute.UPDATES),
    SubpageSearchEntry(R.string.engines, R.string.update_yt_dlp_gallery_dl_and, SettingsRoute.UPDATES),
    SubpageSearchEntry(R.string.credits, R.string.gallery_dl_yt_dlp_instaloader_ffmpeg, SettingsRoute.ABOUT),
)

/** [route]/[onNavigate] are hoisted up to MainScreen rather than owned here — this composable
 * itself gets torn down and rebuilt every time the Settings tab is switched away from and back
 * (MainScreen's `when(selectedTab)` only composes the selected tab's screen at all), so a plain
 * local `remember` here used to reset to ROOT on every tab switch instead of staying wherever the
 * user actually was (reported live: drill into Downloads, tap Library, tap Settings again — lands
 * back on the root list instead of Downloads). Hoisting to MainScreen (which stays composed for
 * the app's whole lifetime) is what actually survives a tab switch. */
@Composable
fun MoreScreen(
    route: SettingsRoute,
    highlightKey: String?,
    onNavigate: (SettingsRoute, String?) -> Unit,
    // False while MainScreen keeps this composed but hidden (see its keptTabs): the back gesture
    // must then belong to whatever is on screen, not a sub-page nobody can see.
    isVisible: Boolean = true,
    // Changed by tapping the Settings tab on a sub-page: back to the main list, animated.
    backSignal: Int = 0,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // The one and only root settings list, always composed underneath: it's what a
        // sub-screen's back reveals, and simply the visible page on ROOT. A second copy used to
        // live inside the animated box below for ROOT, so every back threw this one away and built
        // a fresh list mid-transition (header not measured yet, so it jumped for a frame) — the
        // flicker at the end of the back animation (reported live). Same fix as MainScreen's Home.
        val back = rememberBackRevealState(enabled = isVisible && route != SettingsRoute.ROOT) {
            onNavigate(SettingsRoute.ROOT, null)
        }
        // Opening a sub-page from the root list plays the push (see animateEnter).
        val navigate: (SettingsRoute, String?) -> Unit = { target, key ->
            if (route == SettingsRoute.ROOT && target != SettingsRoute.ROOT) {
                back.animateEnter { onNavigate(target, key) }
            } else {
                onNavigate(target, key)
            }
        }
        Box(modifier = Modifier.fillMaxSize().predictiveBackBehind(back, active = route != SettingsRoute.ROOT)) {
            SettingsRootScreen(onNavigate = navigate)
        }
        // Each sub-page's own back button plays the same peel-away as the gesture, then returns.
        val onBack = { back.animateBack() }
        // The Settings tab tapped on a sub-page: the same, rather than a jump to the list.
        var handledBackSignal by remember { androidx.compose.runtime.mutableIntStateOf(backSignal) }
        LaunchedEffect(backSignal) {
            if (backSignal == handledBackSignal) return@LaunchedEffect
            handledBackSignal = backSignal
            if (route != SettingsRoute.ROOT) onBack()
        }
        if (route != SettingsRoute.ROOT) Box(modifier = Modifier.fillMaxSize().predictiveBackReveal(back)) {
            when (route) {
                SettingsRoute.ROOT -> Unit
                SettingsRoute.APPEARANCE -> AppearanceScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.LIBRARY -> LibrarySettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.FILES -> FilesSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.DOWNLOADS -> DownloadsSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.PROCESSING -> ProcessingSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.ADVANCED -> AdvancedSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.COOKIES -> CookiesSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.UPDATES -> UpdatesSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.BACKUP -> BackupSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.SUBSCRIPTIONS -> SubscriptionsSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.BROWSER -> BrowserSettingsScreen(onBack = onBack, highlightKey = highlightKey)
                SettingsRoute.ABOUT -> AboutScreen(onBack = onBack, highlightKey = highlightKey)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsRootScreen(onNavigate: (SettingsRoute, String?) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val themeState = LocalThemeState.current
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val effectiveDark = when (themeState.mode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> systemDark
    }
    val themeSummary = stringResource(if (effectiveDark) themeState.darkTheme.darkLabel else themeState.lightTheme.lightLabel)
    var filenameFormat by remember { mutableStateOf(GalleryDlPreferences.getFilenameFormat(context)) }
    val cookieVersion by com.comfort.app.data.CookieStore.version.collectAsState()
    var hasCookies by remember { mutableStateOf(false) }
    LaunchedEffect(context, cookieVersion) {
        hasCookies = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            GalleryDlPreferences.getCookies(context).isNotBlank()
        }
    }

    DisposableEffect(context) {
        val prefs = context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == GalleryDlPreferences.KEY_FILENAME_FORMAT || key == null) {
                filenameFormat = GalleryDlPreferences.getFilenameFormat(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    BackHandler(enabled = searchExpanded) {
        searchExpanded = false
        searchQuery = ""
        keyboard?.hide()
    }
    val scrollState = rememberScrollState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    var maxHeaderHeightPx by remember(configuration.screenWidthDp, configuration.screenHeightDp, configuration.fontScale) { mutableStateOf(0) }
    // 4dp under the header (not the sub-pages' 20dp) plus the list's own 8dp top padding below —
    // the combined ~32dp gap between the title and the first card read as too loose (reported live).
    val headerState = rememberCollapsingHeaderState(scrollState, expandedTopPadding = 76.dp, expandedBottomPadding = 4.dp)
    // Split across Folders/Downloads/Processing (previously all one "Downloads" page) to match
    // YTDLnis's own settings shape — see gallery-dl.md's "Break up the Downloads settings page"
    // entry for why: one page covering filenames+folders+network+scheduling+quality+embedding all
    // at once had grown too long to scan.
    val backupTitle = androidx.compose.ui.res.stringResource(com.comfort.app.R.string.backup_title)
    val backupSubtitle = androidx.compose.ui.res.stringResource(com.comfort.app.R.string.backup_root_subtitle)
    // Not remembered: their text comes from resources, read while composing (a cheap list).
    val mainItems = run {
        listOf(
            SettingsItemSpec(Icons.Outlined.WbSunny, stringResource(R.string.look_and_feel), themeSummary, SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.APPEARANCE)) { onNavigate(SettingsRoute.APPEARANCE, null) },
            SettingsItemSpec(Icons.Outlined.VideoLibrary, stringResource(R.string.library_settings), stringResource(R.string.library_settings_subtitle), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.LIBRARY)) { onNavigate(SettingsRoute.LIBRARY, null) },
            SettingsItemSpec(Icons.Outlined.Folder, stringResource(R.string.files_and_folders), stringResource(R.string.files_and_folders_subtitle), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.FILES)) { onNavigate(SettingsRoute.FILES, null) },
            SettingsItemSpec(Icons.Outlined.Download, stringResource(R.string.downloads), stringResource(R.string.network_scheduling_and_queue_behavior), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.DOWNLOADS)) { onNavigate(SettingsRoute.DOWNLOADS, null) },
            SettingsItemSpec(Icons.Outlined.Movie, stringResource(R.string.processing), stringResource(R.string.quality_format_and_embedding), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.PROCESSING)) { onNavigate(SettingsRoute.PROCESSING, null) },
            SettingsItemSpec(Icons.Outlined.Terminal, stringResource(R.string.advanced), stringResource(R.string.advanced_summary), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.ADVANCED)) { onNavigate(SettingsRoute.ADVANCED, null) },
            SettingsItemSpec(Icons.Outlined.Lock, stringResource(R.string.cookies_login), if (hasCookies) stringResource(R.string.configured) else stringResource(R.string.not_set), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.COOKIES)) { onNavigate(SettingsRoute.COOKIES, null) },
            SettingsItemSpec(Icons.Outlined.Update, stringResource(R.string.updates_and_engines), stringResource(R.string.app_yt_dlp_gallery_dl_instaloader), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.UPDATES)) { onNavigate(SettingsRoute.UPDATES, null) },
            SettingsItemSpec(Icons.Outlined.SettingsBackupRestore, backupTitle, backupSubtitle, SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.BACKUP)) { onNavigate(SettingsRoute.BACKUP, null) },
            SettingsItemSpec(Icons.Outlined.Subscriptions, stringResource(R.string.subscriptions_title), stringResource(R.string.subscriptions_root_subtitle), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.SUBSCRIPTIONS)) { onNavigate(SettingsRoute.SUBSCRIPTIONS, null) },
            SettingsItemSpec(Icons.Outlined.Language, stringResource(R.string.browser), stringResource(R.string.browser_root_subtitle), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.BROWSER)) { onNavigate(SettingsRoute.BROWSER, null) },
        )
    }
    val aboutItems = run {
        listOf(SettingsItemSpec(Icons.Outlined.Info, stringResource(R.string.about), stringResource(R.string.version_credits_source), SettingsItemColor.SURFACE_HIGH, routeClues(SettingsRoute.ABOUT)) { onNavigate(SettingsRoute.ABOUT, null) })
    }
    val filteredMainItems = mainItems.filter { it.matches(searchQuery) }
    val filteredAboutItems = aboutItems.filter { it.matches(searchQuery) }
    val isSearching = searchQuery.isNotBlank()
    val searchResources = androidx.compose.ui.platform.LocalContext.current.resources
    // Pre-resolve every subpage search entry's localized strings once per locale/config so typing
    // in the search bar does pure in-memory substring matching instead of ~300 Resource lookups per keystroke.
    val resolvedSubpageIndex = remember(searchResources, configuration.locales) {
        SUBPAGE_SEARCH_INDEX.map { entry ->
            ResolvedSubpageSearchEntry(
                entry = entry,
                title = searchResources.getString(entry.title),
                subtitle = if (entry.subtitle != 0) searchResources.getString(entry.subtitle) else "",
                clues = SEARCH_CLUES[entry.title].orEmpty(),
                localClues = SEARCH_CLUES_LOCAL[entry.title]?.let { searchResources.getString(it) }.orEmpty(),
            )
        }
    }
    val filteredSubpageResults = remember(resolvedSubpageIndex, searchQuery) {
        if (searchQuery.isBlank()) emptyList()
        else resolvedSubpageIndex.filter { searchHit(searchQuery, it.title, it.subtitle, it.clues, it.localClues) }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(top = with(density) { maxHeaderHeightPx.toDp() })
                .padding(horizontal = 20.dp)
                .padding(top = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // Updates waiting (the app's, then the engines'): first on the page, above everything
            // else. Each shows only when there's one.
            if (!isSearching) {
                QuickAppUpdateSection()
                QuickEngineUpdateSection()
            }

            ExpressiveSettingsList(
                items = filteredMainItems,
                emptyMessage = stringResource(R.string.no_settings_match_x, searchQuery).takeIf {
                    isSearching && filteredMainItems.isEmpty() && filteredAboutItems.isEmpty() && filteredSubpageResults.isEmpty()
                },
            )

            // Individual rows from inside a sub-screen (e.g. searching "TLS" surfaces Advanced's
            // own "Impersonate a browser" toggle) rather than just the 6 top-level nav entries
            // above — each one navigates straight to its own sub-screen, same as tapping that
            // sub-screen's own nav row would, just skipping the trip through its own list first.
            // Only ever shown while actually searching: unlike the nav entries above, these aren't
            // a real navigation surface on their own (no menu ever lists them directly), so there's
            // nothing sensible to show here once the query's cleared.
            if (isSearching && filteredSubpageResults.isNotEmpty()) {
                ExpressiveSettingsList(
                    items = filteredSubpageResults.map { resolved ->
                        val entry = resolved.entry
                        val title = resolved.title
                        SettingsItemSpec(entry.route.icon(), title, stringResource(R.string.in_x, stringResource(entry.route.displayName())), SettingsItemColor.SURFACE_HIGH) {
                            // The search field's keyboard would otherwise stay up over the page.
                            focusManager.clearFocus()
                            keyboard?.hide()
                            onNavigate(entry.route, title)
                        }
                    },
                )
            }

            if (filteredAboutItems.isNotEmpty()) {
                ExpressiveSettingsList(items = filteredAboutItems)
            }

            // Clears the floating nav pill overlaying this screen (see MainScreen's own comment
            // on why it overlays instead of reserving Scaffold space) so this list can scroll
            // fully clear of it instead of ending up hidden behind.
            Spacer(Modifier.height(navBarClearance()))
        }

        // Compact single-row bar (leading page icon, title, trailing search toggle) at rest;
        // tapping search morphs this same slot into the full search field (crossfade via
        // AnimatedContent) instead of pushing a second bar into the scrolling content below — the
        // field visually covers the icon+title exactly where they sat. Same scroll-driven
        // collapse/expand as every sub-page's own header (see SettingsSubScaffold): scrolls away
        // like ordinary content, reappears compact on reverse-scroll, and grows back into this
        // full size as scroll nears the top — search still works in either register since both
        // branches below live inside the same alpha/padding-driven overlay.
        // Only shows while the header itself is hidden (the inverse of how far it's slid away).
        StatusBarScrim(alpha = { 1f - headerState.reveal.fraction }, modifier = Modifier.align(Alignment.TopStart))
        SettingsRootHeader(
            headerState = headerState,
            searchExpanded = searchExpanded,
            searchQuery = searchQuery,
            onSearchQueryChange = { searchQuery = it },
            onExpandSearch = { searchExpanded = true },
            onCloseSearch = {
                searchExpanded = false
                searchQuery = ""
                keyboard?.hide()
            },
            onHeaderHeightPx = { maxHeaderHeightPx = maxOf(maxHeaderHeightPx, it) },
            modifier = Modifier.align(Alignment.TopStart),
        )
    }
}

private data class ResolvedSubpageSearchEntry(
    val entry: SubpageSearchEntry,
    val title: String,
    val subtitle: String,
    val clues: String,
    val localClues: String,
)

@Composable
private fun SettingsRootHeader(
    headerState: CollapsingHeaderState,
    searchExpanded: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onExpandSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onHeaderHeightPx: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .compactHeaderReveal(headerState.reveal)
            .background(MaterialTheme.colorScheme.background)
            .onSizeChanged { onHeaderHeightPx(it.height) }
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 20.dp)
            .padding(top = headerState.topPadding, bottom = headerState.bottomPadding),
    ) {
        androidx.compose.animation.AnimatedContent(targetState = searchExpanded, label = "settings-top-bar") { expanded ->
            if (expanded) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    PillSearchBar(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        modifier = Modifier.weight(1f),
                        autoFocus = true,
                        onDismissEmpty = onCloseSearch,
                    )
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = onCloseSearch,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.close_search),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    // 40dp box around the (non-clickable) leading icon, not just the bare
                    // 32dp icon — matches the 40dp IconButton every sub-page's back arrow
                    // sits in (see SettingsSubScaffold), so the title text next to it starts
                    // at the exact same x position on every Settings page, root included.
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.SettingsApplications,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(R.string.backup_part_settings),
                        style = MaterialTheme.typography.displayMedium,
                        fontFamily = com.comfort.app.theme.HeaderFontFamily,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onExpandSearch,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = stringResource(R.string.search),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

// A pill-shaped 56dp search bar filtering whatever's below it in real time — shared with the
// Library page (DownloadsHistoryScreen.kt), which imports this same composable rather than
// keeping its own separate copy of the same look.
@Composable
fun PillSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String = stringResource(R.string.search),
    modifier: Modifier = Modifier,
    // Focus the field and bring up the keyboard as soon as the bar appears — for a bar opened by
    // tapping a search icon, which otherwise needed a second tap on the field itself.
    autoFocus: Boolean = false,
    // Called when the user dismisses the keyboard without having typed anything, so collapsible
    // header search bars (Library, Settings) close automatically instead of sitting open empty.
    onDismissEmpty: (() -> Unit)? = null,
) {
    val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var fieldFocused by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (autoFocus) {
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(Unit) {
            // Tried frame after frame until the field has it: the bar may still be entering
            // (AnimatedContent), and focusing a node that isn't attached yet fails. Tried once, a
            // frame in, it sometimes did, and the keyboard never came up (reported).
            for (attempt in 0 until 30) {
                androidx.compose.runtime.withFrameNanos { }
                if (!fieldFocused) runCatching { focusRequester.requestFocus() }
                if (fieldFocused && view.hasWindowFocus()) break
            }
            if (!fieldFocused) return@LaunchedEffect
            keyboard?.show()
            // Asked again if it isn't up a moment later (asked while the window was still
            // settling, it can be dropped).
            kotlinx.coroutines.delay(250)
            val imeUp = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            if (!fieldFocused) runCatching { focusRequester.requestFocus() }
            if (!imeUp) keyboard?.show()
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth().height(56.dp),
        // A percentage shape, not a fixed 28dp — 28dp only reads as a true pill (MD3's "full"
        // token) because it happens to equal exactly half of this bar's own 56dp height; tied to
        // a literal dp value, it'd stop being a pill the moment this bar's height ever changed.
        // RoundedCornerShape(50) is always exactly half of whatever height it's actually given.
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Box(modifier = Modifier.weight(1f)) {
                // bodyLarge (16sp), MD3's own search-bar text size — bodyMedium read as too small
                // in a 56dp bar (reported live).
                if (query.isEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                        .onFocusChanged { fieldFocused = it.isFocused }
                        .clearFocusOnKeyboardDismiss(
                            onDismiss = {
                                if (query.isBlank()) onDismissEmpty?.invoke()
                            },
                        ),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                )
            }
            // Same clear affordance as the home screen's own "Paste a link" field: only shown once
            // there's something to clear.
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.search_clear), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

// Each setting's words in the language shown (values-*/strings.xml), besides SEARCH_CLUES's English.
// Listed here, not looked up by name, so the release build keeps them (it drops unreferenced strings).
internal val SEARCH_CLUES_LOCAL: Map<Int, Int> = mapOf(
    R.string.sharing_mode to R.string.clues_sharing_mode,
    R.string.multiple_concurrent_downloads to R.string.clues_multiple_concurrent_downloads,
    R.string.playlist_look_ahead to R.string.clues_playlist_look_ahead,
    R.string.wi_fi_only to R.string.clues_wi_fi_only,
    R.string.speed_limit to R.string.clues_speed_limit,
    R.string.retries to R.string.clues_retries,
    R.string.fragment_retries to R.string.clues_fragment_retries,
    R.string.proxy to R.string.clues_proxy,
    R.string.force_ipv4 to R.string.clues_force_ipv4,
    R.string.skip_certificate_checks to R.string.clues_skip_certificate_checks,
    R.string.concurrent_fragments to R.string.clues_concurrent_fragments,
    R.string.sleep_interval to R.string.clues_sleep_interval,
    R.string.socket_timeout to R.string.clues_socket_timeout,
    R.string.buffer_size to R.string.clues_buffer_size,
    R.string.multi_connection_downloads_aria2c to R.string.clues_multi_connection_downloads_aria2c,
    R.string.restrict_to_time_window to R.string.clues_restrict_to_time_window,
    R.string.use_alarm_for_scheduling to R.string.clues_use_alarm_for_scheduling,
    R.string.limit_max_file_size to R.string.clues_limit_max_file_size,
    R.string.download_delay to R.string.clues_download_delay,
    R.string.incognito_by_default to R.string.clues_incognito_by_default,
    R.string.prevent_duplicate_downloads to R.string.clues_prevent_duplicate_downloads,
    R.string.clean_links to R.string.clues_clean_links,
    R.string.remember_last_quality to R.string.clues_remember_last_quality,
    R.string.clean_up_leftover_downloads to R.string.clues_clean_up_leftover_downloads,
    R.string.filename_format to R.string.clues_filename_format,
    R.string.restrict_filenames to R.string.clues_restrict_filenames,
    R.string.trim_filenames to R.string.clues_trim_filenames,
    R.string.download_location to R.string.clues_download_location,
    R.string.folder_per_site to R.string.clues_folder_per_site,
    R.string.folder_per_playlist to R.string.clues_folder_per_playlist,
    R.string.storage to R.string.clues_storage,
    R.string.quality to R.string.clues_quality,
    R.string.audio_language to R.string.clues_audio_language,
    R.string.output_format to R.string.clues_output_format,
    R.string.subtitle_languages to R.string.clues_subtitle_languages,
    R.string.subtitle_auto_title to R.string.clues_subtitle_auto_title,
    R.string.format_id_override to R.string.clues_format_id_override,
    R.string.music_tags to R.string.clues_music_tags,
    R.string.save_chapters_as_cbz to R.string.clues_save_chapters_as_cbz,
    R.string.random_start_times to R.string.clues_random_start_times,
    R.string.bot_detection to R.string.clues_bot_detection,
    R.string.sites to R.string.clues_sites,
    R.string.auto_update to R.string.clues_auto_update,
    R.string.ig_user_agent to R.string.clues_ig_user_agent,
    R.string.navigation_bar to R.string.clues_navigation_bar,
    R.string.queue_in_nav_bar to R.string.clues_queue_in_nav_bar,
    R.string.gestures to R.string.clues_gestures,
    R.string.swipe_between_pages to R.string.clues_swipe_between_pages,
    R.string.single_video_only to R.string.clues_single_video_only,
    R.string.live_streams_from_the_start to R.string.clues_live_streams_from_the_start,
    R.string.embed_thumbnail to R.string.clues_embed_thumbnail,
    R.string.embed_metadata to R.string.clues_embed_metadata,
    R.string.upload_date_as_file_date to R.string.clues_upload_date_as_file_date,
    R.string.embed_chapters to R.string.clues_embed_chapters,
    R.string.split_chapters_title to R.string.clues_split_chapters_title,
    R.string.backup_section to R.string.clues_backup_section,
    R.string.restore_section to R.string.clues_restore_section,
    R.string.command_templates_section to R.string.clues_command_templates_section,
    R.string.sponsorblock_section to R.string.clues_sponsorblock_section,
    R.string.audio_format to R.string.clues_audio_format,
    R.string.save_webp_pictures_as_jpg to R.string.clues_save_webp_pictures_as_jpg,
    R.string.even_out_volume to R.string.clues_even_out_volume,
    R.string.lyrics to R.string.clues_lyrics,
    R.string.save_lrc_file to R.string.clues_save_lrc_file,
    R.string.lyrics_plain_lrc to R.string.clues_lyrics_plain_lrc,
    R.string.lyrics_sponsorblock to R.string.clues_lyrics_sponsorblock,
    R.string.write_description_info_json_files to R.string.clues_write_description_info_json_files,
    R.string.download_subtitles to R.string.clues_download_subtitles,
    R.string.save_subtitle_files to R.string.clues_save_subtitle_files,
    R.string.extra_arguments to R.string.clues_extra_arguments,
    R.string.rotate_player_clients to R.string.clues_rotate_player_clients,
    R.string.which_engines_run to R.string.clues_which_engines_run,
    R.string.impersonate_a_browser to R.string.clues_impersonate_a_browser,
    R.string.yt_dlp_extractor_arguments to R.string.clues_yt_dlp_extractor_arguments,
    R.string.format_sort to R.string.clues_format_sort,
    R.string.custom_headers to R.string.clues_custom_headers,
    R.string.verbose_logging to R.string.clues_verbose_logging,
    R.string.logs_title to R.string.clues_logs_title,
    R.string.subscriptions_title to R.string.clues_subscriptions_title,
    R.string.browser_search_engine to R.string.clues_browser_search_engine,
    R.string.browser_start_mode to R.string.clues_browser_start_mode,
    R.string.browser_desktop_default to R.string.clues_browser_desktop_default,
    R.string.browser_fab_mode to R.string.clues_browser_fab_mode,
    R.string.browser_media_sniffer to R.string.clues_browser_media_sniffer,
    R.string.block_ads to R.string.clues_block_ads,
    R.string.ads_allowed_on to R.string.clues_ads_allowed_on,
    R.string.browser_block_popups to R.string.clues_browser_block_popups,
    R.string.browser_block_3p_cookies to R.string.clues_browser_block_3p_cookies,
    R.string.browser_clear_on_exit to R.string.clues_browser_clear_on_exit,
    R.string.browser_force_dark to R.string.clues_browser_force_dark,
    R.string.browser_text_zoom to R.string.clues_browser_text_zoom,
    R.string.browser_desktop_size to R.string.clues_browser_desktop_size,
    R.string.cookies to R.string.clues_cookies,
    R.string.saved_cookies to R.string.clues_saved_cookies,
    R.string.when_you_delete to R.string.clues_when_you_delete,
    R.string.ask_before_deleting_from_phone to R.string.clues_ask_before_deleting_from_phone,
    R.string.swipe_to_remove to R.string.clues_swipe_to_remove,
    R.string.show_deleted_section to R.string.clues_show_deleted_section,
    R.string.clear_deleted_after to R.string.clues_clear_deleted_after,
    R.string.show_duplicates_section to R.string.clues_show_duplicates_section,
    R.string.videos_in_phone_player to R.string.clues_videos_in_phone_player,
    R.string.music_in_phone_player to R.string.clues_music_in_phone_player,
    R.string.show_compress_video to R.string.clues_show_compress_video,
    R.string.viewer_sound_title to R.string.clues_viewer_sound_title,
    R.string.private_settings to R.string.clues_private_settings,
    R.string.private_lock_after to R.string.clues_private_lock_after,
    R.string.private_block_screenshots to R.string.clues_private_block_screenshots,
    R.string.private_chip_always to R.string.clues_private_chip_always,
    R.string.private_by_default to R.string.clues_private_by_default,
    R.string.follow_system_theme to R.string.clues_follow_system_theme,
    R.string.language to R.string.clues_language,
    R.string.pure_black_dark_mode to R.string.clues_pure_black_dark_mode,
    R.string.app_size to R.string.clues_app_size,
    R.string.light_theme to R.string.clues_light_theme,
    R.string.dark_theme to R.string.clues_dark_theme,
    R.string.app_update_2 to R.string.clues_app_update_2,
    R.string.engines to R.string.clues_engines,
    R.string.credits to R.string.clues_credits,
)

private val ROUTE_CLUES_LOCAL: Map<SettingsRoute, Int> = mapOf(
    SettingsRoute.APPEARANCE to R.string.clues_route_appearance,
    SettingsRoute.LIBRARY to R.string.clues_route_library,
    SettingsRoute.FILES to R.string.clues_route_files,
    SettingsRoute.DOWNLOADS to R.string.clues_route_downloads,
    SettingsRoute.PROCESSING to R.string.clues_route_processing,
    SettingsRoute.ADVANCED to R.string.clues_route_advanced,
    SettingsRoute.COOKIES to R.string.clues_route_cookies,
    SettingsRoute.UPDATES to R.string.clues_route_updates,
    SettingsRoute.BACKUP to R.string.clues_route_backup,
    SettingsRoute.SUBSCRIPTIONS to R.string.clues_route_subscriptions,
    SettingsRoute.BROWSER to R.string.clues_route_browser,
    SettingsRoute.ABOUT to R.string.clues_route_about,
)

/** A Settings row's search words: English, and the language shown. */
@Composable
private fun routeClues(route: SettingsRoute): String =
    ROUTE_CLUES[route].orEmpty() + " " + (ROUTE_CLUES_LOCAL[route]?.let { stringResource(it) } ?: "")

private enum class SettingsItemColor { PRIMARY, TERTIARY, SURFACE_HIGH }

private class SettingsItemSpec(
    val icon: ImageVector,
    val title: String,
    val summary: String,
    val color: SettingsItemColor,
    val clues: String = "",
    val onClick: () -> Unit,
) {
    fun matches(query: String): Boolean = query.isBlank() || searchHit(query, title, summary, clues)
}

// The Settings page's own rows: other words they're searched by (see SEARCH_CLUES).
private val ROUTE_CLUES = mapOf(
    SettingsRoute.APPEARANCE to "theme dark mode colors colours language look",
    SettingsRoute.LIBRARY to "gallery delete trash private player",
    SettingsRoute.FILES to "folder storage location filename save",
    SettingsRoute.DOWNLOADS to "network speed queue wifi proxy schedule",
    SettingsRoute.PROCESSING to "audio mp3 video quality subtitles lyrics thumbnail",
    SettingsRoute.ADVANCED to "yt-dlp arguments headers logs debug",
    SettingsRoute.COOKIES to "login sign in account",
    SettingsRoute.UPDATES to "update yt-dlp gallery-dl instaloader version",
    SettingsRoute.BACKUP to "export import restore",
    SettingsRoute.SUBSCRIPTIONS to "channels follow",
    SettingsRoute.BROWSER to "web adblock",
    SettingsRoute.ABOUT to "version credits licenses",
)

// The M3 Expressive "list group" shape treatment: 3dp gaps between items, extra-large (28dp) on
// the group's outer top/bottom corners, small (8dp) on the corners items share with their
// neighbor. These match MaterialTheme.shapes.extraLarge/.small's own corner values exactly (not
// arbitrary numbers) — kept as literals rather than pulled from those Shape objects since
// RoundedCornerShape's own per-corner constructor takes plain Dp, not a CornerSize/Shape, and
// there's no clean way to mix "this corner from shapes.extraLarge, that one from shapes.small"
// otherwise.
private fun expressiveListItemShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 28.dp
    val inner = 8.dp
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
private fun ExpressiveSettingsList(items: List<SettingsItemSpec>, emptyMessage: String? = null) {
    if (items.isEmpty()) {
        if (emptyMessage != null) {
            Text(emptyMessage, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    // Landscape: two columns of rows (one, full width, left a phone on its side with three rows
    // on screen). Each pair is one row of the group, its corners as one row's would be.
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    if (landscape) {
        val rows = items.chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            rows.forEachIndexed { r, pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                    pair.forEach { item ->
                        val (containerColor, onContainerColor) = when (item.color) {
                            SettingsItemColor.PRIMARY -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                            SettingsItemColor.TERTIARY -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                            SettingsItemColor.SURFACE_HIGH -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface
                        }
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            SettingsListRow(
                                icon = item.icon,
                                title = item.title,
                                summary = item.summary,
                                containerColor = containerColor,
                                onContainerColor = onContainerColor,
                                shape = expressiveListItemShape(r, rows.size),
                                onClick = item.onClick,
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items.forEachIndexed { index, item ->
            val (containerColor, onContainerColor) = when (item.color) {
                SettingsItemColor.PRIMARY -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                SettingsItemColor.TERTIARY -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                SettingsItemColor.SURFACE_HIGH -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface
            }
            SettingsListRow(
                icon = item.icon,
                title = item.title,
                summary = item.summary,
                containerColor = containerColor,
                onContainerColor = onContainerColor,
                shape = expressiveListItemShape(index, items.size),
                onClick = item.onClick,
            )
        }
    }
}

@Composable
internal fun SettingsListRow(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    containerColor: Color,
    onContainerColor: Color,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .semantics { role = Role.Button },
        shape = shape,
        color = containerColor,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // No tinted circle behind this any more — onContainerColor was already chosen to
            // read correctly against this row's own Surface color (containerColor), so it stays
            // the right tint for the bare icon too, not just for a badge drawn on top of it.
            Icon(icon, contentDescription = null, tint = onContainerColor, modifier = Modifier.size(28.dp))
            // 16dp, not 14dp — MD3's spacing system is built on an 8dp grid. Fixed once here
            // rather than everywhere it recurs across this file: every settings row on every
            // subpage renders through this one shared row, so this is the single highest-leverage
            // spacing fix available.
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    // titleMedium (16sp): titleSmall's 14sp read as small next to the 28dp icons.
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                    color = onContainerColor,
                    fontWeight = FontWeight.SemiBold,
                )
                if (summary != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = onContainerColor.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = onContainerColor, modifier = Modifier.size(18.dp))
        }
    }
}
