"""Extra-args / CLI option parsing, loggers, and playlist prefetch helpers for yt_dlp_wrapper."""
import os
import re
import shlex
import yt_dlp
from comfort_events import event
from yt_dlp_patches import _IMPERSONATE_AVAILABLE


def _parse_size(size_str):
    """Converts gallery-dl-style size strings ("500k", "2M", "1G") into a plain byte-count
    integer. Shared by the Speed limit field (bytes-per-second, for yt-dlp's "ratelimit" opt) and
    the Max file size field (bytes, for its "max_filesize" opt) — both engines' own config/CLI
    layers accept these suffixed strings directly, but yt-dlp's Python API (unlike its CLI) wants
    the value pre-parsed into an int before it ever reaches YoutubeDL's constructor dict."""
    if not size_str:
        return None
    match = re.match(r"^\s*([\d.]+)\s*([kKmMgG]?)\s*$", size_str)
    if not match:
        return None
    try:
        value = float(match.group(1))
    except ValueError:
        return None
    unit = match.group(2).lower()
    multiplier = {"": 1, "k": 1024, "m": 1024 * 1024, "g": 1024 * 1024 * 1024}[unit]
    return int(value * multiplier)

def _parse_timestamp(value):
    """Converts a "H:MM:SS"/"MM:SS"/"SS" clip-trim timestamp (from the Home screen's Start/End
    fields) into seconds. Returns None for a blank/unparseable value."""
    value = (value or "").strip()
    if not value:
        return None
    try:
        # A leading/trailing empty segment (e.g. ":10" or "10:") means an omitted hour/minute,
        # not a literal 0 duration to add — treated as 0 rather than fed to float(""), which
        # would otherwise raise and reject an otherwise-valid, very typeable timestamp.
        parts = [float(p) if p else 0.0 for p in value.split(":")]
    except ValueError:
        return None
    seconds = 0.0
    for part in parts:
        seconds = seconds * 60 + part
    return seconds

def _parse_clip_range(clip_range):
    """Converts "start-end" range string(s) — either side of a range optionally blank, meaning
    "from the beginning"/"to the end" — into a list of (start, end) second tuples, or None if none
    of them parse to anything. Several comma-separated ranges ("00:10-00:20,01:00-01:30") are
    accepted, matching the preview sheet's multi-segment trim — see _LocalTrimPP, which cuts and
    concatenates every segment into the one final output file.

    Deliberately NOT a yt-dlp download_ranges callable (what this fed directly into ydl_opts
    before) — that requires the FFmpegFD downloader, which shells ffmpeg out to the source's
    remote HTTPS URL directly so it can seek-and-trim over the network. This bundled ffmpeg build
    has no network protocol support at all (its own `ffmpeg -version` configure string:
    `--disable-network --enable-protocol='file,pipe'`), so that path always failed outright with a
    bare "ffmpeg exited with code 8" — reproduced live against a real Instagram Reel — regardless
    of force_keyframes_at_cuts or any other yt-dlp-side option. _LocalTrimPP instead trims the
    already-fully-downloaded local file after the fact, which only needs the file protocol this
    build does have."""
    if not clip_range:
        return None
    ranges = []
    for part in clip_range.split(","):
        if "-" not in part:
            continue
        start_str, _, end_str = part.partition("-")
        start = _parse_timestamp(start_str)
        end = _parse_timestamp(end_str)
        if start is None and end is None:
            continue
        ranges.append((start or 0, end if end is not None else float("inf")))
    return ranges or None

def _parse_extractor_args(raw):
    """Converts yt-dlp CLI-syntax --extractor-args strings ("youtube:player_client=android,web")
    into the nested dict yt-dlp's own extractor_args opt expects
    ({"youtube": {"player_client": ["android", "web"]}}) — mirrors the real CLI's own parser
    (options.py's _extractor_arg_parser) closely enough to accept the same syntax users would
    find documented for yt-dlp itself. Multiple "IE_KEY:ARGS" blocks can be whitespace-separated,
    standing in for --extractor-args being repeatable on the real CLI for different extractors."""
    if not raw:
        return None
    result = {}
    for block in raw.split():
        if ":" not in block:
            continue
        ie_key, _, args_str = block.partition(":")
        ie_key = ie_key.strip().lower()
        if not ie_key:
            continue
        args = {}
        for arg in args_str.split(";"):
            if "=" not in arg:
                continue
            key, _, vals = arg.partition("=")
            key = key.strip().lower().replace("-", "_")
            values = [v.replace("\\,", ",").strip() for v in re.split(r"(?<!\\),", vals)]
            args[key] = values
        if args:
            result[ie_key] = args
    return result or None


class _PlaylistPrefetch:
    """A YouTube playlist's next songs (or videos) looked up while the one before downloads.

    yt-dlp goes through a playlist one entry at a time: each one's page and player requests,
    YouTube's challenge, its wait before the stream works ("available_at"), then the download and
    the conversion — ~8-10 s a song before its download even starts, measured on the phone
    (2026-11-24). Here a second YoutubeDL of its own, on a thread, lists the playlist and runs
    each entry's extraction up to [AHEAD] entries ahead of the one being downloaded; the download's
    own YouTube extractor then takes the result instead of extracting again (see [attach]).
    Anything not looked up (an entry not in the list, a lookup that failed) is extracted as usual.
    """

    AHEAD = 2
    WAIT_SECONDS = 180

    def __init__(self, url, opts, should_cancel=None):
        import threading
        self._url = url
        self._should_cancel = should_cancel
        self._cond = threading.Condition()
        self._ids = []          # the playlist's entry ids, in order
        self._listed = False
        self._results = {}      # id -> info, or None when the lookup failed
        self._running = None    # the id being looked up now
        self._claimed = set()   # ids the download extracted itself (not waited for)
        self._taken = -1        # the furthest entry the download has asked for
        self._stopped = False
        self._tmp_cookies = None
        base = {k: v for k, v in opts.items() if k not in (
            "progress_hooks", "postprocessor_hooks", "postprocessors", "logger", "download_archive",
            "match_filter", "noplaylist", "outtmpl", "paths", "writethumbnail",
            "writesubtitles", "writeautomaticsub", "writeinfojson")}
        base.update({"quiet": True, "no_warnings": True, "simulate": True, "skip_download": True,
                     "logger": _QuietLogger(), "ignoreerrors": True})
        cookies = opts.get("cookiefile")
        if cookies and os.path.isfile(cookies):
            # Its own copy: yt-dlp writes the cookie file back as it closes, and two instances
            # writing the same file at once could leave it broken. Prefixed to match
            # GalleryDlListing.sweepStaleCookieCopies() so killed jobs don't leak cookies on disk.
            import shutil
            import tempfile
            fd, self._tmp_cookies = tempfile.mkstemp(prefix="cookies-listing-filtered-", suffix=".txt")
            os.close(fd)
            shutil.copyfile(cookies, self._tmp_cookies)
            base["cookiefile"] = self._tmp_cookies
        self._opts = base
        self._thread = threading.Thread(target=self._run, name="playlist-prefetch", daemon=True)
        self._thread.start()

    def _cancelled(self):
        return self._stopped or (self._should_cancel is not None and self._should_cancel())

    def _run(self):
        try:
            with yt_dlp.YoutubeDL(dict(self._opts, extract_flat="in_playlist")) as ydl:
                listing = ydl.extract_info(self._url, download=False)
            ids = []
            for entry in (listing or {}).get("entries") or []:
                if entry and entry.get("id") and (entry.get("ie_key") or "Youtube") == "Youtube":
                    ids.append(entry["id"])
            with self._cond:
                self._ids = ids
                self._listed = True
                self._cond.notify_all()
            if len(ids) < 2:
                return
            with yt_dlp.YoutubeDL(self._opts) as ydl:
                ie = ydl.get_info_extractor("Youtube")
                for i, vid in enumerate(ids):
                    with self._cond:
                        # Not before the download has asked for its first entry (with chosen items,
                        # the playlist's start isn't wanted: looked up, it only took bandwidth), then
                        # up to AHEAD past the one it's on.
                        while not self._cancelled() and (self._taken < 0 or i > self._taken + self.AHEAD):
                            self._cond.wait(1.0)
                        if self._cancelled():
                            return
                        # Passed already (the download asked for a later one), or taken over.
                        if vid in self._results or vid in self._claimed or i < self._taken:
                            continue
                        self._running = vid
                    try:
                        info = ie.extract("https://www.youtube.com/watch?v=" + vid)
                    except Exception:
                        info = None
                    with self._cond:
                        self._results[vid] = info
                        self._running = None
                        self._cond.notify_all()
        except Exception:
            pass
        finally:
            if self._tmp_cookies:
                try:
                    os.remove(self._tmp_cookies)
                except OSError:
                    pass
            with self._cond:
                self._listed = True
                self._stopped = True
                self._cond.notify_all()

    def take(self, vid):
        """The entry [vid] looked up ahead (waiting for it if it's being looked up now), or None
        to extract it as usual."""
        import time as _time
        deadline = _time.monotonic() + self.WAIT_SECONDS
        with self._cond:
            while not self._listed and _time.monotonic() < deadline and not self._cancelled():
                self._cond.wait(0.5)
            if vid not in self._ids:
                return None
            self._taken = max(self._taken, self._ids.index(vid))
            self._cond.notify_all()
            # Not being looked up now and not done: the download extracts it itself (waiting for
            # the thread to come round to it would only be slower).
            if vid not in self._results and self._running != vid:
                self._claimed.add(vid)
                return None
            while vid not in self._results and not self._stopped and _time.monotonic() < deadline:
                self._cond.wait(0.5)
            return self._results.pop(vid, None)

    def attach(self, ydl):
        """The download's own YouTube extractor takes what's been looked up ahead."""
        ie = ydl.get_info_extractor("Youtube")
        original = ie.extract
        prefetch = self

        def extract(url):
            vid = None
            try:
                vid = ie.get_temp_id(url)
            except Exception:
                pass
            info = prefetch.take(vid) if vid else None
            return info if info is not None else original(url)

        ie.extract = extract

    def close(self):
        with self._cond:
            self._stopped = True
            self._cond.notify_all()
        if getattr(self, "_thread", None) is not None:
            self._thread.join(timeout=0.5)
        if self._tmp_cookies:
            try:
                os.remove(self._tmp_cookies)
            except OSError:
                pass
            self._tmp_cookies = None


class _QuietLogger:
    def debug(self, msg):
        pass

    def info(self, msg):
        pass

    def warning(self, msg):
        pass

    def error(self, msg):
        pass


def _is_youtube_playlist_run(url, opts):
    """A YouTube download that may be a playlist (not "Single video only")."""
    if opts.get("noplaylist"):
        return False
    host = (re.match(r"https?://([^/]+)", url or "") or [None, ""])[1].lower()
    return host.endswith("youtube.com") or host == "youtu.be"


class _Logger:
    """Routes yt-dlp's own log messages through the same per-line callback DownloadWorker
    already uses for gallery-dl, instead of yt-dlp's default of printing to stdout — this module
    never touches sys.stdout/sys.argv at all, unlike gallery_dl_wrapper.py, since YoutubeDL takes
    its configuration as a constructor dict and isn't a CLI-only entry point."""
    def __init__(self, callback):
        self.callback = callback

    def debug(self, msg):
        # Only ever reaches here when the caller opted into ydl_opts["verbose"] — write_debug()
        # itself is gated behind that flag before it calls logger.debug() at all (see YoutubeDL's
        # own write_debug()), so this doesn't add any output/overhead to a normal (non-verbose) run.
        if self.callback:
            self.callback(event("debug", message=msg))

    def warning(self, msg):
        if self.callback:
            self.callback(event("warning", message=msg))

    def error(self, msg):
        if self.callback:
            self.callback(event("error", message=msg))

class _LastError:
    """yt-dlp's last error, kept for list_info's answer. With ignoreerrors on, a failed extraction
    returns None and only reports why (the preview sheet showed "no info extracted" for a deleted
    video instead of yt-dlp's "Video unavailable"); this keeps that reason, and keeps it out of
    stdout, where only the JSON line belongs."""
    def __init__(self):
        self.message = None

    def debug(self, msg):
        pass

    def warning(self, msg):
        pass

    def error(self, msg):
        self.message = msg


def _note(emit, code, **fields):
    """A "note" report: an extra command that was left out or changed, by code (the app words it)."""
    if emit:
        emit(event("note", code=code, **{k: str(v) for k, v in fields.items() if v is not None}))


# yt-dlp options that would save files outside the download folder, save nothing (print or list
# instead), or run something besides yt-dlp: --exec and --netrc-cmd run shell commands, a batch
# file or config file brings in options of its own, and there are no browsers to read cookies
# from on the phone. --write-comments can run for many minutes on a popular video.
_EXTRA_NOT_ALLOWED_DESTS = {
    "paths", "simulate", "skip_download", "dumpjson", "dump_single_json", "forceprint", "print_to_file",
    "print_json", "listformats", "listsubtitles", "list_thumbnails", "geturl", "gettitle", "getid",
    "getthumbnail", "getdescription", "getduration", "getfilename", "getformat", "print_help",
    "update_self", "cookiesfrombrowser", "exec_cmd", "exec_before_dl_cmd", "batchfile",
    "load_info_filename", "config_locations", "getcomments", "add_postprocessors", "plugin_dirs",
    "netrc_cmd", "write_pages", "list_extractors", "list_extractor_descriptions",
    "list_impersonate_targets", "ap_list_mso", "rm_cachedir",
    "external_downloader", "external_downloader_args", "ffmpeg_location", "js_runtimes",
    "postprocessor_args", "cookiefile", "download_archive", "cachedir", "netrc_location",
    "enable_file_urls", "client_certificate", "client_certificate_key", "client_certificate_password",
    "remote_components", "usenetrc", "load_pages", "listformats_table",
}
# The same, for options with no dest (they print and exit, or define aliases bypassing checks).
_EXTRA_NOT_ALLOWED_OPTS = {"--version", "--dump-user-agent", "--alias", "--preset-alias"}
# Where an option's dest isn't the YoutubeDL key it ends up in.
_EXTRA_DEST_KEYS = {
    "no_check_certificate": "nocheckcertificate", "continue_dl": "continuedl",
    "playlist_reverse": "playlistreverse", "playlist_random": "playlistrandom",
    "legacy_server_connect": "legacyserverconnect", "headers": "http_headers",
    "user_agent": "http_headers", "referer": "http_headers", "retry_sleep": "retry_sleep_functions",
    "date": "daterange", "dateafter": "daterange", "datebefore": "daterange",
    "breaking_match_filter": "match_filter",
}
# YoutubeDL keys the app builds itself from what the extras say (_extras_to_app / _merge_extras),
# never copied over as they are: the app's post-processors, subtitles and thumbnails, and the
# output template, which must stay inside the download folder.
_EXTRA_APP_KEYS = {
    "postprocessors", "outtmpl", "trim_file_name", "writethumbnail", "writesubtitles",
    "subtitleslangs", "extractor_args", "download_ranges", "format", "_warnings",
    "_deprecation_warnings",
}
# Legacy key=value names that would do what the options above do.
_EXTRA_NOT_ALLOWED_KEYS = {
    "paths", "simulate", "skip_download", "forcejson", "dump_single_json", "forceprint", "print_to_file",
    "listformats", "listsubtitles", "list_thumbnails", "forceurl", "forcetitle", "forceid",
    "forcethumbnail", "forcedescription", "forceduration", "forcefilename", "forceformat",
    "cookiesfrombrowser", "getcomments", "postprocessors", "write_pages", "netrc_cmd", "logger",
    "progress_hooks", "postprocessor_hooks", "post_hooks", "load_info_filename", "plugin_dirs",
    "external_downloader", "external_downloader_args", "ffmpeg_location", "js_runtimes",
    "postprocessor_args", "cookiefile", "download_archive", "cachedir", "netrc_location",
    "enable_file_urls", "exec_cmd", "exec_before_dl_cmd", "config_locations", "batchfile",
    "client_certificate", "client_certificate_key", "client_certificate_password",
    "remote_components", "usenetrc", "load_pages", "listformats_table",
}
_SAFE_EXTRA_POSTPROCESSORS = frozenset((
    "MetadataParser", "MetadataFromField", "FFmpegSubtitlesConvertor", "FFmpegThumbnailsConvertor",
    "FFmpegFixupStretched", "FFmpegFixupM4a", "FFmpegFixupM3u8", "FFmpegFixupTimestamp",
    "FFmpegFixupDuration", "FFmpegFixupDuplicateMoov", "XAttrMetadata",
))


def _quiet_parse(tokens, alone=False):
    """yt_dlp.parse_options(tokens), with whatever it prints kept out of stdout (reports go there).
    A --username without --password makes yt-dlp ask for it on the terminal, which here waits
    forever: checking an option [alone] (its --password may come next) it reads as blank, and
    otherwise it's an error."""
    import contextlib
    import getpass
    import io

    def _no_prompt(prompt="", *args, **kwargs):
        if alone:
            return ""
        raise ValueError(f"--{'ap-' if 'TV provider' in prompt else ''}password is needed too")

    original = getpass.getpass
    getpass.getpass = _no_prompt
    try:
        with contextlib.redirect_stderr(io.StringIO()), contextlib.redirect_stdout(io.StringIO()):
            return yt_dlp.parse_options(list(tokens))
    finally:
        getpass.getpass = original


def _option_error(e):
    """yt-dlp's message for a rejected option, without its usage text and "prog: error:" prefix."""
    text = str(e).strip()
    line = text.splitlines()[-1] if text else type(e).__name__
    return re.sub(r"^[^:\n]*: error: ", "", line).strip()


def _is_url(token):
    return bool(re.match(r"^https?://", token or "", re.I))


def _stays_in_folder(template):
    """Whether an output template keeps its files inside the download folder: not absolute, no
    "~", no ".." step, and no directory separators (so a remote field value of ".." can't climb
    out of staging)."""
    if not template or template in (".", "..") or template.startswith("~") or os.path.isabs(template):
        return False
    if "/" in template or "\\" in template:
        return False
    return ".." not in re.split(r"[\\/]", template)


def _file_name_template(template):
    """Whether an output template from the extras names only a file, so it can be put in the
    download folder: no folder, no absolute or "~" path, not stdout ("-"), not "."/".."."""
    return bool(template) and template not in ("-", ".", "..") and not template.startswith("~") \
        and not os.path.isabs(template) and "/" not in template and "\\" not in template


_GDL_ACTIONS = []


def _gdl_actions():
    """gallery-dl's own options, {option string: argparse action}; {} if it can't be imported."""
    if not _GDL_ACTIONS:
        try:
            from gallery_dl import option as gdl_option
            _GDL_ACTIONS.append(dict(gdl_option.build_parser()._option_string_actions))
        except Exception:  # noqa: BLE001 - then nothing is recognised as gallery-dl's
            _GDL_ACTIONS.append({})
    return _GDL_ACTIONS[0]


def _gdl_span(tokens, i):
    """How many tokens from tokens[i] gallery-dl would take as one option and its value; 0 when
    it doesn't know the option or would reject it (a value missing)."""
    actions = _gdl_actions()
    tok = tokens[i]
    if tok.startswith("--"):
        name, eq, _ = tok.partition("=")
        action = actions.get(name)
        if action is None:  # argparse takes a unique abbreviation too
            matches = {id(a): a for s, a in actions.items() if s.startswith(name) and s.startswith("--")}
            action = next(iter(matches.values())) if len(matches) == 1 else None
        if action is None:
            return 0
        if eq:
            return 1
    else:
        action = actions.get(tok[:2])
        if action is None:
            return 0
        if len(tok) > 2:
            return 1
    nargs = action.nargs
    rest = tokens[i + 1:]
    # argparse doesn't take "-x"-looking text as a value.
    values = next((n for n, t in enumerate(rest) if t.startswith("-") and not re.match(r"^-\d", t)), len(rest))
    if nargs is None:
        need = 1
    elif nargs == "?":
        need = 1 if rest and not rest[0].startswith("-") else 0
    elif nargs in ("*", "+"):
        need = values
    else:
        need = int(nargs)
    return 1 + need if need <= values else 0


class _Extras:
    """The extra commands for one download, checked: what's kept (tokens, parsed once together)
    and which options the user named, with the value each was given."""

    def __init__(self):
        self.tokens = []
        self.parsed = None      # yt_dlp.ParsedOptions of every kept token
        self.defaults = None    # ... of none
        self.named = {}         # option dest -> its value, from the last option naming it
        self.key_values = {}    # the legacy "key=value" form

    def given(self, dest):
        """(True, value) when the user named the option with this dest — even to its default
        value, which a comparison with the defaults can't tell from not naming it. A preset alias
        (-t mp3) names nothing itself, so then a changed value counts too."""
        if dest in self.named:
            return True, self.named[dest]
        if self.parsed is not None and "_" in self.named:
            value = getattr(self.parsed.options, dest, None)
            if value != getattr(self.defaults.options, dest, None):
                return True, value
        return False, None


def _check_extra_group(group, option, context=()):
    """(code, detail) for one option and its values that can't be used, else (None, parsed).
    [context] is what's been kept before it: --password alone is an error, after --username not."""
    if option.get_opt_string() in _EXTRA_NOT_ALLOWED_OPTS or option.dest in _EXTRA_NOT_ALLOWED_DESTS:
        # --no-simulate, --no-exec, --no-batch-file... turn the same thing off, which is fine.
        negating = option.action == "store_false" or (option.action == "store_const" and not option.const)
        if not negating:
            return "extra_not_allowed", None
    try:
        parsed = _quiet_parse(group, alone=True)
    except BaseException as e:  # noqa: BLE001 - optparse raises OptParseError/SystemExit
        try:
            if not context:
                raise
            parsed = _quiet_parse(list(context) + list(group), alone=True)
        except BaseException:  # noqa: BLE001 - retried once the rest is known (_parse_extras)
            return "extra_retry", _option_error(e)
    opts = parsed.ydl_opts
    if option.dest == "outtmpl" and not all(_file_name_template(v) for v in (opts.get("outtmpl") or {}).values() if v):
        return "extra_not_allowed", None
    if opts.get("impersonate") is not None:
        available = _IMPERSONATE_AVAILABLE
        if available:
            try:
                with yt_dlp.YoutubeDL({"quiet": True, "no_warnings": True, "logger": _LastError()}) as ydl:
                    available = ydl._impersonate_target_available(opts["impersonate"])
            except Exception:  # noqa: BLE001
                available = False
        if not available:
            return "extra_invalid", "not available on this device"
    if option.dest == "download_ranges":
        # Sections are cut from the local file (_LocalTrimPP; this ffmpeg has no network): time
        # ranges from the start only, not chapters by name or times counted from the end.
        ranges = opts.get("download_ranges")
        if getattr(ranges, "chapters", None) or any(t < 0 for r in getattr(ranges, "ranges", None) or [] for t in r):
            return "extra_invalid", "not available on this device"
    return None, parsed


def _yt_dlp_spans(tokens, i, parser):
    """The option groups ([option string, values...], Option) yt-dlp would read from tokens[i]
    (several for a cluster of short flags, "-xk"), the token count they take, and a problem
    found on the way as (code, flag, detail)."""
    import optparse
    tok = tokens[i]
    if tok.startswith("--"):
        name, eq, value = tok.partition("=")
        try:
            option = parser._long_opt[parser._match_long_opt(name)]
        except (optparse.BadOptionError, optparse.AmbiguousOptionError):
            return [], 1, ("extra_unknown", tok if not eq else name, None)
        nargs = option.nargs if option.takes_value() else 0
        if eq:
            if nargs != 1:
                return [], 1, ("extra_invalid", name, f"{name} option does not take a value" if not nargs
                               else f"{name} option requires {nargs} arguments")
            return [([name, value], option)], 1, None
        if i + 1 + nargs > len(tokens):
            return [], len(tokens) - i, ("extra_invalid", name, f"{name} option requires {nargs} argument"
                                         + ("s" if nargs > 1 else ""))
        return [([name] + tokens[i + 1:i + 1 + nargs], option)], 1 + nargs, None
    groups, used = [], 1
    for j in range(1, len(tok)):
        flag = "-" + tok[j]
        option = parser._short_opt.get(flag)
        if option is None:
            return groups, used, ("extra_unknown", tok if j == 1 else flag, None)
        if option.takes_value():
            attached = tok[j + 1:]
            nargs = option.nargs - (1 if attached else 0)
            if i + used + nargs > len(tokens):
                return groups, len(tokens) - i, ("extra_invalid", flag, f"{flag} option requires {option.nargs} argument"
                                                 + ("s" if option.nargs > 1 else ""))
            values = ([attached] if attached else []) + tokens[i + used:i + used + nargs]
            groups.append(([flag] + values, option))
            return groups, used + nargs, None
        groups.append(([flag], option))
    return groups, used, None


def _looks_like_gallery_dl(group, option):
    """An option both engines have, written the way gallery-dl's means: -o key=value (gallery-dl's
    --option, not an output template) and -f with {fields} (its --filename, not a format)."""
    value = group[1] if len(group) > 1 else ""
    if option.dest == "outtmpl":
        return "%(" not in value and bool(re.match(r"^[\w.-]+=", value))
    if option.dest == "format":
        return "{" in value
    return False


def _split_extras(text, shared, emit, parser, extras, kept, deferred):
    """One set of extra commands: what's kept goes to [kept] as (tokens, Option, ParsedOptions),
    an option yt-dlp rejected on its own to [deferred] (it may need one that comes later),
    everything else is reported with a note. [shared] is the set the user may have meant for
    gallery-dl: an option only gallery-dl reads (or reads differently) is left to it."""
    import shlex
    if not text or not text.strip():
        return
    try:
        tokens = shlex.split(text)
    except ValueError:
        # An unclosed quote: guessing where it ends could hand yt-dlp half an option.
        _note(emit, "extra_quotes")
        return
    if not any(t.startswith("-") and t != "-" for t in tokens):
        _split_key_values(tokens, emit, extras)
        return
    i = 0
    while i < len(tokens):
        tok = tokens[i]
        if tok == "--" or not tok.startswith("-") or tok == "-":
            rest = tokens[i + 1:] if tok == "--" else [tok]
            for t in rest:
                _note(emit, "extra_url" if _is_url(t) else "extra_unknown", flag=t)
            i += len(rest) + (1 if tok == "--" else 0)
            continue
        groups, used, problem = _yt_dlp_spans(tokens, i, parser)
        checked = []
        if problem is None:
            context = [t for kept_group, _, _ in kept for t in kept_group]
            for group, option in groups:
                code, result = _check_extra_group(group, option, context)
                checked.append((group, option, code, result))
        gdl = _gdl_span(tokens, i) if shared else 0
        if gdl:
            ytdlp_ok = problem is None and all(code is None for *_, code, _ in checked)
            takes_more = gdl > used and not any(_is_url(t) for t in tokens[i + used:i + gdl])
            if not ytdlp_ok or takes_more or any(_looks_like_gallery_dl(g, o) for g, o, *_ in checked):
                _note(emit, "extra_other_engine", flag=tok.partition("=")[0] if tok.startswith("--") else tok[:2],
                      engine="gallery-dl")
                i += gdl
                continue
        for group, option, code, result in checked:
            if code is None:
                kept.append((group, option, result))
            elif code == "extra_retry":
                deferred.append((group, option, result))
            else:
                _note(emit, code, flag=group[0], detail=result)
        if problem is not None:
            code, flag, detail = problem
            _note(emit, code, flag=flag, detail=detail)
            if code == "extra_unknown":
                # Its value ("--range 1-3"), not something else to report.
                while i + used < len(tokens) and not tokens[i + used].startswith("-") and not _is_url(tokens[i + used]):
                    used += 1
        i += used


def _split_key_values(tokens, emit, extras):
    """The old "key=value" form (YoutubeDL's own option names), for text with no options in it.
    Values become numbers, true/false or none where they read as one."""
    valid = set(yt_dlp.parse_options([]).ydl_opts) | set(re.findall(r"^ {0,4}(\w+):\s", yt_dlp.YoutubeDL.__doc__ or "", re.M))
    for token in tokens:
        if _is_url(token):
            _note(emit, "extra_url", flag=token)
            continue
        key, eq, raw = token.partition("=")
        key = key.strip()
        if not eq or key not in valid or key.startswith("_"):
            _note(emit, "extra_key_value", flag=key or token, detail=token)
            continue
        if key in _EXTRA_NOT_ALLOWED_KEYS or (key == "outtmpl" and not _file_name_template(raw)):
            _note(emit, "extra_not_allowed", flag=key)
            continue
        lowered = raw.strip().lower()
        if lowered in ("true", "false"):
            value = lowered == "true"
        elif lowered in ("none", "null"):
            value = None
        else:
            try:
                value = int(raw)
            except ValueError:
                try:
                    value = float(raw)
                except ValueError:
                    value = raw
        extras.key_values[key] = value


def _parse_extras(extra_args, shared_extra_args=None, emit=None):
    """Settings' yt-dlp extra arguments, then the shared ones (Settings' "both" set and the
    download's own extra commands), checked one option at a time so that one bad option costs
    only itself: each is reported with a "note" when it's left out (_split_extras), and what's
    kept is parsed together with yt-dlp's own parser. The shared set comes second, so the
    download's own commands win."""
    extras = _Extras()
    if not (extra_args and extra_args.strip()) and not (shared_extra_args and shared_extra_args.strip()):
        return extras
    from yt_dlp import options as ytdlp_options
    parser = ytdlp_options.create_parser()
    kept, deferred = [], []
    _split_extras(extra_args, False, emit, parser, extras, kept, deferred)
    _split_extras(shared_extra_args, True, emit, parser, extras, kept, deferred)
    for group, option, detail in deferred:
        # "--password b --username a": the password was checked before the username was seen.
        try:
            kept.append((group, option, _quiet_parse([t for g, _, _ in kept for t in g] + group, alone=True)))
        except BaseException:  # noqa: BLE001
            _note(emit, "extra_invalid", flag=group[0], detail=detail)
    if not kept:
        return extras
    extras.defaults = _quiet_parse([])
    try:
        extras.parsed = _quiet_parse([t for group, _, _ in kept for t in group])
    except BaseException:  # noqa: BLE001 - two options that are fine alone clash: drop the later one
        good = []
        for entry in kept:
            try:
                extras.parsed = _quiet_parse([t for group, _, _ in good + [entry] for t in group])
                good.append(entry)
            except BaseException as e:  # noqa: BLE001
                _note(emit, "extra_invalid", flag=entry[0][0], detail=_option_error(e))
        kept = good
        if not kept:
            extras.parsed = None
            return extras
    for group, option, parsed in kept:
        extras.tokens.extend(group)
        if option.dest:
            extras.named[option.dest] = getattr(parsed.options, option.dest, None)
    return extras


def _extra_pp(extras, key):
    """The user's post-processor entries with this key (yt-dlp's own default ones left out)."""
    if extras.parsed is None:
        return []
    default = extras.defaults.ydl_opts.get("postprocessors") or []
    return [pp for pp in extras.parsed.ydl_opts.get("postprocessors") or [] if pp not in default and pp.get("key") == key]


def _merge_extras(ydl_opts, extras, download_dir=None, split_chapters=False):
    """What the extras change, merged into the options the app built: only what the user named or
    changed, a dict (headers, extractor args) per key, output templates put in the download
    folder, and post-processors the app doesn't make itself (_extras_to_app turned the others
    into the app's own settings) added where yt-dlp would run them. Without [download_dir]
    (list_info) only plain options are merged."""
    for key, value in extras.key_values.items():
        if key == "outtmpl":
            if download_dir:
                ydl_opts["outtmpl"] = os.path.join(download_dir, value)
        elif key == "trim_file_name":
            ydl_opts["comfort_trim_file_name"] = value
        else:
            ydl_opts[key] = value
    if extras.parsed is None:
        return
    parsed, defaults = extras.parsed.ydl_opts, extras.defaults.ydl_opts
    named_keys = {_EXTRA_DEST_KEYS.get(d, d) for d in extras.named}
    for key, value in parsed.items():
        if key in _EXTRA_APP_KEYS or key in _EXTRA_NOT_ALLOWED_KEYS or key in _EXTRA_NOT_ALLOWED_DESTS:
            continue
        default = defaults.get(key)
        if value == default and key not in named_keys:
            continue
        base = ydl_opts.get(key)
        if isinstance(value, dict) and isinstance(base, dict):
            ydl_opts[key] = {**base, **{k: v for k, v in value.items() if (default or {}).get(k) != v}}
        else:
            ydl_opts[key] = value
    # The format -x picks ("bestaudio/best") is the app's audio choice's business; only a
    # format the user gave (or a preset alias's) replaces the app's.
    if "format" in extras.named or "_" in extras.named:
        ydl_opts["format"] = parsed["format"]
    # Per extractor and per key: youtube:player_client=web leaves the app's other youtube args.
    user_ie_args = parsed.get("extractor_args") or {}
    if user_ie_args:
        merged = {ie: dict(args) for ie, args in (ydl_opts.get("extractor_args") or {}).items()}
        for ie, args in user_ie_args.items():
            merged.setdefault(ie, {}).update(args)
        ydl_opts["extractor_args"] = merged
    if not download_dir:
        return
    named, trim = extras.given("trim_file_name")
    if named and trim:
        # yt-dlp trims its whole (absolute) path to this, folders included; the app trims the
        # file name only (_patch_filename_byte_limit).
        ydl_opts["comfort_trim_file_name"] = int(trim)
    user_tmpl = {k: v for k, v in (parsed.get("outtmpl") or {}).items() if v and (defaults.get("outtmpl") or {}).get(k) != v}
    if user_tmpl:
        tmpl = ydl_opts.get("outtmpl")
        tmpl = dict(tmpl) if isinstance(tmpl, dict) else {"default": tmpl}
        for kind, value in user_tmpl.items():
            tmpl[kind] = os.path.join(download_dir, value)
        if split_chapters and "default" in user_tmpl and "chapter" not in user_tmpl:
            # Chapters named after the user's name for the whole file, as the app's are after its own.
            tmpl["chapter"] = os.path.join(download_dir, re.sub(r"\.%\(ext\)s$", "", user_tmpl["default"])
                                           + " - %(section_number)03d %(section_title)s.%(ext)s")
        ydl_opts["outtmpl"] = tmpl
    pps = ydl_opts.setdefault("postprocessors", [])

    def _index(*keys):
        return next((i for i, pp in enumerate(pps) if pp.get("key") in keys), len(pps))

    default_pps = defaults.get("postprocessors") or []
    for pp in parsed.get("postprocessors") or []:
        if pp in default_pps:
            continue
        key = pp.get("key")
        if key in ("FFmpegExtractAudio", "EmbedThumbnail", "FFmpegEmbedSubtitle", "FFmpegSplitChapters", "SponsorBlock"):
            continue  # turned into the app's own (_extras_to_app)
        if key == "FFmpegMetadata":
            # One metadata pass: a second one ran ffmpeg again, and --embed-chapters' own
            # (add_metadata False) wiped the tags the app's had written.
            app = next((p for p in pps if p.get("key") == "FFmpegMetadata"), None)
            if app is None:
                pps.insert(_index("EmbedThumbnail"), dict(pp))
            else:
                for field in ("add_chapters", "add_infojson"):
                    if pp.get(field):
                        app[field] = app.get(field) or pp[field]
            continue
        if key == "ModifyChapters":
            if not (pp.get("remove_chapters_patterns") or pp.get("remove_ranges")):
                continue  # SponsorBlock's alone, which the app sets up
            app = next((p for p in pps if p.get("key") == "ModifyChapters"), None)
            if app is None:
                pps.insert(_index("FFmpegMetadata", "EmbedThumbnail"), {**pp, "remove_sponsor_segments": set()})
            else:
                app["remove_chapters_patterns"] = list(app.get("remove_chapters_patterns") or []) + list(pp.get("remove_chapters_patterns") or [])
                app["remove_ranges"] = list(app.get("remove_ranges") or []) + list(pp.get("remove_ranges") or [])
                app["force_keyframes"] = bool(app.get("force_keyframes") or pp.get("force_keyframes"))
            continue
        if key in ("FFmpegVideoRemuxer", "FFmpegVideoConvertor"):
            # Before the tags, cover and chapters go in, so the converted file keeps them.
            pps.insert(_index("ModifyChapters", "FFmpegMetadata", "EmbedThumbnail"), pp)
            continue
        if key in _SAFE_EXTRA_POSTPROCESSORS:
            pps.append(pp)
    named, keyframes = extras.given("force_keyframes_at_cuts")
    if named and keyframes:
        for pp in pps:
            if pp.get("key") == "ModifyChapters":
                pp["force_keyframes"] = True
    if not pps:
        ydl_opts.pop("postprocessors")


def _apply_extra_args(ydl_opts, extra_args, emit=None):
    """list_info's extra arguments: plain options only (nothing is saved there)."""
    _merge_extras(ydl_opts, _parse_extras(extra_args, None, emit))
