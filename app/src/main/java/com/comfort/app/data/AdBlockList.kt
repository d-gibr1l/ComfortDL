package com.comfort.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** The in-app browser's ad blocker ("Block ads", Settings › Browser): the ad and tracker domains
 * of StevenBlack's unified hosts list (github.com/StevenBlack/hosts, MIT), downloaded rather than
 * shipped in the app and refreshed weekly. A request to a listed domain, or to anything under one,
 * is answered empty by the browser (WebBrowser's shouldInterceptRequest). */
object AdBlockList {
    const val SOURCE_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    sealed class State {
        data object NotDownloaded : State()
        data object Downloading : State()
        data class Ready(val domains: Int, val updatedAt: Long) : State()
        data class Failed(val previous: Ready?) : State()
    }

    private val _state = MutableStateFlow<State>(State.NotDownloaded)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile private var domains: Set<String> = emptySet()
    private val mutex = Mutex()

    private fun file(context: Context) = File(context.filesDir, "adblock/domains.txt")

    /** Whether [host] or a domain it's under (ads.example.com under example.com) is listed. */
    fun isBlocked(host: String?): Boolean = isBlocked(domains, host)

    internal fun isBlocked(set: Set<String>, host: String?): Boolean {
        if (host.isNullOrEmpty() || set.isEmpty()) return false
        var h = host.lowercase().trimEnd('.')
        while (true) {
            if (h in set) return true
            val dot = h.indexOf('.')
            if (dot < 0 || dot == h.length - 1) return false
            h = h.substring(dot + 1)
            // A bare top-level domain ("com") is never on the list; stop before it.
            if (!h.contains('.')) return false
        }
    }

    /** The domains in a hosts file: "0.0.0.0 ads.example.com" lines, comments and the file's own
     * localhost entries left out. */
    internal fun parseHosts(lines: Sequence<String>): Set<String> {
        val out = HashSet<String>(100_000)
        for (raw in lines) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
            if (parts.size < 2 || (parts[0] != "0.0.0.0" && parts[0] != "127.0.0.1")) continue
            for (domain in parts.drop(1)) {
                val d = domain.lowercase().trimEnd('.')
                if (d.isEmpty() || d == "0.0.0.0" || d.startsWith("localhost") || d.endsWith(".localdomain") ||
                    d == "local" || d == "broadcasthost" || d.startsWith("ip6-") || !d.contains('.')) continue
                out += d
            }
        }
        return out
    }

    /** Loads the saved list into memory (once) and fetches a new one if it's missing or a week
     * old. Safe to call whenever the browser opens with the blocker on. */
    suspend fun ensure(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        mutex.withLock {
            val f = file(app)
            if (domains.isEmpty() && f.isFile) load(f)
            if (!f.isFile || System.currentTimeMillis() - f.lastModified() > MAX_AGE_MS) download(app)
        }
    }

    /** Fetches the list now (Settings › Browser › Update now). */
    suspend fun update(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock { download(context.applicationContext) }
    }

    /** What's on disk, without loading it: for the settings page. */
    fun refreshState(context: Context) {
        val f = file(context)
        if (_state.value is State.Downloading) return
        if (domains.isNotEmpty()) {
            _state.value = State.Ready(domains.size, f.lastModified())
        } else if (f.isFile) {
            _state.value = State.Ready(f.useLines { s -> s.count { it.isNotBlank() } }, f.lastModified())
        }
    }

    private fun load(f: File) {
        val set = HashSet<String>(100_000)
        f.forEachLine { if (it.isNotBlank()) set += it.trim() }
        domains = set
        _state.value = State.Ready(set.size, f.lastModified())
    }

    private fun download(context: Context) {
        val previous = _state.value as? State.Ready
        _state.value = State.Downloading
        val f = file(context)
        f.parentFile?.mkdirs()
        val parsed = fetchDomains()
        if (parsed == null || parsed.size < 1000) {
            // A refused or cut-off download keeps the list already in use.
            _state.value = State.Failed(previous ?: (if (domains.isNotEmpty()) State.Ready(domains.size, f.lastModified()) else null))
            return
        }
        val part = File(f.parentFile, "domains.txt.part")
        part.bufferedWriter().use { w -> parsed.forEach { w.write(it); w.write("\n") } }
        f.delete()
        part.renameTo(f)
        domains = parsed
        _state.value = State.Ready(parsed.size, f.lastModified())
    }

    private fun fetchDomains(retries: Int = 3): Set<String>? {
        for (attempt in 1..retries) {
            val result = runCatching {
                val conn = (URL(SOURCE_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Comfort-App")
                }
                try {
                    if (conn.responseCode !in 200..299) null
                    else conn.inputStream.bufferedReader().useLines { parseHosts(it) }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (result != null) return result
            if (attempt < retries) runCatching { Thread.sleep(attempt * 1500L) }
        }
        return null
    }
}
