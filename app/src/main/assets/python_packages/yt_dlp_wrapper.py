import hashlib
import html
import importlib.util
import json
import os
import re
import shlex
import subprocess
import time
import yt_dlp
from yt_dlp.networking.impersonate import ImpersonateTarget
from yt_dlp.postprocessor.common import PostProcessor
from yt_dlp.postprocessor.ffmpeg import FFmpegEmbedSubtitlePP, FFmpegExtractAudioPP, FFmpegPostProcessor, FFmpegSplitChaptersPP
from yt_dlp.utils import ISO639Utils, PostProcessingError, prepend_extension
from yt_dlp.postprocessor.metadataparser import MetadataParserPP
from yt_dlp.postprocessor.modify_chapters import ModifyChaptersPP
from yt_dlp.postprocessor.sponsorblock import SponsorBlockPP
import net_resilience
import custom_names
from comfort_events import event, parse, uploaded_field

from yt_dlp_patches import (
    _AUDIO_EXTS,
    _CACERT_PATH,
    _DURATION_RE,
    _EMBED_THUMBNAIL_PATCHED,
    _EXTERNAL_DOWNLOADER_PROGRESS_PATCHED,
    _FFMPEG_ENV_PATCHED,
    _IMPERSONATE_AVAILABLE,
    _impersonate_available,
    _INPUT_FORMAT_RE,
    _LOOP_GUARD_PATCHED,
    _MOVFLAGS_PATCHED,
    _NAME_LIMIT_PATCHED,
    _STREAM_LINE_RE,
    _cache_preprocessed_player,
    _ensure_preprocessed_player_cache,
    _ffmpeg_env,
    _ffprobe_like,
    _loop_key,
    _patch_embed_thumbnail_fallback,
    _patch_external_downloader_progress,
    _patch_extraction_loop_guard,
    _patch_ffmpeg_env,
    _patch_ffprobe_fallback,
    _patch_filename_byte_limit,
    _patch_movflags_for_non_mp4,
    _player_cache_done,
)
from yt_dlp_postprocessors import (
    _AudioLanguageTagPP,
    _CAPTION_FROM_DESCRIPTION_EXTRACTORS,
    _CAPTION_FROM_DESCRIPTION_SITES,
    _CaptionPP,
    _DropUnfinishedConversionPP,
    _FORMAT_ID_RE,
    _FinalFilePP,
    _GENERIC_VIDEO_TITLE_RE,
    _H264_KBPS,
    _LocalTrimPP,
    _MP4_AUDIO,
    _MP4_VIDEO,
    _MkvRemuxPP,
    _Mp4ConvertPP,
    _PICKED_FORMATS_FILE,
    _POST_EXTRACTORS,
    _RememberFormatsPP,
    _STREAM_RE,
    _SafeEmbedSubtitlePP,
    _SafeModifyChaptersPP,
    _SplitChaptersPP,
    _SponsorBlockSkippingShortsPP,
    _URL_RE,
    _VIDEO_EXTS,
    _apply_title_artist_override,
    _audio_args,
    _caption,
    _h264_args,
    _has_subtitles,
    _is_short,
    _loudnorm_filter,
    _playlist_name,
    _probe_media,
    _subtitle_has_captions,
    short_id,
)
from yt_dlp_extras import (
    _EXTRA_APP_KEYS,
    _EXTRA_DEST_KEYS,
    _EXTRA_NOT_ALLOWED_DESTS,
    _EXTRA_NOT_ALLOWED_KEYS,
    _EXTRA_NOT_ALLOWED_OPTS,
    _Extras,
    _GDL_ACTIONS,
    _LastError,
    _Logger,
    _PlaylistPrefetch,
    _QuietLogger,
    _apply_extra_args,
    _check_extra_group,
    _extra_pp,
    _file_name_template,
    _gdl_actions,
    _gdl_span,
    _is_url,
    _is_youtube_playlist_run,
    _looks_like_gallery_dl,
    _merge_extras,
    _note,
    _option_error,
    _parse_clip_range,
    _parse_extractor_args,
    _parse_extras,
    _parse_size,
    _parse_timestamp,
    _quiet_parse,
    _split_extras,
    _split_key_values,
    _stays_in_folder,
    _yt_dlp_spans,
)
from yt_dlp_listing import (
    _GIPHY_RE,
    _NOT_SUBTITLES,
    _QUALITY_CAPS,
    _SIZE_INFO_KEYS,
    _YT_CHANNEL_HOME_RE,
    _audio_languages,
    _channel_videos_url,
    _giphy_file_url,
    _short_error,
    _sizes_by_quality,
    _subtitle_choices,
    _video_language,
    latest_entries,
    list_info,
    probe,
    search,
)


net_resilience.install()  # stalled connects retry on a fresh connection; see its docstring


class _Cancelled(Exception):
    pass

# yt-dlp names each pre-merge fragment "<title>.f<format_id>.<ext>" when video and audio were
# fetched as separate formats to be merged (bestvideo+bestaudio) — e.g. "foo.f395.mp4" and
# "foo.f251.webm" for a video-only and an audio-only stream about to be combined into one file.
# A single already-muxed format downloads straight to the plain output name instead. format_id
# isn't always purely numeric — Instagram's DASH representations use ids like "dash-1234567v" —
# so this matches on shape (starts right after the dot with an alphanumeric, no embedded dots)
# rather than requiring digits only.
_FRAGMENT_SUFFIX_RE = re.compile(r"\.f[A-Za-z0-9][A-Za-z0-9_-]*\.[^./\\]+$")


def _is_audio_only_format(info):
    """Whether the format being fetched carries no video track.

    yt-dlp's convention: vcodec "none" means "no video"; a missing vcodec means "unknown". Many
    extractors never fill it in (RedGifs, generic direct links, ...), so treating a missing
    vcodec as "none" labelled a plain silent RedGifs mp4 "Extracting audio" for its whole
    download. Unknown → decided from the other fields: any picture dimension means video; an
    audio container or yt-dlp's own "audio only" resolution means audio; otherwise video, the
    safe default (a wrong "Downloading" is harmless, a wrong "Extracting audio" is misleading)."""
    vcodec = info.get("vcodec")
    if vcodec:
        return vcodec == "none"
    if info.get("height") or info.get("width") or info.get("fps"):
        return False
    if (info.get("resolution") or "").lower() == "audio only":
        return True
    acodec = info.get("acodec")
    if (info.get("ext") or "").lower() in _AUDIO_EXTS | {"weba"}:
        return True
    # Only an audio codec named and nothing hinting at a picture: an audio stream.
    return bool(acodec and acodec != "none" and info.get("abr") and not info.get("vbr"))

_SUBTITLE_EXTENSIONS = ("vtt", "srt", "ass", "ssa", "ttml", "srv1", "srv2", "srv3", "json3")


def _pick_subtitles(tokens, uploaded, automatic, language, allow_auto):
    """The subtitle keys to fetch for the app's languages ("de", "pt-BR", "orig" for the video's
    own), one track per language: uploaded "xx", uploaded "xx-*" (de-DE), then — only with
    automatic captions allowed — automatic "xx" (YouTube translates its speech recognition into
    any language), automatic "xx-orig", then an uploaded track translated into it ("fr-en",
    YouTube's French from the English upload; the original language's first). A language with
    nothing to offer is skipped."""
    uploaded = {k: v for k, v in (uploaded or {}).items() if k not in _NOT_SUBTITLES}
    automatic = automatic or {}
    picked, seen = [], set()
    for token in tokens:
        code = language if token.lower() == "orig" else token
        if not code or code.lower() in seen:
            continue
        seen.add(code.lower())
        # "pt-BR", then plain "pt": YouTube tags a dubbed video's original audio "en-US".
        codes = [code.lower()] + ([code.lower().split("-")[0]] if "-" in code else [])
        key = next((k for low in codes for exact in (True, False) for k in uploaded
                    if (k.lower() == low if exact else k.lower().startswith(low + "-"))), None)
        if key is None and allow_auto:
            wanted = [w for low in codes for w in [low, low + "-orig"]
                      + [f"{low}-{src.lower()}" for src in [language, *uploaded] if src]]
            key = next((k for w in wanted for k in automatic if k.lower() == w), None)
        # "de" and "orig" can land on the same track (a German video).
        if key is not None and key not in picked:
            picked.append(key)
    return picked


def _pick_subtitles_on(ydl):
    """Makes [ydl] fetch _pick_subtitles' tracks for its subtitleslangs. yt-dlp matches those as
    regexes against every key, so "de" never finds "de-DE" and "orig" means nothing to it; here
    its own selection is handed the exact keys instead. The video's language is taken as each
    video comes through process_video_result, which is what calls process_subtitles."""
    tokens = list(ydl.params.get("subtitleslangs") or [])
    process_video_result, process_subtitles = ydl.process_video_result, ydl.process_subtitles
    language = [None]

    def _process_video_result(info_dict, *args, **kwargs):
        language[0] = _video_language(info_dict)
        return process_video_result(info_dict, *args, **kwargs)

    def _process_subtitles(video_id, normal_subtitles, automatic_captions):
        keys = _pick_subtitles(
            tokens, normal_subtitles, automatic_captions,
            language[0] or _video_language({"automatic_captions": automatic_captions}),
            bool(ydl.params.get("writeautomaticsub")))
        if not keys:
            return None  # an empty list would be yt-dlp's "pick one for me" (English first)
        ydl.params["subtitleslangs"] = [re.escape(k) for k in keys]
        try:
            return process_subtitles(video_id, normal_subtitles, automatic_captions)
        finally:
            ydl.params["subtitleslangs"] = tokens

    ydl.process_video_result = _process_video_result
    ydl.process_subtitles = _process_subtitles


def _subtitle_failures_as_warnings(ydl):
    """A subtitle track that fails to download is a warning, not the download's failure (seen:
    YouTube answering a translated track with HTTP 429). yt-dlp only lets one through with
    ignoreerrors fully on, so it's on just while the tracks are written; the failed one has no
    file and _SafeEmbedSubtitlePP leaves it out.

    Once YouTube refuses one with "Too Many Requests", the rest of the download's videos don't
    ask again: each would be refused as well, a second and a half apiece between the videos of a
    playlist (seen on a list of Shorts)."""
    write_subtitles = ydl._write_subtitles
    refused = [False]

    def _write_subtitles(info_dict, filename):
        if refused[0]:
            return []
        ignoreerrors = ydl.params.get("ignoreerrors")
        report_warning = ydl.report_warning

        def _report_warning(message, *args, **kwargs):
            if "HTTP Error 429" in str(message):
                refused[0] = True
            return report_warning(message, *args, **kwargs)

        ydl.params["ignoreerrors"] = True
        ydl.report_warning = _report_warning
        try:
            return write_subtitles(info_dict, filename)
        finally:
            ydl.params["ignoreerrors"] = ignoreerrors
            ydl.report_warning = report_warning
            if refused[0]:
                ydl.to_screen("[info] YouTube refused the subtitles (too many requests): not asking again for this download's other videos")

    ydl._write_subtitles = _write_subtitles


def _load_cached_info(path):
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        return data if isinstance(data, dict) else None
    except Exception:
        return None


def _cached_info_is_for(path_or_info, url):
    """Whether a preview's saved extraction was made for [url] as it's downloaded now (after
    _channel_videos_url's rewrites): one saved before a rewrite (a Giphy page's, before its link
    went to the GIF's MP4) kept the download fetching the page for 20 minutes (found testing new
    sites). Kept when it can't be told: no original_url (an older extraction) counts as a match."""
    info = path_or_info if isinstance(path_or_info, dict) else _load_cached_info(path_or_info)
    if info is None:
        return False
    saved = info.get("original_url")
    return not saved or saved == url


def _cached_info_is_playlist(path_or_info):
    """Whether a preview's saved extraction is a whole playlist. A preview lists a video opened
    from inside a playlist (watch?v=...&list=...) as the playlist, so it can be picked from;
    reused by a download with "Single video only" on, it downloaded every item (--no-playlist is
    applied by the extractor, which reusing the saved extraction skips). Seen 2026-11-27: a
    previewed link shared again with Instant downloaded a 182-video playlist."""
    info = path_or_info if isinstance(path_or_info, dict) else _load_cached_info(path_or_info)
    return bool(info is not None and info.get("_type") in ("playlist", "multi_video"))


def _cached_info_lacks_translations(path_or_info, tokens):
    """Whether the preview's saved extraction (download()'s info_json_path) can't give [tokens]
    a track that a fresh one could: YouTube only lists translations of uploaded tracks ("fr-en")
    when automatic captions are asked for, which the preview doesn't, so a video with uploaded
    subtitles but no speech recognition ("Me at the zoo") has no French there at all."""
    info = path_or_info if isinstance(path_or_info, dict) else _load_cached_info(path_or_info)
    if info is None:
        return False
    uploaded = [k for k in info.get("subtitles") or {} if k not in _NOT_SUBTITLES]
    automatic = info.get("automatic_captions") or {}
    if info.get("_type", "video") != "video" or not uploaded or \
            any(k.lower().endswith("-" + u.lower()) for k in automatic for u in uploaded):
        return False
    language = _video_language(info)
    return any(not _pick_subtitles([t], info["subtitles"], automatic, language, True)
               for t in tokens if t.lower() != "orig")


def _retry_sleep(n):
    """Seconds before yt-dlp's retry number n (0-based) — see retry_sleep_functions in download()."""
    return min(2 ** n, 30)


def _resume_format(download_dir, chosen_format, no_playlist):
    """[chosen_format] with the streams an earlier, stopped run of this download was fetching put
    first, when their partial files are still here. Starting again later than the preview's saved
    extraction lasts (_INFO_JSON_MAX_AGE_SECONDS: a download that stepped aside for Start now and
    waited for a slot, or one the schedule window closed on), yt-dlp extracts afresh and can pick
    other streams — another YouTube itag is another ".f399.mp4.part" name, so the earlier part was
    never resumed and the file started from zero. Single videos only: in a playlist a pinned itag
    would apply to every entry. Falls back to [chosen_format] when those streams are gone."""
    if not no_playlist:
        return chosen_format
    try:
        names = os.listdir(download_dir)
    except OSError:
        return chosen_format
    if not any(n.endswith((".part", ".ytdl")) or ".part-Frag" in n for n in names):
        return chosen_format
    try:
        with open(os.path.join(download_dir, _PICKED_FORMATS_FILE), encoding="utf-8") as f:
            picked = json.load(f)
    except (OSError, ValueError):
        return chosen_format
    if not isinstance(picked, dict) or len(picked) != 1:
        return chosen_format
    format_id = next(iter(picked.values()))
    if not isinstance(format_id, str) or not _FORMAT_ID_RE.fullmatch(format_id):
        return chosen_format
    return f"{format_id}/{chosen_format}"


# How long a preview's saved extraction (see list_info's info_cache_path) is trusted by
# download(). Site stream links typically last hours; this stays well inside that, and yt-dlp
# re-extracts on its own if a reused link fails anyway.
_INFO_JSON_MAX_AGE_SECONDS = 20 * 60


_AUDIO_SELECTOR_RE = re.compile(r"\b(bestaudio\*?|ba\*?)(?=[\[+/]|$)")


def _with_audio_language(fmt, language):
    """[fmt] asking for the audio track in [language] (a dub's code, "es", or a prefix of one,
    "de" for "de-DE") wherever it picks the best audio, and [fmt] as it was after that — a video
    without that dub gets its original audio. yt-dlp can't be told a language through
    format_sort (its "lang" field is the site's own preference, the original's on YouTube), so
    it's a filter: "bestvideo+bestaudio/best" becomes
    "bestvideo+bestaudio[language^=es]/bestvideo+bestaudio/best". Alternatives without a
    bestaudio ("best", a fixed format id) are left to the fallback."""
    if not language or not fmt:
        return fmt
    tagged = [_AUDIO_SELECTOR_RE.sub(lambda m: f"{m.group(1)}[language^={language}]", alt)
              for alt in fmt.split("/") if _AUDIO_SELECTOR_RE.search(alt)]
    return "/".join(tagged + [fmt]) if tagged else fmt


# A video selector ("best", "bestvideo", "worst*", and short "b", "bv*", "w" …), not an audio one:
# "bestaudio" and "ba" are left alone, as is anything inside a filter ("[ext=webm]").
_VIDEO_SELECTOR_RE = re.compile(r"(?<![\w\]=])((?:best|worst|b|w)(?:video|v)?\*?)(?![\w*])")


def _without_ogv(fmt):
    """[fmt] passing over OGV (Theora) video wherever there's anything else, and [fmt] as it was
    after that: Android's player can't play it. Archive.org lists its MP4 and OGV copies of a film
    at 240p and 304p, so "best" took the OGV (found testing new sites); Wikimedia offers OGV too.
    "bestvideo+bestaudio/best" becomes "bestvideo[ext!=ogv]+bestaudio/best[ext!=ogv]/" followed by
    the original."""
    if not fmt:
        return fmt
    # Every alternative, in its place: only the video ones change ("bestaudio/best" stays
    # audio first).
    tagged = [_VIDEO_SELECTOR_RE.sub(lambda m: f"{m.group(1)}[ext!=ogv]", alt) for alt in fmt.split("/")]
    return "/".join(tagged + [fmt]) if tagged != fmt.split("/") else fmt


def download(url, download_dir, cookies_path=None, callback=None, filename_format=None,
             extra_args=None, archive_path=None, limit_rate=None, format_selector=None,
             should_cancel=None, js_runtime_path=None, ffmpeg_path=None,
             audio_only=False, download_subtitles=False, subtitle_langs=None,
             embed_thumbnail=False, embed_metadata=False, no_playlist=True,
             resolution_cap=None, output_format=None, retries=None, playlist_items=None, max_filesize=None,
             write_info_files=False, clip_range=None, proxy_url=None, live_from_start=False,
             extractor_args=None, save_thumbnail=False, force_ipv4=False, concurrent_fragments=None,
             no_check_certificates=False, sleep_interval_seconds=None, custom_headers=None,
             format_sort_extra=None, verbose=False, embed_chapters=False, save_subtitle_files=False,
             restrict_filenames=True, trim_filenames=True, fragment_retries=None,
             socket_timeout_seconds=None, buffer_size_kb=None, youtube_client_rotation=False,
             impersonate=False, aria2_path=None, aria2_lib_dir=None, ffmpeg_lib_dir=None,
             override_title=None, override_artist=None, info_json_path=None,
             audio_format=None, normalize_audio=False, site=None,
             sponsorblock_remove=None, sponsorblock_mark=None, split_chapters=False,
             audio_language=None, shared_extra_args=None, subtitle_auto=False, playlist_look_ahead=True,
             direct_fallback=False, merge_audio=None,
             no_video_cover=False):
    """Downloads a video via yt-dlp's embeddable YoutubeDL API — deliberately not yt_dlp.main(),
    which (like gallery-dl's CLI entry point) reads sys.argv, a process-global that two
    concurrent calls would race on. YoutubeDL instead takes all configuration as a constructor
    dict and reports progress through callbacks, so it's self-contained per call. Every finished
    file's absolute path is sent to `callback`, matching how DownloadWorker's actualCallback
    already expects one path per line from gallery_dl_wrapper.download().

    `extra_args` is Settings' yt-dlp extra arguments; `shared_extra_args` is Settings' set for
    both engines plus the download's own extra commands, which may be meant for gallery-dl
    (see _parse_extras)."""
    _ensure_preprocessed_player_cache()
    url = _channel_videos_url(url)
    # DownloadWorker throttles nothing on its own end, so a raw per-chunk progress_hook (which
    # fires dozens of times a second) would otherwise flood the DB with writes — this closure
    # state caps real updates to twice a second. QueueScreen's own progress bar eases toward each
    # new value over 450ms (see its animateFloatAsState) rather than snapping to it; at the
    # original once-a-second cadence the ease finished with ~550ms left before the next update,
    # visible as a brief pause-then-jump. Twice a second keeps a new target arriving before the
    # current ease finishes, so the animation reads as continuous motion instead.
    # A file the in-app browser caught (WebBrowser.queueCaught) carries this marker: if yt-dlp
    # can't save it, it's downloaded directly instead (_direct_download). Not a yt-dlp flag, so
    # it's taken out before the rest reaches yt-dlp's own option parser.
    if not isinstance(url, str) or not re.match(r"^https?://", url, re.I):
        return "Error: unsupported URL scheme"
    # Internal browser markers are passed explicitly via direct_fallback / merge_audio (and
    # stripped unconditionally from both free-text arg strings so user extra args can't spoof them).
    if extra_args and _DIRECT_FALLBACK_FLAG in extra_args:
        extra_args = extra_args.replace(_DIRECT_FALLBACK_FLAG, " ")
    if shared_extra_args and _DIRECT_FALLBACK_FLAG in shared_extra_args:
        shared_extra_args = shared_extra_args.replace(_DIRECT_FALLBACK_FLAG, " ")
    _, extra_args = _take_merge_audio(extra_args)
    _, shared_extra_args = _take_merge_audio(shared_extra_args)
    direct_fallback = bool(direct_fallback)
    if merge_audio and not re.match(r"^https?://", merge_audio, re.I):
        merge_audio = None
    saved_any = [False]
    held_files = []
    _report = callback
    if callback is not None:

        def callback(line, _report=_report):
            parsed = parse(line) or {}
            if parsed.get("type") == "file":
                saved_any[0] = True
                if merge_audio and parsed.get("path"):
                    held_files.append(parsed)
                    return None
            return _report(line)

    last_progress_emit = [0.0]
    last_emitted_bytes = [0]
    last_reported_total = [None]
    reported_title = [False]
    reported_thumbnail = [False]
    # The playlist entry last announced as downloading (its id), for the "item" event.
    reported_item = [None]
    last_filename = [None]

    # Every one of these postprocessors further transforms the file yt-dlp just finished
    # downloading (ExtractAudio changes its extension and deletes the original; the others embed
    # into it in place) — same idea as the merge-fragment filtering below: reporting the
    # pre-postprocessing file to `callback` would let DownloadWorker move or delete it out from
    # under ffmpeg while these are still running. When any are requested, the raw "finished" event
    # from progress_hook is suppressed entirely (not just fragment-shaped filenames) and the
    # *last* one's own completion is reported instead — this list (in the same order they're
    # appended to ydl_opts below) is what tells postprocessor_hook which one that is. Only
    # meaningful with ffmpeg bundled, since every one of these postprocessors requires it.
    # Parsed early (not down where it's actually used, alongside the other ydl_opts) so its
    # presence can feed custom_pp_keys below, same as every other postprocessor-triggering flag.
    extras = _parse_extras(extra_args, shared_extra_args, callback)
    # What the extras ask for that the app does itself turns on (or off) the app's own way of
    # doing it: yt-dlp's stock steps next to the app's ran ffmpeg twice, wiped tags, embedded
    # into a file that was then converted, or wrote chapters where the app doesn't look.
    metadata_off = cover_off = converts_video = False
    extra_audio_codec = extra_audio_quality = None
    named, value = extras.given("extractaudio")
    if named and value:
        # -x on a video download: the app's audio download, so the cover and tags go in too.
        audio_only = True
    if audio_only:
        named, value = extras.given("audioformat")
        if named and value and value != "best":
            audio_format = extra_audio_codec = value
        named, value = extras.given("audioquality")
        if named and value is not None:
            extra_audio_quality = str(value)
    named, value = extras.given("addmetadata")
    if named:
        embed_metadata, metadata_off = bool(value), not value
    named, value = extras.given("addchapters")
    if named:
        embed_chapters = bool(value)
    named, value = extras.given("embedthumbnail")
    if named:
        embed_thumbnail, cover_off = bool(value), not value
    named, value = extras.given("writethumbnail")
    if named:
        save_thumbnail = bool(value)
    named, value = extras.given("embedsubtitles")
    if named:
        download_subtitles = bool(value)
    named, value = extras.given("writesubtitles")
    if named:
        save_subtitle_files = bool(value)
    # Languages the user typed are yt-dlp's own regexes, matched its own way, not the app's pick.
    pick_subtitles = True
    named, value = extras.given("subtitleslangs")
    if named and value:
        subtitle_langs = ",".join(value)
        pick_subtitles = False
    named, value = extras.given("allsubtitles")
    if named and value:
        subtitle_langs = "all"
        pick_subtitles = False
        save_subtitle_files = save_subtitle_files or not download_subtitles
    named, value = extras.given("writeautomaticsub")
    if named and value and not (download_subtitles or save_subtitle_files):
        save_subtitle_files = True  # the files are what was asked for
    named, value = extras.given("split_chapters")
    if named:
        split_chapters = bool(value)
    for dest in ("sponsorblock_remove", "sponsorblock_mark"):
        named, value = extras.given(dest)
        if named and value:
            current = sponsorblock_remove if dest == "sponsorblock_remove" else sponsorblock_mark
            merged = ",".join(sorted({c for c in (current or "").split(",") if c} | set(value)))
            if dest == "sponsorblock_remove":
                sponsorblock_remove = merged
            else:
                sponsorblock_mark = merged
    named, value = extras.given("no_sponsorblock")
    if named and value:
        sponsorblock_remove = sponsorblock_mark = None
    named, _ = extras.given("download_ranges")
    sections = getattr(extras.parsed.ydl_opts.get("download_ranges"), "ranges", None) if named else None
    if sections:
        # Cut from the downloaded file (_LocalTrimPP), as the preview sheet's trim is: yt-dlp's
        # own way streams the sections through ffmpeg, and this ffmpeg has no network.
        clip_range = ",".join(f"{start}-{'' if end == float('inf') else end}" for start, end in sections)
    for dest in ("remuxvideo", "recodevideo"):
        named, value = extras.given(dest)
        converts_video = converts_video or bool(named and value)
    named, force_keyframes = extras.given("force_keyframes_at_cuts")
    force_keyframes = bool(named and force_keyframes)
    # The app's own metadata pass and cover: an audio download always gets both, unless the
    # user's extras said --no-embed-metadata / --no-embed-thumbnail.
    embed_tags = (embed_metadata or embed_chapters or audio_only) and not (metadata_off and not embed_chapters)
    embed_cover = (embed_thumbnail or audio_only) and not cover_off and not no_video_cover
    clip_ranges = _parse_clip_range(clip_range)
    # SponsorBlock's segments and the chapters are times in the whole video; a clip range cuts
    # that timeline, so a clipped download leaves them out rather than cutting at wrong times.
    sb_remove = set() if clip_ranges or not ffmpeg_path else {c for c in (sponsorblock_remove or "").split(",") if c}
    sb_mark = set() if clip_ranges or not ffmpeg_path else {c for c in (sponsorblock_mark or "").split(",") if c} - sb_remove
    split_chapters = bool(split_chapters and ffmpeg_path and not clip_ranges)
    if sb_mark:
        # Marked segments are chapters, so they're only seen with chapters embedded.
        embed_chapters = True

    custom_pp_keys = []
    if ffmpeg_path:
        if audio_only:
            custom_pp_keys.append("ExtractAudio")
        # Metadata *before* EmbedThumbnail — FFmpegMetadataPP's own ffmpeg command includes "-vn"
        # (no video), and mutagen exposes an m4a's embedded cover art back to ffmpeg as an
        # attached-pic video stream when re-reading the file; running Metadata after Thumbnail
        # silently stripped the cover art that step had just embedded (reproduced live: an audio
        # download with both "Embed Metadata" and a thumbnail landed with real tags but no art at
        # all). Embedding art last means nothing downstream ever remuxes the file again to lose it.
        if embed_tags:
            custom_pp_keys.append("Metadata")
        # Cover art is worth embedding into an audio file regardless of the general "Embed
        # thumbnail" setting (which is really about *video* files) — an audio-only download with
        # no cover art at all looks broken in most music players, whereas video thumbnails are
        # much more optional (the video frame itself is the "thumbnail"). audio_only's own
        # ExtractAudio entry is appended just above, so this stays in the same relative order —
        # EmbedThumbnail needs to run *after* ExtractAudio so info['ext'] is already 'm4a' by the
        # time it runs, which is what lets it use mutagen's ffmpeg-free embed path at all.
        if embed_cover:
            custom_pp_keys.append("EmbedThumbnail")
            _patch_embed_thumbnail_fallback()
        if download_subtitles and not audio_only:
            custom_pp_keys.append("EmbedSubtitle")
        if clip_ranges:
            # _LocalTrimPP (registered further down, once the YoutubeDL instance exists to
            # construct it with) always runs last regardless of what else is requested — see its
            # own doc comment — so it's always the last key appended here too, matching whichever
            # combination of the above actually applies this run.
            custom_pp_keys.append("LocalTrim")

    def progress_hook(d):
        if should_cancel is not None and should_cancel():
            raise _Cancelled()
        status = d.get("status")
        if status == "downloading" and callback:
            info = d.get("info_dict") or {}
            # Fetching a subtitle track goes through this hook too. It has no video codec, so it
            # read as an "audio phase" with a tiny size on the queue card; it isn't a media file.
            if str(d.get("filename") or "").rsplit(".", 1)[-1].lower() in _SUBTITLE_EXTENSIONS:
                return
            # A "bestvideo+bestaudio" merge fetches two entirely separate sub-files in this same
            # download() call — reported_size latching after the *first* one (the video) meant the
            # audio track's own, much smaller total never got reported at all: the card kept
            # showing "X of <video's size>" straight through the audio phase too, since nothing
            # ever told it a new, differently-sized file had started. yt-dlp's own "filename" key
            # changes with each new sub-file (".fXXX.mp4" for video, then ".fXXX-audio-....mp4" for
            # audio) — reproduced live against a Twitter video: [size] fired once for the ~27MB
            # video, never again for the ~1.3MB audio track that followed. Resetting reported_size
            # (and the speed/throttle state, so the audio phase's own rate isn't computed against
            # the video phase's last sample) on that change lets each sub-file report its own real
            # size, same as if it were its own separate download.
            filename = d.get("filename")
            if filename != last_filename[0]:
                last_filename[0] = filename
                last_reported_total[0] = None
                last_progress_emit[0] = 0.0
                last_emitted_bytes[0] = 0
                # Tells the UI which sub-file is actually downloading right now — the audio track
                # of a video+audio merge looks, from the user's side, like a second download
                # starting out of nowhere with its own (much smaller) size, easy to mistake for a
                # stuck/wrong progress bar rather than what it actually is. See
                # _is_audio_only_format: a *missing* vcodec is "unknown", not "no video".
                is_audio_track = _is_audio_only_format(info)
                callback(event("phase", phase="audio" if is_audio_track else "video"))
                # A quick "exactly what did it pick" readout beside the site badge — resolution/
                # fps/container for a video track, bitrate+codec for an audio one. Every field
                # here is best-effort (an HLS/DASH manifest doesn't always expose all of them);
                # tags simply get skipped rather than showing a placeholder when missing.
                tags = []
                if is_audio_track:
                    abr = info.get("abr") or info.get("tbr")
                    acodec = info.get("acodec")
                    codec_name = acodec.split(".")[0].upper() if acodec and acodec != "none" else None
                    if abr and codec_name:
                        tags.append(f"{int(abr)} kbps {codec_name}")
                    elif abr:
                        tags.append(f"{int(abr)} kbps")
                    elif codec_name:
                        tags.append(codec_name)
                else:
                    if height := info.get("height"):
                        tags.append(f"{height}p")
                    if (fps := info.get("fps")) and fps > 30:
                        tags.append(f"{int(fps)}fps")
                    if ext := info.get("ext"):
                        tags.append(ext.upper())
                if tags:
                    callback(event("format", tags="|".join(tags)))
            # Each playlist entry as it starts: the card shows the song (or video) downloading
            # now under the playlist's name — "Artist - Song", or "Poster - caption".
            if info.get("id") and info.get("id") != reported_item[0] and _playlist_name(info):
                reported_item[0] = info.get("id")
                who = info.get("artist") or info.get("uploader") or info.get("channel") or info.get("creator")
                what = info.get("track") or _caption(info)
                name = f"{who} - {what}" if who and what else (what or who)
                if name:
                    callback(event("item", title=str(name)[:200]))
            if not reported_title[0]:
                # Extraction has already happened by the time any "downloading" event fires, so
                # the real poster/caption are available immediately — sent once, this early,
                # rather than waiting for a file to actually finish (DownloadWorker's own
                # derivation from the saved filename), so the queue card shows what's actually
                # downloading well before the first byte lands, not just a "Downloading from X"
                # placeholder for the whole transfer.
                # A playlist (or channel) download is named after the playlist, not its first
                # item: "Uploader - Playlist title", or whichever of the two exists.
                playlist_title = _playlist_name(info)
                # How many items this run downloads (the picked ones, if picked): the card's
                # "4 of 12" — without it a playlist only counted up, with no total.
                if playlist_title and isinstance(info.get("n_entries"), int) and info["n_entries"] > 1:
                    callback(event("total", count=info["n_entries"]))
                if playlist_title:
                    reported_title[0] = True
                    callback(event("title", title=playlist_title[:200]))
                    # The folder its files go in, with "A folder per playlist or album" on.
                    callback(event("collection", name=playlist_title[:200]))
                poster = info.get("uploader") or info.get("channel") or info.get("creator")
                caption = _caption(info)
                if not reported_title[0] and (poster or caption):
                    reported_title[0] = True
                    # Same words as the filename: "Poster - caption", or just whichever exists.
                    title = f"{poster} - {caption}" if poster and caption else (caption or poster)
                    callback(event("title", title=title[:2000]))
                # Same idea, same timing — the extractor already picked a thumbnail URL by now.
                # Sent from this same one-shot block (guarded by reported_title, not its own flag)
                # since a title-less video is rare enough not to bother re-checking every tick.
                if not reported_thumbnail[0]:
                    thumbnail = info.get("thumbnail")
                    if thumbnail:
                        reported_thumbnail[0] = True
                        callback(event("thumbnail", url=thumbnail))
                # Real track metadata, distinct from the uploader/caption-based [title] line
                # above — "artist" is only ever populated by extractors that genuinely carry
                # music metadata (YouTube Music releases); a plain YouTube video's info_dict
                # simply has no "artist" key, so this falls back to the same poster (uploader/
                # channel/creator) [title] already uses rather than ever sending "Unknown" —
                # DownloadWorker's own AUDIO_EXTENSIONS check is what actually decides whether
                # this download counts as audio at all, not whether this metadata happens to
                # exist.
                artist = info.get("artist") or poster
                album = info.get("album")
                track = info.get("track")
                # Its length, before the names: with them the app looks the song's lyrics up while
                # it downloads, and the music player's sources match a song by its length too.
                duration = info.get("duration")
                if isinstance(duration, (int, float)) and duration > 0:
                    callback(event("duration", seconds=int(round(duration))))
                if artist:
                    callback(event("artist", artist=artist[:200]))
                if album:
                    callback(event("album", album=album[:200]))
                if track:
                    callback(event("track", track=track[:200]))
            # When audio_only falls back to a muxed video+audio format (chosen_format's own
            # "bestaudio.../best" fallback — this site had no separate audio-only stream at all),
            # `total` here is the video-inclusive download's size, not what FFmpegExtractAudioPP
            # is about to produce once it strips the video track out. Reporting it as this
            # download's own expected size showed something like "4MB of 180MB" even once
            # genuinely finished, since the real final audio file ends up far smaller — reproduced
            # live against a Twitter video downloaded as audio-only. Suppressing it here (leaving
            # expectedBytes at 0) falls back to the same "unknown total" indeterminate progress
            # DownloadWorker/QueueScreen already use elsewhere; the real, correct size still shows
            # immediately afterward from the finished file's own size on disk (DownloadWorker's
            # fileSize = candidate.length()), never from this pre-extraction estimate.
            skip_size = audio_only and not _is_audio_only_format(info)
            now = time.monotonic()
            if now - last_progress_emit[0] >= 0.24:
                # total_bytes_estimate (used by the HLS-native downloader whenever there's no
                # exact Content-Length, only an average-fragment-size guess — Reddit's native
                # videos and Twitter/X both stream this way) genuinely changes as more fragments
                # complete and the average improves — reproduced live: an early estimate can be
                # well off from where it settles a few seconds in. Reporting it only once (the old
                # behavior) froze the UI on whatever guess happened to exist at that first tick,
                # including a wrong one, even though it kept visibly changing on a real terminal.
                # Re-checked on the same throttle as [progress] below (every 0.5s) so a genuinely
                # exact total_bytes (a plain Content-Length, which never changes) only gets sent
                # once in practice anyway — nothing here forces a resend when the value is stable.
                total = d.get("total_bytes") or d.get("total_bytes_estimate")
                if total and not skip_size and total != last_reported_total[0]:
                    last_reported_total[0] = total
                    callback(event("size", bytes=total))
                downloaded = d.get("downloaded_bytes") or 0
                # Not d.get("speed") — yt-dlp computes that as a cumulative average over the whole
                # transfer so far (total bytes ÷ total elapsed time since this file started), not a
                # recent/instantaneous rate, so it drifts more and more sluggishly the longer a
                # download runs instead of reflecting what's actually happening right now. The
                # bytes moved since the *last* emit, divided by the actual time since then, is a
                # real short-window rate — on the first sample (nothing to diff against yet) it
                # falls back to yt-dlp's own value just this once. Also falls back whenever
                # downloaded_bytes has gone *backwards* since the last sample: a merge (bestvideo
                # +bestaudio) fetches two separate sub-files in the same download() call, each with
                # its own downloaded_bytes counting from 0 — without this check, the video track
                # finishing and the audio track starting produces a large bogus negative delta.
                elapsed = now - last_progress_emit[0]
                if last_progress_emit[0] > 0 and elapsed > 0 and downloaded >= last_emitted_bytes[0]:
                    speed = (downloaded - last_emitted_bytes[0]) / elapsed
                else:
                    speed = d.get("speed") or 0
                last_progress_emit[0] = now
                last_emitted_bytes[0] = downloaded
                callback(event("progress", downloaded=downloaded, speed=speed))
            return
        if status != "finished" or not callback:
            return
        if ffmpeg_path:
            # Whenever ffmpeg is available, *some* postprocessor always runs after the raw
            # download finishes — at minimum MetadataParser (always registered below), possibly
            # also a Merger (bestvideo+bestaudio), ExtractAudio, EmbedThumbnail, Metadata,
            # EmbedSubtitle and/or LocalTrim depending on what was requested. _FinalFilePP (always
            # added last — see its own doc comment for exactly why postprocessor_hook can't do
            # this reliably) reports the real final file once that whole chain has actually
            # finished; reporting the bare downloaded file here too would either be a harmless
            # duplicate (nothing renamed it) or, worse, a stale path a later postprocessor is
            # about to delete (exactly what ExtractAudio does to produce its own differently-named
            # output) — so this is always left to _FinalFilePP instead whenever ffmpeg exists.
            return
        filename = d.get("filename") or (d.get("info_dict") or {}).get("filepath")
        if not filename:
            return
        if _FRAGMENT_SUFFIX_RE.search(filename):
            # This is a pre-merge fragment, not the real final file — but this branch only runs
            # at all when ffmpeg_path is falsy, meaning no Merger can exist to consume it either;
            # kept as a defensive no-op rather than reporting a fragment DownloadWorker can't use.
            return
        callback(event("file", path=os.path.abspath(filename), **uploaded_field(d.get("info_dict") or {})))

    # "bestvideo*+bestaudio/best" (yt-dlp's own default "bv*+ba/b") lets already-muxed single-file
    # streams compete alongside video-only streams — on sites like Twitter/X that offer both a
    # direct progressive HTTP MP4 and separate HLS video+audio at the same resolution, legacy
    # "bestvideo+bestaudio/best" (without "*") ignored the progressive MP4 and forced two slower
    # segmented HLS downloads plus an ffmpeg merge. On DASH-only tiers (e.g. YouTube 720p+/1080p+),
    # "bestvideo*" still picks the separate high-res video and merges "+bestaudio". When a specific
    # audio dub is requested, keep "bestvideo" (video-only) so a lower-res muxed track in the
    # original language can't short-circuit the dub. Without ffmpeg, "best/18" avoids merging.
    default_format = (
        ("bestvideo+bestaudio/best" if audio_language else "bestvideo*+bestaudio/best")
        if ffmpeg_path
        else "best/18"
    )
    # audio_only overrides any quality-cap format_selector the caller passed — a video-shaped
    # selector here would just waste bandwidth downloading video that gets discarded.
    # Which audio stream depends on the format it's saved as (audio_format, Settings > Processing):
    # - original/M4A: m4a (YouTube's AAC, itag 140) when there is one — saved as is, no re-encode,
    #   and it plays and tags everywhere — else the best stream (Opus on YouTube, itag 251).
    # - Opus: YouTube's own Opus stream, saved as is.
    # - MP3/FLAC: always a re-encode, so the best stream of any kind is the best starting point.
    if audio_format in ("mp3", "flac"):
        audio_selector = "bestaudio/best"
    elif audio_format == "opus":
        audio_selector = "bestaudio[acodec=opus]/bestaudio/best"
    else:
        audio_selector = "bestaudio[ext=m4a]/bestaudio/best"
    chosen_format = audio_selector if audio_only else (format_selector or default_format)
    # A dub instead of the original audio (the preview sheet's audio language, or Settings').
    chosen_format = _with_audio_language(chosen_format, audio_language)
    if not audio_only:
        chosen_format = _without_ogv(chosen_format)
    # Picking up a stopped download: the streams its partial files belong to.
    chosen_format = _resume_format(download_dir, chosen_format, no_playlist)
    # Poster name, then caption; DownloadWorker derives the entity's own display title from this
    # same "name - caption [id]" shape (see its own comment on that), so the two need to keep
    # matching. Only this *default* template; a caller-supplied filename_format (a saved template,
    # or a per-download override) is used exactly as given.
    # "comfort_name" is "<poster> - <caption>" with the caption cleaned up (_CaptionPP), or just
    # the poster when a post is only a link. trim_filenames (Settings > Folders) caps the caption at 150 bytes.
    # A format in gallery-dl's syntax (Settings > Folders, when changed from the default) is filled
    # in by _CaptionPP into "comfort_custom_name"; a yt-dlp template ("%(...)s") is used as given.
    if filename_format and not _stays_in_folder(filename_format):
        if callback:
            callback(event("warning", message="Filename format ignored: it would save outside the download folder"))
        filename_format = None
    custom_format = filename_format if filename_format and "%(" not in filename_format else None
    if custom_format:
        outtmpl = "%(comfort_custom_name)s.%(ext)s"
    else:
        outtmpl = filename_format or "%(comfort_name,uploader,channel,creator|Unknown)s [%(comfort_id,id)s].%(ext)s"
    if split_chapters:
        # Each chapter's file: the download's own name, then its number and title.
        chapter_tmpl = re.sub(r"\.%\(ext\)s$", "", outtmpl) + " - %(section_number)03d %(section_title)s.%(ext)s"
        outtmpl_opt = {"default": os.path.join(download_dir, outtmpl), "chapter": os.path.join(download_dir, chapter_tmpl)}
    else:
        outtmpl_opt = os.path.join(download_dir, outtmpl)
    ydl_opts = {
        "outtmpl": outtmpl_opt,
        "format": chosen_format,
        "progress_hooks": [progress_hook],
        "logger": _Logger(callback),
        "noprogress": True,
        "quiet": True,
        "no_color": True,
        # Don't stamp the file with the server's Last-Modified (yt-dlp's default): for Redgifs that
        # is the upload time, which then leaves the saved file looking uploaded, not downloaded.
        "updatetime": False,
        # Was hardcoded True unconditionally — now a real Settings > Folders choice (see
        # GalleryDlPreferences.isRestrictFilenames's own doc comment), defaulting to the same
        # always-on behavior this had before so an existing install's downloads look identical
        # unless the user actually changes it.
        "restrictfilenames": restrict_filenames,
        # The CLI sets this by default (unless --abort-on-error is passed); the raw YoutubeDL API
        # does not — without it, one bad item in a multi-item URL (e.g. an Instagram carousel's
        # non-video photo entries, which legitimately have "No video formats found") raises
        # immediately out of ydl.download() and aborts the whole call, silently skipping every
        # item after it — including any real videos later in the same carousel. Reproduced live:
        # a 3-item Instagram post (1 photo + 2 real videos) downloaded zero videos without this,
        # because the photo item (processed first) raised before yt-dlp ever reached the videos.
        # "only_download" still lets a genuine extraction-level failure (bad URL, private/deleted
        # post, etc.) raise normally — it only tolerates individual items failing mid-playlist.
        "ignoreerrors": False if no_playlist else "only_download",
    }
    if verbose:
        # Every internal debug line yt-dlp itself would print with --verbose on the real CLI, not
        # just the handful this app's own _Logger.debug() (see its own comment) already forwards
        # regardless of this flag — troubleshooting-only, see GalleryDlPreferences.isVerboseLogging.
        ydl_opts["verbose"] = True
    if force_ipv4:
        # yt-dlp's own -4/--force-ipv4 CLI flag is implemented as exactly this under the hood —
        # binding outgoing connections to 0.0.0.0 forces IPv4 address resolution.
        ydl_opts["source_address"] = "0.0.0.0"
    if concurrent_fragments:
        ydl_opts["concurrent_fragment_downloads"] = int(concurrent_fragments)
    if no_check_certificates:
        ydl_opts["nocheckcertificate"] = True
    if sleep_interval_seconds:
        # A real random range, like yt-dlp's own --min-sleep-interval/--max-sleep-interval pair is
        # meant to be used — a fixed per-request delay is exactly the kind of clockwork pattern
        # that's easy for a site's own rate-limit/bot-detection to fingerprint. The floor is
        # hardcoded at 2s (not user-configurable) since anything lower isn't meaningfully
        # different from no delay at all; the app's own setting is just the ceiling.
        ydl_opts["sleep_interval"] = 2
        # max(2, ...) since yt-dlp asserts min <= max — guards a stale/out-of-range stored value
        # from a version before this setting became a 2-20 slider (see GalleryDlPreferences).
        ydl_opts["max_sleep_interval"] = max(2, int(sleep_interval_seconds))
    if socket_timeout_seconds:
        # How long a single read/connect can stall before yt-dlp gives up on it (then retries,
        # per the "retries" handling above) — yt-dlp's own default is 20s, generous enough that
        # most users never touch this; only useful on a slow/flaky connection where 20s of
        # silence isn't actually a dead request yet.
        ydl_opts["socket_timeout"] = float(socket_timeout_seconds)
    if buffer_size_kb:
        # yt-dlp's own --buffer-size, in bytes — this app's own setting is entered in KB for a
        # more human-scaled number.
        ydl_opts["buffersize"] = int(buffer_size_kb) * 1024
    # Only when impersonation really happens (curl_cffi is bundled with arm64-v8a and armeabi-v7a):
    # elsewhere the setting does nothing, and turning aria2c off for it lost aria2c for nothing.
    use_impersonate = bool(impersonate and _impersonate_available())
    if aria2_path and not use_impersonate:
        # If impersonation is enabled, we MUST NOT use aria2c: aria2c is linked against standard
        # GnuTLS/OpenSSL and cannot mimic Chrome's TLS fingerprint. Using it for the final download
        # would reveal the bot and trigger a 403 block (crashing FFmpeg later), undoing the
        # impersonation work done during extraction. 
        # We also explicitly map it only to "default" so yt-dlp still uses its native m3u8 downloader
        # for HLS streams (aria2c downloads m3u8 manifests as text files).
        ydl_opts["external_downloader"] = {"default": aria2_path}
        # Real multi-connection segmented downloading of a single file (yt-dlp's own downloader
        # fetches one file with one connection) — matches --downloader in the real CLI. aria2c
        # isn't statically linked (see Aria2Runtime.kt's own doc comment for the full dependency
        # story), so its own dynamic linker needs LD_LIBRARY_PATH pointed at the unzipped bundle of
        # its actual shared-library deps; os.environ here is inherited by the subprocess yt-dlp's
        # own Aria2cFD spawns aria2c as, same as any other child process inheriting its parent's
        # environment unless explicitly overridden.
        if aria2_lib_dir:
            existing = os.environ.get("LD_LIBRARY_PATH")
            os.environ["LD_LIBRARY_PATH"] = f"{aria2_lib_dir}:{existing}" if existing else aria2_lib_dir
        # aria2c's GnuTLS-linked TLS stack has no CA trust store of its own here (unlike a request
        # made through Python's own ssl module, which transparently uses Android's system trust
        # store) — reproduced live as every HTTPS URL failing with "SSL/TLS handshake failure: not
        # signed by known authorities", aria2c's own generic error for "I have literally no CA
        # certificates to check against". cacert.pem sits next to this script itself (copied there
        # by PythonRuntime.ensureProvisioned alongside the wrapper scripts).
        # Disable aria2c's 16 MB userspace RAM disk cache so downloaded chunks reach the OS file
        # immediately (still buffered by the kernel page cache) and our st_blocks progress poller
        # updates smoothly every 0.5 s instead of freezing for several seconds and jumping in bursts.
        aria2_args = ["--disk-cache=0"]
        if os.path.exists(_CACERT_PATH):
            aria2_args.append(f"--ca-certificate={_CACERT_PATH}")
        ydl_opts["external_downloader_args"] = {"aria2c": aria2_args}
        _patch_external_downloader_progress()
    if custom_headers:
        # "Header-Name: value" lines, one per header — merged into (not replacing) yt-dlp's own
        # default request headers, the same override-specific-headers behavior --add-header has on
        # the real CLI.
        headers = {}
        for line in custom_headers.splitlines():
            if ":" not in line:
                continue
            name, _, value = line.partition(":")
            name, value = name.strip(), value.strip()
            if name and value:
                headers[name] = value
        if headers:
            ydl_opts["http_headers"] = headers
    if use_impersonate:
        # An empty ImpersonateTarget() (rather than a specific browser/version string) asks yt-dlp
        # for its own default target — the first one whose backend is actually available in this
        # bundled environment. YoutubeDL.__init__'s own availability check
        # (self.params.get('impersonate') passed straight to _impersonate_target_available) skips
        # the True/''-to-ImpersonateTarget() normalization that _parse_impersonate_targets does
        # elsewhere in this yt-dlp version — passing the bare `True` the CLI's --impersonate
        # accepts hits an `assert isinstance(target, ImpersonateTarget)` in is_supported_target()
        # instead (reproduced live: AssertionError with an empty message, right out of
        # YoutubeDL(ydl_opts) construction). Constructing the real object ourselves sidesteps that.
        net_resilience.patch_curl_cffi()
        ydl_opts["impersonate"] = ImpersonateTarget()
    if retries:
        # "retries" alone only covers whole-request failures (extraction, a plain single-file
        # fetch); a merge download's separate video/audio fragments each get their own retry
        # budget via "fragment_retries", uncovered by the first one on its own — default it to
        # the same count unless the caller supplies its own value below.
        ydl_opts["retries"] = int(retries)
        ydl_opts["fragment_retries"] = int(retries)
    if fragment_retries is not None:
        # Explicit override, kept separate from "retries" above so a user can give flaky
        # fragmented downloads (HLS/DASH) a different retry budget than whole-request retries.
        ydl_opts["fragment_retries"] = int(fragment_retries)
    # A pause before each retry, growing 1, 2, 4, 8, 16 s then 30 s each: yt-dlp retries at once by
    # default, so with the network gone (a Wi-Fi blink) its 10 tries were used up in a second and
    # the download failed. Spaced like this, 10 tries span about 3 minutes — what DownloadWorker
    # rides out (NETWORK_GRACE_MS) before sending the download back to wait for the network. Only a
    # default: --retry-sleep among the extra arguments replaces it.
    ydl_opts["retry_sleep_functions"] = {kind: _retry_sleep for kind in ("http", "fragment")}
    # Built once, combining every reason to prefer one format over another, rather than each
    # concern setting "format_sort" independently and silently clobbering whichever ran last.
    format_sort_terms = []
    embed_subtitles = False
    if resolution_cap and not audio_only:
        # "res" sorts by min(height, width) rather than raw height — the conventional quality
        # number regardless of portrait/landscape orientation — so this correctly biases
        # "bestvideo"/"best" in chosen_format toward the closest resolution at-or-under the cap
        # instead of the raw-height filter this replaced, which broke on portrait video (see
        # GalleryDlPreferences.VideoQuality.resolutionCap()'s comment for the full story).
        format_sort_terms.append(f"res:{resolution_cap}")
    if output_format == "mp4" and not audio_only:
        # Prefer MP4/M4A containers before protocol so an MP4 download still picks an MP4 stream
        # over a single-file WebM/VP9 stream that can't mux cleanly without re-encoding.
        format_sort_terms.append("ext:mp4:m4a")
    # Between otherwise-equal formats (same resolution/container), prefer a single-file download
    # over one split into pieces (HLS/DASH segments). yt-dlp's own order compares size and bitrate
    # before protocol, so on Reddit — which offers every video both ways — it picked the HLS copy
    # for 2 of 3 videos tested (2026-10-06). Placed before vcodec/acodec so a site that omits the
    # vcodec string on its direct HTTP MP4 (e.g. Twitter/X's http-2176 vs hls-785) still picks the
    # single progressive MP4 instead of losing to HLS on codec metadata.
    format_sort_terms.append("proto")
    if output_format == "mp4" and not audio_only:
        # Muxing VP9/AV1 video or Opus audio into MP4 either fails or breaks playback on some
        # players (YouTube serves both H.264 and AV1 as ext=mp4 over https), so bias toward H.264
        # and AAC within equally-good protocols while still falling back when unavailable.
        format_sort_terms.append("vcodec:h264")
        format_sort_terms.append("acodec:aac")
    if format_sort_extra:
        # Raw --format-sort syntax (e.g. "codec:vp9,fps") from Settings > Advanced — appended
        # last so it can still reorder/override the quality-cap and MP4-compatibility terms above
        # rather than being silently outranked by them.
        format_sort_terms.extend(term.strip() for term in format_sort_extra.split(",") if term.strip())
    if format_sort_terms:
        ydl_opts["format_sort"] = format_sort_terms
    if playlist_items:
        # The share-sheet picker's own explicit "download exactly these items" selection —
        # matches gallery-dl's --filter counterpart (see gallery_dl_wrapper.py) but as yt-dlp's own
        # native "1,3,4"/"1-3" playlist_items syntax, mapped from the same 1-indexed item numbers
        # the picker showed (see GalleryDlListing.listViaYtDlp's entryToGalleryItem — the same
        # top-to-bottom order yt-dlp itself enumerates the playlist in). Deliberately overrides
        # no_playlist below: a user who explicitly picked specific items from a multi-item listing
        # wants those items downloaded, not yt-dlp's single-video "noplaylist" shortcut silently
        # discarding everything but item 1.
        ydl_opts["playlist_items"] = playlist_items
    elif no_playlist:
        # Only set when actually requested, not unconditionally — verified live (same URL, single
        # variable changed) that passing this at all turns a ~6s extraction into 60-250+s in this
        # yt-dlp version, seemingly by forcing a much more expensive resolution path that compounds
        # with this build's now-failing JS-challenge solver (yt-dlp recently moved to a "remote
        # components" challenge-solver model our bundled quickjs config predates — see the
        # "[jsc] ... was skipped" warning some downloads log now). That was before yt-dlp-ejs was
        # bundled (the solver's missing part); "Single video only" is on by default since
        # 2026-11-02 (see GalleryDlPreferences.isNoPlaylist).
        ydl_opts["noplaylist"] = True
    if ffmpeg_path:
        ydl_opts["ffmpeg_location"] = ffmpeg_path
        if ffmpeg_lib_dir:
            # armeabi-v7a only (FfmpegRuntime.kt's own doc comment) — that build isn't statically
            # linked the way the other two ABIs' ffmpeg is, so its own dynamic linker needs
            # LD_LIBRARY_PATH pointed at its unzipped dependency bundle before it runs, same
            # mechanism as aria2_lib_dir above (os.environ is inherited by whatever subprocess
            # yt-dlp itself spawns ffmpeg as — FFmpegFD/FFmpegPostProcessor, later in this same
            # process). Appended, not assigned outright — aria2_lib_dir may have already set this
            # same variable above if aria2 is also enabled, and both entries need to survive.
            existing = os.environ.get("LD_LIBRARY_PATH")
            os.environ["LD_LIBRARY_PATH"] = f"{ffmpeg_lib_dir}:{existing}" if existing else ffmpeg_lib_dir
        # FFmpegFD.available() (checked specifically for a partial/trimmed download — see
        # clip_range below) instantiates FFmpegPostProcessor() with no downloader at all, so it
        # never sees ydl_opts["ffmpeg_location"] and reports ffmpeg missing even though it's
        # right there — a known yt-dlp gap ("Fixme: This may be wrong when --ffmpeg-location is
        # used" in its own source). Its real CLI works around exactly this by also setting this
        # module-level ContextVar directly; reproduced live (clip trim aborted with "ffmpeg is
        # not installed" despite ffmpeg_location being set) and fixed the same way.
        FFmpegPostProcessor._ffmpeg_location.set(ffmpeg_path)
        # Letting yt-dlp pick MP4 for a merge (its own default when the video track allows it)
        # used to produce unplayable output on real devices — some sites (Instagram among them)
        # serve VP9 video, and muxing VP9 into an MP4 container needs a "vpcC" codec-configuration
        # box that this build's ffmpeg doesn't reliably write, silently producing a file every
        # player rejects with "Empty VP Codec Configuration box". MKV has no such requirement for
        # any codec combination, which is why it stayed the hardcoded default — now that
        # output_format is a real user choice (Settings > Downloads), MP4 additionally gets the
        # vcodec:h264/acodec:aac format_sort bias above so it picks a source that mixes cleanly
        # when one's actually available; MKV needs no such steering.
        #
        # That bias can only ever reorder *existing* candidates, not conjure a compatible one —
        # reproduced live against a real Instagram Reel offering VP9 video with no H264 variant at
        # all (common for Reels specifically): yt-dlp still forced a stream-copy remux into .mp4
        # and produced the "Empty VP Codec Configuration box" failure. "mp4/mkv" (a preference
        # *list*) is yt-dlp's own mechanism for this: get_compatible_ext() (see YoutubeDL.py)
        # returns the first extension the actual codecs can losslessly satisfy, with "mkv" always
        # accepted — a real .mp4 whenever the streams fit one, otherwise an .mkv, which
        # _Mp4ConvertPP (added in _attempt below) then re-encodes into an MP4 that plays anywhere.
        ydl_opts["merge_output_format"] = f"{output_format}/mkv" if output_format == "mp4" else (output_format or "mkv")
        # Built in the same order as custom_pp_keys above — get_postprocessor() resolves each
        # "key" to a "<key>PP" class (e.g. "FFmpegExtractAudio" -> FFmpegExtractAudioPP), while
        # the runtime hook event names strip the "Ffmpeg" prefix (-> "ExtractAudio"), which is
        # why custom_pp_keys uses the stripped form even though these dicts use the full name.
        postprocessors = []
        # Same trick YTDLnis's own generated command uses (--parse-metadata "%(uploader,channel,
        # creator|)l:^(?P<uploader>.*?)(?:(?= - Topic)|$)"): YouTube's auto-generated "Topic"
        # channels (for albums/singles with no official upload) report an uploader literally named
        # "<Artist> - Topic". Stripping that suffix here, unconditionally and pre_process (so it
        # runs before the filename template above is evaluated), cleans up both the embedded
        # metadata and the poster part of the default filename —
        # same field/fallback chain the outtmpl above already uses, for consistency.
        postprocessors.append({
            "key": "MetadataParser",
            "when": "pre_process",
            "actions": [(
                # An email address as the uploader (Archive.org gives the account's: a film saved
                # as "someone@yahoo.com - Popeye for President", found testing new sites): the
                # creator or channel instead, or nothing. Left alone when it isn't one.
                MetadataParserPP.Actions.INTERPRET,
                "%(uploader|)s\x1f%(creator,channel|)s",
                r"^[^@\s\x1f]+@[^@\s\x1f]+\.[A-Za-z]{2,}\x1f(?P<uploader>.*)$",
            ), (
                MetadataParserPP.Actions.INTERPRET,
                # An empty fallback, not "Unknown": that became the uploader of a post without
                # one, and its file "Unknown - <title>" (a Streamable clip).
                "%(uploader,channel,creator|)s",
                r"(?P<uploader>.*?)(?: - Topic)?$",
            )],
        })
        _patch_movflags_for_non_mp4()
        _patch_ffmpeg_env(ffmpeg_path)
        if audio_only:
            # "best" keeps the source's own codec and only changes the container ("-acodec copy",
            # see FFmpegExtractAudioPP.run): AAC -> .m4a, Opus -> .opus. A named format converts
            # unless the source already is that codec, which is then copied too. Quality: LAME VBR
            # V0 for MP3 ("0" maps to -q:a 0), 256k AAC, 160k Opus (values over 10 are kbps).
            codec = extra_audio_codec or (audio_format if audio_format in ("mp3", "m4a", "opus", "flac") else "best")
            quality = extra_audio_quality or {"mp3": "0", "m4a": "256", "opus": "160"}.get(codec)
            postprocessors.append({"key": "FFmpegExtractAudio", "preferredcodec": codec, "preferredquality": quality})
        if sb_remove or sb_mark:
            # As yt-dlp's own --sponsorblock-remove/--sponsorblock-mark set them up: the segments
            # are fetched once the video is picked, then ModifyChapters cuts the removed ones out
            # and turns the marked ones into chapters — before FFmpegMetadata embeds chapters.
            postprocessors.append({
                "key": "SponsorBlock",
                "categories": sb_remove | sb_mark,
                "api": "https://sponsor.ajay.app",
                "when": "after_filter",
            })
            postprocessors.append({
                "key": "ModifyChapters",
                "remove_chapters_patterns": [],
                "remove_sponsor_segments": sb_remove,
                "remove_ranges": [],
                "sponsorblock_chapter_title": "[SponsorBlock]: %(category_names)l",
                "force_keyframes": False,
            })
        if embed_tags:
            # A single FFmpegMetadata entry handles both — add_chapters is that postprocessor's
            # own independent kwarg (this is literally how the real CLI's --embed-chapters is
            # implemented), so embed_chapters doesn't need a metadata embed to come along with it.
            # "or audio_only": same reasoning as "embed_thumbnail or audio_only" below — an
            # audio download always gets its real artist/album/title written into the file itself,
            # regardless of the global "Embed Metadata" setting, the same way Spotify downloads
            # already always do via spotify_wrapper.py's own unconditional mutagen retag.
            # Reproduced live without this: DownloadEntity.artist/album were captured correctly
            # (the separate [artist]/[album] callback lines, read straight off this same
            # info_dict, always fire), but the saved file's own tags stayed empty/"<unknown>"
            # whenever the user hadn't separately turned this setting on — a real, confusing
            # inconsistency between what the app's own Library showed and what the file itself
            # actually carried.
            #
            # Appended *before* EmbedThumbnail (custom_pp_keys above has the matching order, and
            # its own doc comment there has the full story) — FFmpegMetadataPP's own ffmpeg
            # command includes "-vn", which silently strips an m4a's embedded cover art if a
            # thumbnail was already embedded by the time this runs.
            postprocessors.append({"key": "FFmpegMetadata", "add_chapters": embed_chapters,
                                   **({"add_metadata": False} if metadata_off else {})})
        if embed_cover:
            ydl_opts["writethumbnail"] = True
            postprocessors.append({"key": "EmbedThumbnail"})
        if (download_subtitles or save_subtitle_files) and not audio_only:
            # writesubtitles alone (no EmbedSubtitle postprocessor) leaves the fetched track as
            # its own sidecar .srt/.vtt file next to the video — DownloadWorker's own staging-dir
            # sidecar sweep (the same mechanism that already saves .json/.description/thumbnail
            # sidecars) picks these up and moves them into the gallery, same as any other
            # non-primary output file. Embedding (download_subtitles) and the sidecar file
            # (save_subtitle_files) are independent choices; either, both, or neither can be on.
            ydl_opts["writesubtitles"] = True
            ydl_opts["subtitleslangs"] = [lang.strip() for lang in (subtitle_langs or "en").split(",") if lang.strip()]
            if subtitle_auto:
                # A language with no uploaded track gets the automatic one (_pick_subtitles).
                ydl_opts["writeautomaticsub"] = True
            if "all" in ydl_opts["subtitleslangs"]:
                pick_subtitles = False  # yt-dlp's own "all": every uploaded track
            # Embedded by _SafeEmbedSubtitlePP (added in _attempt below, after these), not
            # yt-dlp's stock "FFmpegEmbedSubtitle", which fails the whole download on a bad track.
            embed_subtitles = download_subtitles
        if postprocessors:
            ydl_opts["postprocessors"] = postprocessors
    if js_runtime_path:
        # Sites like YouTube now require solving a JavaScript challenge to get real format URLs
        # at all — without this, extraction returns zero usable formats regardless of the format
        # selector above (yt-dlp's own "pure-Python fallback" is deprecated and severely limited).
        # This replaces the default {"deno": {}} entirely rather than adding to it, since deno
        # itself isn't bundled and would just be tried first, fail, and fall through anyway.
        # The Python API takes a dict of {runtime: {config}} — NOT the "runtime:path" string list
        # the --js-runtimes CLI flag parses into; passing a list here raises "Invalid js_runtimes
        # format" from YoutubeDL.__init__'s own validation.
        ydl_opts["js_runtimes"] = {"quickjs": {"path": js_runtime_path}}
    if cookies_path:
        ydl_opts["cookiefile"] = cookies_path
    if archive_path:
        # Same idea as gallery-dl's --download-archive — DownloadWorker's own DownloadedFileRecord
        # table is still the real source of truth for dedup (see its comment for why), this is
        # just yt-dlp's own bookkeeping so a resume doesn't re-fetch already-finished files either.
        ydl_opts["download_archive"] = archive_path
    rate = _parse_size(limit_rate)
    if rate:
        ydl_opts["ratelimit"] = rate
    if proxy_url:
        ydl_opts["proxy"] = proxy_url
    if live_from_start:
        # A no-op for anything that isn't currently live (info_dict.get('is_live') gates every
        # actual use of this internally), so safe to set unconditionally from a global preference.
        ydl_opts["live_from_start"] = True
    # _parse_extractor_args returns None (not {}) for an empty/unset field — the common case, since
    # this is normally left blank — which setdefault() below would crash on.
    parsed_extractor_args = _parse_extractor_args(extractor_args) or {}
    if youtube_client_rotation:
        # Rotates through multiple internal YouTube API clients instead of just "web" — if one
        # client's endpoint is throttling or returning degraded formats, yt-dlp falls back to the
        # next. A default only: merged in first so an explicit youtube:player_client=... already
        # present in extractor_args (the free-text Advanced setting) still wins outright, same
        # "app default, explicit override wins" shape custom_headers already uses above.
        # "default" first: yt-dlp's own current client set. The plain android/web/ios list alone
        # now leaves only the 360p combined format on YouTube (android/ios skip when cookies are
        # set, web gets SABR-only streams) — reproduced live, it's why Instant saved 360p.
        youtube_args = parsed_extractor_args.setdefault("youtube", {})
        youtube_args.setdefault("player_client", ["default", "android", "web", "ios"])
    if parsed_extractor_args:
        ydl_opts["extractor_args"] = parsed_extractor_args
    # no_video_cover: the caller puts its own cover in and beside the file (spotify_wrapper.py,
    # Spotify's): the video's thumbnail was downloaded, cropped and embedded only to be replaced,
    # ~2 s a song.
    if save_thumbnail and not no_video_cover:
        # Writes the thumbnail out as its own file next to the media, unlike embed_thumbnail
        # above which muxes it into the file itself — the preview sheet offers these as two
        # separate choices because they produce genuinely different results.
        ydl_opts["writethumbnail"] = True
    filesize_bytes = _parse_size(max_filesize)
    if filesize_bytes:
        ydl_opts["max_filesize"] = filesize_bytes
    if write_info_files:
        ydl_opts["writedescription"] = True
        ydl_opts["writeinfojson"] = True
    # clip_ranges was already parsed earlier (feeds custom_pp_keys above) — _LocalTrimPP itself is
    # registered below, once the YoutubeDL instance exists to construct it with.

    _merge_extras(ydl_opts, extras, download_dir, split_chapters)

    # The extension the finished file ends up with when the app converts it, as yt-dlp's own CLI
    # sets it: the audio format picked (ExtractAudio), or .mp4 (_Mp4ConvertPP). Without it, a
    # download stopped after the conversion had removed the original wasn't recognised as done when
    # it started again — yt-dlp looked for the original's name only — and was downloaded all over
    # (seen 2026-10-30: a song stopped by a Wi-Fi blip while converting). A conversion stopped
    # part-way is handled by _DropUnfinishedConversionPP. Not over one the extras chose themselves.
    final_ext = None
    if ffmpeg_path and not ydl_opts.get("final_ext"):
        if audio_only and codec in FFmpegExtractAudioPP.SUPPORTED_EXTS:
            # The file's extension, not the codec's name: AAC and ALAC land as .m4a, Vorbis as .ogg.
            final_ext = (getattr(yt_dlp.postprocessor.ffmpeg, "ACODECS", {}).get(codec) or (codec,))[0]
        elif not audio_only and output_format == "mp4" and not converts_video and not split_chapters:
            final_ext = "mp4"
    if final_ext:
        ydl_opts["final_ext"] = final_ext

    # YouTube refuses the stream links it hands a signed-in session with 403 on this connection
    # (reproduced on the phone: the same download with and without the cookie file, every other
    # option equal — only the cookie run failed, on its first request). The Instant path rarely
    # hit it only because Settings' client rotation leaves just the 360p combined format, which
    # isn't refused. So when a YouTube download with cookies gets that 403, it's retried once
    # without them, extracting fresh (a saved preview was made with the cookies too).
    is_youtube = bool(re.search(r"(^|[/.])(youtube\.com|youtu\.be|youtube-nocookie\.com)(/|$|:)", url.split("?", 1)[0]))
    refused = []
    logger = ydl_opts.get("logger")
    _log_error = logger.error if logger is not None else None
    if is_youtube and ydl_opts.get("cookiefile") and logger is not None:
        def _error(msg):
            if "HTTP Error 403" in str(msg):
                refused.append(msg)
                # Downgraded to a warning: the retry below decides whether this download failed,
                # and DownloadWorker would otherwise keep this as the card's error message.
                if callback:
                    callback(event("warning", message=str(msg)))
                return
            _log_error(msg)
        logger.error = _error

    _patch_filename_byte_limit()
    _patch_extraction_loop_guard()

    def _attempt(opts, reuse_info):
        # A YouTube playlist: its next entries looked up while one downloads (_PlaylistPrefetch).
        prefetch = _PlaylistPrefetch(url, opts, should_cancel) \
            if playlist_look_ahead and _is_youtube_playlist_run(url, opts) else None
        try:
            _attempt_with(opts, reuse_info, prefetch)
        finally:
            if prefetch:
                prefetch.close()

    def _attempt_with(opts, reuse_info, prefetch):
        with yt_dlp.YoutubeDL(opts) as ydl:
            if prefetch:
                prefetch.attach(ydl)
            # Added after ydl_opts' own pre_process MetadataParser, so it sees the cleaned uploader.
            ydl.add_post_processor(_CaptionPP(ydl, trim=trim_filenames, custom_format=custom_format, site=site), when="pre_process")
            ydl.add_post_processor(_RememberFormatsPP(ydl, download_dir), when="before_dl")
            if final_ext:
                ydl.add_post_processor(_DropUnfinishedConversionPP(ydl, final_ext), when="before_dl")
            if pick_subtitles and opts.get("writesubtitles"):
                _pick_subtitles_on(ydl)
            if opts.get("writesubtitles") or opts.get("writeautomaticsub"):
                _subtitle_failures_as_warnings(ydl)
            if embed_subtitles:
                # Same place the stock step had: after metadata/thumbnail, before trimming and
                # _FinalFilePP. already_have_subtitle keeps the subtitle file on disk when "Save
                # subtitle files" is on too — the stock step deleted it after embedding.
                ydl.add_post_processor(_SafeEmbedSubtitlePP(ydl, already_have_subtitle=save_subtitle_files), when="post_process")
            if ffmpeg_path:
                # Custom instances, so not through ydl_opts["postprocessors"] (plain {"key": ...}
                # dicts yt-dlp resolves to its stock classes). Everything at the "post_process"
                # stage runs in list order; ydl_opts' own (ExtractAudio, Metadata, EmbedThumbnail)
                # are already in it, and add_post_processor appends after them.
                for pp in ydl._pps.get("after_filter", []):
                    if type(pp) is SponsorBlockPP:
                        pp.__class__ = _SponsorBlockSkippingShortsPP
                post = ydl._pps["post_process"]
                for pp in post:
                    if type(pp) is ModifyChaptersPP:
                        pp.__class__ = _SafeModifyChaptersPP
                if audio_language:
                    # First, on the merged file, so every later step carries the tag.
                    post.insert(0, _AudioLanguageTagPP(ydl))
                if audio_only and (clip_ranges or normalize_audio):
                    # Straight after ExtractAudio, before tags and cover art (see _LocalTrimPP).
                    after_extract = next((i + 1 for i, pp in enumerate(post) if pp.pp_key() == "ExtractAudio"), 0)
                    post.insert(after_extract, _LocalTrimPP(ydl, clip_ranges, normalize=normalize_audio))
                elif clip_ranges:
                    # Last, so embedded metadata, thumbnail and subtitles are trimmed with it.
                    ydl.add_post_processor(_LocalTrimPP(ydl, clip_ranges), when="post_process")
                if output_format == "mp4" and not audio_only and not converts_video:
                    # First, so everything after it writes into the final .mp4. Not when the
                    # extras convert the video themselves (--remux-video/--recode-video).
                    post.insert(0, _Mp4ConvertPP(ydl))
                elif output_format == "mkv" and not audio_only and not converts_video:
                    # The same, for MKV: a single-file video moved into one (_MkvRemuxPP).
                    post.insert(0, _MkvRemuxPP(ydl))
            if split_chapters:
                # After everything that changes the file (tags, cover, subtitles), so every part
                # carries them; before _FinalFilePP, which reports the parts.
                ydl.add_post_processor(_SplitChaptersPP(ydl, force_keyframes=force_keyframes), when="post_process")
            if ffmpeg_path and callback:
                # See _FinalFilePP's own doc comment for why this (not postprocessor_hooks) is
                # what reports the real final file whenever any postprocessing could happen —
                # added last, after _LocalTrimPP above, so it always runs genuinely last.
                ydl.add_post_processor(
                    _FinalFilePP(ydl, callback, override_title, override_artist, source_url=url), when="post_process",
                )
            # The preview sheet already ran this exact extraction a moment ago (list_info saves
            # its full result to info_json_path). Reusing it skips the whole "extracting" phase
            # instead of starting over from the page (reported live). Format selection, playlist
            # items, trimming etc. still run fresh against it with *this* download's options.
            # yt-dlp's own "saved links failed, extract again" fallback in download_with_info_file()
            # never runs here: "ignoreerrors" reports a failed download instead of raising it. The
            # age check just avoids trying links that have most likely expired.
            cached_info = None
            if reuse_info and info_json_path and os.path.isfile(info_json_path) and \
                    time.time() - os.path.getmtime(info_json_path) < _INFO_JSON_MAX_AGE_SECONDS:
                cached_info = _load_cached_info(info_json_path)
            if cached_info is not None and \
                    _cached_info_is_for(cached_info, url) and \
                    not (opts.get("noplaylist") and _cached_info_is_playlist(cached_info)) and \
                    not (pick_subtitles and opts.get("writesubtitles") and opts.get("writeautomaticsub")
                         and _cached_info_lacks_translations(cached_info, opts.get("subtitleslangs") or [])):
                ydl.process_ie_result(cached_info, download=True)
            else:
                ydl.download([url])

    try:
        try:
            _attempt(ydl_opts, reuse_info=True)
        except _Cancelled:
            raise
        except Exception:
            # Usually reported, not raised ("ignoreerrors"), but a redirect can raise it instead —
            # a Spotify match on music.youtube.com redirects to a mix playlist and the 403 came out
            # as an exception, skipping the retry below. Only a refused stream is retried.
            if not refused:
                raise
        if refused:
            if callback:
                callback(event("warning", message="YouTube refused the stream with your cookies (HTTP 403); retrying without them"))
            logger.error = _log_error
            opts = dict(ydl_opts)
            opts.pop("cookiefile", None)
            _attempt(opts, reuse_info=False)
        if direct_fallback and not saved_any[0]:
            status = _direct_download(url, download_dir, ydl_opts, callback, shlex.join(extras.tokens))
        else:
            status = "Done"
    except _Cancelled:
        return "Cancelled"
    except Exception as e:
        if direct_fallback and not saved_any[0]:
            if callback:
                callback(event("warning", message=f"yt-dlp couldn't download it ({e}); downloading the file directly"))
            status = _direct_download(url, download_dir, ydl_opts, callback, shlex.join(extras.tokens))
        else:
            if callback:
                callback(event("error", message=str(e)))
            return f"Error: {e}"
    for held in held_files:
        if should_cancel and should_cancel():
            return "Cancelled"
        merged = _merge_audio(held["path"], merge_audio, ydl_opts, ffmpeg_path, _report)
        # Its report as it was (the post's date with it), but for the merged file's path.
        _report(event("file", path=merged, **({"uploaded": held["uploaded"]} if held.get("uploaded") else {})))
    return status


_DIRECT_FALLBACK_FLAG = "--comfort-direct-fallback"
_MERGE_AUDIO_FLAG = "--comfort-merge-audio"


def _take_merge_audio(extra_args):
    """(audio URL, extra_args without it) for WebBrowser.queueCaught's "--comfort-merge-audio
    <url>" — not a yt-dlp option, so it's taken out before yt-dlp parses the rest."""
    if not extra_args or _MERGE_AUDIO_FLAG not in extra_args:
        return None, extra_args
    import shlex
    try:
        tokens = shlex.split(extra_args)
    except ValueError:
        return None, extra_args
    if _MERGE_AUDIO_FLAG not in tokens[:-1]:
        return None, extra_args
    i = tokens.index(_MERGE_AUDIO_FLAG)
    return tokens[i + 1], shlex.join(tokens[:i] + tokens[i + 2:])


def _merge_audio(video_path, audio_url, ydl_opts, ffmpeg_path, report):
    """Fetches [audio_url] the way the page did (_page_opener) and copies it into the video at
    [video_path] as its sound — both streams as they are, nothing re-encoded. Returns the path
    to report: the video with sound, or the video as saved if that couldn't be done (said so)."""
    import subprocess
    import urllib.request
    audio_path = video_path + ".audio.part"
    base, ext = os.path.splitext(video_path)
    merged_path = base + ".merged" + ext
    try:
        if not ffmpeg_path:
            raise ValueError("ffmpeg isn't available")
        if not isinstance(audio_url, str) or not re.match(r"^https?://", audio_url, re.I):
            raise ValueError("unsupported audio URL scheme")
        opener, headers = _page_opener(ydl_opts)
        with opener.open(urllib.request.Request(audio_url, headers=headers), timeout=30) as response:
            with open(audio_path, "wb") as f:
                while True:
                    block = response.read(256 * 1024)
                    if not block:
                        break
                    f.write(block)
        result = subprocess.run(
            [ffmpeg_path, "-y", "-v", "error", "-i", video_path, "-i", audio_path,
             "-map", "0:v:0", "-map", "1:a:0", "-c", "copy", "-movflags", "+faststart", merged_path],
            capture_output=True, text=True, env=_ffmpeg_env(), timeout=600,
        )
        if result.returncode != 0 or not os.path.isfile(merged_path):
            raise ValueError(((result.stderr or "").strip().splitlines() or ["ffmpeg failed"])[-1][:300])
        os.replace(merged_path, video_path)
    except Exception as e:
        if report:
            report(event("warning", message=f"Saved without its separate sound track: {e}"))
    finally:
        for leftover in (audio_path, merged_path):
            try:
                os.remove(leftover)
            except OSError:
                pass
    return os.path.abspath(video_path)


def _page_opener(ydl_opts):
    """A urllib opener and headers for a request made like the page's own: the headers the page
    sent (Referer, Origin, User-Agent and any auth header, all in ydl_opts' http_headers by now),
    the cookies saved from the browser, through the same proxy."""
    import http.cookiejar
    import ssl
    import urllib.request
    # yt-dlp merged its own defaults into http_headers (YoutubeDL.__init__ edits the dict it
    # was given): a page's Accept and "Sec-Fetch-Mode: navigate", which a host that refused
    # yt-dlp may refuse here too. Only the headers the page itself sent are kept.
    from yt_dlp.utils.networking import std_headers
    headers = {"User-Agent": "Mozilla/5.0"}
    headers.update({
        k: v for k, v in (ydl_opts.get("http_headers") or {}).items()
        if v and std_headers.get(k) != v
    })
    jar = http.cookiejar.MozillaCookieJar()
    if ydl_opts.get("cookiefile"):
        try:
            jar.load(ydl_opts["cookiefile"], ignore_discard=True, ignore_expires=True)
        except Exception:
            pass
    handlers = [urllib.request.HTTPCookieProcessor(jar)]
    if os.path.exists(_CACERT_PATH):
        handlers.append(urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=_CACERT_PATH)))
    # net_resilience's: urllib's own ProxyHandler can't use a socks:// proxy.
    return net_resilience.build_opener(*handlers, proxy_url=ydl_opts.get("proxy")), headers


def _literal_metadata(extra_args):
    """The fixed values WebBrowser.queueCaught sets with --parse-metadata ("#<value>:#(?P<field>.+)"),
    as {field: value} — the page's site and title, for naming a directly downloaded file."""
    import shlex
    try:
        tokens = shlex.split(extra_args or "")
    except ValueError:
        return {}
    found = {}
    for i, token in enumerate(tokens[:-1]):
        if token != "--parse-metadata":
            continue
        m = re.match(r"^#(.*?)(?<!\\):(?:\(\?s\))?#\(\?P<(\w+)>", tokens[i + 1], re.DOTALL)
        if m:
            found[m.group(2)] = m.group(1).replace("\\:", ":").replace("%%", "%")
    return found


def _direct_download(url, download_dir, ydl_opts, callback, extra_args):
    """Downloads [url] as a plain file — for media the in-app browser caught that yt-dlp couldn't
    take (an unknown kind of link, a host refusing its default headers). The same request the page
    made (_page_opener). Named like yt-dlp's default, "<site> - <page title> [<id>]", with the
    extension from the Content-Disposition name, the URL or the Content-Type. A web page coming
    back instead of a file is a failure."""
    import mimetypes
    import urllib.request

    def emit(line):
        if callback:
            callback(line)

    part_path = None
    try:
        if not isinstance(url, str) or not re.match(r"^https?://", url, re.I):
            raise ValueError("unsupported URL scheme")
        opener, headers = _page_opener(ydl_opts)
        with opener.open(urllib.request.Request(url, headers=headers), timeout=30) as response:
            content_type = (response.headers.get_content_type() or "").lower()
            if content_type in ("text/html", "application/xhtml+xml"):
                raise ValueError("the link gave a web page, not a file")
            name_from_header = None
            disposition = response.headers.get("Content-Disposition") or ""
            m = re.search(r"filename\*?=(?:UTF-8'')?\"?([^\";]+)", disposition, re.I)
            if m:
                name_from_header = urllib.parse.unquote(m.group(1)).strip()
            source_name = name_from_header or urllib.parse.unquote(urllib.parse.urlparse(response.url).path.rsplit("/", 1)[-1])
            ext = os.path.splitext(source_name)[1].lstrip(".").lower()
            if not re.fullmatch(r"[a-z0-9]{1,5}", ext):
                ext = (mimetypes.guess_extension(content_type) or ".bin").lstrip(".")
                ext = {"jpe": "jpg", "mpga": "mp3", "qt": "mov"}.get(ext, ext)
                if not re.fullmatch(r"[a-z0-9]{1,5}", ext):
                    ext = "bin"
            meta = _literal_metadata(extra_args)
            title = " - ".join(v for v in (meta.get("uploader"), meta.get("title")) if v) or os.path.splitext(source_name)[0] or "download"
            raw_name = re.sub(r'[\\/:*?"<>|\x00-\x1f]', "_", f"{title} [{short_id(url)}]")
            path = os.path.join(download_dir, custom_names.fit_name(f"{raw_name}.{ext}"))
            part_path = path + ".part"
            raw_len = (response.headers.get("Content-Length") or "").strip()
            total = int(raw_len) if raw_len.isdigit() else 0
            if total:
                emit(event("size", bytes=total))
            done, last = 0, 0.0
            with open(part_path, "wb") as f:
                while True:
                    block = response.read(256 * 1024)
                    if not block:
                        break
                    f.write(block)
                    done += len(block)
                    now = time.monotonic()
                    if now - last >= 0.5:
                        last = now
                        emit(event("progress", downloaded=done, speed=0))
        if total and done < total:
            raise ValueError(f"the download stopped at {done} of {total} bytes")
        os.replace(part_path, path)
        part_path = None
        emit(event("file", path=os.path.abspath(path)))
        return "Done"
    except Exception as e:
        if part_path and os.path.exists(part_path):
            try:
                os.remove(part_path)
            except OSError:
                pass
        emit(event("error", message=f"Downloading the file directly failed too: {e}"))
        return f"Error: {e}"


# CLI entry point for PythonRuntime.kt (subprocess model, replacing Chaquopy's direct callAttr()).
# should_cancel is deliberately not wired here — with each download now its own OS process,
# cancellation is just Kotlin killing the process, no cooperative polling needed. argv is all
# strings, so an empty string is this module's own "None" sentinel; DownloadWorker.kt passes "" for
# any positional arg it would otherwise pass Kotlin null for.
if __name__ == "__main__":
    import sys as _sys

    def _s(v):
        return None if v == "" else v

    def _b(v):
        return v == "1"

    def _emit(line):
        print(line, flush=True)

    if len(_sys.argv) < 2 or _sys.argv[1] not in ("download", "list", "probe", "search", "latest"):
        print("Usage: yt_dlp_wrapper.py download <21 positional args> | list <5 positional args> | probe <url>"
              " | search <query> <count> <proxy> <page> <cookies> | latest <url> <limit> <proxy> <cookies>", file=_sys.stderr)
        _sys.exit(2)

    if _sys.argv[1] == "latest":
        # latest <url> <limit> <proxy> <cookies>
        a = _sys.argv[2:]
        try:
            if not a or not a[0].strip():
                raise ValueError("No link given")
            result = latest_entries(a[0], limit=_s(a[1]) if len(a) > 1 else None,
                                    proxy_url=_s(a[2]) if len(a) > 2 else None,
                                    cookies_path=_s(a[3]) if len(a) > 3 else None)
        except Exception as e:  # noqa: BLE001 - the contract is one JSON line, never a traceback
            result = json.dumps({"error": _short_error(e)})
        print(result, flush=True)
        _sys.exit(0)

    if _sys.argv[1] == "search":
        # search <query> <count> <proxy> <page> <cookies>
        a = _sys.argv[2:]
        print(search(a[0], count=_s(a[1]) if len(a) > 1 else None, proxy_url=_s(a[2]) if len(a) > 2 else None,
                     page=_s(a[3]) if len(a) > 3 else None, cookies_path=_s(a[4]) if len(a) > 4 else None), flush=True)
        _sys.exit(0)

    if _sys.argv[1] == "probe":
        print(probe(_sys.argv[2]), flush=True)
        _sys.exit(0)

    if _sys.argv[1] == "list":
        a = _sys.argv[2:]
        print(list_info(
            url=a[0], cookies_path=_s(a[1]), extra_args=_s(a[2]), js_runtime_path=_s(a[3]),
            impersonate=_b(a[4]) if len(a) > 4 else False,
            info_cache_path=_s(a[5]) if len(a) > 5 else None,
            limit=_s(a[6]) if len(a) > 6 else None,
        ), flush=True)
        _sys.exit(0)

    a = _sys.argv[2:]
    status = download(
        url=a[0], download_dir=a[1], cookies_path=_s(a[2]),
        callback=_emit, filename_format=_s(a[3]), extra_args=_s(a[4]),
        archive_path=_s(a[5]), limit_rate=_s(a[6]), format_selector=_s(a[7]),
        should_cancel=None, js_runtime_path=_s(a[8]), ffmpeg_path=_s(a[9]),
        audio_only=_b(a[10]), download_subtitles=_b(a[11]), subtitle_langs=_s(a[12]),
        embed_thumbnail=_b(a[13]), embed_metadata=_b(a[14]), no_playlist=_b(a[15]),
        resolution_cap=(int(a[16]) if a[16] else None),
        output_format=_s(a[17]) if len(a) > 17 else None,
        retries=_s(a[18]) if len(a) > 18 else None,
        playlist_items=_s(a[19]) if len(a) > 19 else None,
        max_filesize=_s(a[20]) if len(a) > 20 else None,
        write_info_files=_b(a[21]) if len(a) > 21 else False,
        clip_range=_s(a[22]) if len(a) > 22 else None,
        proxy_url=_s(a[23]) if len(a) > 23 else None,
        live_from_start=_b(a[24]) if len(a) > 24 else False,
        extractor_args=_s(a[25]) if len(a) > 25 else None,
        save_thumbnail=_b(a[26]) if len(a) > 26 else False,
        force_ipv4=_b(a[27]) if len(a) > 27 else False,
        concurrent_fragments=(int(a[28]) if len(a) > 28 and a[28] else None),
        no_check_certificates=_b(a[29]) if len(a) > 29 else False,
        sleep_interval_seconds=(int(a[30]) if len(a) > 30 and a[30] else None),
        # No escaping needed — PythonRuntime.run() execs via ProcessBuilder with a real argv list,
        # not a shell, so a literal newline inside this one positional argument passes through
        # exactly as typed (same reasoning already applies to extractor_args above).
        custom_headers=_s(a[31]) if len(a) > 31 else None,
        format_sort_extra=_s(a[32]) if len(a) > 32 else None,
        verbose=_b(a[33]) if len(a) > 33 else False,
        embed_chapters=_b(a[34]) if len(a) > 34 else False,
        save_subtitle_files=_b(a[35]) if len(a) > 35 else False,
        restrict_filenames=_b(a[36]) if len(a) > 36 else True,
        trim_filenames=_b(a[37]) if len(a) > 37 else True,
        fragment_retries=(int(a[38]) if len(a) > 38 and a[38] else None),
        socket_timeout_seconds=(_s(a[39]) if len(a) > 39 else None),
        buffer_size_kb=(int(a[40]) if len(a) > 40 and a[40] else None),
        youtube_client_rotation=_b(a[41]) if len(a) > 41 else False,
        impersonate=_b(a[42]) if len(a) > 42 else False,
        aria2_path=(_s(a[43]) if len(a) > 43 else None),
        aria2_lib_dir=(_s(a[44]) if len(a) > 44 else None),
        ffmpeg_lib_dir=(_s(a[45]) if len(a) > 45 else None),
        override_title=(_s(a[46]) if len(a) > 46 else None),
        override_artist=(_s(a[47]) if len(a) > 47 else None),
        info_json_path=(_s(a[48]) if len(a) > 48 else None),
        audio_format=(_s(a[49]) if len(a) > 49 else None),
        normalize_audio=_b(a[50]) if len(a) > 50 else False,
        sponsorblock_remove=(_s(a[51]) if len(a) > 51 else None),
        sponsorblock_mark=(_s(a[52]) if len(a) > 52 else None),
        split_chapters=_b(a[53]) if len(a) > 53 else False,
        audio_language=(_s(a[54]) if len(a) > 54 else None),
        shared_extra_args=(_s(a[55]) if len(a) > 55 else None),
        subtitle_auto=_b(a[56]) if len(a) > 56 else False,
        playlist_look_ahead=_b(a[57]) if len(a) > 57 else True,
        direct_fallback=_b(a[58]) if len(a) > 58 else False,
        merge_audio=(_s(a[59]) if len(a) > 59 else None),
    )
    print(event("exit", status=status), flush=True)
