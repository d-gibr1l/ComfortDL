"""Offline regression checks for lyrics.py text cleaning when embedding and writing .lrc sidecars.

Enhanced LRC word/syllable timestamps (<mm:ss.xx>), duet/voice markers (<R>, <v1:>), and metadata
header tags ([ar:...], [ti:...], [by:...]) must be stripped before writing standard line-synced LRC
or plain lyrics.

    python -B tools/test_lyrics_clean.py
"""
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main",
                                "assets", "python_packages"))
import lyrics  # noqa: E402


class LyricsCleanTest(unittest.TestCase):
    def _run_add_lyrics(self, hit, mode="synced", write_lrc=True, strip_enhanced=False):
        captured = {"embedded": None, "lrc_text": None, "result": None}
        with tempfile.TemporaryDirectory() as tmp:
            audio_path = os.path.join(tmp, "Habits.m4a")
            with open(audio_path, "wb") as f:
                f.write(b"fake-audio")
            cache_path = os.path.join(tmp, "cache.json")
            payload = {"trackName": "Habits", "duration": 180}
            payload.update(hit)
            with open(cache_path, "w", encoding="utf-8") as f:
                json.dump(payload, f)

            def fake_embed(_path, text):
                captured["embedded"] = text

            with mock.patch.object(lyrics, "_tags", return_value=("Habits", "Genevieve Stokes", None, 180)), \
                    mock.patch.object(lyrics, "_embed", side_effect=fake_embed), \
                    mock.patch.object(lyrics, "_lookup", side_effect=AssertionError("unexpected network lookup")):
                captured["result"] = lyrics.add_lyrics(
                    audio_path,
                    mode=mode,
                    write_lrc=write_lrc,
                    cache=cache_path,
                    strip_enhanced=strip_enhanced,
                )

            lrc_path = os.path.splitext(audio_path)[0] + ".lrc"
            if os.path.isfile(lrc_path):
                with open(lrc_path, encoding="utf-8") as f:
                    captured["lrc_text"] = f.read().strip()
        return captured

    def test_synced_mode_preserves_enhanced_tags_by_default(self):
        raw = "\n".join([
            "[ar:Genevieve Stokes]",
            "[ti:Habits]",
            "[by:LRCLIB]",
            "[00:02.27]<00:02.27>Habits <00:03.05>I'm <00:03.39>try<00:03.43>ing",
            "[00:06.64]<R><00:06.64>Lovers <00:08.49>ad<00:08.75>mit",
        ])
        expected = "\n".join([
            "[00:02.27]<00:02.27>Habits <00:03.05>I'm <00:03.39>try<00:03.43>ing",
            "[00:06.64]<R><00:06.64>Lovers <00:08.49>ad<00:08.75>mit",
        ])

        out = self._run_add_lyrics({"syncedLyrics": raw, "plainLyrics": ""}, mode="synced", write_lrc=True)

        self.assertEqual(out["result"], {"lyrics": "synced", "lrc": True})
        self.assertEqual(out["embedded"], expected)
        self.assertEqual(out["lrc_text"], expected)

    def test_synced_mode_shifts_both_line_and_word_stamps_with_offset(self):
        raw = "[offset:+1500]\n[00:05.00]<00:05.00>Line <00:05.50>one\n[00:01.00]<00:01.20>Clamped"
        expected = "[00:03.50]<00:03.50>Line <00:04.00>one\n[00:00.00]<00:00.00>Clamped"

        out = self._run_add_lyrics({"syncedLyrics": raw, "plainLyrics": ""}, mode="synced", write_lrc=True)

        self.assertEqual(out["result"], {"lyrics": "synced", "lrc": True})
        self.assertEqual(out["embedded"], expected)
        self.assertEqual(out["lrc_text"], expected)

    def test_synced_mode_strips_enhanced_stamps_headers_and_voice_tags_when_enabled(self):
        raw = "\n".join([
            "[ar:Genevieve Stokes]",
            "[ti:Habits]",
            "[by:LRCLIB]",
            "[re:Comfort]",
            "[ve:1.0]",
            "[00:02.27]<00:02.27>Habits <00:03.05>I'm <00:03.39>try<00:03.43>ing <00:06.18>it <00:06.20>",
            "[00:06.64]<R><00:06.64>Lovers <00:08.49>ad<00:08.75>mit",
            "[00:14.33]<00:14.33>",
            "[00:05.00][00:20.00]<00:05.00>chorus <00:06.00>line<00:07.00>",
        ])
        expected = "\n".join([
            "[00:02.27]Habits I'm trying it",
            "[00:06.64]Lovers admit",
            "[00:14.33]",
            "[00:05.00][00:20.00]chorus line",
        ])

        out = self._run_add_lyrics(
            {"syncedLyrics": raw, "plainLyrics": ""},
            mode="synced",
            write_lrc=True,
            strip_enhanced=True,
        )

        self.assertEqual(out["result"], {"lyrics": "synced", "lrc": True})
        self.assertEqual(out["embedded"], expected)
        self.assertEqual(out["lrc_text"], expected)

    def test_section_headers_like_chorus_artist_are_preserved(self):
        raw = "\n".join([
            "[ar:Artist Name]",
            "[ti:Song Title]",
            "[Chorus: Artist]",
            "Singing the chorus",
            "",
            "[Verse 1: Guest]",
            "Another line",
        ])
        expected = "\n".join([
            "[Chorus: Artist]",
            "Singing the chorus",
            "",
            "[Verse 1: Guest]",
            "Another line",
        ])

        plain_out = self._run_add_lyrics({"syncedLyrics": "", "plainLyrics": raw}, mode="plain", write_lrc=False)
        self.assertEqual(plain_out["embedded"], expected)

        synced_out = self._run_add_lyrics({"syncedLyrics": raw, "plainLyrics": ""}, mode="synced", write_lrc=True)
        self.assertEqual(synced_out["embedded"], expected)

    def test_plain_mode_strips_headers_timestamps_and_voice_tags(self):
        raw = "\n".join([
            "[ar:Genevieve Stokes]",
            "[ti:Habits]",
            "[00:02.27]<R><00:02.27>Habits <00:03.05>I'm <00:03.39>try<00:03.43>ing",
            "",
            "[00:06.64]<v1:>Lovers ad<00:08.75>mit",
        ])
        expected = "\n".join([
            "Habits I'm trying",
            "",
            "Lovers admit",
        ])

        out = self._run_add_lyrics({"syncedLyrics": "", "plainLyrics": raw}, mode="plain", write_lrc=True)

        self.assertEqual(out["result"], {"lyrics": "plain", "lrc": False})
        self.assertEqual(out["embedded"], expected)
        self.assertIsNone(out["lrc_text"])

    def test_synced_mode_falls_back_to_cleaned_plain_when_synced_empty(self):
        raw_plain = "\n".join([
            "[ti:Habits]",
            "[00:02.27]<R><00:02.27>Habits <00:03.05>I'm <00:03.39>try<00:03.43>ing",
            "",
            "[00:06.64]<v1:>Lovers ad<00:08.75>mit",
        ])
        expected = "\n".join([
            "Habits I'm trying",
            "",
            "Lovers admit",
        ])

        out = self._run_add_lyrics({"syncedLyrics": "", "plainLyrics": raw_plain}, mode="synced", write_lrc=True)

        self.assertEqual(out["result"], {"lyrics": "plain", "lrc": False})
        self.assertEqual(out["embedded"], expected)
        self.assertIsNone(out["lrc_text"])

    def test_bare_instrumental_break_is_preserved(self):
        out = self._run_add_lyrics({"syncedLyrics": "[00:14.33]", "plainLyrics": ""}, mode="synced", write_lrc=True)

        self.assertEqual(out["result"], {"lyrics": "synced", "lrc": True})
        self.assertEqual(out["embedded"], "[00:14.33]")
        self.assertEqual(out["lrc_text"], "[00:14.33]")

    def test_untimed_lines_with_inline_tags_collapse_extra_spaces(self):
        raw_plain = "\n".join([
            "<R><00:02.27>Habits   <00:03.05>I'm   <v1:>trying  ",
            "Lovers  <00:08.49>ad<00:08.75>mit   now",
        ])
        expected = "\n".join([
            "Habits I'm trying",
            "Lovers admit now",
        ])

        out = self._run_add_lyrics({"syncedLyrics": "", "plainLyrics": raw_plain}, mode="plain", write_lrc=False)

        self.assertEqual(out["result"], {"lyrics": "plain", "lrc": False})
        self.assertEqual(out["embedded"], expected)

    def test_synced_mode_applies_positive_offset_header_and_removes_it(self):
        raw = "[offset:+1500]\n[00:05.00]Line one\n[00:01.00]Clamped"
        expected = "[00:03.50]Line one\n[00:00.00]Clamped"

        out = self._run_add_lyrics({"syncedLyrics": raw, "plainLyrics": ""}, mode="synced", write_lrc=True)

        self.assertEqual(out["result"], {"lyrics": "synced", "lrc": True})
        self.assertEqual(out["embedded"], expected)
        self.assertEqual(out["lrc_text"], expected)

    def test_synced_mode_applies_negative_offset_header_and_removes_it(self):
        raw = "[offset:-2000]\n[00:02.27]Habits\n[00:06.64]Lovers"
        expected = "[00:04.27]Habits\n[00:08.64]Lovers"

        out = self._run_add_lyrics({"syncedLyrics": raw, "plainLyrics": ""}, mode="synced", write_lrc=True)

        self.assertEqual(out["result"], {"lyrics": "synced", "lrc": True})
        self.assertEqual(out["embedded"], expected)
        self.assertEqual(out["lrc_text"], expected)


if __name__ == "__main__":
    unittest.main()
