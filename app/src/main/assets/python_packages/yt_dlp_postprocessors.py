"""Custom yt-dlp PostProcessor / FFmpegPostProcessor subclasses and their direct helpers."""
import html
import json
import os
import re
import subprocess
from yt_dlp.postprocessor.common import PostProcessor
from yt_dlp.postprocessor.ffmpeg import FFmpegEmbedSubtitlePP, FFmpegPostProcessor, FFmpegSplitChaptersPP
from yt_dlp.postprocessor.modify_chapters import ModifyChaptersPP
from yt_dlp.postprocessor.sponsorblock import SponsorBlockPP
from yt_dlp.utils import ISO639Utils, PostProcessingError, prepend_extension
import custom_names
from comfort_events import event, uploaded_field
from yt_dlp_patches import _ffmpeg_env


def _subtitle_has_captions(path):
    """Whether a fetched subtitle file holds anything to embed. YouTube can serve a caption track
    that's only a header (seen: a 440-byte .vtt for "Me at the zoo"), which ffmpeg rejects with
    "Invalid data found when processing input". Text formats need at least one timed cue ("-->");
    other formats only need to be non-empty."""
    try:
        if not path or not os.path.isfile(path) or os.path.getsize(path) == 0:
            return False
        if path.rsplit(".", 1)[-1].lower() in ("vtt", "srt"):
            with open(path, encoding="utf-8", errors="ignore") as f:
                return "-->" in f.read()
        return True
    except OSError:
        return False


class _SafeEmbedSubtitlePP(FFmpegEmbedSubtitlePP):
    """yt-dlp's subtitle embedding, except subtitles can never cost the download itself. The stock
    step fails the whole download when ffmpeg can't read a subtitle file — reproduced live: the
    video and audio downloaded and merged fine, then an empty caption track turned it into an
    error. Tracks with nothing in them are left out before embedding, and if ffmpeg still fails,
    the video is kept without subtitles (a warning, not an error)."""

    def run(self, info):
        subtitles = info.get("requested_subtitles") or {}
        usable = {lang: sub for lang, sub in subtitles.items() if _subtitle_has_captions(sub.get("filepath"))}
        skipped = [lang for lang in subtitles if lang not in usable]
        if skipped:
            self.report_warning(f"Skipping subtitles with no captions in them: {', '.join(skipped)}")
        # An MKV gets them as SRT: ffmpeg stores WebVTT in Matroska as "D_WEBVTT/SUBTITLES", which
        # the app's player (Media3) and many others don't read — reproduced on the phone: both
        # embedded tracks were in the file, the viewer saw neither. MP4's mov_text is read fine.
        converted = []
        if info.get("ext") == "mkv":
            for lang, sub in list(usable.items()):
                path = sub.get("filepath")
                if not path or sub.get("ext") in ("srt", "ass", "ssa"):
                    continue
                srt = prepend_extension(path, "comfort", expected_real_ext=sub.get("ext")).rsplit(".", 1)[0] + ".srt"
                try:
                    self.run_ffmpeg(path, srt, ["-f", "srt"])
                except PostProcessingError as e:
                    self.report_warning(f"Couldn't convert the {lang} subtitles to SRT, embedding them as they are: {e}")
                    continue
                usable[lang] = {**sub, "filepath": srt, "ext": "srt"}
                converted.append(srt)
        info = {**info, "requested_subtitles": usable}
        try:
            files, info = super().run(info)
        except PostProcessingError as e:
            self.report_warning(f"Couldn't embed subtitles, keeping the video without them: {e}")
            files = []
        # The SRT copies are only for embedding: a saved subtitle file stays the site's own.
        for path in converted:
            if os.path.exists(path) and path not in files:
                try:
                    os.remove(path)
                except OSError:
                    pass
        return files, {**info, "requested_subtitles": subtitles}


def _is_short(info):
    """A YouTube Short: by its link, or yt-dlp's own media_type."""
    if info.get("media_type") == "short":
        return True
    return any("/shorts/" in (info.get(k) or "") for k in ("original_url", "webpage_url", "url"))


class _SponsorBlockSkippingShortsPP(SponsorBlockPP):
    """SponsorBlock, except for a Short: they have no sponsor segments, and the lookup was a
    second between each video of a list of Shorts. Swapped in for the stock instance in
    download()."""

    @classmethod
    def pp_key(cls):
        return "SponsorBlock"

    def run(self, info):
        if _is_short(info):
            self.to_screen("Skipping SponsorBlock: a Short has no sponsor segments")
            return [], info
        return super().run(info)


class _SafeModifyChaptersPP(ModifyChaptersPP):
    """ModifyChapters (SponsorBlock's cuts), except subtitles can never cost the download. The
    stock step cuts each subtitle file along with the video, and one it can't read fails the whole
    download after the video downloaded and merged fine (reproduced live: a .vtt, with an ffmpeg
    built before it had subtitle formats). Tracks with no captions are left out, and if a cut
    still fails, it's done again on the video alone: every file is cut to a temp copy and only
    renamed once all of them worked, so nothing has changed yet. Swapped in for the stock instance
    in download()."""

    @classmethod
    def pp_key(cls):
        return "ModifyChapters"

    def run(self, info):
        subtitles = info.get("requested_subtitles") or {}
        if not subtitles:
            return super().run(info)
        usable = {lang: s for lang, s in subtitles.items() if _subtitle_has_captions(s.get("filepath"))}
        try:
            # A copy: run() rewrites the chapters and duration before cutting.
            files, info = super().run({**info, "requested_subtitles": usable})
        except PostProcessingError as e:
            # Left uncut: a kept subtitle runs ahead of the video after each removed segment.
            self.report_warning(f"Couldn't cut the subtitles, cutting the video alone: {e}")
            files, info = super().run({**info, "requested_subtitles": None})
        info["requested_subtitles"] = subtitles
        return files, info


class _AudioLanguageTagPP(FFmpegPostProcessor):
    """Tags the audio with the language of the track that was downloaded. YouTube's dubbed tracks
    say "eng" in the file itself whatever they're in (seen: the German dub of a MrBeast Short), so
    a German download played as "English". A copy, no re-encode; failing only costs the tag."""

    def run(self, info):
        path = info.get("filepath")
        audio = next((f for f in info.get("requested_formats") or [] if f.get("acodec") not in (None, "none")), info)
        language = audio.get("language")
        if not path or not language or not os.path.isfile(path):
            return [], info
        code = ISO639Utils.short2long(language.split("-")[0]) or language
        temp = prepend_extension(path, "temp")
        try:
            self.run_ffmpeg(path, temp, ["-map", "0", "-c", "copy", "-metadata:s:a:0", f"language={code}"])
            os.replace(temp, path)
        except Exception as e:  # noqa: BLE001
            self.report_warning(f"Couldn't tag the audio language: {e}")
            if os.path.exists(temp):
                os.remove(temp)
        return [], info


_STREAM_RE = re.compile(r"Stream #\d+:\d+[^:]*: (Video|Audio): ([^\n]+)")


def _probe_media(executable, path):
    """The first real video stream and first audio stream of `path`, read from `ffmpeg -i`'s own
    stream listing (there's no ffprobe in the app): {"video": {"codec", "width", "height", "kbps"},
    "audio": {"codec", "kbps", "rate"}}, either None when absent. A cover image ("attached pic")
    isn't the video. Empty dict if ffmpeg couldn't be run at all."""
    try:
        out = subprocess.run([executable, "-hide_banner", "-i", path], capture_output=True,
                             text=True, errors="replace", timeout=60, env=_ffmpeg_env()).stderr
    except Exception:
        return {}
    result = {"video": None, "audio": None}
    for kind, rest in _STREAM_RE.findall(out):
        codec = rest.split()[0].rstrip(",")
        kbps = re.search(r"(\d+) kb/s", rest)
        kbps = int(kbps.group(1)) if kbps else None
        if kind == "Video" and result["video"] is None and "attached pic" not in rest:
            size = re.search(r"(\d{2,5})x(\d{2,5})", rest)
            result["video"] = {
                "codec": codec, "kbps": kbps,
                "width": int(size.group(1)) if size else None,
                "height": int(size.group(2)) if size else None,
            }
        elif kind == "Audio" and result["audio"] is None:
            rate = re.search(r"(\d+) Hz", rest)
            result["audio"] = {"codec": codec, "kbps": kbps, "rate": int(rate.group(1)) if rate else None}
    return result


def _has_subtitles(executable, path):
    """Whether `path` has a subtitle stream, from `ffmpeg -i`'s stream listing."""
    try:
        out = subprocess.run([executable, "-hide_banner", "-i", path], capture_output=True,
                             text=True, errors="replace", timeout=60, env=_ffmpeg_env()).stderr
    except Exception:
        return False
    return re.search(r"Stream #\d+:\d+[^:]*: Subtitle:", out) is not None


# Bitrate for re-encoded H.264 when the source's own isn't known, by the short side of the frame.
_H264_KBPS = ((240, 600), (360, 1200), (480, 2500), (720, 5000), (1080, 8000), (1440, 16000))


def _h264_args(video, spec="v:0"):
    """Output args encoding `spec` to H.264 on the phone's own hardware encoder (h264_mediacodec —
    there's no software H.264 encoder in the build). Its input has to be NV12 with both sides a
    multiple of 16: 1080-wide video (Instagram Reels) or a 480x854 frame fails with "Invalid
    argument" otherwise (tested on a Galaxy S24), so up to 15 pixels are cropped off each dimension
    (centred, so a few per edge). A bit more bitrate than
    the source had, since re-encoding already-compressed video loses some."""
    width, height = (video or {}).get("width"), (video or {}).get("height")
    short = min(width, height) if width and height else 1080
    table = next((kbps for side, kbps in _H264_KBPS if short <= side), 35000)
    src = (video or {}).get("kbps")
    kbps = int(min(max(src * 1.15, 400), table * 2)) if src else table
    return [f"-filter:{spec}", "crop=trunc(iw/16)*16:trunc(ih/16)*16", f"-c:{spec}", "h264_mediacodec",
            f"-b:{spec}", f"{kbps}k", f"-pix_fmt:{spec}", "nv12"]


def _audio_args(ext, audio, spec="a:0"):
    """Output args re-encoding `spec` into the codec that belongs in a `.ext` file: AAC for
    mp4/m4a, LAME VBR V0 for mp3, Opus for opus/ogg/webm, FLAC for flac, and in mkv the source's
    own kind (Opus stays Opus, anything else AAC). Lossy bitrates follow the source's, within limits."""
    codec = (audio or {}).get("codec")
    src = (audio or {}).get("kbps") or 0
    aac = [f"-c:{spec}", "aac", f"-b:{spec}", f"{min(max(src, 128), 320) if src else 192}k"]
    opus = [f"-c:{spec}", "libopus", f"-b:{spec}", f"{min(max(src, 96), 256) if src else 160}k"]
    if ext == "mp3":
        return [f"-c:{spec}", "libmp3lame", f"-q:{spec}", "0"]
    if ext in ("opus", "ogg", "oga", "webm"):
        return opus
    if ext == "flac":
        return [f"-c:{spec}", "flac"]
    if ext == "wav":
        return [f"-c:{spec}", "pcm_s16le"]
    if ext in ("mkv", "mka"):
        return opus if codec == "opus" else ([f"-c:{spec}", "flac"] if codec == "flac" else aac)
    return aac


def _loudnorm_filter(audio):
    """EBU R128 levelling to -16 LUFS (what streaming services aim for). loudnorm always outputs
    192 kHz, so it's resampled back to the source's own rate."""
    rate = (audio or {}).get("rate") or 48000
    return f"loudnorm=I=-16:TP=-1.5:LRA=11,aresample={rate}"


class _LocalTrimPP(FFmpegPostProcessor):
    """Trims the just-produced file to `ranges` (a list of (start, end) second tuples — see
    _parse_clip_range) and/or evens out its volume (`normalize`), replacing it in place at the same
    path. Multiple ranges are each cut to their own temp file, then joined with ffmpeg's concat
    demuxer (every segment has the same codecs, so the join itself is a plain copy).

    Cuts are re-encoded so they land exactly where asked: video to H.264 (_h264_args), audio to the
    file's own kind of codec (_audio_args), everything else (a cover image, subtitles) copied. An
    input-side -ss with re-encoding is frame-exact — ffmpeg decodes from the keyframe before and
    drops what comes before the start. If encoding fails (a .webm video: H.264 can't go in WebM),
    it falls back to a stream copy, which can only cut at keyframes — up to a few seconds off.

    Video downloads run this last, after metadata, thumbnail and subtitle embedding, so those are
    trimmed along with it. Audio downloads run it right after ExtractAudio, before tags and cover
    art are embedded: an Ogg/Opus cover is a tag ffmpeg can't write back, so a later re-encode
    would drop it."""

    def __init__(self, downloader, ranges, precise=True, normalize=False):
        super().__init__(downloader)
        self._ranges = ranges
        self._precise = precise
        self._normalize = normalize

    @classmethod
    def pp_key(cls):
        # The base implementation derives the key from cls.__name__[:-2], which for this class's
        # name yields "_LocalTrim" (leading underscore intact) — postprocessor_hook reports
        # d["postprocessor"] from this, and a mismatched key once left a successful trim reported as
        # "No downloadable content found". Explicit, so it doesn't depend on the Python name.
        return "LocalTrim"

    def _encode_opts(self, filepath, ext):
        media = _probe_media(self.executable, filepath)
        video, audio = media.get("video"), media.get("audio")
        if video and ext == "webm":
            return None
        if video:
            opts = ["-map", "0", "-c", "copy", *_h264_args(video)]
            if audio:
                opts += _audio_args(ext, audio)
            return opts
        if audio:
            opts = ["-map", "0:a:0", *_audio_args(ext, audio)]
            if self._normalize:
                opts += ["-filter:a:0", _loudnorm_filter(audio)]
            return opts
        return None

    def _cut(self, filepath, ranges, out_opts):
        base, ext = os.path.splitext(filepath)
        ext = ext.lstrip(".")
        has_subs = _has_subtitles(self.executable, filepath)
        segment_paths = []
        temp_paths = []
        try:
            for i, (start, end) in enumerate(ranges):
                seg_path = f"{base}.trimseg{i}.{ext}"
                seek_opts = []
                if start:
                    seek_opts += ["-ss", str(start)]
                if end != float("inf"):
                    seek_opts += ["-to", str(end)]
                if not has_subs:
                    # Input-side (ahead of -i, see real_run_ffmpeg): a fast seek, frame-exact when
                    # re-encoding, keyframe-aligned when copying.
                    self.real_run_ffmpeg([(filepath, seek_opts)], [(seg_path, list(out_opts))])
                    segment_paths.append(seg_path)
                    continue
                # Copied subtitle packets don't go through that seek: the cue before the start came
                # along and pulled the whole cut's start back with it (3.8-7 s of a 19 s video came
                # out 5.8 s long, the extra at its start). So the video and audio are cut as above
                # without the subtitles, the subtitles on their own with an output-side seek (only
                # packets are read, nothing decoded), and the two put back together.
                av_path = f"{base}.trimseg{i}.av.{ext}"
                subs_path = f"{base}.trimseg{i}.subs.{ext}"
                temp_paths += [av_path, subs_path]
                self.real_run_ffmpeg([(filepath, seek_opts)], [(av_path, [*out_opts, "-map", "-0:s"])])
                self.real_run_ffmpeg([(filepath, [])], [(subs_path, ["-map", "0:s", *seek_opts, "-c", "copy"])])
                self.real_run_ffmpeg(
                    [(av_path, []), (subs_path, [])],
                    [(seg_path, ["-map", "0", "-map", "1", "-c", "copy"])],
                )
                os.remove(av_path)
                os.remove(subs_path)
                segment_paths.append(seg_path)

            if len(segment_paths) == 1:
                result = segment_paths[0]
            else:
                concat_list_path = f"{base}.trimconcat.txt"
                temp_paths.append(concat_list_path)
                with open(concat_list_path, "w", encoding="utf-8") as f:
                    for seg_path, (start, end) in zip(segment_paths, ranges):
                        safe_seg = seg_path.replace("\r", "").replace("\n", "").replace("'", "'\\''")
                        f.write(f"file '{safe_seg}'\n")
                        # Each part's own length, not its file's: a subtitle shown past the cut's
                        # end makes the file longer, and the next part would start that much late.
                        if end != float("inf"):
                            f.write(f"duration {end - (start or 0):.3f}\n")
                result = f"{base}.trimmed.{ext}"
                temp_paths.append(result)
                self.real_run_ffmpeg(
                    [(concat_list_path, ["-f", "concat", "-safe", "0"])],
                    # stream_copy_opts maps every stream itself: another "-map 0" had the result
                    # carry each one twice.
                    [(result, list(self.stream_copy_opts(ext=ext)))],
                )
                os.remove(concat_list_path)
                for seg_path in segment_paths:
                    os.remove(seg_path)
                temp_paths.remove(result)
            # A start past the real end makes ffmpeg write a valid but empty file and exit 0 —
            # replacing the complete original with it would look like a plain success.
            if os.path.getsize(result) == 0:
                os.remove(result)
                raise PostProcessingError(
                    "Trim produced an empty file — the requested range is likely past the end of "
                    "the actual video"
                )
            return result
        except Exception:
            for seg_path in segment_paths + temp_paths:
                if os.path.exists(seg_path):
                    os.remove(seg_path)
            raise

    def run(self, info):
        filepath = info.get("filepath")
        if not filepath or not os.path.exists(filepath) or not (self._ranges or self._normalize):
            return [], info
        ext = os.path.splitext(filepath)[1].lstrip(".").lower()
        ranges = self._ranges or [(0, float("inf"))]

        out_opts = self._encode_opts(filepath, ext) if (self._precise or self._normalize) else None
        result = None
        if out_opts:
            try:
                result = self._cut(filepath, ranges, out_opts)
            except Exception as e:
                if not self._ranges:
                    self.report_warning(f"Couldn't even out the volume, keeping it as it was: {e}")
                    return [], info
                self.report_warning(f"Exact cut failed, cutting at the nearest keyframes instead: {e}")
        if result is None:
            if not self._ranges:
                return [], info
            result = self._cut(filepath, ranges, list(self.stream_copy_opts(ext=ext)))
        # Same path the file already had, so nothing downstream needs to know a trim happened.
        os.replace(result, filepath)
        return [], info


# Video codecs and audio codecs an .mp4 plays everywhere with.
_MP4_VIDEO = ("h264", "hevc")
_MP4_AUDIO = ("aac", "mp3")
# "ogv": Archive.org's and Wikimedia's Theora copies, which the phone can't play as they are.
_VIDEO_EXTS = ("mp4", "mkv", "webm", "mov", "m4v", "flv", "ts", "3gp", "avi", "ogv")


class _MkvRemuxPP(FFmpegPostProcessor):
    """Makes "MKV" (Settings › Video format) the type of every video, not only of one joined from
    separate video and audio (merge_output_format): a site's ready-made single file was kept as
    it came — a Twitch clip as .mp4, an Archive.org film as .ogv (found testing new sites). The
    streams are copied as they are, nothing is re-encoded, so it takes a second or two; MKV takes
    any codec. Subtitles go in as text (MKV can't hold MP4's own kind). Songs and pictures are
    left alone, and so is a file that can't be moved (it's kept as it came, with a warning).

    Runs first among the post-processors, as _Mp4ConvertPP does, so tags, cover and subtitles
    are written into the .mkv."""

    @classmethod
    def pp_key(cls):
        return "MkvRemux"

    def run(self, info):
        path = info.get("filepath")
        if not path or not os.path.exists(path):
            return [], info
        ext = os.path.splitext(path)[1].lstrip(".").lower()
        if ext == "mkv" or ext not in _VIDEO_EXTS:
            return [], info
        media = _probe_media(self.executable, path)
        if not media.get("video"):
            return [], info
        out_path = f"{os.path.splitext(path)[0]}.mkv"
        opts = ["-map", "0:v:0", "-map", "0:a?", "-map", "0:s?", "-c", "copy", "-c:s", "srt"]
        self.to_screen(f"Moving into MKV: {path}")
        try:
            self.real_run_ffmpeg([(path, [])], [(out_path, opts)])
        except Exception as e:
            if os.path.exists(out_path):
                os.remove(out_path)
            self.report_warning(f"Couldn't move into MKV, keeping the {ext.upper()} file: {e}")
            return [], info
        info["filepath"] = out_path
        info["ext"] = "mkv"
        return [path], info


class _Mp4ConvertPP(FFmpegPostProcessor):
    """Makes "MP4" mean an MP4 every player opens. yt-dlp's merge (merge_output_format "mp4/mkv")
    falls back to .mkv whenever the streams can't go in an MP4 as they are — VP9/AV1 video, Opus
    audio, often the only streams YouTube's higher resolutions and Instagram Reels have — and an AV1
    .mp4 still won't play on older phones. Here the video is re-encoded to H.264 (the phone's own
    hardware encoder, ~7x real time for 720p on a Galaxy S24) and the audio to AAC, each only when
    it isn't already one of those; whatever already fits is copied untouched.

    Runs first among the post-processors, before metadata/thumbnail/subtitle embedding, so those
    are written into the final .mp4 rather than the file that gets replaced."""

    @classmethod
    def pp_key(cls):
        return "Mp4Convert"

    def run(self, info):
        path = info.get("filepath")
        if not path or not os.path.exists(path):
            return [], info
        ext = os.path.splitext(path)[1].lstrip(".").lower()
        if ext not in _VIDEO_EXTS:
            return [], info
        media = _probe_media(self.executable, path)
        video, audio = media.get("video"), media.get("audio")
        if not video:
            return [], info
        video_ok = video["codec"] in _MP4_VIDEO
        audio_ok = audio is None or audio["codec"] in _MP4_AUDIO
        if ext == "mp4" and video_ok and audio_ok:
            return [], info

        opts = ["-map", "0:v:0", "-map", "0:a:0?"]
        if video_ok:
            opts += ["-c:v:0", "copy"] + (["-tag:v:0", "hvc1"] if video["codec"] == "hevc" else [])
        else:
            opts += _h264_args(video)
        if audio is not None:
            opts += ["-c:a:0", "copy"] if audio_ok else _audio_args("mp4", audio)

        base = os.path.splitext(path)[0]
        out_path = f"{base}.mp4" if ext != "mp4" else f"{base}.converted.mp4"
        self.to_screen(f"Converting to MP4: {path}")
        try:
            self.real_run_ffmpeg([(path, [])], [(out_path, opts)])
        except Exception as e:
            if os.path.exists(out_path):
                os.remove(out_path)
            self.report_warning(f"Couldn't convert to MP4, keeping the {ext.upper()} file: {e}")
            return [], info
        if ext == "mp4":
            os.replace(out_path, path)
            return [], info
        info["filepath"] = out_path
        info["ext"] = "mp4"
        return [path], info


_URL_RE = re.compile(r"https?://\S+")


# The one copy, shared by both wrappers (and matched by OldNames.shortId in the app).
short_id = custom_names.short_id



# Sites whose multi-video "playlists" are posts (see _playlist_name).
_POST_EXTRACTORS = {
    "Instagram", "Twitter", "TikTok", "Reddit", "Facebook", "Threads", "Bluesky", "Tumblr",
    "Pinterest", "Weibo", "VK",
}

def _playlist_name(info):
    """The name of the playlist [info] (one of its entries) came from: "Uploader - Title", the
    title alone, or the uploader alone, whichever exist; None for a single video (no playlist).
    The uploader isn't repeated when the title already starts with it (a channel's "Name - Videos")."""
    if info.get("playlist_index") is None:
        return None
    # A post with several videos (a carousel, a thread) also comes as a "playlist", named after
    # the post: those keep "Poster - caption", like a single one.
    if (info.get("extractor_key") or "") in _POST_EXTRACTORS:
        return None
    title = info.get("playlist_title") or info.get("playlist")
    if isinstance(title, str):
        title = title.strip() or None
    else:
        title = None
    # A playlist "titled" by its id is no title (some extractors set playlist to the id).
    if title and title == info.get("playlist_id"):
        title = None
    uploader = (info.get("playlist_uploader") or info.get("playlist_channel") or "").strip() or None
    if title and uploader and not title.lower().startswith(uploader.lower()):
        return f"{uploader} - {title}"
    return title or uploader

# Social post extractors where yt-dlp puts the full post caption in `description` while `title`
# is either a generic placeholder ("Video by <user>", "TikTok video #...") or truncated to ~100 chars.
# Reddit is excluded because its `title` is the real post title.
_CAPTION_FROM_DESCRIPTION_EXTRACTORS = _POST_EXTRACTORS - {"Reddit"}
_CAPTION_FROM_DESCRIPTION_SITES = {
    "instagram", "twitter", "x", "tiktok", "facebook", "threads", "bluesky", "bsky", "tumblr",
    "pinterest", "weibo", "vk",
}
_GENERIC_VIDEO_TITLE_RE = re.compile(r"^(video by |tiktok video #|instagram\b)", re.IGNORECASE)


def _caption(info):
    """The post's own words for the filename and the queue card: its title (or description when
    it has none — or description first on social post sites where yt-dlp truncates `title` or uses
    a placeholder like "Video by <user>"), without the poster's name in front, links or extra
    spaces. Empty when nothing's left: the name is then just the poster."""
    poster = str(info.get("uploader") or info.get("channel") or info.get("creator") or "").strip()
    extractor_key = str(info.get("extractor_key") or info.get("extractor") or "").split(":")[0]
    site = custom_names.site_of(info.get("webpage_url") or info.get("original_url"))
    raw_title = str(info.get("title") or "").strip()
    prefer_description = (
        extractor_key in _CAPTION_FROM_DESCRIPTION_EXTRACTORS
        or site in _CAPTION_FROM_DESCRIPTION_SITES
        or bool(_GENERIC_VIDEO_TITLE_RE.match(raw_title))
    )
    candidates = (info.get("description"), info.get("title")) if prefer_description else (info.get("title"), info.get("description"))
    for raw in candidates:
        text = re.sub(r"\s+", " ", _URL_RE.sub(" ", html.unescape(str(raw or "")))).strip()
        if poster and text.lower().startswith(poster.lower()):
            text = text[len(poster):]
        text = text.strip(" -–—|:·")
        # No letters or digits (a lone emoji) names nothing, and restricted filenames turn it to "_".
        if re.search(r"\w", text) and text.lower() != poster.lower():
            return text
    return ""


class _CaptionPP(PostProcessor):
    """Stores the default filename's "<poster> - <caption>" (or just the poster, or just the
    caption) as "comfort_name". One field, not a conditional " - " in the template: restricted
    filenames sanitize each field on its own and strip a separator at a field's edge. Runs
    pre_process, after the "- Topic" uploader cleanup, before the filename is worked out."""

    def __init__(self, downloader, trim=True, custom_format=None, site=None):
        super().__init__(downloader)
        self._trim = trim
        # Settings > Folders' filename format (gallery-dl's syntax), when the user set their own;
        # [site] is "{category}" when the caller knows better than the extractor (Spotify).
        self._custom_format = custom_format
        self._site = site

    def run(self, info):
        poster = str(info.get("uploader") or info.get("channel") or info.get("creator") or "").strip()
        raw_caption = _caption(info)
        caption = raw_caption
        if self._trim and len(caption.encode("utf-8")) > 150:
            caption = caption.encode("utf-8")[:150].decode("utf-8", "ignore").rstrip() + "…"
        info["comfort_name"] = " - ".join(p for p in (poster, caption) if p) or "Unknown"
        info["comfort_id"] = short_id(info.get("id"))
        if self._custom_format:
            # Custom formats control their own length (the capped default carries "[:150]" itself).
            info["comfort_custom_name"] = custom_names.render(self._custom_format, self._fields(info, poster, raw_caption)) \
                or f"{info['comfort_name']} [{info['comfort_id']}]"
        return [], info

    def _fields(self, info, poster, caption):
        """This video's details under gallery-dl's field names (the format's language), on top of
        yt-dlp's own (so "{duration}", "{upload_date}"... work as well)."""
        extractor = str(info.get("extractor") or info.get("extractor_key") or "").split(":")[0].lower()
        if not extractor or extractor == "generic":
            extractor = custom_names.site_of(info.get("webpage_url") or info.get("original_url"))
        fields = {k: v for k, v in info.items() if isinstance(v, (str, int, float)) or v is None}
        fields.update(
            category=self._site or extractor,
            subcategory="",
            poster_name=poster, author=poster, username=poster, uploader=poster,
            title=caption, content=caption,
            description=info.get("description") or "",
            id=info.get("id") or "", filename=info.get("id") or "",
            short_id=info.get("comfort_id") or "",
            num=1, count=1,
            date=info.get("upload_date") or "",
            extension=info.get("ext") or "",
        )
        return fields


# The streams a download picked, kept in its folder next to the partial files: a download stopped
# mid-file (paused, stepped aside for Start now, the schedule window closing) asks for the same
# ones when it starts again. No .json extension, so DownloadWorker's sidecar sweep doesn't save it.
_PICKED_FORMATS_FILE = ".comfort-formats"
_FORMAT_ID_RE = re.compile(r"[\w.-]+(\+[\w.-]+)*")


class _RememberFormatsPP(PostProcessor):
    """Writes each video's format_id ("137+140") to _PICKED_FORMATS_FILE just before its download
    starts. See _resume_format for why."""

    def __init__(self, downloader, download_dir):
        super().__init__(downloader)
        self._path = os.path.join(download_dir, _PICKED_FORMATS_FILE)

    def run(self, info):
        video_id, format_id = info.get("id"), info.get("format_id")
        if video_id and format_id:
            try:
                with open(self._path, encoding="utf-8") as f:
                    picked = json.load(f)
            except (OSError, ValueError):
                picked = {}
            picked[str(video_id)] = str(format_id)
            try:
                with open(self._path + ".tmp", "w", encoding="utf-8") as f:
                    json.dump(picked, f)
                os.replace(self._path + ".tmp", self._path)
            except OSError:
                pass
        return [], info


class _DropUnfinishedConversionPP(PostProcessor):
    """A download stopped while its file was being converted (WorkManager stopping it when the
    network blinks, say) is started again with the original still there, next to a half-written
    converted file: ffmpeg writes straight to the final name, and the original is only removed once
    the conversion has finished. With final_ext set (see download()), yt-dlp would take that half
    file for the finished download — so, just before it looks, a converted file whose original is
    still there is removed, and the conversion runs again from the whole original. A converted file
    on its own is the finished one, and is kept: no download again."""

    def __init__(self, downloader, final_ext):
        super().__init__(downloader)
        self._final_ext = final_ext

    def run(self, info):
        name, ext = info.get("_filename"), info.get("ext")
        if name and ext and ext != self._final_ext:
            base = os.path.splitext(name)[0]
            original, converted = f"{base}.{ext}", f"{base}.{self._final_ext}"
            if os.path.isfile(original) and os.path.isfile(converted):
                try:
                    os.remove(converted)
                except OSError:
                    pass
        return [], info


class _FinalFilePP(PostProcessor):
    """Reports the download's real final file to `callback` once every other requested
    postprocessor (whichever combination of ExtractAudio/EmbedThumbnail/Metadata/EmbedSubtitle/
    LocalTrim custom_pp_keys ends up representing) has actually finished — added last, after
    _LocalTrimPP itself, so it's genuinely the last thing to run.

    This exists because postprocessor_hook (yt-dlp's own progress_hooks-style mechanism for
    postprocessors) can't be trusted for this: PostProcessorMetaClass.run_wrapper (postprocessor/
    common.py) snapshots info_dict *before* calling the postprocessor's own run(), then fires the
    'finished' hook event with that same pre-run snapshot — so for any postprocessor that renames
    its own output (ExtractAudio: source.mp4 -> source.m4a; the others all modify their file in
    place, which is why this went unnoticed until audio-only downloads existed), the 'finished'
    event always reports the *previous*, about-to-be-deleted filename. Reproduced live: a YouTube
    Music audio-only download reported the original .mp4 — which yt-dlp's own cleanup deletes
    immediately after producing the real .m4a — leaving DownloadWorker nothing to find on disk
    ("No downloadable content found at this link", despite the .m4a existing the whole time).

    A real PostProcessor's own run() has no such snapshot problem: by the time THIS one's run()
    is called, every prior postprocessor in the chain has already returned its own updated info
    dict (see YoutubeDL.run_pp/run_all_pps, which thread the return value from each postprocessor
    into the next) — so info['filepath'] here is always the true, currently-real final path."""

    def __init__(self, downloader, callback, override_title=None, override_artist=None, source_url=None):
        super().__init__(downloader)
        self._callback = callback
        self._override_title = override_title
        self._override_artist = override_artist
        self._source_url = source_url

    def run(self, info):
        parts = info.get("__comfort_parts")
        if parts:
            # Split by chapter (_SplitChaptersPP): each part is a file of its own, and the full one
            # is gone. No title override: every part would get the same title.
            for path in parts:
                self._callback(event("file", path=os.path.abspath(path), **uploaded_field(info)))
            return [], info
        filepath = info.get("filepath")
        if filepath:
            # Applied here — after every other postprocessor (ExtractAudio/EmbedThumbnail/
            # Metadata/...) has already finished, same reasoning as this whole class's own doc
            # comment above, and the identical ordering fix spotify_wrapper.py's own retag needed
            # this session: DownloadWorker's actualCallback moves/deletes the staging file the
            # moment it receives this callback's own path line, synchronously — retagging has to
            # happen before that line fires, not after.
            if self._override_title or self._override_artist:
                _apply_title_artist_override(filepath, self._override_title, self._override_artist)
            self._callback(event("file", path=os.path.abspath(filepath), **uploaded_field(info)))
        return [], info


class _SplitChaptersPP(FFmpegSplitChaptersPP):
    """yt-dlp's --split-chapters, with the full file then dropped: the chapters are what was asked
    for. A video with fewer than two chapters is kept whole (one "chapter" would just be a copy).
    The parts are left in info for _FinalFilePP to report, in place of the full file."""

    @classmethod
    def pp_key(cls):
        return "SplitChapters"

    # Containers with no room for a picture stream: an audio download's embedded cover shows up in
    # ffmpeg as a second (video) stream, and copying it ("-map 0") failed every part with
    # "Unsupported codec id in stream 1" — so for these only the audio is copied, and the cover is
    # then copied over as the tag these formats keep it in (_copy_cover_tag).
    _AUDIO_ONLY_EXTS = ("opus", "ogg", "oga", "webm", "weba")

    def stream_copy_opts(self, copy=True, *, ext=None):
        opts = list(FFmpegSplitChaptersPP.stream_copy_opts(copy, ext=ext))
        if self._audio_only_copy:
            opts[1] = "0:a"
        return opts

    def run(self, info):
        self._audio_only_copy = (
            os.path.splitext(info.get("filepath") or "")[1].lstrip(".").lower() in self._AUDIO_ONLY_EXTS
            and info.get("vcodec") in (None, "none")  # a .webm can be a video
        )
        files, info = super().run(info)
        parts = [c["filepath"] for c in (info.get("chapters") or [])
                 if c.get("filepath") and os.path.isfile(c["filepath"])]
        if self._audio_only_copy:
            self._copy_cover_tag(info.get("filepath"), parts)
        if len(parts) < 2:
            for path in parts:
                if path != info.get("filepath"):
                    os.remove(path)
            return files, info
        info["__comfort_parts"] = parts
        return files + [info["filepath"]], info

    @staticmethod
    def _copy_cover_tag(source, parts):
        """The full file's embedded cover (Ogg/Opus keep it as a METADATA_BLOCK_PICTURE tag, which
        the audio-only copy above doesn't carry) onto each part. Best-effort: a part without it
        just has no cover."""
        try:
            import mutagen
            pictures = (mutagen.File(source) or {}).get("metadata_block_picture")
            if not pictures:
                return
            for path in parts:
                part = mutagen.File(path)
                if part is not None and part.tags is not None:
                    part["metadata_block_picture"] = pictures
                    part.save()
        except Exception:  # noqa: BLE001
            pass


def _apply_title_artist_override(filepath, title, artist):
    """The download preview sheet's own editable title/artist (SongPreviewCard) — overrides
    whatever the source itself reported, the same way spotify_wrapper.py's own
    _retag_with_spotify_metadata overrides a matched YouTube video's tags with Spotify's real
    ones. Text tags only (no cover art — EmbedThumbnail, earlier in the postprocessor chain,
    already handled that); silently no-ops on a format mutagen's "easy" interface can't open,
    same tolerance every other optional metadata step in this app's audio pipeline already has."""
    try:
        import mutagen
        audio = mutagen.File(filepath, easy=True)
        if audio is not None:
            if title:
                audio["title"] = title
            if artist:
                audio["artist"] = artist
            audio.save()
    except Exception:
        pass
