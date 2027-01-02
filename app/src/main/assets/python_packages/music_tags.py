"""Tags a downloaded song from a music catalogue rather than what the video site gave: looks the
song up on MusicBrainz (musicbrainz.org, free and open, with covers from the Cover Art Archive)
by its title, artist and length, and at the same time on Apple Music's public search (the
iTunes Search API), used when MusicBrainz has nothing that fits or only compilations. Writes
what it finds into the file's tags: title, artist, album, album artist, year, track and disc
number, genre and ISRC, and the album's cover in full size.

    music_tags.py <path> [title] [artist] [fallback_title] [fallback_artist] [seconds] [keep_names 0|1] [cache.json]
    music_tags.py --fetch <cache.json> <title> <artist>
    music_tags.py --fetch-file <cache.json> <path> <lookup 0|1> [fallback_title] [fallback_artist]

--fetch looks the song up while it downloads (from what the app already knows of it) and leaves
the match in cache.json; the run that tags the finished file uses it when it fits (same title,
length within a few seconds), else looks again.

title/artist: what the app knows the song as (the preview sheet's edits, or the engine's); the
fallbacks stand in for tags the file doesn't have. keep_names 1: the title and artist were set by
hand, so only the rest is filled in.

Prints one JSON line: {"source": "musicbrainz" | "itunes" | "none", "title", "artist", "album"}.
Never fails the download: no network, no match or a file mutagen can't tag just prints "none"."""

import json
import os
import re
import shutil
import ssl
import sys
import tempfile
import time
import urllib.parse
import urllib.request

import net_resilience  # its urlopen: through the job's proxy, a SOCKS one included

_CACERT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "cacert.pem")
# MusicBrainz asks every client to name itself (no personal details).
_UA = "Comfort/1.0 ( https://github.com/d-gibr1l/ComfortDL )"
# A match's length has to be within this of the file's.
_LENGTH_SLACK_S = 5
# Album names that give a compilation away when the catalogue doesn't say so.
_COMPILATION_NAME = re.compile(
    r"\b(best of|greatest|hits|collection|anthology|essentials?|anthems|party|megamix|originals|"
    r"now that'?s|vol(ume)?\.? ?\d|ed\. ?\d|\d0'?s)\b", re.I)


def _as_they_finish(calls, deadline):
    """Runs each of [calls] ({name: fn}) at once, on daemon threads, and yields (name, result) as
    each finishes, until [deadline] (time.monotonic()). A call that raised yields None. Daemon
    threads: one still running at the deadline is left behind and doesn't hold the script open."""
    import queue
    import threading
    done = queue.SimpleQueue()

    def run(name, fn):
        try:
            result = fn()
        except Exception:
            result = None
        done.put((name, result))

    for name, fn in calls.items():
        threading.Thread(target=run, args=(name, fn), daemon=True).start()
    for _ in range(len(calls)):
        left = deadline - time.monotonic()
        if left <= 0:
            return
        try:
            yield done.get(timeout=left)
        except Exception:
            return


def _first_cover(urls, deadline):
    """The first of [urls]' pictures to come in, all asked for at once: the Cover Art Archive
    often takes 7-10 s a picture, one after another they used up the script's time."""
    urls = [u for u in urls if u]
    for _, data in _as_they_finish({i: (lambda u=u: _get_bytes(u)) for i, u in enumerate(urls)}, deadline):
        if data:
            return data
    return None


_SSL_CTX_UNSET = object()
_SSL_CTX = _SSL_CTX_UNSET


def _ctx():
    global _SSL_CTX
    if _SSL_CTX is _SSL_CTX_UNSET:
        _SSL_CTX = ssl.create_default_context(cafile=_CACERT) if os.path.exists(_CACERT) else None
    return _SSL_CTX


def _get_json(url):
    # MusicBrainz takes one request a second and turns quicker ones away (503): an album's songs
    # are tagged one after another, so a refusal waits and asks again.
    for attempt in range(4):
        req = urllib.request.Request(url, headers={"User-Agent": _UA, "Accept": "application/json"})
        try:
            with net_resilience.urlopen(req, timeout=10, context=_ctx()) as resp:
                return json.loads(resp.read().decode("utf-8", "replace"))
        except urllib.error.HTTPError as e:
            if e.code == 503 and attempt < 3:
                time.sleep(1.2 * (attempt + 1))
                continue
            if e.code in (404, 503):
                return None
            raise
    return None


def _get_bytes(url):
    req = urllib.request.Request(url, headers={"User-Agent": _UA})
    try:
        with net_resilience.urlopen(req, timeout=15, context=_ctx()) as resp:
            data = resp.read()
            return data if len(data) > 1000 else None
    except Exception:
        return None


def _tags(path):
    """(title, artist, seconds) from the file's own tags; any may be None."""
    import mutagen
    try:
        audio = mutagen.File(path, easy=True)
    except Exception:
        audio = None
    if audio is None:
        return None, None, None

    def first(key):
        v = audio.get(key) if audio.tags is not None else None
        return (v[0] if isinstance(v, list) and v else v) or None

    seconds = getattr(audio.info, "length", None)
    return first("title"), first("artist"), (round(seconds) if seconds else None)


# What video titles carry that a song's name doesn't.
_NOISE = re.compile(
    r"\s*[\(\[]([^\)\]]*\b(official|video|audio|lyrics?|visuali[sz]er|music video|mv|hd|hq|4k|"
    r"remaster(ed)?|from the|soundtrack|explicit|clean)\b[^\)\]]*)[\)\]]",
    re.IGNORECASE,
)


def _clean_title(title, artist):
    t = _NOISE.sub("", title or "").strip()
    # "Artist - Title" uploads.
    if artist and t.lower().startswith(artist.lower() + " - "):
        t = t[len(artist) + 3:]
    return t.strip(" -") or (title or "").strip()


def _norm(s):
    return re.sub(r"[^\w]+", " ", (s or "").lower()).strip()


def _same(a, b):
    a, b = _norm(a), _norm(b)
    return bool(a) and bool(b) and (a == b or a in b or b in a)


def _musicbrainz(title, artist, seconds):
    q = 'recording:"%s" AND artist:"%s"' % (title.replace('"', ""), artist.replace('"', ""))
    found = _get_json("https://musicbrainz.org/ws/2/recording?" + urllib.parse.urlencode(
        {"query": q, "fmt": "json", "limit": "15"}))
    if not found:
        # Not asked (the request failed), which isn't "not there" (see _lookup's _LAST_COMPLETE).
        return None
    best, best_rank = None, None
    for rec in found.get("recordings") or []:
        if int(rec.get("score") or 0) < 85:
            continue
        if not _same(rec.get("title"), title):
            continue
        credit = "".join((c.get("name") or "") + (c.get("joinphrase") or "") for c in rec.get("artist-credit") or [])
        if not _same(credit, artist) and not any(_same(c.get("name"), artist) for c in rec.get("artist-credit") or []):
            continue
        length = rec.get("length")
        if seconds and length and abs(length / 1000 - seconds) > _LENGTH_SLACK_S:
            continue
        for rel in rec.get("releases") or []:
            group = rel.get("release-group") or {}
            kind = (group.get("primary-type") or "").lower()
            secondary = [s.lower() for s in group.get("secondary-types") or []]
            official = (rel.get("status") or "").lower() == "official"
            # A release credited to someone else ("Various Artists", a DJ's mix) is a compilation
            # even when MusicBrainz doesn't label it one.
            rel_artist = "".join((c.get("name") or "") + (c.get("joinphrase") or "") for c in rel.get("artist-credit") or [])
            compilation = ("compilation" in secondary or "live" in secondary or "dj-mix" in secondary
                           or (rel_artist and not _same(rel_artist, artist)))
            # An official album first, then an EP or single; compilations and live ones last.
            rank = (
                0 if official else 1,
                1 if compilation else 0,
                {"album": 0, "ep": 1, "single": 2}.get(kind, 3),
                rel.get("date") or "9999",
            )
            if best_rank is None or rank < best_rank:
                best, best_rank = (rec, rel, credit), rank
    if not best:
        return None, False
    rec, rel, credit = best
    media = (rel.get("media") or [{}])[0]
    track = (media.get("track") or [{}])[0]
    group = rel.get("release-group") or {}
    album_artist = "".join((c.get("name") or "") + (c.get("joinphrase") or "") for c in rel.get("artist-credit") or []) or credit
    tags = sorted(rec.get("tags") or [], key=lambda t: -int(t.get("count") or 0))
    out = {
        "title": rec.get("title"),
        "artist": credit,
        "album": rel.get("title"),
        "albumartist": album_artist,
        "date": (rel.get("date") or "")[:4] or None,
        "tracknumber": track.get("number") or track.get("position"),
        "tracktotal": media.get("track-count") or rel.get("track-count"),
        "discnumber": media.get("position"),
        "genre": tags[0]["name"].title() if tags else None,
        "isrc": (rec.get("isrcs") or [None])[0],
        "length_s": round(rec["length"] / 1000) if rec.get("length") else None,
        "covers": [
            "https://coverartarchive.org/release/%s/front-1200" % rel.get("id"),
            "https://coverartarchive.org/release-group/%s/front-1200" % group.get("id"),
        ] if rel.get("id") else [],
    }
    return out, best_rank[1] == 1


def _itunes(title, artist, seconds):
    found = _get_json("https://itunes.apple.com/search?" + urllib.parse.urlencode(
        {"term": artist + " " + title, "media": "music", "entity": "song", "limit": "15"}))
    if not found:
        return None
    best, best_rank = None, None
    for i, r in enumerate(found.get("results") or []):
        if not _same(r.get("trackName"), title) or not _same(r.get("artistName"), artist):
            continue
        length = r.get("trackTimeMillis")
        if seconds and length and abs(length / 1000 - seconds) > _LENGTH_SLACK_S:
            continue
        # The artist's own album before a various-artists or best-of one; otherwise Apple's order,
        # which puts the original album first (release dates can't be trusted for that: reissues
        # carry the original's year, often as January 1st).
        compilation = bool(r.get("collectionArtistName") and not _same(r.get("collectionArtistName"), artist)) \
            or bool(_COMPILATION_NAME.search(r.get("collectionName") or ""))
        rank = (1 if compilation else 0, i)
        if best_rank is None or rank < best_rank:
            best, best_rank = r, rank
    if best is None:
        return None, False
    r = best
    length = r.get("trackTimeMillis")
    art = r.get("artworkUrl100") or ""
    return {
        "title": r.get("trackName"),
        "artist": r.get("artistName"),
        "album": r.get("collectionName"),
        "albumartist": r.get("collectionArtistName") or r.get("artistName"),
        "date": (r.get("releaseDate") or "")[:4] or None,
        "tracknumber": r.get("trackNumber"),
        "tracktotal": r.get("trackCount"),
        "discnumber": r.get("discNumber"),
        "genre": r.get("primaryGenreName"),
        "isrc": None,
        "length_s": round(length / 1000) if length else None,
        "covers": [art.replace("100x100bb", "1200x1200bb")] if art else [],
    }, best_rank[0] == 1


def _write(path, found, title, artist):
    import mutagen
    audio = mutagen.File(path, easy=True)
    if audio is None:
        raise ValueError("unsupported")
    if audio.tags is None:
        audio.add_tags()

    def put(key, value):
        if value in (None, ""):
            return
        try:
            audio[key] = [str(value)]
        except Exception:
            pass  # a key this format's easy tags don't have (isrc in MP4)

    put("title", title)
    put("artist", artist)
    put("album", found.get("album"))
    put("albumartist", found.get("albumartist"))
    put("date", found.get("date"))
    number, total = found.get("tracknumber"), found.get("tracktotal")
    if number:
        put("tracknumber", "%s/%s" % (number, total) if total else number)
    put("discnumber", found.get("discnumber"))
    put("genre", found.get("genre"))
    put("isrc", found.get("isrc"))
    audio.save()


def _cover_mime(data):
    return "image/png" if data[:8] == b"\x89PNG\r\n\x1a\n" else "image/jpeg"


def _write_atomic_bytes(path, data):
    tmp = f"{path}.{os.getpid()}.tmp"
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, path)


def _write_atomic_json(path, payload):
    tmp = f"{path}.{os.getpid()}.tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(payload, f)
    os.replace(tmp, path)


def _embed_cover(path, data):
    ext = os.path.splitext(path)[1].lower()
    mime = _cover_mime(data)
    if ext in (".m4a", ".mp4"):
        from mutagen.mp4 import MP4, MP4Cover
        audio = MP4(path)
        fmt = MP4Cover.FORMAT_PNG if mime == "image/png" else MP4Cover.FORMAT_JPEG
        audio["covr"] = [MP4Cover(data, imageformat=fmt)]
        audio.save()
    elif ext == ".mp3":
        from mutagen.id3 import ID3, APIC
        audio = ID3(path)
        audio.delall("APIC")
        audio.add(APIC(encoding=3, mime=mime, type=3, desc="Cover", data=data))
        audio.save()
    elif ext in (".flac", ".opus", ".ogg"):
        import base64
        from mutagen.flac import FLAC, Picture
        picture = Picture()
        picture.type, picture.mime, picture.desc, picture.data = 3, mime, "Cover", data
        if ext == ".flac":
            audio = FLAC(path)
            audio.clear_pictures()
            audio.add_picture(picture)
        else:
            from mutagen.oggopus import OggOpus
            from mutagen.oggvorbis import OggVorbis
            audio = OggOpus(path) if ext == ".opus" else OggVorbis(path)
            audio["metadata_block_picture"] = [base64.b64encode(picture.write()).decode("ascii")]
        audio.save()


# Whether the last _lookup heard from every catalogue (fetch and fetch_file keep it with their
# answer, see _cached).
_LAST_COMPLETE = False


def _lookup(title, artist, seconds, deadline=None):
    """(match, source) from MusicBrainz, else Apple Music; (None, None) when neither fits. Both
    asked at once, each answer waited for until [deadline] (time.monotonic(); 15 s from now).
    MusicBrainz's match is taken unless it only found the song on compilations (a famous song has
    hundreds of recordings there, and the search's first 15 can all be compilations): then Apple
    Music's, if it has the artist's own album. Apple Music's cover joins MusicBrainz's when both
    name the same album, so the quicker of them is used (_first_cover)."""
    global _LAST_COMPLETE
    answers = dict(_as_they_finish({
        "musicbrainz": lambda: _musicbrainz(title, artist, seconds),
        "itunes": lambda: _itunes(title, artist, seconds),
    }, deadline or time.monotonic() + 15))
    # Both answered, in time and without a failed request: a "not found" is then really that.
    _LAST_COMPLETE = all(answers.get(name) is not None for name in ("musicbrainz", "itunes"))
    mb, mb_compilation = answers.get("musicbrainz") or (None, False)
    it, it_compilation = answers.get("itunes") or (None, False)
    if mb and not mb_compilation:
        if it and _same(it.get("album"), mb.get("album")):
            mb["covers"] = (mb.get("covers") or []) + (it.get("covers") or [])
        return mb, "musicbrainz"
    if it and (not it_compilation or not mb):
        return it, "itunes"
    if mb:
        return mb, "musicbrainz"
    return None, None


def fetch(cache, title, artist):
    """The early lookup, while the song downloads: from what the app already knows of it (its
    length isn't known yet), into [cache] for the run that tags the finished file."""
    found, source = None, None
    started = time.monotonic()
    # Whether the catalogues all answered (_LAST_COMPLETE): then "nothing" is an answer the run
    # that tags the file can keep (see _cached), not a lookup that didn't happen or failed.
    complete = False
    try:
        artist = (artist or "").strip()
        title = _clean_title(title, artist)
        if title and artist:
            found, source = _lookup(title, artist, None, started + _LOOKUP_SECONDS)
            complete = _LAST_COMPLETE
        # The cover too, so nothing is left to fetch once the song is in.
        data = _first_cover((found or {}).get("covers") or [], started + _COVER_SECONDS)
        if data:
            _write_atomic_bytes(cache + ".cover", data)
    except Exception:
        pass
    try:
        _write_atomic_json(cache, {"found": found, "source": source, "title": title, "complete": complete})
    except Exception:
        pass


def _cached(cache, title, seconds):
    """The early lookup's match, if it's this song: the same title, and its length within
    _LENGTH_SLACK_S of the file's (it was looked up before the length was known). Third: whether
    it looked this song up in full and found nothing, so it isn't looked up again: a song no
    catalogue has (most of SoundCloud's) was searched for twice, the second time with the song
    already in, 2-8 s more before it was saved (found timing SoundCloud songs)."""
    if not cache or not os.path.isfile(cache):
        return None, None, False
    try:
        with open(cache, encoding="utf-8") as f:
            hit = json.load(f)
    except Exception:
        return None, None, False
    found = hit.get("found")
    if not _same(hit.get("title"), title):
        return None, None, False
    if not found:
        return None, None, bool(hit.get("complete"))
    if seconds and found.get("length_s") and abs(found["length_s"] - seconds) > _LENGTH_SLACK_S:
        return None, None, False
    return found, hit.get("source"), False


# DownloadWorker kills this script at 25 s (MUSIC_TAGS_CAP_MS). From the start: the catalogues
# are waited for this long, a cover this long, which leaves the rest for saving the file.
_LOOKUP_SECONDS = 13
_COVER_SECONDS = 20


def tag(path, title=None, artist=None, fallback_title=None, fallback_artist=None, fallback_seconds=None, keep_names=False, cache=None):
    result = {"source": "none"}
    started = time.monotonic()
    work = None
    try:
        t, a, seconds = _tags(path)
        artist = (artist or a or fallback_artist or "").strip()
        raw_title = (title or t or fallback_title or "").strip()
        title = _clean_title(raw_title, artist)
        # The preview sheet hands over its pre-filled title as if set by hand; one still carrying a
        # video's extras ("(Official Video)", "(From the … Soundtrack)") wasn't tidied by anyone,
        # so the catalogue's name replaces it. The artist given is kept.
        keep_title = keep_names and title == raw_title
        seconds = seconds or fallback_seconds
        if not title or not artist:
            return result
        # Looked up while the song downloaded, if that fits this file; else now.
        found, source, none_found = _cached(cache, title, seconds)
        cover = None
        if found and os.path.isfile(cache + ".cover"):
            with open(cache + ".cover", "rb") as f:
                cover = f.read()
        if not found and not none_found:
            found, source = _lookup(title, artist, seconds, started + _LOOKUP_SECONDS)
        if not found:
            return result
        # Written to a copy that replaces the song in one step: saving tags and a cover moves the
        # whole audio in place, and the worker's kill at its time limit, landing mid-save, left the
        # download corrupted. (In the app's cache, TMPDIR: the same filesystem as the staging
        # folder, whose leftovers would be saved to the gallery.)
        fd, work = tempfile.mkstemp(suffix=os.path.splitext(path)[1])
        os.close(fd)
        shutil.copyfile(path, work)
        # A name set by hand is written as given; otherwise the catalogue's.
        _write(work, found, title if keep_title else found.get("title"), artist if keep_names else found.get("artist"))
        data = cover or _first_cover(found.get("covers") or [], started + _COVER_SECONDS)
        if data:
            try:
                _embed_cover(work, data)
            except Exception:
                pass
        os.replace(work, path)
        work = None
        result = {
            "source": source,
            "title": title if keep_title else found.get("title"),
            "artist": artist if keep_names else found.get("artist"),
            "album": found.get("album"),
        }
    except Exception:
        pass
    finally:
        if work is not None:
            try:
                os.remove(work)
            except OSError:
                pass
    return result

def fetch_file(cache, path, lookup=True, fallback_title=None, fallback_artist=None):
    """A song of an album or playlist, looked up as soon as its file is in (the rest still
    downloading), from the file's own tags: the match left in [cache] as fetch() leaves it, for the
    run that tags the file when it's saved. Prints {"title", "artist", "seconds"}: the catalogue's
    names if it was found, else the file's, for the song's lyrics lookup. [lookup] off (song details
    turned off): only the file's names, nothing looked up or written."""
    title, artist, seconds = None, None, None
    try:
        t, a, seconds = _tags(path)
        artist = (a or fallback_artist or "").strip()
        title = _clean_title(t or fallback_title or "", artist)
        if lookup and title and artist:
            started = time.monotonic()
            found, source = _lookup(title, artist, seconds, started + _LOOKUP_SECONDS)
            complete = _LAST_COMPLETE
            data = _first_cover((found or {}).get("covers") or [], started + _COVER_SECONDS)
            if data:
                _write_atomic_bytes(cache + ".cover", data)
            _write_atomic_json(cache, {"found": found, "source": source, "title": title, "complete": complete})
            if found:
                title = found.get("title") or title
                artist = found.get("artist") or artist
    except Exception:
        pass
    print(json.dumps({"title": title, "artist": artist, "seconds": seconds}), flush=True)


if __name__ == "__main__":
    a = sys.argv[1:]
    if a and a[0] == "--fetch":
        if len(a) >= 4:
            fetch(a[1], a[2], a[3])
        sys.exit(0)
    if a and a[0] == "--fetch-file":
        if len(a) >= 4:
            fetch_file(a[1], a[2], a[3] == "1", (a[4] or None) if len(a) > 4 else None, (a[5] or None) if len(a) > 5 else None)
        sys.exit(0)
    if not a:
        print("Usage: music_tags.py <path> [title] [artist] [fallback_title] [fallback_artist] [seconds] [keep_names]", file=sys.stderr)
        sys.exit(2)

    def arg(i):
        return (a[i] or None) if len(a) > i else None

    print(json.dumps(tag(
        a[0], arg(1), arg(2), arg(3), arg(4),
        int(a[5]) if len(a) > 5 and a[5].isdigit() else None,
        len(a) > 6 and a[6] == "1",
        (a[7] or None) if len(a) > 7 else None,
    )), flush=True)
