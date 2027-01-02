"""Instagram posts/reels via Instaloader — the default engine for single Instagram posts (see
VideoSiteRouter.resolveEngine / the "Use Instaloader for Instagram" setting).

Why a third engine for one site: tested side by side without cookies, gallery-dl (bundled and
latest) hit Instagram's login wall on every post ("HTTP redirect to login page"), while
Instaloader fetched public posts anonymously — every carousel image, reels, and captions. With
cookies the user's Instagram session is loaded too, so private/restricted posts work the same way.

Speaks the exact same stdout line protocol DownloadWorker already parses for the other wrappers,
so nothing downstream needs to know which engine produced a file:
  [total] N          items this run will fetch (after the picker's item filter)
  [title] ...        "owner - caption" display title, as soon as metadata is known
  [thumbnail] URL    remote preview image for the queue card
  [error] ERROR: ... a human-readable failure reason (only the "ERROR:" form counts as real)
  /abs/path          one line per finished file inside the staging dir
Anything that fails here (0 files) makes DownloadWorker fall back to the classic gallery-dl/
yt-dlp path, so this never makes an Instagram download worse than before it existed.

`list` prints one line of JSON shaped like gallery-dl's --dump-json ([3, url, {num, filename,
extension, description}] per item, [-1, {error, message}] on failure) so GalleryDlListing reuses
its existing parser, and item "num"s match gallery-dl's own 1-based carousel numbering — the
picker's "num in {...}" filter means the same items to either engine.
"""

import json
import os
import random
import re
import sys
import time

import instaloader
from instaloader import Highlight, Instaloader, Post, Profile, RateController
import net_resilience
import custom_names
import browser_tls
from comfort_events import event, uploaded_field
net_resilience.install()  # stalled connects retry on a fresh connection; see its docstring

_SHORTCODE_RE = re.compile(
    r"instagram\.com/(?:[A-Za-z0-9_.]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)", re.IGNORECASE,
)
_SHARE_RE = re.compile(
    r"instagram\.com/share/(?:(?:reel|reels|p|tv)/)?([A-Za-z0-9_-]+)", re.IGNORECASE,
)
_HIGHLIGHT_RE = re.compile(
    r"instagram\.com/stories/highlights/(\d+)", re.IGNORECASE,
)
_STORY_RE = re.compile(
    r"instagram\.com/stories/([A-Za-z0-9_.]+)(?:/(\d+))?", re.IGNORECASE,
)
_PROFILE_RE = re.compile(
    r"instagram\.com/([A-Za-z0-9_.]+)(?:/(?:reels|tagged|saved|feed))?/?(?:[?#]|$)", re.IGNORECASE,
)
_RESERVED_IG_PATHS = frozenset({
    "p", "reel", "reels", "tv", "stories", "explore", "accounts", "direct", "about",
    "legal", "developer", "developers", "challenge", "consent", "session", "api",
    "graphql", "static", "web", "share", "privacy", "terms", "help", "nametag",
})
_MAX_PROFILE_LIST_ITEMS = 60
_ITEM_FILTER_RE = re.compile(r"\{([\d,\s]+)\}")
# What download_pic saves: the extension comes from the server's Content-Type ("jpeg" -> "jpg").
_MEDIA_EXTENSIONS = (".mp4", ".jpg", ".png", ".webp", ".heic", ".gif")
_RESTRICT_RE = re.compile(r"[^0-9A-Za-z_.\[\]-]")
_BAD_FILENAME_CHARS = re.compile(r'[\\/:*?"<>|\r\n\t]+')
# Rate-limit waits longer than this abort instead of sleeping: Instaloader's own default is to wait
# out a 429 for as long as Instagram asks (often many minutes), which would leave a download
# sitting at "Downloading..." with nothing happening. Failing fast hands it to the classic
# gallery-dl/yt-dlp fallback instead.
_MAX_RATE_LIMIT_WAIT_SECONDS = 20
# How long a preview's saved post (list_items' info_cache_path) is trusted by download(), same
# window as yt_dlp_wrapper's. A saved media link that no longer works just triggers a fresh fetch.
_INFO_CACHE_MAX_AGE_SECONDS = 20 * 60


class _RateLimited(Exception):
    pass


class _TooLarge(Exception):
    pass


# Settings > Downloads for this one job (set by download()): the ones that apply to every engine.
_SETTINGS = {"limit_rate": None, "retries": None, "max_filesize": None, "restrict": False}


def _parse_size(value):
    """"500k", "2M", "1g" or plain bytes (Settings' speed limit and max file size, the form yt-dlp
    and gallery-dl take) -> bytes, 1024-based like theirs. None when unset or unreadable."""
    m = re.fullmatch(r"\s*(\d+(?:\.\d+)?)\s*([kmg]?)\s*", value or "", re.IGNORECASE)
    if not m:
        return None
    return int(float(m.group(1)) * 1024 ** "_kmg".index((m.group(2) or "_").lower()))


def _write_raw(context):
    """Instaloader's InstaloaderContext.write_raw, plus the speed limit (bytes/s, averaged over the
    file like yt-dlp's --limit-rate) and max file size (the file is skipped, as with the others:
    _TooLarge, from its Content-Length or once it gets past the limit)."""
    import requests

    def write_raw(resp, filename):
        rate, max_bytes = _SETTINGS["limit_rate"], _SETTINGS["max_filesize"]
        temp = filename + ".temp"
        if not isinstance(resp, requests.Response):
            with open(temp, "wb") as f:
                f.write(resp)
            os.replace(temp, filename)
            return
        length = resp.headers.get("Content-Length")
        if max_bytes and length and length.isdigit() and int(length) > max_bytes:
            resp.close()
            raise _TooLarge()
        started, written = time.monotonic(), 0
        try:
            with open(temp, "wb") as f:
                while True:
                    chunk = resp.raw.read(64 * 1024)
                    if not chunk:
                        break
                    f.write(chunk)
                    written += len(chunk)
                    if max_bytes and written > max_bytes:
                        raise _TooLarge()
                    if rate:
                        ahead = written / rate - (time.monotonic() - started)
                        if ahead > 0:
                            time.sleep(ahead)
        except BaseException:
            try:
                os.remove(temp)
            except OSError:
                pass
            raise
        os.replace(temp, filename)

    return write_raw


def _apply_network_settings(retries, no_check_certificates, force_ipv4):
    """For this whole process (one download job): certificate checks off, IPv4 only."""
    _SETTINGS["retries"] = retries
    if force_ipv4:
        net_resilience.force_ipv4()
    if no_check_certificates:
        import requests
        import urllib3
        urllib3.disable_warnings()
        original = requests.Session.request

        def request(self, *args, **kwargs):
            kwargs["verify"] = False
            return original(self, *args, **kwargs)

        requests.Session.request = request


class _ProxyUnsupported(Exception):
    pass


class _LoginWalled(Exception):
    """Instagram sends this connection to its login page for everything, its home page included
    ("is_from_rle"): too many posts fetched without an account. Not the post: every engine gets
    the same (yt-dlp: "exceeded the rate-limit for accessing posts anonymously"), and it lifts
    after a while. Seen live 2026-11-29 on the phone while the PC, same IP, still got through."""


def _login_walled(context):
    """Whether Instagram's home page sends this session to the login page."""
    try:
        r = _get_as(context._session, _IG, _browser_headers(context.user_agent, "page"),
                    allow_redirects=False, timeout=15)
    except Exception:  # noqa: BLE001 — unknown: report the original error
        return False
    return r.status_code in (301, 302, 303, 307) and "/accounts/login" in (r.headers.get("location") or "")


def _check_proxy(proxy_url):
    """Instaloader talks through requests, which needs PySocks for a socks:// proxy — not in this
    runtime. Without it every request would fail one by one (and be retried); stopping here says so
    at once, and the download goes on to the other engines (yt-dlp has its own SOCKS support)."""
    if not proxy_url or not proxy_url.lower().startswith("socks"):
        return
    try:
        import socks  # noqa: F401
    except ImportError:
        raise _ProxyUnsupported() from None


# ── Requests as a browser sends them ─────────────────────────────────────────────────────────
# Instaloader's own requests stood out as a script's (checked by recording them, 2026-12-09):
# literal "authority:"/"scheme:" headers (HTTP/2's own, pasted in as ordinary ones), a
# "Content-Length: 0" on every GET, a Referer on a page typed in ("Sec-Fetch-Site: none"), and
# blank placeholder cookies (sessionid=; mid=; ig_vw=1920; csrftoken=; ...) on every request,
# sent along with the real ones once Instagram set them, and to its image and video servers too.
# Here every request carries what Chrome sends for that kind of request, for the user agent in
# use, and only the cookies Instagram itself gave (only to instagram.com).

_IG = "https://www.instagram.com/"
_IG_APP_ID = "936619743392459"


def _greased_brand(seed):
    """Chromium's made-up third brand for [seed] (its major version), as Chrome itself makes it:
    "Not_A Brand";v="24" for Chrome 131, "Not_A Brand";v="8" for 120."""
    chars = [" ", "(", ":", "-", ".", "/", ")", ";", "=", "?", "_"]
    return f"Not{chars[seed % 11]}A{chars[(seed + 1) % 11]}Brand", ["8", "99", "24"][seed % 3]


def _client_hints(ua):
    """sec-ch-ua, -mobile and -platform as Chrome sends them with [ua]; none for a browser that
    isn't Chromium (Firefox, Safari don't send them) or one that adds its own brand."""
    m = re.search(r"Chrome/(\d+)", ua or "")
    if not m or re.search(r"Edg/|OPR/|SamsungBrowser/|YaBrowser/", ua):
        return {}
    major = int(m.group(1))
    grease, grease_v = _greased_brand(major)
    own = "Android WebView" if "; wv)" in ua else "Google Chrome"
    brands = [None, None, None]
    order = [(0, 1, 2), (0, 2, 1), (1, 0, 2), (1, 2, 0), (2, 0, 1), (2, 1, 0)][major % 6]
    brands[order[0]] = f'"{grease}";v="{grease_v}"'
    brands[order[1]] = f'"Chromium";v="{major}"'
    brands[order[2]] = f'"{own}";v="{major}"'
    platform = ("Android" if "Android" in ua else "Windows" if "Windows" in ua else "macOS" if "Mac OS X" in ua
                else "Chrome OS" if "CrOS" in ua else "Linux")
    return {"sec-ch-ua": ", ".join(brands), "sec-ch-ua-mobile": "?1" if "Mobile" in ua else "?0",
            "sec-ch-ua-platform": f'"{platform}"'}


def _accept_encoding():
    """What Chrome offers, less what this Python can't decode (br and zstd need their modules)."""
    import urllib3.util.request
    have = urllib3.util.request.ACCEPT_ENCODING
    return ", ".join(e for e in ("gzip", "deflate", "br", "zstd") if e in have)


def _browser_headers(ua, kind, referer=None, extra=None):
    """The headers, in Chrome's order, for [kind]: "page" (a page opened), "api" (the web app's own
    requests to instagram.com), "image" or "video" (a post's file, from Instagram's servers)."""
    h = {"Connection": "keep-alive", **_client_hints(ua)}
    if kind == "api":
        h["X-IG-App-ID"] = _IG_APP_ID
        h.update(extra or {})
    if kind == "page":
        h["Upgrade-Insecure-Requests"] = "1"
    h["User-Agent"] = ua
    h["Accept"] = {
        "page": "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,"
                "*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
        "image": "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
    }.get(kind, "*/*")
    if kind == "api":
        h["Origin"] = _IG[:-1]
    h["Sec-Fetch-Site"] = {"page": "none", "api": "same-origin"}.get(kind, "cross-site")
    h["Sec-Fetch-Mode"] = {"page": "navigate", "api": "cors"}.get(kind, "no-cors")
    if kind == "page":
        h["Sec-Fetch-User"] = "?1"
    h["Sec-Fetch-Dest"] = {"page": "document", "api": "empty"}.get(kind, kind)
    if kind != "page":
        h["Referer"] = referer or _IG
    h["Accept-Encoding"] = "identity;q=1, *;q=0" if kind == "video" else _accept_encoding()
    h["Accept-Language"] = "en-US,en;q=0.9"
    return h


def _media_kind(url):
    return "video" if re.search(r"\.mp4(\?|$)", url or "") else "image"


def _media_headers(ua, url):
    headers = _browser_headers(ua, _media_kind(url))
    headers.pop("Connection")
    return headers


# Settings › Advanced › Impersonate a browser (curl_cffi), on by default; set from the command line.
# The browser's own TLS and HTTP/2 (browser_tls), where curl_cffi is bundled (arm64).
_IMPERSONATE = True


def _chrome_tls(session, ua):
    """[session] sending through the browser [ua] names (browser_tls), when impersonating."""
    return browser_tls.mount(session, ua) if _IMPERSONATE else session


def _headers_as(session, headers):
    """[session] sending exactly [headers], in their order (requests puts the session's first)."""
    from requests.structures import CaseInsensitiveDict
    session.headers = CaseInsensitiveDict(headers)
    return _chrome_tls(session, headers.get("User-Agent"))


def _get_as(session, url, headers, **kwargs):
    """One GET from [session] with [headers] in place of its own."""
    saved = session.headers
    try:
        return _headers_as(session, headers).get(url, **kwargs)
    finally:
        session.headers = saved


def _patch_instaloader_requests():
    import functools
    from contextlib import contextmanager
    import requests
    from instaloader import instaloadercontext as ilc
    ctx = ilc.InstaloaderContext

    def default_http_header(self, empty_session_only=False):
        return _browser_headers(self.user_agent, "api")

    def get_anonymous_session(self):
        # No placeholder cookies: Instagram's own, once it sets them, are the only ones.
        session = _headers_as(requests.Session(), _browser_headers(self.user_agent, "api"))
        session.request = functools.partial(session.request, timeout=self.request_timeout)
        return session

    def load_session(self, username, sessiondata):
        session = self.get_anonymous_session()
        for name, value in sessiondata.items():
            if value:
                session.cookies.set(name, value, domain=".instagram.com", path="/")
        csrf = sessiondata.get("csrftoken") or ""
        _headers_as(session, _browser_headers(self.user_agent, "api", extra={"X-CSRFToken": csrf} if csrf else None))
        self._session = session
        self.username = username

    @contextmanager
    def graphql_session(self, referer, csrf=None, lsd=None):
        with ilc.copy_session(self._session, self.request_timeout) as tmpsession:
            extra = {}
            if lsd is not None:
                extra["X-FB-LSD"] = lsd
            if csrf:
                extra["X-CSRFToken"] = csrf
            # The Referer as the page's address, not URL-quoted ("https%3A//...") as Instaloader had it.
            yield _headers_as(tmpsession, _browser_headers(self.user_agent, "api", referer=referer, extra=extra))

    def get_page(self, session, path):
        self.do_sleep()
        self._rate_controller.wait_before_query('other')
        url = _IG + path
        try:
            resp = _get_as(session, url, _browser_headers(self.user_agent, "page"), allow_redirects=False)
        except requests.exceptions.RequestException as err:
            raise instaloader.exceptions.ConnectionException("Page request to {}: {}".format(url, err)) from err
        self._raise_if_login_redirect(resp)
        if resp.status_code == 404:
            raise instaloader.exceptions.QueryReturnedNotFoundException(self._response_error(resp))
        if resp.status_code != 200:
            raise instaloader.exceptions.ConnectionException(self._response_error(resp))
        return resp.text

    def csrf_token(self):
        def from_cookies():
            return next((c.value for c in self._session.cookies if c.name == 'csrftoken' and c.value), None)
        token = from_cookies()
        if not token:
            _get_as(self._session, _IG, _browser_headers(self.user_agent, "page"), timeout=self.request_timeout)
            token = from_cookies()
        return token or ''

    def media_session(self, url):
        # Instagram's files: no cookies (a browser sends instagram.com's only to instagram.com).
        session = _headers_as(requests.Session(), _media_headers(self.user_agent, url))
        session.request = functools.partial(session.request, timeout=self.request_timeout)
        return session

    def get_raw(self, url):
        with media_session(self, url) as session:
            resp = session.get(url, stream=True)
        self._raise_for_download_status(resp)
        resp.raw.decode_content = True
        return resp

    def head(self, url, allow_redirects=False):
        with media_session(self, url) as session:
            resp = session.head(url, allow_redirects=allow_redirects)
        self._raise_for_download_status(resp)
        return resp

    ctx._default_http_header = default_http_header
    ctx.get_anonymous_session = get_anonymous_session
    ctx.load_session = load_session
    ctx._graphql_session = graphql_session
    ctx._get_page = get_page
    ctx._csrf_token = csrf_token
    ctx.get_raw = get_raw
    ctx.head = head


_patch_instaloader_requests()


class _FailFastRateController(RateController):
    def sleep(self, secs):
        if secs > _MAX_RATE_LIMIT_WAIT_SECONDS:
            raise _RateLimited()
        time.sleep(secs)


# Logged out, Instaloader 4.16 asks for a post with the web app's "media shortcode web info" query
# (doc_id 27128499623469141), which Instagram answers with "Rate limit exceeded" (code 1675004) almost
# at once now, while the query its logged-out post page itself uses (PolarisLoggedOutDesktopWWWPost-
# RootContentQuery, by media id — yt-dlp's too) still returns the post (checked live 2026-11-28 on the
# same connection: the first failed for every post, the second returned reels and carousels). Its
# "if_not_gated_logged_out" is the same media item Instaloader's own query returns, so it goes through
# Instaloader's own normalisation. Logged in, Instaloader's own query is used as before.
_LOGGED_OUT_POST_DOC_ID = "27130156389949648"
_GRAPHQL_RATE_LIMITED = 1675004


def _graphql_rate_limited(resp):
    errors = resp.get("errors") if isinstance(resp, dict) else None
    return isinstance(errors, list) and any(isinstance(e, dict) and e.get("code") == _GRAPHQL_RATE_LIMITED for e in errors)


_instaloader_obtain_metadata = Post._obtain_metadata


def _obtain_metadata(self):
    if self._full_metadata_dict or self._context.is_logged_in:
        return _instaloader_obtain_metadata(self)
    media = None
    try:
        # From the post's own page, as the web app asks it.
        resp = self._context.doc_id_graphql_query(
            _LOGGED_OUT_POST_DOC_ID, {"media_id": str(Post.shortcode_to_mediaid(self.shortcode))}, web_api=True,
            referer=f"{_IG}p/{self.shortcode}/")
        media = ((resp.get("data") or {}).get("xig_polaris_media") or {}).get("if_not_gated_logged_out")
        limited = _graphql_rate_limited(resp)
    except instaloader.exceptions.QueryReturnedNotFoundException:
        raise
    except instaloader.exceptions.ConnectionException:
        limited = False
    if not media:
        try:
            # Not given that way (a gated post, the query changed): Instaloader's own way.
            return _instaloader_obtain_metadata(self)
        except instaloader.exceptions.BadResponseException:
            if limited:
                raise _RateLimited() from None
            raise
    self._full_metadata_dict = Post._normalize_post_data(media)
    if self.shortcode != self._full_metadata_dict["shortcode"]:
        self._node.update(self._full_metadata_dict)
        raise instaloader.exceptions.PostChangedException


Post._obtain_metadata = _obtain_metadata


def _s(v):
    return None if v in (None, "") else v


def shortcode_of(url):
    m = _SHORTCODE_RE.search(url or "")
    return m.group(1) if m else None


def _resolve_share_url(url, cookies_path=None, proxy_url=None, socket_timeout_seconds=None):
    """Resolve Instagram /share/<code> redirect links to their canonical /p/ or /reel/ URL."""
    if not url or not _SHARE_RE.search(url):
        return url
    try:
        cookies = _read_instagram_cookies(cookies_path) if cookies_path else {}
        loader = _new_loader(cookies, proxy_url, socket_timeout_seconds)
        resp = loader.context._session.get(
            url,
            allow_redirects=True,
            timeout=socket_timeout_seconds or 15,
            stream=True,
        )
        final_url = resp.url or ""
        if final_url and final_url != url and not _SHARE_RE.search(final_url):
            # Only a post's own address: signed out, Instagram redirects to its login page
            # (/accounts/login/?next=/p/<code>/), which was taken for the post.
            if _SHORTCODE_RE.search(final_url):
                resp.close()
                return final_url
            from urllib.parse import parse_qs, urlsplit
            nxt = parse_qs(urlsplit(final_url).query).get("next", [""])[0]
            m = _SHORTCODE_RE.search("instagram.com" + nxt) if nxt.startswith("/") else None
            if m:
                resp.close()
                return f"https://www.instagram.com/p/{m.group(1)}/"
        # Some /share/ responses return 200 with canonical/og:url in the HTML head. Decompressed:
        # raw.read() alone gives the gzip/br bytes as sent, where the address is never found.
        head = resp.raw.read(64 * 1024, decode_content=True).decode("utf-8", errors="ignore")
        resp.close()
        m = _SHORTCODE_RE.search(head)
        if m:
            return f"https://www.instagram.com/p/{m.group(1)}/"
    except Exception:
        pass
    return url


def parse_target(url):
    """Classify an Instagram URL into ('post', shortcode), ('highlight', id),
    ('story', (username, story_pk_or_None)), ('profile', username), or (None, None)."""
    raw = url or ""
    m = _SHORTCODE_RE.search(raw)
    if m:
        return ("post", m.group(1))
    m = _HIGHLIGHT_RE.search(raw)
    if m:
        return ("highlight", m.group(1))
    m = _STORY_RE.search(raw)
    if m and m.group(1).lower() not in _RESERVED_IG_PATHS:
        return ("story", (m.group(1), m.group(2)))
    m = _PROFILE_RE.search(raw)
    if m and m.group(1).lower() not in _RESERVED_IG_PATHS:
        return ("profile", m.group(1))
    return (None, None)


def _read_instagram_cookies(cookies_path):
    """Netscape cookies.txt -> {name: value} for instagram.com only. "#HttpOnly_" lines are real
    cookies (the prefix marks the flag), not comments. The same name can appear under more than one
    Instagram domain (seen live: csrftoken/ds_user_id/rur twice) — the one expiring last is the
    current one, so it wins regardless of file order."""
    cookies = {}
    expiries = {}
    if not cookies_path or not os.path.isfile(cookies_path):
        return cookies
    with open(cookies_path, encoding="utf-8", errors="replace") as f:
        for raw in f:
            line = raw.rstrip("\r\n")
            if line.startswith("#HttpOnly_"):
                line = line[len("#HttpOnly_"):]
            elif not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 7:
                continue
            domain = parts[0].lstrip(".").lower()
            if domain == "instagram.com" or domain.endswith(".instagram.com"):
                try:
                    expiry = int(parts[4])
                except ValueError:
                    expiry = 0
                # 0 is a session cookie (no expiry) — treat it as the freshest.
                expiry = expiry or 2**62
                if expiry >= expiries.get(parts[5], -1):
                    expiries[parts[5]] = expiry
                    cookies[parts[5]] = parts[6]
    return cookies


# The user agent every instagram.com request is sent with (Settings > Instaloader > User agent):
# by default the phone's browser's, the one the in-app sign-in used, so a session's cookies and its
# requests come from one device; empty for Instaloader's own (a desktop Chrome).
_USER_AGENT = None


def _new_loader(session_cookies, proxy_url, timeout_seconds):
    loader = Instaloader(
        quiet=True,
        user_agent=_USER_AGENT or None,
        # Instaloader's own pause before every instagram.com request (random, ~1.7s on average, up
        # to 15s) is off: a post is one lookup, and the slow part of a rate limit is handled by
        # _FailFastRateController. Settings > Downloads' sleep interval applies instead, between
        # files (see download()), the way it does for yt-dlp.
        sleep=False,
        download_pictures=False, download_videos=False, download_video_thumbnails=False,
        save_metadata=False, compress_json=False,
        # 20s of silence (yt-dlp's default too) already means a dead connection; 60s here showed
        # up as a download frozen for 2 minutes (a stalled read, then a retry that stalled too).
        # One more attempt instead, each on a fresh connection.
        # Settings > Downloads' retries (attempts = retries + 1), else 3 attempts.
        max_connection_attempts=int(_SETTINGS["retries"]) + 1 if _SETTINGS["retries"] else 3,
        request_timeout=float(timeout_seconds) if timeout_seconds else 20.0,
        rate_controller=lambda ctx: _FailFastRateController(ctx),
    )
    if session_cookies and session_cookies.get("sessionid"):
        cookies = dict(session_cookies)
        # load_session() reads csrftoken unconditionally for its X-CSRFToken header.
        cookies.setdefault("csrftoken", "")
        # Any non-empty username marks the context as logged in; the real username isn't needed
        # to fetch a post, and test_login() would cost an extra request against the rate limit.
        loader.load_session(cookies.get("ds_user_id") or "user", cookies)
    loader.context.write_raw = _write_raw(loader.context)
    if proxy_url:
        # Only the main session: Instaloader makes a fresh session for each query and each file,
        # and those get the proxy from the environment PythonRuntime sets for every job.
        loader.context._session.proxies = {"http": proxy_url, "https": proxy_url}
    return loader


def _friendly_error(exc):
    if isinstance(exc, _ProxyUnsupported):
        return "Instaloader can't use a SOCKS proxy — use an http:// proxy, or turn off Instaloader in Settings"
    if isinstance(exc, _LoginWalled):
        return ("Instagram is limiting downloads without an account from this connection — try again later, "
                "or use Instagram cookies (Settings > Cookies & Login)")
    if isinstance(exc, _RateLimited):
        return "Instagram is rate-limiting requests right now — try again in a few minutes"
    if isinstance(exc, instaloader.exceptions.LoginRequiredException):
        return "Instagram requires a logged-in session for this post — add Instagram cookies in Settings > Cookies & Login"
    if isinstance(exc, instaloader.exceptions.BadResponseException):
        return "Instagram didn't return this post — it may be private, age-restricted, or need a logged-in session"
    if isinstance(exc, instaloader.exceptions.ConnectionException):
        return f"Couldn't reach Instagram: {exc}"
    return f"{type(exc).__name__}: {exc}"


def _fresh_cache(path):
    return bool(path) and os.path.isfile(path) and time.time() - os.path.getmtime(path) < _INFO_CACHE_MAX_AGE_SECONDS


def _save_post(post, path):
    """Best-effort: a failure only means the download fetches the post again, same as before."""
    if not path:
        return
    try:
        os.makedirs(os.path.dirname(path), exist_ok=True)
        tmp = path + ".tmp"
        instaloader.save_structure_to_file(post, tmp)
        os.replace(tmp, path)
    except Exception:  # noqa: BLE001
        pass


def _fetch_post(url, cookies_path, proxy_url, timeout_seconds, info_cache_path=None):
    """(loader, post, from_cache). Uses the preview's saved post when it's recent (see
    _INFO_CACHE_MAX_AGE_SECONDS) — skipping the metadata request entirely — otherwise tries the
    saved Instagram session first when there is one, then anonymously: an expired session fails
    outright where a public post would have worked without it."""
    shortcode = shortcode_of(url)
    if not shortcode:
        raise ValueError("Not an Instagram post or reel link")
    _check_proxy(proxy_url)
    session = _read_instagram_cookies(cookies_path)
    if _fresh_cache(info_cache_path):
        try:
            loader = _new_loader(session if session.get("sessionid") else None, proxy_url, timeout_seconds)
            post = instaloader.load_structure_from_file(loader.context, info_cache_path)
            if isinstance(post, Post) and post.shortcode == shortcode:
                return loader, post, True
        except Exception:  # noqa: BLE001 — unreadable cache: just fetch normally
            pass
    attempts = [session, None] if session.get("sessionid") else [None]
    last_exc = None
    for cookies in attempts:
        loader = _new_loader(cookies, proxy_url, timeout_seconds)
        try:
            return loader, Post.from_shortcode(loader.context, shortcode), False
        except _RateLimited:
            raise
        except instaloader.exceptions.LoginRequiredException as exc:
            # Without an account: a post Instagram wants a login for, or Instagram sending this
            # connection to the login page for everything. Its home page tells them apart.
            last_exc = _LoginWalled() if cookies is None and _login_walled(loader.context) else exc
        except Exception as exc:  # noqa: BLE001 — every failure is reported, not just Instaloader's
            last_exc = exc
    raise last_exc


def _media_items(post):
    """[(num, is_video, media_url, preview_url)] in carousel order, 1-based like gallery-dl."""
    if post.typename == "GraphSidecar":
        return [
            (i, node.is_video, node.video_url if node.is_video else node.display_url, node.display_url)
            for i, node in enumerate(post.get_sidecar_nodes(), start=1)
        ]
    return [(1, post.is_video, post.video_url if post.is_video else post.url, post.url)]


def _clean(text, limit=None):
    text = _BAD_FILENAME_CHARS.sub(" ", text or "")
    text = re.sub(r"\s+", " ", text).strip().rstrip(".")
    if limit is not None and len(text) > limit:
        text = text[:limit].rstrip()
    return text


def _caption_line(post):
    caption = post.caption or ""
    first = next((ln for ln in caption.splitlines() if ln.strip()), "")
    return first


def _display_title(post):
    owner = post.owner_username or "instagram"
    caption = _clean(_caption_line(post), 60)
    return f"{owner} - {caption}" if caption else owner


def _parse_item_filter(item_filter):
    m = _ITEM_FILTER_RE.search(item_filter or "")
    if not m:
        return None
    return {int(n) for n in m.group(1).replace(" ", "").split(",") if n}


def _read_archive(path):
    if not path or not os.path.isfile(path):
        return set()
    with open(path, encoding="utf-8") as f:
        return {ln.strip() for ln in f if ln.strip()}


def _append_archive(path, key):
    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write(key + "\n")


def _new_collection_loader(cookies_path, proxy_url, timeout_seconds, require_cookies=False):
    cookies = _read_instagram_cookies(cookies_path)
    if require_cookies and not cookies:
        raise ValueError("Instagram stories and highlights require a signed-in account (Settings > Cookies & Login)")
    loader = _new_loader(cookies, proxy_url, timeout_seconds)
    return loader, cookies


def _story_item_tuple(num, item, owner_fallback, subcategory):
    is_video = bool(item.is_video)
    media_url = item.video_url if is_video else item.url
    preview_url = item.url
    owner = getattr(item, "owner_username", None) or owner_fallback or "instagram"
    key = f"{subcategory}_{item.mediaid}"
    return (num, key, is_video, media_url, preview_url, owner, "", item.date_utc, subcategory)


def _fetch_collection(kind, value, cookies_path, proxy_url, timeout_seconds, max_items=None):
    """Fetch stories, highlights, or profile posts as a normalized list of
    (num, key, is_video, media_url, preview_url, owner, caption, date_utc, subcategory)."""
    require_cookies = kind in ("story", "highlight")
    loader, cookies = _new_collection_loader(cookies_path, proxy_url, timeout_seconds, require_cookies=require_cookies)
    try:
        if kind == "story":
            username, story_pk = value
            profile = Profile.from_username(loader.context, username)
            raw_items = []
            for story in loader.get_stories(userids=[profile.userid]):
                for s_item in story.get_items():
                    raw_items.append(s_item)
            if story_pk:
                matched = [it for it in raw_items if str(it.mediaid) == str(story_pk)]
                if matched:
                    raw_items = matched
            if not raw_items:
                raise ValueError(f"No active stories found for @{username}")
            items = [_story_item_tuple(i, it, username, "story") for i, it in enumerate(raw_items, start=1)]
            thumb = items[0][4] if items else None
            return loader, items, f"{username} - Stories", thumb, username

        if kind == "highlight":
            highlight_id = str(value)
            hl = Highlight(loader.context, {"id": highlight_id, "title": ""})
            raw_items = list(hl.get_items())
            if not raw_items:
                raise ValueError("No items found in this Instagram highlight")
            owner = getattr(raw_items[0], "owner_username", None) or "instagram"
            items = [_story_item_tuple(i, it, owner, "highlight") for i, it in enumerate(raw_items, start=1)]
            thumb = items[0][4] if items else None
            return loader, items, f"{owner} - Highlight {highlight_id}", thumb, owner

        if kind == "profile":
            username = value
            profile = Profile.from_username(loader.context, username)
            items = []
            num = 0
            for post in profile.get_posts():
                caption = _caption_line(post)
                post_items = _media_items(post)
                multi = post.typename == "GraphSidecar"
                for sub_num, is_video, media_url, preview_url in post_items:
                    num += 1
                    key = f"{post.shortcode}_{sub_num}" if multi else post.shortcode
                    items.append((num, key, is_video, media_url, preview_url, post.owner_username or username, caption, post.date_utc, "profile"))
                    if max_items is not None and len(items) >= max_items:
                        break
                if max_items is not None and len(items) >= max_items:
                    break
            if not items:
                raise ValueError(f"No posts found for @{username}")
            thumb = profile.profile_pic_url or items[0][4]
            return loader, items, f"{username}", thumb, username
    except instaloader.exceptions.LoginRequiredException as exc:
        raise _LoginWalled() if not cookies else exc
    raise ValueError(f"Unsupported Instagram target: {kind}")


def _download_collection(loader, items, title, thumb_url, owner_fallback, download_dir, item_filter,
                         archive_path, write_info_files, emit, filename_format, sleep_interval_seconds):
    wanted = _parse_item_filter(item_filter)
    if wanted is not None:
        items = [it for it in items if it[0] in wanted]
    done = _read_archive(archive_path)

    emit(event("total", count=len(items)))
    pending = [it[3] for it in items if it[1] not in done]
    if len(pending) <= 25:
        sizes = _content_lengths(loader, pending)
        if pending and all(m in sizes for m in pending):
            emit(event("size", bytes=sum(sizes[m] for m in pending)))
    else:
        sizes = {}
    emit(event("title", title=title))
    if thumb_url:
        emit(event("thumbnail", url=thumb_url))

    os.makedirs(download_dir, exist_ok=True)
    used_names = set()

    def item_name(num, key, is_video, owner, caption, date_utc, subcategory):
        name = None
        if filename_format:
            clean_cap = _clean(caption)
            name = custom_names.render(filename_format, {
                "category": "instagram", "subcategory": subcategory,
                "poster_name": owner or "", "username": owner or "", "author": owner or "",
                "title": clean_cap, "content": clean_cap, "description": caption or "",
                "id": key, "shortcode": key, "post_shortcode": key,
                "filename": key, "short_id": key, "num": num, "count": len(items),
                "date": date_utc.strftime("%Y-%m-%d %H:%M:%S") if date_utc else "",
                "extension": "mp4" if is_video else "jpg",
                "likes": 0, "type": "video" if is_video else "image",
            })
            if name and name in used_names:
                name = f"{name} [{key}]"
        if not name:
            cap_part = _clean(caption, 60)
            base_label = f"{owner} - {cap_part}" if cap_part else (owner or owner_fallback or "instagram")
            name = f"{_clean(base_label, 90) or key} [{key}]"
        name = _restricted(name)
        ext = ".mp4" if is_video else ".jpg"
        name = custom_names.fit_name(name + ext)[:-len(ext)]
        if name in used_names:
            name = custom_names.fit_name(f"{name} [{key}]{ext}")[:-len(ext)]
        used_names.add(name)
        return name

    saved = 0
    fetched_one = False
    for num, key, is_video, media_url, _preview, owner, caption, date_utc, subcategory in items:
        if key in done:
            continue
        if not media_url:
            continue
        max_bytes = _SETTINGS["max_filesize"]
        if max_bytes and sizes.get(media_url, 0) > max_bytes:
            continue
        base = os.path.join(download_dir, item_name(num, key, is_video, owner, caption, date_utc, subcategory))
        if sleep_interval_seconds and fetched_one:
            time.sleep(random.uniform(2, max(2, int(sleep_interval_seconds))))
        fetched_one = True
        try:
            for leftover in (base + ext + temp for ext in _MEDIA_EXTENSIONS for temp in ("", ".temp")):
                if os.path.isfile(leftover):
                    os.remove(leftover)
            loader.download_pic(base, media_url, date_utc)
        except _TooLarge:
            continue
        except Exception as exc:  # noqa: BLE001
            emit(event("error", message=f"ERROR: {_friendly_error(exc)}"))
            continue
        prefix = os.path.basename(base) + "."
        produced = sorted(n for n in os.listdir(download_dir)
                          if n.startswith(prefix) and os.path.splitext(n)[1].lower() in _MEDIA_EXTENSIONS)
        if not produced:
            continue
        _append_archive(archive_path, key)
        emit(event("file", path=os.path.abspath(os.path.join(download_dir, produced[0])), **uploaded_field(date_utc)))
        if write_info_files:
            try:
                if caption:
                    with open(base + ".description", "w", encoding="utf-8") as f:
                        f.write(caption)
                with open(base + ".json", "w", encoding="utf-8") as f:
                    json.dump({
                        "id": key,
                        "username": owner or owner_fallback or "instagram",
                        "caption": caption or "",
                        "date": date_utc.isoformat() if date_utc else None,
                        "subcategory": subcategory,
                        "is_video": bool(is_video),
                    }, f, ensure_ascii=False, default=str)
            except Exception:  # noqa: BLE001 — sidecars are best-effort
                pass
        saved += 1

    return "ok" if saved or not any(it[1] not in done for it in items) else "error"


def _list_collection_json(loader, items):
    sizes = _content_lengths(loader, [it[3] for it in items[:25]]) if len(items) <= 25 else {}
    out = []
    for num, key, is_video, media_url, preview_url, owner, caption, _date_utc, _sub in items:
        out.append([3, preview_url, {
            "num": num,
            "filename": key,
            "extension": "mp4" if is_video else "jpg",
            "description": caption,
            "username": owner,
            **({"filesize": sizes[media_url]} if media_url in sizes else {}),
        }])
    return json.dumps(out, ensure_ascii=False)


def download(url, download_dir, cookies_path=None, item_filter=None, archive_path=None,
             write_info_files=False, proxy_url=None, socket_timeout_seconds=None, emit=print,
             info_cache_path=None, filename_format=None, sleep_interval_seconds=None,
             limit_rate=None, retries=None, max_filesize=None, restrict_filenames=False,
             force_ipv4=False, no_check_certificates=False):
    _SETTINGS.update(limit_rate=_parse_size(limit_rate), max_filesize=_parse_size(max_filesize),
                     restrict=restrict_filenames)
    _apply_network_settings(retries, no_check_certificates, force_ipv4)
    try:
        url = _resolve_share_url(url, cookies_path, proxy_url, socket_timeout_seconds)
        kind, value = parse_target(url)
        if kind in ("story", "highlight", "profile"):
            loader, items, title, thumb_url, owner = _fetch_collection(
                kind, value, cookies_path, proxy_url, socket_timeout_seconds,
            )
            return _download_collection(
                loader, items, title, thumb_url, owner, download_dir, item_filter,
                archive_path, write_info_files, emit, filename_format, sleep_interval_seconds,
            )
        loader, post, from_cache = _fetch_post(url, cookies_path, proxy_url, socket_timeout_seconds, info_cache_path)
        items = _media_items(post)
        return _download_post(loader, post, from_cache, items, url, download_dir, cookies_path, item_filter,
                              archive_path, write_info_files, proxy_url, socket_timeout_seconds, emit,
                              filename_format, sleep_interval_seconds)
    except Exception as exc:  # noqa: BLE001 — reported as an error line, never a bare traceback
        emit(event("error", message=f"ERROR: {_friendly_error(exc)}"))
        return "error"


def _restricted(name):
    """Settings > Folders' "Restrict filenames": the characters yt-dlp's restricted names keep
    (letters, digits, "_", ".", "-" and the "[id]" brackets), anything else "_" — the same rule
    gallery_dl_wrapper gives gallery-dl, so a file is named alike whichever engine saved it.
    (yt-dlp's own sanitize_filename, used before, also dropped the brackets.)"""
    if not _SETTINGS["restrict"]:
        return name
    return _RESTRICT_RE.sub("_", name).strip("_") or name


def _download_post(loader, post, from_cache, items, url, download_dir, cookies_path, item_filter, archive_path,
                   write_info_files, proxy_url, socket_timeout_seconds, emit, filename_format, sleep_interval_seconds):
    wanted = _parse_item_filter(item_filter)
    if wanted is not None:
        items = [it for it in items if it[0] in wanted]
    done = _read_archive(archive_path)
    shortcode = post.shortcode
    multi = post.typename == "GraphSidecar"

    emit(event("total", count=len(items)))
    # The whole download's size up front, like gallery-dl and yt-dlp report theirs — only when
    # every file to fetch answered, so the queue card never shows a total that's too small.
    pending = [media for num, _v, media, _p in items if (f"{shortcode}_{num}" if multi else shortcode) not in done]
    sizes = _content_lengths(loader, pending)
    if pending and all(m in sizes for m in pending):
        emit(event("size", bytes=sum(sizes[m] for m in pending)))
    title = _display_title(post)
    emit(event("title", title=title))
    if post.url:
        emit(event("thumbnail", url=post.url))

    os.makedirs(download_dir, exist_ok=True)
    # Same "poster - caption [unique-id].ext" shape as the other engines' default filename format,
    # so DownloadWorker's derivePosterCaptionTitle recovers the same display title from it.
    safe_title = _clean(title, 90) or shortcode
    used_names = set()

    def item_name(num, is_video, key):
        """Settings > Folders' filename format (gallery-dl's syntax, see custom_names) when the
        user set their own, else "poster - caption [id]". Kept unique within the post."""
        name = None
        if filename_format:
            caption = _clean(post.caption)
            name = custom_names.render(filename_format, {
                "category": "instagram", "subcategory": "post",
                "poster_name": post.owner_username or "", "username": post.owner_username or "",
                "author": post.owner_username or "",
                "title": caption, "content": caption,
                "description": post.caption or "",
                "id": shortcode, "shortcode": shortcode, "post_shortcode": shortcode,
                "filename": key, "short_id": key, "num": num, "count": len(items),
                "date": post.date_utc.strftime("%Y-%m-%d %H:%M:%S") if post.date_utc else "",
                "extension": "mp4" if is_video else "jpg",
                "likes": post.likes, "type": "video" if is_video else "image",
            })
            if name and name in used_names:
                name = f"{name} [{key}]"
        name = _restricted(name or f"{safe_title} [{key}]")
        # At most custom_names' NAME_MAX_BYTES with its extension (see there): the default name
        # allows 90 characters and a custom format's caption 150, up to ~600 bytes in Japanese
        # or emoji, past Android's 255.
        ext = ".mp4" if is_video else ".jpg"
        name = custom_names.fit_name(name + ext)[:-len(ext)]
        if name in used_names:
            name = custom_names.fit_name(f"{name} [{key}]{ext}")[:-len(ext)]
        used_names.add(name)
        return name

    saved = 0
    fetched_one = False
    fresh_urls = {}  # filled only if saved links turn out to be expired, see below
    for num, is_video, media_url, _preview in items:
        key = f"{shortcode}_{num}" if multi else shortcode
        if key in done:
            continue
        if not media_url:
            emit(event("error", message=f"ERROR: Instagram didn't provide a download link for item {num} of this post"))
            continue
        max_bytes = _SETTINGS["max_filesize"]
        if max_bytes and sizes.get(media_url, 0) > max_bytes:
            continue  # skipped, not failed: the same as yt-dlp's and gallery-dl's max file size
        base = os.path.join(download_dir, item_name(num, is_video, key))
        # Settings > Downloads' sleep interval: a random 2-to-N second pause before each file but
        # the first, like yt-dlp's --min/--max-sleep-interval.
        if sleep_interval_seconds and fetched_one:
            time.sleep(random.uniform(2, max(2, int(sleep_interval_seconds))))
        fetched_one = True
        try:
            for leftover in (base + ext + temp for ext in _MEDIA_EXTENSIONS for temp in ("", ".temp")):
                if os.path.isfile(leftover):
                    os.remove(leftover)
            media_url = fresh_urls.get(num, media_url)
            try:
                loader.download_pic(base, media_url, post.date_utc)
            except _TooLarge:
                raise
            except Exception:  # noqa: BLE001
                if not from_cache:
                    raise
                # The preview's saved media links didn't work (expired): fetch the post fresh
                # once and use its links for this item and every one after it (fresh_urls is
                # looked up per item above — the loop itself keeps iterating the original list).
                loader, post, from_cache = _fetch_post(url, cookies_path, proxy_url, socket_timeout_seconds)
                fresh_urls.update({n: m for n, _v, m, _p in _media_items(post)})
                media_url = fresh_urls.get(num, media_url)
                loader.download_pic(base, media_url, post.date_utc)
        except _TooLarge:
            continue
        except Exception as exc:  # noqa: BLE001
            emit(event("error", message=f"ERROR: {_friendly_error(exc)}"))
            continue
        prefix = os.path.basename(base) + "."
        produced = sorted(n for n in os.listdir(download_dir)
                          if n.startswith(prefix) and os.path.splitext(n)[1].lower() in _MEDIA_EXTENSIONS)
        if not produced:
            continue
        _append_archive(archive_path, key)
        emit(event("file", path=os.path.abspath(os.path.join(download_dir, produced[0])), **uploaded_field(post.date_utc)))
        saved += 1

    if write_info_files and saved:
        info_base = os.path.join(download_dir, _restricted(f"{safe_title} [{shortcode}]"))
        try:
            with open(info_base + ".description", "w", encoding="utf-8") as f:
                f.write(post.caption or "")
            with open(info_base + ".json", "w", encoding="utf-8") as f:
                json.dump(post._node, f, ensure_ascii=False, default=str)
        except Exception:  # noqa: BLE001 — sidecars are best-effort, the media already landed
            pass
    # Everything already in the archive (a resumed download that had finished) is still success.
    return "ok" if saved or not any((f"{shortcode}_{n}" if multi else shortcode) not in done for n, *_ in items) else "error"


def list_items(url, cookies_path=None, proxy_url=None, socket_timeout_seconds=None, info_cache_path=None):
    try:
        url = _resolve_share_url(url, cookies_path, proxy_url, socket_timeout_seconds)
        kind, value = parse_target(url)
        if kind in ("story", "highlight", "profile"):
            loader, items, _title, _thumb, _owner = _fetch_collection(
                kind, value, cookies_path, proxy_url, socket_timeout_seconds,
                max_items=_MAX_PROFILE_LIST_ITEMS if kind == "profile" else None,
            )
            return _list_collection_json(loader, items)
        _loader, post, _cached = _fetch_post(url, cookies_path, proxy_url, socket_timeout_seconds)
        items = _media_items(post)
        # After _media_items, so the full metadata it may have fetched is saved along with it.
        _save_post(post, info_cache_path)
        return _list_json(_loader, post, items)
    except Exception as exc:  # noqa: BLE001
        message = _friendly_error(exc)
        return json.dumps([[-1, {"error": type(exc).__name__, "message": message}]])


def _content_lengths(loader, urls, timeout=4.0, deadline=6.0):
    """{url: size} for whichever of Instagram's [urls] answered within [deadline] seconds (a slow
    or missing size never holds up what it decorates). Asked as a browser starts fetching a file:
    the loader's user agent and Chrome's headers, a one-byte ranged GET (not a HEAD, which no
    browser sends), a few at a time; through requests, which keeps the headers' names as given
    (urllib's net_resilience.content_lengths sends "User-agent", "Sec-ch-ua")."""
    import queue
    import requests
    import threading
    ua = loader.context.user_agent
    wanted = list(dict.fromkeys(u for u in urls if isinstance(u, str) and u.startswith("https://")))
    if not wanted:
        return {}

    todo = queue.SimpleQueue()
    for u in wanted:
        todo.put(u)
    done = queue.SimpleQueue()
    stop = time.monotonic() + deadline

    def work():
        session = requests.Session()
        if _IMPERSONATE:
            browser_tls.mount(session, ua)
        try:
            while time.monotonic() < stop:
                try:
                    url = todo.get_nowait()
                except queue.Empty:
                    return
                headers = {**_media_headers(ua, url), "Range": "bytes=0-0"}
                try:
                    with session.get(url, headers=headers, stream=True, timeout=timeout) as resp:
                        total = (resp.headers.get("Content-Range") or "").rpartition("/")[2]
                        done.put((url, int(total) if total.isdigit() else None))
                except Exception:  # noqa: BLE001 — no size is fine
                    done.put((url, None))
        finally:
            try:
                for adapter in session.adapters.values():
                    close_local = getattr(adapter, "close_thread_session", None)
                    if close_local:
                        close_local()
                session.close()
            except Exception:  # noqa: BLE001
                pass

    for _ in range(min(4, len(wanted))):
        threading.Thread(target=work, daemon=True).start()
    out = {}
    while len(out) < len(wanted):
        left = stop - time.monotonic()
        if left <= 0:
            break
        try:
            url, size = done.get(timeout=left)
        except queue.Empty:
            break
        if size:
            out[url] = size
    return out


def _list_json(_loader, post, items):
    caption = post.caption or ""
    # Asked from Instagram's media servers in parallel (a few seconds at most): Instaloader itself
    # doesn't list sizes, and the preview shows how big the download will be.
    sizes = _content_lengths(_loader, [media for _n, _v, media, _p in items])
    out = []
    for num, is_video, media_url, preview_url in items:
        # The preview image doubles as the picker thumbnail for a video item too — the extension
        # alone is what marks it as a video (VideoSiteRouter.isVideoFilename).
        out.append([3, preview_url, {
            "num": num,
            "filename": f"{post.shortcode}_{num}",
            "extension": "mp4" if is_video else "jpg",
            "description": caption,
            "username": post.owner_username,
            **({"filesize": sizes[media_url]} if media_url in sizes else {}),
            # A single video's length (a carousel's videos don't have theirs listed): the
            # Configure sheet offers a GIF for a short one.
            **({"duration": duration} if len(items) == 1 and is_video and (duration := _video_duration(post)) else {}),
        }])
    return json.dumps(out, ensure_ascii=False)


def _video_duration(post):
    """The post's video length in seconds, or None (Instaloader's video_duration: from the post
    already fetched for its video_url)."""
    try:
        value = post.video_duration
        return float(value) if value and float(value) > 0 else None
    except Exception:
        return None


if __name__ == "__main__":
    # Captions and usernames routinely carry emoji; DownloadWorker reads this pipe as UTF-8, so
    # never let the interpreter's locale guess otherwise (and crash mid-download on one).
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:  # noqa: BLE001
        pass

    def _emit(line):
        print(line, flush=True)

    if len(sys.argv) < 2:
        print("Usage: instaloader_wrapper.py <download|list> ...", file=sys.stderr)
        sys.exit(2)

    _cmd, _rest = sys.argv[1], sys.argv[2:]
    _rest += [""] * (19 - len(_rest))
    if _cmd == "download":
        _USER_AGENT = _s(_rest[17])
        _IMPERSONATE = _rest[18] != "0"
        _status = download(
            url=_rest[0], download_dir=_rest[1], cookies_path=_s(_rest[2]),
            item_filter=_s(_rest[3]), archive_path=_s(_rest[4]),
            write_info_files=(_rest[5] == "1"), proxy_url=_s(_rest[6]),
            socket_timeout_seconds=_s(_rest[7]), emit=_emit,
            info_cache_path=_s(_rest[8]),
            filename_format=_s(_rest[9]),
            sleep_interval_seconds=_s(_rest[10]),
            limit_rate=_s(_rest[11]), retries=_s(_rest[12]), max_filesize=_s(_rest[13]),
            restrict_filenames=(_rest[14] == "1"), force_ipv4=(_rest[15] == "1"),
            no_check_certificates=(_rest[16] == "1"),
        )
        print(event("exit", status=_status), flush=True)
    elif _cmd == "list":
        _USER_AGENT = _s(_rest[5])
        _IMPERSONATE = _rest[6] != "0"
        print(list_items(url=_rest[0], cookies_path=_s(_rest[1]), proxy_url=_s(_rest[2]),
                         socket_timeout_seconds=_s(_rest[3]), info_cache_path=_s(_rest[4])), flush=True)
    else:
        print(f"Unknown command: {_cmd}", file=sys.stderr)
        sys.exit(2)
