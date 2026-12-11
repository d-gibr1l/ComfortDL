"""Structured report lines the wrappers send to the app (DownloadWorker / GalleryDlListing).

Each report is one line: ASCII record separator (0x1E) followed by a JSON object with a "type"
field — read on the Kotlin side by EngineEventParser. The marker tells a report apart from anything
the engines' own loggers print on the same stdout, and JSON carries any text (a title with a
newline, an error with a traceback) without a parser having to guess where a value ends.

Types: size{bytes} total{count} phase{phase} format{tags} progress{downloaded, speed}
thumbnail{url} title{title} artist{artist} album{album} track{track} error{message}
file{path, full_name?, uploaded?} — full_name: the name to save it under, when its own was
shortened (custom_names.full_name_for); uploaded: when it was published, epoch seconds (uploaded_at)
warning{message} debug{message} status{message} exit{status}
note{code, flag?, engine?, detail?} — an extra command left out or changed (ExtraCommandNotes)
"""
import json

MARK = "\x1e"


def event(type_, **fields):
    """The line for one report, e.g. event("size", bytes=1234)."""
    if type_ == "file" and fields.get("path") and "full_name" not in fields:
        try:
            import custom_names
            full = custom_names.full_name_for(fields["path"])
            if full:
                fields["full_name"] = full
        except Exception:  # noqa: BLE001 — the report goes out without it
            pass
    return MARK + json.dumps({"type": type_, **fields}, ensure_ascii=False, separators=(",", ":"), default=str)


def uploaded_at(value):
    """When a post or video was published, as epoch seconds, from what an engine knows of it: a
    yt-dlp info dict (timestamp, release_timestamp, upload_date "YYYYMMDD"), a datetime (gallery-dl's
    "date", Instaloader's date_utc; naive ones are UTC) or a number. None when there's nothing."""
    import datetime
    try:
        if isinstance(value, dict):
            for key in ("timestamp", "release_timestamp"):
                if isinstance(value.get(key), (int, float)) and value[key] > 0:
                    return int(value[key])
            for key in ("upload_date", "release_date"):
                day = value.get(key)
                if isinstance(day, str) and len(day) == 8 and day.isdigit():
                    return int(datetime.datetime.strptime(day, "%Y%m%d").replace(tzinfo=datetime.timezone.utc).timestamp())
            return None
        if isinstance(value, datetime.datetime):
            if value.tzinfo is None:
                value = value.replace(tzinfo=datetime.timezone.utc)
            return int(value.timestamp())
        if isinstance(value, (int, float)) and not isinstance(value, bool) and value > 0:
            return int(value)
    except Exception:  # noqa: BLE001 — a date that won't read is no date
        pass
    return None


def uploaded_field(value):
    """{"uploaded": seconds} for a file report, or {} when the date isn't known."""
    seconds = uploaded_at(value)
    return {"uploaded": seconds} if seconds else {}


def parse(line):
    """The report a line carries, as a dict — None for anything else (an engine's own log text)."""
    if not isinstance(line, str) or not line.startswith(MARK):
        return None
    try:
        report = json.loads(line[len(MARK):])
    except ValueError:
        return None
    return report if isinstance(report, dict) else None


def file_path(line):
    """The saved file a "file" report names, else None."""
    report = parse(line)
    return report.get("path") if report and report.get("type") == "file" else None
