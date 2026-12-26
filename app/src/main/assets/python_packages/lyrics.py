"""Adds lyrics to a downloaded song: looks the song up on LRCLIB (lrclib.net — free, no key) by
the artist, title, album and length already in its tags, and embeds what it finds.

    lyrics.py <path> <synced|plain> <write_lrc 0|1> [title] [artist] [fallback_title] [fallback_artist] [seconds]

"synced" prefers time-stamped LRC lyrics (players that understand them scroll along with the
song; the rest show the text with its [mm:ss.xx] stamps) and falls back to plain text; "plain"
embeds plain text only. With write_lrc, synced mode also saves them to <song>.lrc beside the file, for
players that only read sidecars. title/artist override the tags (the preview sheet's edits);
the fallbacks and seconds stand in for tags the file doesn't have or can't hold — a .webm song
(some Spotify tracks), whose lyrics can only go in the .lrc file.

    lyrics.py --fetch <cache.json> <title> <artist> [album]

looks the song up before it has finished downloading (from what the app already knows of it) and
leaves LRCLIB's answer in cache.json; a later run given that cache (its 9th argument) uses it when
it fits the downloaded song (its title, and length within 3 s), else looks again.

Prints one JSON line: {"lyrics": "synced" | "plain" | "none" | "instrumental", "lrc": bool}.
Never fails the download: no network, no match or an unreadable file just prints "none"."""

import json
import os
import re
import ssl
import sys
import urllib.parse
import urllib.request

import net_resilience  # its urlopen: through the job's proxy, a SOCKS one included

_CACERT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "cacert.pem")
_UA = "Comfort (https://github.com/d-gibr1l/ComfortDL)"


def _tags(path):
    """(title, artist, album, seconds) from the file's own tags; any of them may be None."""
    import mutagen
    try:
        audio = mutagen.File(path, easy=True)
    except Exception:
        audio = None
    if audio is None:
        return None, None, None, None
    def first(key):
        v = audio.get(key) if audio.tags is not None else None
        return (v[0] if isinstance(v, list) and v else v) or None
    seconds = getattr(audio.info, "length", None)
    return first("title"), first("artist"), first("album"), (round(seconds) if seconds else None)


_SSL_CTX_UNSET = object()
_SSL_CTX = _SSL_CTX_UNSET


def _ssl_ctx():
    global _SSL_CTX
    if _SSL_CTX is _SSL_CTX_UNSET:
        _SSL_CTX = ssl.create_default_context(cafile=_CACERT) if os.path.exists(_CACERT) else None
    return _SSL_CTX


def _get(url):
    req = urllib.request.Request(url, headers={"User-Agent": _UA})
    try:
        with net_resilience.urlopen(req, timeout=10, context=_ssl_ctx()) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def _artists(artist):
    """The tag as given, then just the first artist: YouTube Music tags every credited artist
    ("Djo, Joe Keery"), LRCLIB files the song under the main one."""
    first = re.split(r",|;| & | feat\.? | ft\.? | x ", artist, maxsplit=1, flags=re.I)[0].strip()
    return [artist] if not first or first == artist else [artist, first]


# A release note in brackets or after a dash: "Her Majesty (Remastered 2009)", "Song - Radio Edit".
# LRCLIB files the song without it, and its search finds nothing with it (seen: zero results).
_RELEASE_NOTE = re.compile(
    r"\s*(?:[(\[][^)\]]*\b(?:remaster(?:ed)?|mono|stereo|version|edit|mix|live|bonus|deluxe|anniversary)\b[^)\]]*[)\]]"
    r"|\s-\s.*\b(?:remaster(?:ed)?|mono|stereo|version|edit|mix|live|bonus)\b.*)\s*$",
    re.I,
)


def _titles(title):
    """The title as given, then without a trailing release note."""
    bare = title
    while True:
        stripped = _RELEASE_NOTE.sub("", bare).strip()
        if stripped == bare or not stripped:
            break
        bare = stripped
    return [title] if bare == title else [title, bare]


def _lookup(title, artist, album, seconds):
    for name in _artists(artist):
        for t in _titles(title):
            # A failed request (LRCLIB answers 503 at times) moves on to the next title, it doesn't
            # end the lookup.
            try:
                hit = _lookup_one(t, name, album, seconds)
            except Exception:
                continue
            if hit:
                return hit
    return None


def _lookup_one(title, artist, album, seconds):
    """LRCLIB's exact match first (it wants the length within a couple of seconds), then its search
    for the closest-length result — titles on YouTube rarely match a release exactly."""
    params = {"track_name": title, "artist_name": artist}
    if album:
        params["album_name"] = album
    if seconds:
        params["duration"] = seconds
    hit = _get("https://lrclib.net/api/get?" + urllib.parse.urlencode(params))
    if hit and (hit.get("syncedLyrics") or hit.get("plainLyrics") or hit.get("instrumental")):
        return hit
    results = _get("https://lrclib.net/api/search?" + urllib.parse.urlencode(
        {"track_name": title, "artist_name": artist})) or []
    results = [r for r in results if r.get("syncedLyrics") or r.get("plainLyrics")]
    if seconds:
        results = [r for r in results if abs((r.get("duration") or 0) - seconds) <= 3]
        results.sort(key=lambda r: (not r.get("syncedLyrics"), abs((r.get("duration") or 0) - seconds)))
    return results[0] if results else None


def _embed(path, text):
    ext = os.path.splitext(path)[1].lower()
    if ext in (".m4a", ".mp4", ".m4b", ".aac"):
        from mutagen.mp4 import MP4
        audio = MP4(path)
        if audio.tags is None:
            audio.add_tags()
        audio.tags["\xa9lyr"] = [text]
        audio.save()
    elif ext == ".mp3":
        from mutagen.id3 import ID3, USLT, ID3NoHeaderError
        try:
            tags = ID3(path)
        except ID3NoHeaderError:
            tags = ID3()
        tags.delall("USLT")
        # "und" (undetermined): LRCLIB doesn't say what language the lyrics are in.
        tags.add(USLT(encoding=3, lang="und", desc="", text=text))
        tags.save(path)
    else:
        # FLAC, Ogg/Opus and the like: Vorbis comments, where players read LYRICS.
        import mutagen
        audio = mutagen.File(path)
        if audio is None:
            raise ValueError("unsupported")
        if audio.tags is None:
            audio.add_tags()
        audio.tags["LYRICS"] = text
        audio.save()


def _norm(s):
    return re.sub(r"[^\w]+", " ", (s or "").lower()).strip()


def _cached(cache, title, seconds):
    """The early lookup's answer, if it's this song: its title in the song's title (or the other
    way round), and its length within 3 s of the file's."""
    if not cache or not os.path.isfile(cache):
        return None
    try:
        with open(cache, encoding="utf-8") as f:
            hit = json.load(f)
    except Exception:
        return None
    if not hit or not (hit.get("syncedLyrics") or hit.get("plainLyrics") or hit.get("instrumental")):
        return None
    a, b = _norm(hit.get("trackName")), _norm(title)
    if not a or not b or (a not in b and b not in a):
        return None
    if seconds and hit.get("duration") and abs(hit["duration"] - seconds) > 3:
        return None
    return hit


def fetch(cache, title, artist, album=None):
    """The early lookup: LRCLIB's answer for what's known of the song, into [cache]."""
    hit = None
    try:
        hit = _lookup(title, artist, album, None)
    except Exception:
        pass
    try:
        with open(cache, "w", encoding="utf-8") as f:
            json.dump(hit or {}, f)
    except Exception:
        pass


_LINE_STAMPS_RE = re.compile(r"^(\s*(?:\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\])+)(.*)$")
_ANY_LINE_STAMP_RE = re.compile(r"\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]")
_WORD_STAMP_RE = re.compile(r"<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>")
_ANY_WORD_STAMP_RE = re.compile(r"<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>")
_VOICE_TAG_RE = re.compile(r"<(?:R|L|D|v\d*:?)>", re.IGNORECASE)
_META_HEADER_RE = re.compile(
    r"^\s*\[(?:ar|ti|al|au|lr|length|by|offset|re|tool|ve|la|id|#)\s*:.*\]\s*$",
    re.IGNORECASE,
)
_OFFSET_HEADER_RE = re.compile(r"^\s*\[offset:\s*([+-]?\d+)\s*\]\s*$", re.IGNORECASE)


def _shift_stamp_ms(match, offset_ms, open_ch="[", close_ch="]"):
    m, s, frac = match.group(1), match.group(2), match.group(3) or ""
    if len(frac) == 0:
        frac_ms = 0
    elif len(frac) == 1:
        frac_ms = int(frac) * 100
    elif len(frac) == 2:
        frac_ms = int(frac) * 10
    else:
        frac_ms = int(frac)
    old_ms = int(m) * 60000 + int(s) * 1000 + frac_ms
    new_ms = max(0, old_ms - offset_ms)
    mm = new_ms // 60000
    ss = (new_ms % 60000) // 1000
    cc = (new_ms % 1000) // 10
    return f"{open_ch}{mm:02d}:{ss:02d}.{cc:02d}{close_ch}"


def _clean_line_body(body):
    body = _WORD_STAMP_RE.sub("", body)
    body = _VOICE_TAG_RE.sub("", body)
    return re.sub(r" {2,}", " ", body).strip()


def _clean_synced_lrc(text, strip_enhanced=False):
    """Apply [offset:] headers and drop known LRC metadata headers.

    When strip_enhanced is False (default), inline word timestamps (<mm:ss.xx>) and duet/voice
    markers (<R>, etc.) are preserved and word timestamps are shifted by [offset:] alongside
    line timestamps. When strip_enhanced is True, those enhanced markers are removed.
    """
    if not text:
        return ""
    raw_lines = text.splitlines()
    offset_ms = 0
    for raw in raw_lines:
        om = _OFFSET_HEADER_RE.match(raw)
        if om:
            offset_ms += int(om.group(1))
    lines = []
    for raw in raw_lines:
        m = _LINE_STAMPS_RE.match(raw)
        if m:
            stamps = m.group(1).lstrip()
            if offset_ms != 0:
                stamps = _ANY_LINE_STAMP_RE.sub(lambda sm: _shift_stamp_ms(sm, offset_ms), stamps)
            raw_body = m.group(2)
            if strip_enhanced:
                body = _clean_line_body(raw_body)
            else:
                body = raw_body.strip()
                if offset_ms != 0:
                    body = _ANY_WORD_STAMP_RE.sub(
                        lambda wm: _shift_stamp_ms(wm, offset_ms, "<", ">"),
                        body,
                    )
            lines.append(stamps + body)
            continue
        if _META_HEADER_RE.match(raw):
            continue
        cleaned = _clean_line_body(raw) if strip_enhanced else raw.strip()
        if cleaned:
            lines.append(cleaned)
        elif lines and lines[-1] != "":
            lines.append("")
    while lines and lines[-1] == "":
        lines.pop()
    return "\n".join(lines)


def _clean_plain_lyrics(text):
    """Strip metadata headers, line/word timestamps, and voice tags, keeping single stanza breaks."""
    if not text:
        return ""
    lines = []
    for raw in text.splitlines():
        if _META_HEADER_RE.match(raw):
            continue
        cleaned = _clean_line_body(_ANY_LINE_STAMP_RE.sub("", raw))
        if cleaned:
            lines.append(cleaned)
        elif lines and lines[-1] != "":
            lines.append("")
    while lines and lines[-1] == "":
        lines.pop()
    return "\n".join(lines)


def add_lyrics(path, mode="synced", write_lrc=True, title=None, artist=None,
               fallback_title=None, fallback_artist=None, fallback_seconds=None, cache=None,
               strip_enhanced=False):
    result = {"lyrics": "none", "lrc": False}
    try:
        t, a, album, seconds = _tags(path)
        title, artist = title or t or fallback_title, artist or a or fallback_artist
        seconds = seconds or fallback_seconds
        if not title or not artist:
            return result
        hit = _cached(cache, title, seconds) or _lookup(title, artist, album, seconds)
        if not hit:
            return result
        if hit.get("instrumental") and not hit.get("plainLyrics"):
            result["lyrics"] = "instrumental"
            return result
        synced = _clean_synced_lrc(hit.get("syncedLyrics") or "", strip_enhanced=strip_enhanced)
        plain = _clean_plain_lyrics(hit.get("plainLyrics") or "")
        text, kind = (synced, "synced") if mode == "synced" and synced else (plain, "plain")
        if not text:
            return result
        try:
            _embed(path, text)
            embedded = True
        except Exception:
            embedded = False  # a container mutagen can't tag (.webm): the .lrc file is all there is
        # Synced lyrics go to the .lrc in synced mode; a file that couldn't take them gets
        # whatever was found.
        lrc_text = synced if kind == "synced" else (None if embedded else text)
        if write_lrc and lrc_text:
            with open(os.path.splitext(path)[0] + ".lrc", "w", encoding="utf-8") as f:
                f.write(lrc_text + "\n")
            result["lrc"] = True
        if embedded or result["lrc"]:
            result["lyrics"] = kind
    except Exception:
        pass
    return result


if __name__ == "__main__":
    a = sys.argv[1:]
    if a and a[0] == "--fetch":
        if len(a) >= 4:
            fetch(a[1], a[2], a[3], (a[4] or None) if len(a) > 4 else None)
        sys.exit(0)
    if not a:
        print("Usage: lyrics.py <path> <synced|plain> <write_lrc 0|1> [title] [artist]", file=sys.stderr)
        sys.exit(2)
    print(json.dumps(add_lyrics(
        a[0],
        mode=a[1] if len(a) > 1 else "synced",
        write_lrc=(a[2] == "1") if len(a) > 2 else True,
        title=(a[3] or None) if len(a) > 3 else None,
        artist=(a[4] or None) if len(a) > 4 else None,
        fallback_title=(a[5] or None) if len(a) > 5 else None,
        fallback_artist=(a[6] or None) if len(a) > 6 else None,
        fallback_seconds=int(a[7]) if len(a) > 7 and a[7].isdigit() else None,
        cache=(a[8] or None) if len(a) > 8 else None,
        strip_enhanced=(a[9] == "1") if len(a) > 9 else False,
    )), flush=True)
