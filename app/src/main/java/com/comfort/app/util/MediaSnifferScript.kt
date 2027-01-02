package com.comfort.app.util

/**
 * Builds the in-app browser's document-start media-sniffer JavaScript injected by [MediaSniffer].
 *
 * - Wraps `fetch` and `XMLHttpRequest` to spot media responses, HLS/DASH manifests, and inline links.
 * - Scans `<video>`/`<audio>`/`<img>` elements (including attached shadow roots) on a 2 s cadence.
 * - Wraps `MediaSource.addSourceBuffer` to pair MSE tracks and forward chunks while recording.
 * - Notes DRM requests (`requestMediaKeySystemAccess`).
 */
internal object MediaSnifferScript {

    fun build(jsName: String, nonce: String): String = """
        (function () {
          if (window.__comfortSniff) return;
          window.__comfortSniff = true;
          var B = window.$jsName;
          if (!B) return;
          var N = '$nonce';
          var stringify = JSON.stringify;
          var queue = [], timer = null;
          function send(item) {
            queue.push(item);
            if (!timer) timer = setTimeout(function () {
              timer = null;
              var q = queue; queue = [];
              try { B.report(N, stringify(q)); } catch (e) {}
            }, 400);
          }
          function abs(u) { try { return new URL(u, location.href).href; } catch (e) { return null; } }
          function kindOfType(ct) {
            ct = (ct || '').toLowerCase();
            if (/mpegurl|dash\+xml/.test(ct)) return 'stream';
            if (/^audio\//.test(ct)) return 'audio';
            if (/^video\/|^application\/ogg/.test(ct)) return 'video';
            return null;
          }
          function manifest(text) {
            if (!text) return false;
            var t = text.slice(0, 4096).replace(/^\s+/, '');
            return t.indexOf('#EXTM3U') === 0 || /<MPD[\s>]/.test(t);
          }
          var LINK = /https?:\/\/[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4|webm|m4v|mov|m4a|mp3)(?:\?[^\s"'<>\\]*)?(?=["'\s<>\\,\]\}]|$)/gi;
          function links(text, most) {
            if (!text || text.length > 4000000) return;
            text = text.replace(/\\\//g, '/').replace(/\\u0026/gi, '&');
            var m, n = 0;
            LINK.lastIndex = 0;
            while ((m = LINK.exec(text)) && n++ < (most || 50)) send({ u: m[0], t: 'net' });
          }
          // Which file each player's pieces come from, so the playing video's own file can be
          // told apart from others the page preloads (Instagram fetches the next reels too).
          // Matched by content: the first 64 bytes of every response, and of every chunk a
          // page streams one in by (Instagram reads response.body and copies the chunks into
          // new buffers, so the buffer objects themselves can't be followed), are noted with
          // the response's URL; appendBuffer looks its data's first 64 bytes up. No match, no
          // claim. Pieces of a segmented stream (.ts, .m4s) aren't files worth naming.
          var seen = new Map();
          var PIECE = /\.(?:ts|m4s|cmf[va]|aac)(?:[?#]|$)/i;
          function print(bytes) {
            if (!bytes || bytes.byteLength < 16) return null;
            return String.fromCharCode.apply(null, bytes.subarray(0, 64));
          }
          function note(bytes, url) {
            if (!url || PIECE.test(url)) return;
            var f = print(bytes);
            if (!f) return;
            if (seen.size > 3000) seen.clear();
            seen.set(f, url);
          }
          function inspect(url, ct, readText, small) {
            if (!url) return;
            var k = kindOfType(ct);
            if (k) { send({ u: url, t: k, ct: (ct || '').split(';')[0] }); return; }
            // A playlist served as binary (application/octet-stream): read only when it's small,
            // so a video's own bytes are never read.
            if (!/json|text|mpegurl|xml|javascript/i.test(ct || 'text/plain') && !(small && /octet-stream|binary/i.test(ct))) return;
            readText(function (text) {
              if (manifest(text)) send({ u: url, t: 'stream' });
              else links(text);
            });
          }

          var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
          XMLHttpRequest.prototype.open = function (m, u) { this.__cu = u; return XO.apply(this, arguments); };
          XMLHttpRequest.prototype.send = function () {
            var x = this;
            x.addEventListener('load', function () {
              try {
                var ab = x.responseType === 'arraybuffer' && x.response ? new Uint8Array(x.response) : null;
                if (ab) note(ab, x.responseURL || abs(x.__cu));
                inspect(x.responseURL || abs(x.__cu), x.getResponseHeader('content-type'), function (cb) {
                  if (x.responseType === '' || x.responseType === 'text') cb(x.responseText);
                  else if (x.responseType === 'json' && x.response) cb(JSON.stringify(x.response));
                  else if (ab) cb(String.fromCharCode.apply(null, ab.subarray(0, 1024)));
                }, !ab || ab.byteLength < 262144);
              } catch (e) {}
            });
            return XS.apply(this, arguments);
          };

          function readCappedText(resp, maxBytes, cb) {
            try {
              var cloned = resp.clone();
              var body = cloned.body;
              if (!body || !body.getReader) { cloned.text().then(cb, function () {}); return; }
              var reader = body.getReader();
              var dec = new TextDecoder();
              var out = '', total = 0;
              function pump() {
                reader.read().then(function (r) {
                  if (r.done) { cb(out); return; }
                  if (r.value) {
                    total += r.value.byteLength;
                    if (total > maxBytes) { try { reader.cancel(); } catch (e) {} return; }
                    out += dec.decode(r.value, { stream: true });
                  }
                  pump();
                }, function () {});
              }
              pump();
            } catch (e) {}
          }

          var F = window.fetch;
          if (F) window.fetch = function () {
            var p = F.apply(this, arguments);
            p.then(function (r) {
              try {
                if (r.type === 'opaque') return;
                var len = +(r.headers.get('content-length') || 0);
                inspect(r.url, r.headers.get('content-type'), function (cb) {
                  if (len > 4000000) return;
                  if (len > 0) r.clone().text().then(cb, function () {});
                  else readCappedText(r, 4000000, cb);
                }, len > 0 && len < 262144);
              } catch (e) {}
            }, function () {});
            return p;
          };

          try {
            var RP = Response.prototype, RAB = RP.arrayBuffer;
            RP.arrayBuffer = function () {
              var u = this.url;
              return RAB.apply(this, arguments).then(function (b) { note(new Uint8Array(b), u); return b; });
            };
            // A streamed media body: each chunk it gives, however it's consumed — through a
            // reader, or piped on (Instagram pipes it through its own transform and on into a
            // sink, so no reader ever sees it; a pass-through tap goes in front there, at the
            // point the page locks the stream anyway). Only bodies served as media.
            var streamUrl = new WeakMap(), readerUrl = new WeakMap();
            var BODY = Object.getOwnPropertyDescriptor(RP, 'body');
            if (BODY && BODY.get) Object.defineProperty(RP, 'body', {
              configurable: true, enumerable: BODY.enumerable,
              get: function () {
                var b = BODY.get.call(this);
                try {
                  if (b && this.url && /^(?:video|audio)\/|octet-stream/i.test(this.headers.get('content-type') || '')) streamUrl.set(b, this.url);
                } catch (e) {}
                return b;
              },
            });
            function tap(u) {
              return new TransformStream({ transform: function (c, ctl) { if (c instanceof Uint8Array) note(c, u); ctl.enqueue(c); } });
            }
            var RS = ReadableStream.prototype, PT = RS.pipeThrough, PTO = RS.pipeTo, GR = RS.getReader;
            RS.pipeThrough = function (t, o) {
              var u = streamUrl.get(this);
              return u ? PT.call(PT.call(this, tap(u)), t, o) : PT.apply(this, arguments);
            };
            RS.pipeTo = function (d, o) {
              var u = streamUrl.get(this);
              return u ? PTO.call(PT.call(this, tap(u)), d, o) : PTO.apply(this, arguments);
            };
            RS.getReader = function () {
              var r = GR.apply(this, arguments), u = streamUrl.get(this);
              if (u) readerUrl.set(r, u);
              return r;
            };
            var RD = ReadableStreamDefaultReader.prototype.read;
            ReadableStreamDefaultReader.prototype.read = function () {
              var p = RD.apply(this, arguments), u = readerUrl.get(this);
              if (u) p.then(function (c) { if (c && !c.done && c.value instanceof Uint8Array) note(c.value, u); }, function () {});
              return p;
            };
          } catch (e) {}

          try {
            var RK = navigator.requestMediaKeySystemAccess;
            if (RK) navigator.requestMediaKeySystemAccess = function () { send({ t: 'drm' }); return RK.apply(this, arguments); };
          } catch (e) {}

          var MS = window.MediaSource || window.ManagedMediaSource;
          if (MS && MS.prototype.addSourceBuffer) {
            var ASB = MS.prototype.addSourceBuffer, EOS = MS.prototype.endOfStream;
            var frameId = Math.random().toString(36).slice(2, 8), next = 0;
            // blob: URL -> its MediaSource, to find the one behind a <video>.
            var sources = {};
            var sourceKeys = [];
            try {
              var COU = URL.createObjectURL;
              URL.createObjectURL = function (o) {
                var u = COU.apply(this, arguments);
                try {
                  if (o instanceof MS) {
                    sources[u] = o;
                    sourceKeys.push(u);
                    if (sourceKeys.length > 32) { delete sources[sourceKeys.shift()]; }
                  }
                } catch (e) {}
                return u;
              };
              var ROU = URL.revokeObjectURL;
              if (ROU) URL.revokeObjectURL = function (u) {
                try { delete sources[u]; } catch (e) {}
                return ROU.apply(this, arguments);
              };
            } catch (e) {}
            MS.prototype.addSourceBuffer = function (mime) {
              var sb = ASB.apply(this, arguments), ms = this;
              var audio = /^audio\//i.test(String(mime));
              var id = frameId + '-' + (next++), chain = Promise.resolve(), queued = 0;
              send({ t: 'mse' });
              var AB = sb.appendBuffer;
              sb.appendBuffer = function (data) {
                try {
                  var src = seen.get(print(data instanceof ArrayBuffer ? new Uint8Array(data) : new Uint8Array(data.buffer, data.byteOffset, data.byteLength)));
                  if (src) {
                    var fed = ms.__comfortFed || (ms.__comfortFed = {});
                    if (!(src in fed) && Object.keys(fed).length < 8) fed[src] = audio ? 'audio' : 'video';
                  }
                } catch (e) {}
                try {
                  if (B.recording(N) && queued < 32) {
                    var view = data instanceof ArrayBuffer ? new Uint8Array(data) : new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
                    var copy = new Blob([view.slice(0)]);
                    queued++;
                    chain = chain.then(function () {
                      queued--;
                      if (!B.recording(N)) return;
                      return new Promise(function (done) {
                        var fr = new FileReader();
                        fr.onload = function () {
                          try { if (B.recording(N)) B.chunk(N, id, String(mime), String(fr.result).split(',')[1] || ''); } catch (e) {}
                          done();
                        };
                        fr.onerror = function () { done(); };
                        fr.readAsDataURL(copy);
                      });
                    });
                  }
                } catch (e) {}
                return AB.apply(this, arguments);
              };
              return sb;
            };
            if (EOS) MS.prototype.endOfStream = function () {
              try { if (B.recording(N)) B.ended(N); } catch (e) {}
              return EOS.apply(this, arguments);
            };
          }

          // Track shadow roots via attachShadow instead of scanning every DOM element with querySelectorAll('*').
          var shadowRefs = [];
          var hasWeakRef = typeof WeakRef === 'function';
          try {
            var AS = Element.prototype.attachShadow;
            if (AS) Element.prototype.attachShadow = function () {
              var sr = AS.apply(this, arguments);
              if (sr) shadowRefs.push(hasWeakRef ? new WeakRef(sr) : sr);
              return sr;
            };
          } catch (e) {}
          function each(selector, fn) {
            document.querySelectorAll(selector).forEach(fn);
            if (!shadowRefs.length) return;
            var live = [];
            for (var i = 0; i < shadowRefs.length; i++) {
              var sr = hasWeakRef ? shadowRefs[i].deref() : shadowRefs[i];
              if (sr && sr.isConnected !== false) {
                live.push(shadowRefs[i]);
                try { sr.querySelectorAll(selector).forEach(fn); } catch (e) {}
              }
            }
            shadowRefs = live;
          }
          var lastScanJson = '';
          function scan() {
            if (!document.documentElement) return;
            var out = [];
            each('video, audio', function (v) {
              var urls = [v.currentSrc || v.src], po = v.poster ? abs(v.poster) : '';
              v.querySelectorAll('source').forEach(function (s) { urls.push(s.src); });
              urls.forEach(function (u) {
                if (!u) return;
                if (u.indexOf('blob:') === 0) {
                  out.push({ t: 'mse', po: po });
                  // The files this player is built from, as this element: playing or not.
                  var fed = (sources[u] || {}).__comfortFed || {};
                  // A video file with its sound in a file of its own (Instagram's): paired.
                  var pa = Object.keys(fed).filter(function (f) { return fed[f] === 'audio'; })[0] || '';
                  Object.keys(fed).forEach(function (f) {
                    var a = fed[f] === 'audio';
                    out.push({ u: f, t: a ? 'audio' : 'video', w: a ? 0 : v.videoWidth || 0, h: a ? 0 : v.videoHeight || 0, p: !v.paused, po: a ? '' : po, pa: a ? '' : pa });
                  });
                  return;
                }
                out.push({ u: u, t: v.tagName.toLowerCase(), w: v.videoWidth || 0, h: v.videoHeight || 0, p: !v.paused, po: po });
              });
            });
            each('img', function (i) {
              if (i.currentSrc && i.naturalWidth >= 200) out.push({ u: i.currentSrc, t: 'img', w: i.naturalWidth, h: i.naturalHeight, p: false });
            });
            if (window === window.top) {
              var og = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
              if (og && og.content) out.push({ u: abs(og.content), t: 'og' });
            }
            // Before anything plays: the page's own video tag (og:video; a player page, not a
            // file, is dropped by its extension) and the links in players' inline settings
            // (JW Player, Video.js, a file host's <script>), each script read once.
            document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"], meta[name="twitter:player:stream"]').forEach(function (m) {
              var u = m.content && abs(m.content);
              if (u) out.push({ u: u, t: 'net' });
            });
            document.querySelectorAll('script:not([src])').forEach(function (sc) {
              if (read.has(sc)) return;
              read.add(sc);
              var t = sc.textContent;
              if (t && t.length < 500000) links(t, 8);
            });
            if (out.length) {
              var payload = JSON.stringify(out);
              if (payload !== lastScanJson) {
                lastScanJson = payload;
                try { B.report(payload); } catch (e) {}
              }
            }
          }
          var read = new WeakSet();
          setInterval(scan, 2000);
          document.addEventListener('DOMContentLoaded', scan);
          document.addEventListener('play', function () { setTimeout(scan, 300); }, true);
        })();
    """.trimIndent()
}
