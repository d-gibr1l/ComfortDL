"""A browser's own connection for requests-based engines (Instaloader, gallery-dl): Settings ›
Advanced › Impersonate a browser (curl_cffi).

Python's own connection (OpenSSL through urllib3, over HTTP/1.1) tells a site at once it isn't a
browser, whatever the headers say: measured 2026-12-09, requests' JA4 was t13d1812h1_..., and
gallery-dl's own "browser" emulation (a browser's cipher order) still t13d1613h1_ / t13d1713h1_,
all HTTP/1.1, where Chrome's is t13d1516h2_8daaf6152771_... over HTTP/2.

mount(session, user_agent) puts a transport adapter on a requests session that sends through
curl_cffi as the browser [user_agent] names (Chrome, Chrome on Android, Firefox or Safari): its TLS
handshake and HTTP/2. The headers and cookies stay the session's own (the curl side keeps none),
so the engine works with it unchanged. curl_cffi is bundled with the arm64 runtime only; without
it, mount() leaves the session as it is.
"""

import threading

try:
    from curl_cffi import requests as _curl  # bundled with the arm64 runtime only
    AVAILABLE = True
except Exception:  # noqa: BLE001
    _curl = None
    AVAILABLE = False

_ADAPTERS = {}
_LOCK = threading.Lock()


def target(user_agent):
    """curl_cffi's profile for the browser [user_agent] says it is."""
    ua = user_agent or ""
    if "Firefox/" in ua:
        return "firefox"
    if "Chrome/" not in ua and "CriOS/" not in ua and "Safari/" in ua and "Version/" in ua:
        return "safari_ios" if ("iPhone" in ua or "iPad" in ua) else "safari"
    return "chrome_android" if "Android" in ua else "chrome"


def mount(session, user_agent):
    """[session] sending through the browser [user_agent] names, where curl_cffi is bundled."""
    if not AVAILABLE:
        return session
    key = target(user_agent)
    with _LOCK:
        adapter = _ADAPTERS.get(key)
        if adapter is None:
            adapter = _ADAPTERS[key] = _BrowserTlsAdapter(key)
    session.mount("https://", adapter)
    session.mount("http://", adapter)
    return session


class _BrowserTlsAdapter(object):
    """A requests transport through curl_cffi. One curl session per thread, kept open for the job
    (one process), so connections are reused as a browser's are; requests sessions close their
    adapters after each file, so close() leaves it open."""

    def __init__(self, impersonate):
        self._target = impersonate
        self._local = threading.local()

    def _session(self):
        s = getattr(self._local, "session", None)
        if s is None:
            s = self._local.session = _curl.Session(impersonate=self._target, default_headers=False)
        return s

    def send(self, request, stream=False, timeout=None, verify=True, cert=None, proxies=None):
        import email.message
        import requests
        from requests.structures import CaseInsensitiveDict
        headers = dict(request.headers)
        encoding = None
        for name in list(headers):
            if name.lower() == "accept-encoding":
                encoding = headers.pop(name)
        proxy = (proxies or {}).get("https" if request.url.startswith("https") else "http")
        try:
            resp = self._session().request(
                request.method, request.url, headers=headers, data=request.body,
                timeout=timeout if timeout is not None else 30, allow_redirects=False, stream=stream,
                # A CA bundle's path (requests' own setting) as on: curl_cffi checks with its own.
                verify=verify if isinstance(verify, bool) else True, proxy=proxy,
                # curl undoes what it asks for (and sends this as the Accept-Encoding header).
                accept_encoding=encoding, discard_cookies=True)
        except _curl.exceptions.Timeout as err:
            raise requests.exceptions.ReadTimeout(str(err), request=request) from err
        except _curl.exceptions.RequestException as err:
            raise requests.exceptions.ConnectionError(str(err), request=request) from err

        out = requests.Response()
        out.status_code = resp.status_code
        out.reason = getattr(resp, "reason", "") or ""
        out.url = request.url
        out.request = request
        out.connection = self
        items = resp.headers.multi_items()
        # curl already undid the compression: requests mustn't try again.
        out.headers = CaseInsensitiveDict(
            (k, v) for k, v in items if k.lower() not in ("content-encoding", "set-cookie"))
        out.encoding = requests.utils.get_encoding_from_headers(out.headers)
        # Set-Cookie, every one, where requests looks for them (extract_cookies_to_jar).
        msg = email.message.Message()
        for k, v in items:
            msg[k] = v
        out.raw = _CurlRaw(resp, stream, msg)
        requests.cookies.extract_cookies_to_jar(out.cookies, request, out.raw)
        return out

    def close(self):
        pass


class _CurlRaw(object):
    """The response body for requests (read(n)), from curl_cffi's stream or its whole content."""

    # gallery-dl's downloader asks (it then reads the file's first bytes with read(16)).
    chunked = False

    def __init__(self, resp, stream, msg):
        self._resp = resp
        self._chunks = resp.iter_content(chunk_size=64 * 1024) if stream else iter([resp.content])
        self._buffer = b""
        self._original_response = type("_Original", (), {"msg": msg})()
        self.decode_content = True

    def read(self, amt=None, **_kwargs):
        while amt is None or len(self._buffer) < amt:
            chunk = next(self._chunks, None)
            if chunk is None:
                break
            self._buffer += chunk
        if amt is None:
            data, self._buffer = self._buffer, b""
        else:
            data, self._buffer = self._buffer[:amt], self._buffer[amt:]
        return data

    def close(self):
        try:
            self._resp.close()
        except Exception:  # noqa: BLE001
            pass

    def release_conn(self):
        self.close()
