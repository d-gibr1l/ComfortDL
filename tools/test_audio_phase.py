"""Offline check of yt_dlp_wrapper.py's _is_audio_only_format: what decides whether the queue card
says "Extracting audio" (the [phase] event) and whether an audio-only download's size is hidden.

A missing vcodec means "unknown" in yt-dlp, not "no video". Reading it as "none" labelled a plain
RedGifs mp4 "Extracting audio" for its whole download (2026-12-07). The format dicts below have
the same fields yt-dlp's extractors produce for these sites.

Needs yt-dlp importable by the Python that runs this (`pip install -U yt-dlp`). No network.

    python -B tools/test_audio_phase.py
"""
import os
import sys
import unittest

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main",
                                "assets", "python_packages"))
from yt_dlp_wrapper import _is_audio_only_format  # noqa: E402


class AudioOnlyFormat(unittest.TestCase):
    def assertVideo(self, fmt):
        self.assertFalse(_is_audio_only_format(fmt), fmt)

    def assertAudio(self, fmt):
        self.assertTrue(_is_audio_only_format(fmt), fmt)

    def test_unknown_codec_with_picture_is_video(self):
        # RedGifs (yt-dlp's _parse_gif_data): url, format_id, width, height, quality — no codecs.
        self.assertVideo({"format_id": "sd", "ext": "mp4", "width": 270, "height": 480})
        self.assertVideo({"format_id": "hd", "ext": "mp4", "width": 608, "height": 1080})
        # A direct link that only got an fps from the manifest.
        self.assertVideo({"ext": "mp4", "fps": 30})
        # A .webm can be either; a width settles it.
        self.assertVideo({"ext": "webm", "width": 640})

    def test_nothing_known_defaults_to_video(self):
        # A generic direct mp4 link: yt-dlp knows only the extension.
        self.assertVideo({"ext": "mp4"})
        self.assertVideo({"ext": "webm"})
        self.assertVideo({})

    def test_explicit_codecs_win(self):
        # YouTube's split DASH formats.
        self.assertAudio({"format_id": "140", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2"})
        self.assertAudio({"format_id": "251", "ext": "webm", "vcodec": "none", "acodec": "opus"})
        self.assertAudio({"format_id": "233", "ext": "mp4", "vcodec": "none"})  # HLS audio in .mp4
        self.assertVideo({"format_id": "137", "ext": "mp4", "vcodec": "avc1.640028", "height": 1080})
        self.assertVideo({"vcodec": "h264"})

    def test_unknown_codec_audio_hints(self):
        # A direct .mp3/.m4a link, or a site that leaves vcodec out of its audio formats.
        for ext in ("mp3", "m4a", "opus", "ogg", "flac", "aac", "wav", "weba"):
            self.assertAudio({"ext": ext})
        self.assertAudio({"resolution": "audio only"})
        self.assertAudio({"acodec": "opus", "abr": 128})
        # An audio bitrate *and* a video bitrate: a muxed stream.
        self.assertVideo({"acodec": "aac", "abr": 128, "vbr": 900})


if __name__ == "__main__":
    unittest.main()
