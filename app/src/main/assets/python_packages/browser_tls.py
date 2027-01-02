"""A browser's own connection for requests-based engines (Instaloader, gallery-dl): Settings ›
Advanced › Impersonate a browser (curl_cffi).

Python's own connection (OpenSSL through urllib3, over HTTP/1.1) tells a site at once it isn't a
browser, whatever the headers say: measured 2026-12-09, requests' JA4 was t13d1812h1_..., and
gallery-dl's own "browser" emulation (a browser's cipher order) still t13d1613h1_ / t13d1713h1_,
all HTTP/1.1, where Chrome's is t13d1516h2_8daaf6152771_... over HTTP/2.

mount(session, user_agent) puts a transport adapter on a requests session that sends through
curl_cffi as the browser [user_agent] names (Chrome, Chrome on Android, Firefox or Safari): its TLS
handshake and HTTP/2. The headers and cookies stay the session's own (the curl side keeps none),
so the engine works with it unchanged. curl_cffi is bundled with the arm64-v8a and armeabi-v7a
runtimes; without it, mount() leaves the session as it is.
"""

import threading

try:
    from curl_cffi import requests as _curl  # bundled with arm64-v8a and armeabi-v7a runtimes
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
    try:
        import net_resilience
        net_resilience.patch_curl_cffi()
    except Exception:  # noqa: BLE001
        pass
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
            # Settings › Force IPv4 (net_resilience.force_ipv4, which both engines' wrappers set):
            # the engine's own IPv4 setting lived in the adapter this one replaces, and curl
            # doesn't connect through Python's sockets.
            from curl_cffi.const import CurlIpResolve, CurlOpt
            options = {CurlOpt.IPRESOLVE: CurlIpResolve.V4} if _ipv4_only() else None
            s = self._local.session = _curl.Session(
                impersonate=self._target, default_headers=False, curl_options=options)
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
        proxy = requests.utils.select_proxy(request.url, proxies)
        eff_timeout = timeout if timeout is not None else 30
        if isinstance(eff_timeout, (int, float)):
            eff_timeout = (float(eff_timeout), float(eff_timeout))
        elif isinstance(eff_timeout, tuple) and len(eff_timeout) == 2:
            c_t, r_t = eff_timeout
            if c_t is None and r_t is None:
                eff_timeout = (30.0, 30.0)
            else:
                eff_timeout = (float(c_t if c_t is not None else r_t), float(r_t if r_t is not None else c_t))
        try:
            resp = self._session().request(
                request.method, request.url, headers=headers, data=request.body,
                timeout=eff_timeout, allow_redirects=False, stream=stream,
                # A CA bundle's path (requests' own setting) as on: curl_cffi checks with its own.
                verify=verify if isinstance(verify, bool) else True, proxy=proxy,
                # curl undoes what it asks for (and sends this as the Accept-Encoding header).
                accept_encoding=encoding, discard_cookies=True)
        except _curl.exceptions.RequestException as err:
            raise _as_requests_error(err, request=request) from err

        out = requests.Response()
        out.status_code = resp.status_code
        out.reason = getattr(resp, "reason", "") or ""
        out.url = request.url
        out.request = request
        out.connection = self
        items = resp.headers.multi_items()
        # curl already undid non-identity compression: requests mustn't try again, and the
        # server's compressed Content-Length no longer matches the decoded body length.
        decompressed = any(
            k.lower() == "content-encoding" and (v or "").strip().lower() not in ("", "identity")
            for k, v in items
        )
        skipped_headers = {"content-encoding", "set-cookie"}
        if decompressed:
            skipped_headers.add("content-length")
        out.headers = CaseInsensitiveDict(
            (k, v) for k, v in items if k.lower() not in skipped_headers)
        out.encoding = requests.utils.get_encoding_from_headers(out.headers)
        # Set-Cookie, every one, where requests looks for them (extract_cookies_to_jar).
        msg = email.message.Message()
        for k, v in items:
            msg[k] = v
        out.raw = _CurlRaw(resp, stream, msg)
        requests.cookies.extract_cookies_to_jar(out.cookies, request, out.raw)
        return out

    def close_thread_session(self):
        s = getattr(self._local, "session", None)
        if s is not None:
            self._local.session = None
            try:
                s.close()
            except Exception:  # noqa: BLE001
                pass

    def close(self):
        pass


def _ipv4_only():
    import socket
    try:
        import net_resilience
    except Exception:  # noqa: BLE001
        return False
    return net_resilience._forced_family == socket.AF_INET


def _as_requests_error(err, request=None):
    """[err] from curl_cffi as the requests error the engines retry on (curl_cffi's own aren't
    requests exceptions, so a reset or stall mid-file wasn't retried, and stopped the gallery)."""
    import requests
    if isinstance(err, _curl.exceptions.Timeout):
        return requests.exceptions.ReadTimeout(str(err), request=request)
    if isinstance(err, _curl.exceptions.SSLError):
        return requests.exceptions.SSLError(str(err), request=request)
    if isinstance(err, _curl.exceptions.ProxyError):
        return requests.exceptions.ProxyError(str(err), request=request)
    return requests.exceptions.ConnectionError(str(err), request=request)


class _CurlRaw(object):
    """The response body for requests (read(n)), from curl_cffi's stream or its whole content."""

    # gallery-dl's downloader asks (it then reads the file's first bytes with read(16)).
    chunked = False

    def __init__(self, resp, stream, msg):
        self._resp = resp
        self._closed = False
        self._chunks = resp.iter_content(chunk_size=64 * 1024) if stream else iter([resp.content])
        self._buffer = bytearray()
        self._pos = 0
        self._original_response = type("_Original", (), {"msg": msg})()
        self.decode_content = True

    def read(self, amt=None, **_kwargs):
        if amt is None:
            parts = [bytes(memoryview(self._buffer)[self._pos:])] if self._pos < len(self._buffer) else []
            self._buffer.clear()
            self._pos = 0
            while True:
                try:
                    chunk = next(self._chunks, None)
                except _curl.exceptions.RequestException as err:
                    self.close()
                    raise _as_requests_error(err) from err
                if chunk is None:
                    self.close()
                    break
                parts.append(chunk)
            return b"".join(parts)
        while len(self._buffer) - self._pos < amt:
            try:
                chunk = next(self._chunks, None)
            except _curl.exceptions.RequestException as err:
                self.close()
                raise _as_requests_error(err) from err
            if chunk is None:
                self.close()
                break
            if self._pos > 0 and self._pos >= len(self._buffer):
                self._buffer.clear()
                self._pos = 0
            self._buffer.extend(chunk)
        end = min(len(self._buffer), self._pos + amt)
        data = bytes(memoryview(self._buffer)[self._pos:end])
        self._pos = end
        if self._pos >= len(self._buffer):
            self._buffer.clear()
            self._pos = 0
        elif self._pos >= 65536:
            del self._buffer[:self._pos]
            self._pos = 0
        return data

    def close(self):
        if self._closed:
            return
        self._closed = True
        try:
            self._resp.close()
        except Exception:  # noqa: BLE001
            pass

    def release_conn(self):
        self.close()
