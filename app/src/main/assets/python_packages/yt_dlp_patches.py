"""yt-dlp monkey-patches and low-level environment/runtime helpers."""
import importlib.util
import os
import re
import subprocess
import yt_dlp
from yt_dlp.postprocessor.ffmpeg import FFmpegPostProcessor
import custom_names
import net_resilience


def _cache_preprocessed_player():
    """Keeps YouTube's player script, as the JS challenge solver preprocesses it, between songs.
    yt-dlp has the cache but leaves it off ("files are large and we do not support rotation"), so
    QuickJS rebuilt the whole player for every song: measured on the phone, a song took 7-10 s to
    look up, 5 s with the player cached (the first one 2.5 s more, to save it). The rotation is done
    here: only the newest few cached players are kept (YouTube changes the player every few days)."""
    try:
        from yt_dlp.extractor.youtube.jsc._builtin import ejs
        for cls in vars(ejs).values():
            if isinstance(cls, type) and hasattr(cls, "_ENABLE_PREPROCESSED_PLAYER_CACHE"):
                cls._ENABLE_PREPROCESSED_PLAYER_CACHE = True
        base = os.environ.get("XDG_CACHE_HOME")
        folder = os.path.join(base, "yt-dlp", "challenge-solver") if base else None
        if folder and os.path.isdir(folder):
            players = sorted(
                (os.path.join(folder, f) for f in os.listdir(folder) if f.startswith("player")),
                key=os.path.getmtime, reverse=True)
            for old in players[3:]:
                try:
                    os.remove(old)
                except OSError:
                    pass
    except Exception:
        pass


_player_cache_done = False


def _ensure_preprocessed_player_cache():
    global _player_cache_done
    if not _player_cache_done:
        _player_cache_done = True
        _cache_preprocessed_player()


# curl_cffi is the only impersonate backend this bundled yt-dlp ships with (see
# PythonRuntime.kt's own comment on where it comes from) — bundled for arm64-v8a and armeabi-v7a
# (via tools/build-curl-cffi.sh), not x86_64. Setting ydl_opts["impersonate"] with zero backends
# available doesn't just skip impersonation quietly — YoutubeDL.__init__ hard-raises
# 'Impersonate target "" is not available' before a single request is attempted, killing the whole
# download outright. Checking only importlib.util.find_spec("curl_cffi") wasn't enough either: if
# _wrapper.abi3.so failed to dlopen or an updated yt-dlp rejected the installed curl_cffi version,
# find_spec still returned True and YoutubeDL crashed. Verifying yt_dlp.networking._curlcffi lazily
# on first impersonated job catches both while avoiding importing curl_cffi when impersonate is off.
_IMPERSONATE_CHECKED = None


def _impersonate_available():
    global _IMPERSONATE_CHECKED
    if _IMPERSONATE_CHECKED is None:
        if importlib.util.find_spec("curl_cffi") is None:
            _IMPERSONATE_CHECKED = False
        else:
            try:
                import yt_dlp.networking._curlcffi  # noqa: F401
                _IMPERSONATE_CHECKED = True
            except Exception:  # noqa: BLE001
                _IMPERSONATE_CHECKED = False
    return _IMPERSONATE_CHECKED


_IMPERSONATE_AVAILABLE = importlib.util.find_spec("curl_cffi") is not None

# Same bundled cacert.pem, same reasoning, as spotify_wrapper.py's own _CACERT_PATH: this
# embedded Python build has no system CA trust store wired into its default SSL context, so any
# bare urlopen()/create_default_context() call here needs an explicit path to it. Previously
# recomputed independently at five separate call sites in this file (each its own
# os.path.join(os.path.dirname(os.path.abspath(__file__)), "cacert.pem")) — already drifted
# slightly (some wrapped ssl.create_default_context in try/except, others didn't) purely because
# nothing tied the copies together. Only the path is unified here; each call site still does its
# own local `import ssl` and ssl.create_default_context(...) call, matching this file's existing
# pattern of importing ssl lazily only where it's actually needed.
_CACERT_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "cacert.pem")


_EXTERNAL_DOWNLOADER_PROGRESS_PATCHED = False

def _patch_external_downloader_progress():
    """aria2c (see the aria2_path branch above) is invoked through yt-dlp's own ExternalFD, which
    shells the whole transfer out to one blocking subprocess call and only calls _hook_progress
    once, after that subprocess has already exited (see downloader/external.py's real_download:
    a single status='finished' dict built from the completed file's own size on disk — no
    status='downloading' event is ever fired while the subprocess is still running). This app's
    own progress_hook (above) only knows how to turn "downloading" events into the [size]/
    [progress] lines DownloadWorker.kt parses for the live progress bar/byte count — so with
    aria2c on, those lines never appear at all, even though the file is visibly growing on disk
    the whole time. (DownloadWorker.kt's speed figure keeps working regardless, since it's
    computed separately, once, from total elapsed time when the finished file callback lands —
    which is what made this look like only speed survived rather than everything breaking.)

    Patched by wrapping ExternalFD.real_download with a background thread that polls the same
    tmpfilename real_download itself already writes to (aria2c has `--file-allocation=none`, so
    its output file grows incrementally in place rather than being preallocated), feeding each
    growth into self._hook_progress as a synthetic "downloading" event — same shape yt-dlp's own
    native downloader produces, so progress_hook above (and everything downstream of it) can't
    tell the difference. Applied once per process (this script is invoked fresh per download, but
    the guard costs nothing and avoids double-wrapping if that ever changes)."""
    global _EXTERNAL_DOWNLOADER_PROGRESS_PATCHED
    if _EXTERNAL_DOWNLOADER_PROGRESS_PATCHED:
        return
    _EXTERNAL_DOWNLOADER_PROGRESS_PATCHED = True

    import ssl
    import threading
    import urllib.request
    from yt_dlp.downloader.external import ExternalFD

    # Same cacert.pem already bundled for aria2c's own --ca-certificate (see the aria2_path
    # branch above) — this embedded Python build has no system CA trust store wired into its
    # default SSL context (confirmed live: a plain urllib.request.urlopen() call here failed
    # every single time with "unable to get local issuer certificate", the exact same class of
    # error aria2c's own GnuTLS stack hit before it got this same file), so a bare urlopen() call
    # needs an explicit context pointed at it just like aria2c needed an explicit flag.
    _probe_ssl_context = None
    if os.path.exists(_CACERT_PATH):
        try:
            _probe_ssl_context = ssl.create_default_context(cafile=_CACERT_PATH)
        except Exception:
            _probe_ssl_context = None

    def _probe_total_bytes(info_dict):
        # info_dict["filesize"/"filesize_approx"] is the extractor's own upfront estimate — often
        # simply absent for a DASH manifest that doesn't advertise size (reproduced live: an
        # Instagram reel's video format had neither). The native (non-aria2c) downloader never
        # needed this fallback because it makes the real HTTP request itself and reads Content-
        # Length straight off that live response; aria2c makes that same request but, being an
        # opaque external subprocess yt-dlp only waits on, never reports what it saw back. A quick
        # HEAD (falling back to a 1-byte ranged GET for a CDN that rejects HEAD) recovers the same
        # number directly, best-effort — total size just stays unknown (matching pre-fix behavior,
        # not a regression) if even that fails.
        url = info_dict.get("url")
        if not url or not re.match(r"^https?://", str(url), re.I):
            return None
        headers = dict(info_dict.get("http_headers") or {})
        for method, extra_headers in (("HEAD", {}), ("GET", {"Range": "bytes=0-0"})):
            try:
                req = urllib.request.Request(url, method=method, headers={**headers, **extra_headers})
                with net_resilience.urlopen(req, timeout=10, context=_probe_ssl_context) as resp:
                    if method == "GET":
                        content_range = resp.headers.get("Content-Range")
                        if content_range and "/" in content_range:
                            total = content_range.rsplit("/", 1)[-1]
                            return int(total) if total.isdigit() else None
                    length = resp.headers.get("Content-Length")
                    if length and length.isdigit():
                        return int(length)
            except Exception:
                continue
        return None

    _orig_real_download = ExternalFD.real_download

    def _real_download_with_polling(self, filename, info_dict):
        tmpfilename = self.temp_name(filename)
        total_bytes = (info_dict.get("filesize") or info_dict.get("filesize_approx")
                       or _probe_total_bytes(info_dict))
        stop_event = threading.Event()

        def _poll():
            # -x16/-s16 (see the aria2c command line built above) is a genuinely segmented
            # download: up to 16 connections each write to their own byte offset in the same
            # output file concurrently, which needs the file seekable out to its full logical
            # length from early on — so os.path.getsize() (the highest offset anything has ever
            # written to, i.e. a sparse file's logical length) jumps toward the full size the
            # moment the *last* segment (writing near the end of the file) starts, however little
            # data any segment has actually transferred yet. Reproduced live: progress showing
            # ~100% within a second of a download starting. os.stat().st_blocks counts actual
            # disk blocks allocated — sparse holes that were seeked-over but never written don't
            # consume blocks — so multiplying by the POSIX-standard 512-byte block size recovers
            # real bytes-on-disk regardless of which segment wrote them or in what order.
            last_size = 0
            while not stop_event.wait(0.25):
                try:
                    size = os.stat(tmpfilename).st_blocks * 512
                except OSError:
                    continue
                if total_bytes:
                    size = min(size, total_bytes)
                if size > last_size:
                    last_size = size
                    self._hook_progress({
                        "status": "downloading",
                        "downloaded_bytes": size,
                        "total_bytes": total_bytes,
                        "filename": filename,
                        "elapsed": 0,
                    }, info_dict)

        poll_thread = threading.Thread(target=_poll, daemon=True)
        poll_thread.start()
        try:
            return _orig_real_download(self, filename, info_dict)
        finally:
            stop_event.set()
            poll_thread.join(timeout=2)

    ExternalFD.real_download = _real_download_with_polling

_EMBED_THUMBNAIL_PATCHED = False
# Audio containers yt-dlp embeds a cover into (_square_audio_cover crops only for these).
_AUDIO_EXTS = {"m4a", "mp3", "opus", "ogg", "oga", "flac", "mka", "aac", "alac", "wav"}

def _patch_embed_thumbnail_fallback():
    """EmbedThumbnailPP only accepts jpg/png (or any format at all, for mkv/mka) straight from
    the extractor; anything else — YouTube's own thumbnails are commonly .webp — gets run through
    FFmpegThumbnailsConvertorPP.convert_thumbnail(..., 'png') first (see its own call site in
    embedthumbnail.py's run()). That conversion needs both a real PNG encoder and yt-dlp's
    "image2" output muxer, and this bundled ffmpeg has neither: --enable-muxer above never
    includes image2/png (only 'mp4,ipod,matroska,webm,adts,wav,mp3' — see the aria2_path branch's
    own sibling comment on this same build's --disable-encoders for the parallel audio-side
    story), so the conversion always fails. Reproduced live: enabling "Embed thumbnail" for an
    audio-only YouTube Music download failed the *entire* download with "Postprocessing: Error
    splitting the argument list: Option not found" over a cosmetic, non-essential step — the
    actual audio had already downloaded and extracted successfully by that point.

    Fixed two ways, layered:

    1. For YouTube specifically, avoid ever needing the conversion at all. Its own extractor
       (extractor/youtube/_video.py) generates a plain .jpg sibling for *every* .webp thumbnail
       candidate at the same name/resolution — `for name in thumbnail_names for ext in ('webp',
       'jpg')` — and ranks the webp one only one preference point higher, which is why it's
       normally the one picked and downloaded. Swapping "/vi_webp/"->"/vi/" and ".webp"->".jpg"
       in the chosen thumbnail's URL isn't a guessed pattern — it's the exact same URL yt-dlp's
       own extractor would have generated had it ranked jpg first. Fetching that instead lets
       mutagen (embedthumbnail.py's own primary, ffmpeg-free path for m4a/mp4) embed a real
       thumbnail directly, no conversion needed.

    2. Everywhere else (a site whose thumbnail is some other non-jpg/png format, or the jpg
       fetch above fails for any reason), fall back to catching the failure and degrading to "no
       thumbnail embedded" instead of failing the whole download — the same "a real capability
       gap in this stripped ffmpeg build shouldn't sink an otherwise-successful transfer"
       philosophy as the audio-codec and impersonate-fallback fixes elsewhere in this file. A
       genuinely unrelated embedding failure (corrupt thumbnail, disk full, ...) still surfaces
       via the debug callback line, just no longer fatally."""
    global _EMBED_THUMBNAIL_PATCHED
    if _EMBED_THUMBNAIL_PATCHED:
        return
    _EMBED_THUMBNAIL_PATCHED = True

    import ssl
    import urllib.request
    from yt_dlp.postprocessor.embedthumbnail import EmbedThumbnailPP

    # Same reasoning as the aria2c size-probe's own SSL context (see _patch_external_downloader_
    # progress): this embedded Python's default SSL context has no CA trust store wired in.
    _ssl_context = None
    if os.path.exists(_CACERT_PATH):
        try:
            _ssl_context = ssl.create_default_context(cafile=_CACERT_PATH)
        except Exception:
            _ssl_context = None

    def _prefer_jpg_thumbnail(info):
        thumbnails = info.get("thumbnails") or []
        idx = next((-i for i, t in enumerate(thumbnails[::-1], 1) if t.get("filepath")), None)
        if idx is None:
            return
        entry = thumbnails[idx]
        filepath = entry.get("filepath") or ""
        if os.path.splitext(filepath)[1].lower() in (".jpg", ".jpeg", ".png"):
            return
        url = entry.get("url") or ""
        if not re.match(r"^https?://", str(url), re.I):
            return
        jpg_url = url.replace("/vi_webp/", "/vi/").replace(".webp", ".jpg")
        if jpg_url == url:
            return
        jpg_path = os.path.splitext(filepath)[0] + ".jpg"
        try:
            req = urllib.request.Request(jpg_url, headers={"User-Agent": "Mozilla/5.0"})
            with net_resilience.urlopen(req, timeout=15, context=_ssl_context) as resp:
                data = resp.read()
            if not data:
                return
            with open(jpg_path, "wb") as f:
                f.write(data)
        except Exception:
            return
        entry["filepath"] = jpg_path
        entry["url"] = jpg_url

    def _square_audio_cover(pp, info):
        """A song's cover, cropped to its centre square. YouTube's thumbnails are 16:9 video
        frames — for YouTube Music, the square album art centred between black bars — so a song
        embedded one as is, borders and all. Audio only: a video's thumbnail is its picture.
        A cover in another format (webp, when the jpg fetch above failed) becomes a JPEG on
        the way, which mutagen can embed. A square cover comes out unchanged. Any failure keeps
        the original cover."""
        if (info.get("ext") or "").lower() not in _AUDIO_EXTS:
            return
        thumbnails = info.get("thumbnails") or []
        entry = next((t for t in reversed(thumbnails) if t.get("filepath")), None)
        if entry is None:
            return
        src = entry["filepath"]
        if not os.path.exists(src):
            return
        is_png = os.path.splitext(src)[1].lower() == ".png"
        dst = os.path.splitext(src)[0] + (".square.png" if is_png else ".square.jpg")
        try:
            pp.real_run_ffmpeg(
                [(src, [])],
                [(dst, ["-vf", "crop='min(iw,ih)':'min(iw,ih)'", "-frames:v", "1"]
                  + ([] if is_png else ["-q:v", "2"]))],
            )
        except Exception as e:
            pp.to_screen(f"Cover kept as is; {e}")
            return
        if not os.path.exists(dst) or os.path.getsize(dst) == 0:
            return
        final = os.path.splitext(src)[0] + (".png" if is_png else ".jpg")
        os.replace(dst, final)
        if final != src:
            try:
                os.remove(src)
            except OSError:
                pass
        entry["filepath"] = final

    _orig_run = EmbedThumbnailPP.run

    def _run_with_fallback(self, info):
        _prefer_jpg_thumbnail(info)
        _square_audio_cover(self, info)
        try:
            return _orig_run(self, info)
        except Exception as e:
            self.to_screen(f"Not embedding thumbnail; {e}")
            return [], info

    EmbedThumbnailPP.run = _run_with_fallback

_MOVFLAGS_PATCHED = False

def _patch_movflags_for_non_mp4():
    """FFmpegPostProcessor.real_run_ffmpeg (postprocessor/ffmpeg.py) appends "-movflags
    +faststart" to every output file's args — an option only the MP4 muxer has. ffmpeg rejects it
    for any other output ("Invalid argument") instead of ignoring it, so an .opus, .mp3, .flac or
    .mkv output (an audio extraction, a trim) failed outright. Popen.run is the one point every
    ffmpeg run goes through; the pair is dropped there whenever the output isn't mp4-family.

    Used to come with an ACODECS remap of opus/vorbis to .webm, for the old build that had no ogg
    muxer; this build writes .opus/.ogg itself, so audio keeps its real extension."""
    global _MOVFLAGS_PATCHED
    if _MOVFLAGS_PATCHED:
        return
    _MOVFLAGS_PATCHED = True

    from yt_dlp.utils import Popen

    _orig_run = Popen.run.__func__

    def _run_without_bad_movflags(cls, *args, **kwargs):
        cmd = args[0] if args else None
        if isinstance(cmd, list) and "-movflags" in cmd:
            idx = cmd.index("-movflags")
            if idx + 1 < len(cmd) and cmd[idx + 1] == "+faststart":
                out_path = str(cmd[-1]) if cmd else ""
                if not out_path.lower().endswith((".mp4", ".m4a", ".m4v", ".mov")):
                    cmd = cmd[:idx] + cmd[idx + 2:]
                    args = (cmd, *args[1:])
        return _orig_run(cls, *args, **kwargs)

    Popen.run = classmethod(_run_without_bad_movflags)


_NAME_LIMIT_PATCHED = False


def _patch_filename_byte_limit():
    """Every name yt-dlp works out (the download's, a chapter's, a thumbnail's or subtitle's,
    which are built from it) goes through YoutubeDL._prepare_filename; its file's part is
    shortened there (custom_names.fit_name). The caption alone was capped at 150 bytes before,
    which left the poster's name, a custom format's fields and the temporary names' room out of
    the count."""
    global _NAME_LIMIT_PATCHED
    if _NAME_LIMIT_PATCHED:
        return
    _NAME_LIMIT_PATCHED = True

    original = yt_dlp.YoutubeDL._prepare_filename

    def _prepare_filename(self, *args, **kwargs):
        filename = original(self, *args, **kwargs)
        if not filename or filename == "-":
            return filename
        folder, name = os.path.split(filename)
        trim = self.params.get("comfort_trim_file_name")
        if trim:
            # The extras' --trim-filenames, on the file's name only: yt-dlp's own counts the
            # folders too, so the download folder's path alone could use it all up.
            stem, ext = os.path.splitext(name)
            if len(ext) > 12:  # not a real extension (see fit_name)
                stem, ext = name, ""
            name = stem[:trim].rstrip() + ext
        return os.path.join(folder, custom_names.fit_name(name)) if folder else custom_names.fit_name(name)

    yt_dlp.YoutubeDL._prepare_filename = _prepare_filename


_LOOP_GUARD_PATCHED = False


def _loop_key(url, ie_key):
    """A page as the loop guard compares it: no scheme, "www.", query, fragment or last slash
    (a redirect adds and drops tracking parameters), and the extractor it's for."""
    import urllib.parse
    parts = urllib.parse.urlsplit(str(url))
    host = parts.netloc.lower().removeprefix("www.")
    return host + parts.path.rstrip("/"), ie_key


def _patch_extraction_loop_guard():
    """Stops yt-dlp when a link leads back to itself. yt-dlp follows each hand-off (a redirect,
    an embed, a url_transparent result) by calling extract_info again inside the current call,
    and has no guard of its own against a page that leads back to one still being read. A Reddit
    picture gallery does (seen 2026-12-11, nightly 2026.12.10): the post hands over its
    reddit.com/gallery/<id> link (the extractor's own check for that wants "/<id>/", with a
    slash after), and Reddit redirects that back to the post, forever, so the download sat at
    0% and gallery-dl, next in line for the pictures, never got its turn. Only a page already
    open in the same chain counts, with the same extractor: the same link read twice one after
    the other is not a loop."""
    global _LOOP_GUARD_PATCHED
    if _LOOP_GUARD_PATCHED:
        return
    _LOOP_GUARD_PATCHED = True
    import threading
    chain = threading.local()
    original = yt_dlp.YoutubeDL.extract_info

    def extract_info(self, url, *args, **kwargs):
        ie_key = kwargs.get("ie_key") if "ie_key" in kwargs else (args[1] if len(args) > 1 else None)
        open_pages = chain.__dict__.setdefault("pages", [])
        key = _loop_key(url, ie_key)
        if key in open_pages:
            raise yt_dlp.utils.ExtractorError(
                f"This link leads back to itself ({url}): nothing for yt-dlp to download", expected=True)
        open_pages.append(key)
        try:
            return original(self, url, *args, **kwargs)
        finally:
            open_pages.pop()

    yt_dlp.YoutubeDL.extract_info = extract_info


def _ffmpeg_env():
    """This process's environment minus LD_LIBRARY_PATH, for running ffmpeg. That variable points
    at the bundled Python's own libraries (libz, libcrypto, ...) so Python can start, and ffmpeg
    links system libraries (libz, libandroid, libmediandk) whose own dependencies then resolve to
    those copies instead — reproduced on the phone: "CANNOT LINK EXECUTABLE ... cannot locate
    symbol OpenSSL_add_all_algorithms referenced by /system/lib64/libsqlite.so", so yt-dlp saw no
    ffmpeg at all ("ffprobe and ffmpeg not found"). ffmpeg needs nothing from that path."""
    env = dict(os.environ)
    env.pop("LD_LIBRARY_PATH", None)
    return env


_FFMPEG_ENV_PATCHED = False

def _patch_ffmpeg_env(ffmpeg_path):
    """Every ffmpeg yt-dlp starts — merging, post-processing, its version check, the ffmpeg
    downloader — goes through yt_dlp.utils.Popen's constructor; those get _ffmpeg_env()."""
    global _FFMPEG_ENV_PATCHED
    if _FFMPEG_ENV_PATCHED:
        return
    _FFMPEG_ENV_PATCHED = True

    from yt_dlp.utils import Popen

    name = os.path.basename(ffmpeg_path)
    _orig_init = Popen.__init__

    def _init(self, args, *rest, **kwargs):
        exe = args[0] if isinstance(args, (list, tuple)) and args else args
        if isinstance(exe, (str, bytes)) and os.path.basename(os.fsdecode(exe)) == name:
            kwargs["env"] = {k: v for k, v in (kwargs.get("env") or os.environ).items() if k != "LD_LIBRARY_PATH"}
        _orig_init(self, args, *rest, **kwargs)

    Popen.__init__ = _init
    _patch_ffprobe_fallback()


_INPUT_FORMAT_RE = re.compile(r"Input #0, (.+?), from ")
_DURATION_RE = re.compile(r"Duration: (\d+):(\d{2}):(\d{2}(?:\.\d+)?)")
_STREAM_LINE_RE = re.compile(r"Stream #\d+:\d+(?:\[\w+\])?(?:\((\w+)\))?[^:]*: (Video|Audio|Subtitle|Data|Attachment): ([^\n]+)")


def _ffprobe_like(executable, path):
    """What `ffprobe -show_format -show_streams -print_format json` would say about `path`, as much
    of it as `ffmpeg -i` prints: the container, the duration, and each stream's type, codec, size
    and language. There's no ffprobe in the app, and yt-dlp asks it for the real duration before
    SponsorBlock cuts or chapters split a file, for the codecs before concatenating, and whether an
    HLS download needs its MPEG-TS fixed — all of which failed on the phone with "ffprobe not
    found" (worked on a PC, which has one)."""
    out = subprocess.run([executable, "-hide_banner", "-i", path], capture_output=True,
                         text=True, errors="replace", timeout=60, env=_ffmpeg_env()).stderr
    fmt = {}
    m = _INPUT_FORMAT_RE.search(out)
    if m:
        fmt["format_name"] = m.group(1)
    m = _DURATION_RE.search(out)
    if m:
        fmt["duration"] = str(int(m.group(1)) * 3600 + int(m.group(2)) * 60 + float(m.group(3)))
    streams = []
    for index, (language, kind, rest) in enumerate(_STREAM_LINE_RE.findall(out)):
        stream = {"index": index, "codec_type": kind.lower(), "codec_name": rest.split()[0].rstrip(",")}
        size = re.search(r"(\d{2,5})x(\d{2,5})", rest) if kind == "Video" else None
        if size:
            stream.update(width=int(size.group(1)), height=int(size.group(2)))
        if language:
            stream["tags"] = {"language": language}
        if "attached pic" in rest:
            stream["disposition"] = {"attached_pic": 1}
        streams.append(stream)
    return {"format": fmt, "streams": streams}


def _patch_ffprobe_fallback():
    """yt-dlp's get_metadata_object, answered from ffmpeg (_ffprobe_like) when there's no ffprobe
    beside it — it otherwise just raises "ffprobe not found"."""
    from yt_dlp.postprocessor.ffmpeg import FFmpegPostProcessor
    original = FFmpegPostProcessor.get_metadata_object

    def get_metadata_object(self, path, opts=[]):
        if self.probe_basename == "ffprobe" or not self.available:
            return original(self, path, opts)
        return _ffprobe_like(self.executable, path)

    FFmpegPostProcessor.get_metadata_object = get_metadata_object
