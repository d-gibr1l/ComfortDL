package com.comfort.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The in-app browser's bookmarks and history, each a small JSON file in the app's files folder,
 * held in memory once read. History keeps one entry per address (its last visit and how many),
 * newest first, at most [HISTORY_MAX]. A private tab records nothing here.
 */
object BrowserStore {
    @Serializable
    data class Bookmark(val url: String, val title: String, val addedAt: Long)

    @Serializable
    data class Visit(val url: String, val title: String, val lastVisit: Long, val visits: Int = 1)

    /** A tile on the start page. */
    @Serializable
    data class Shortcut(val url: String, val title: String)

    /** One row the address bar suggests: a bookmark, or a page from history. */
    data class Suggestion(val url: String, val title: String, val bookmarked: Boolean)

    const val HISTORY_MAX = 1000

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile private var loaded = false

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    /** Newest first. */
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _shortcuts = MutableStateFlow<List<Shortcut>>(emptyList())
    /** In the order shown. Until the user changes them, the sites Comfort starts with. */
    val shortcuts: StateFlow<List<Shortcut>> = _shortcuts.asStateFlow()

    val DEFAULT_SHORTCUTS = listOf(
        Shortcut("https://www.google.com", "Google"),
        Shortcut("https://m.youtube.com", "YouTube"),
        Shortcut("https://x.com", "X"),
        Shortcut("https://www.instagram.com", "Instagram"),
        Shortcut("https://www.tiktok.com", "TikTok"),
        Shortcut("https://www.reddit.com", "Reddit"),
        Shortcut("https://www.pixiv.net", "Pixiv"),
        Shortcut("https://vimeo.com", "Vimeo"),
    )
    const val SHORTCUTS_MAX = 16

    private val _history = MutableStateFlow<List<Visit>>(emptyList())
    /** Last visited first. */
    val history: StateFlow<List<Visit>> = _history.asStateFlow()

    private fun bookmarksFile(context: Context) = File(context.applicationContext.filesDir, "browser_bookmarks.json")
    private fun historyFile(context: Context) = File(context.applicationContext.filesDir, "browser_history.json")
    private fun shortcutsFile(context: Context) = File(context.applicationContext.filesDir, "browser_shortcuts.json")
    private fun iconsDir(context: Context) = File(context.applicationContext.filesDir, "browser_icons")

    /** Reads both files once (on the caller's thread: call from IO, or accept a small read). */
    fun load(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            _bookmarks.value = read(bookmarksFile(context), ListSerializer(Bookmark.serializer()))
            _history.value = read(historyFile(context), ListSerializer(Visit.serializer()))
            val shortcuts = shortcutsFile(context)
            _shortcuts.value = if (shortcuts.isFile) read(shortcuts, ListSerializer(Shortcut.serializer())) else DEFAULT_SHORTCUTS
            loaded = true
        }
    }

    private fun <T> read(file: File, serializer: kotlinx.serialization.KSerializer<List<T>>): List<T> =
        runCatching { if (file.isFile) json.decodeFromString(serializer, file.readText()) else emptyList() }
            .onFailure { android.util.Log.w("BrowserStore", "couldn't read ${file.name}", it) }
            .getOrDefault(emptyList())

    private fun <T> write(file: File, serializer: kotlinx.serialization.KSerializer<List<T>>, value: List<T>) {
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(serializer, value))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { android.util.Log.w("BrowserStore", "couldn't save ${file.name}", it) }
    }

    private fun saveBookmarks(context: Context) {
        val app = context.applicationContext
        scope.launch { synchronized(lock) { write(bookmarksFile(app), ListSerializer(Bookmark.serializer()), _bookmarks.value) } }
    }

    private fun saveShortcuts(context: Context) {
        val app = context.applicationContext
        scope.launch { synchronized(lock) { write(shortcutsFile(app), ListSerializer(Shortcut.serializer()), _shortcuts.value) } }
    }

    // History changes with every page: written at most once a second.
    private var historySave: Job? = null
    private fun saveHistory(context: Context) {
        val app = context.applicationContext
        if (historySave?.isActive == true) return
        historySave = scope.launch {
            delay(1_000)
            synchronized(lock) { write(historyFile(app), ListSerializer(Visit.serializer()), _history.value) }
        }
    }

    /** The address bookmarks and history go by: without the #fragment, and without a trailing "/" on
     * a bare site, so "example.com" and "example.com/" are one. */
    fun key(url: String): String {
        val noFragment = url.substringBefore('#')
        val schemeEnd = noFragment.indexOf("://")
        val pathStart = if (schemeEnd < 0) -1 else noFragment.indexOf('/', schemeEnd + 3)
        return if (pathStart >= 0 && pathStart == noFragment.length - 1) noFragment.dropLast(1) else noFragment
    }

    /** Pages worth keeping: http(s) only, not the browser's own blank page. */
    fun recordable(url: String?): Boolean =
        url != null && (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))

    // Bookmarks.

    fun isBookmarked(url: String): Boolean {
        val k = key(url)
        return _bookmarks.value.any { key(it.url) == k }
    }

    /** Adds [url] (or takes it out when it's there). True when it's now a bookmark. */
    fun toggleBookmark(context: Context, url: String, title: String): Boolean {
        load(context)
        val added = synchronized(lock) {
            val k = key(url)
            val now = _bookmarks.value
            val isAdding = now.none { key(it.url) == k }
            _bookmarks.value = if (isAdding) listOf(Bookmark(url, title.ifBlank { url }, System.currentTimeMillis())) + now
            else now.filterNot { key(it.url) == k }
            isAdding
        }
        saveBookmarks(context)
        return added
    }

    fun removeBookmark(context: Context, url: String) {
        load(context)
        synchronized(lock) {
            val k = key(url)
            _bookmarks.value = _bookmarks.value.filterNot { key(it.url) == k }
        }
        saveBookmarks(context)
    }

    fun renameBookmark(context: Context, url: String, title: String) {
        load(context)
        val k = key(url)
        _bookmarks.value = _bookmarks.value.map { if (key(it.url) == k) it.copy(title = title.ifBlank { it.url }) else it }
        saveBookmarks(context)
    }

    // Start page shortcuts.

    fun hasShortcut(url: String): Boolean {
        val k = key(url)
        return _shortcuts.value.any { key(it.url) == k }
    }

    /** False when it's there already or the start page is full ([SHORTCUTS_MAX]). */
    fun addShortcut(context: Context, url: String, title: String): Boolean {
        load(context)
        if (hasShortcut(url) || _shortcuts.value.size >= SHORTCUTS_MAX) return false
        _shortcuts.value = _shortcuts.value + Shortcut(url, title.ifBlank { hostOf(url) })
        saveShortcuts(context)
        return true
    }

    /** [oldUrl]'s tile given a new name and address, in the same place. */
    fun editShortcut(context: Context, oldUrl: String, url: String, title: String) {
        load(context)
        val k = key(oldUrl)
        _shortcuts.value = _shortcuts.value.map { if (key(it.url) == k) Shortcut(url, title.ifBlank { hostOf(url) }) else it }
        saveShortcuts(context)
    }

    fun removeShortcut(context: Context, url: String) {
        load(context)
        val k = key(url)
        _shortcuts.value = _shortcuts.value.filterNot { key(it.url) == k }
        saveShortcuts(context)
    }

    // Site icons, as the page gave them: kept per site so the start page and lists show them
    // without asking another server for them.

    private val ICON_SANITIZE_RE = Regex("[^a-z0-9.-]")

    fun iconFile(context: Context, url: String): File? {
        val host = hostOf(url).takeIf { it.isNotBlank() && it != url } ?: return null
        return File(iconsDir(context), host.replace(ICON_SANITIZE_RE, "_") + ".png")
    }

    fun saveIcon(context: Context, url: String, icon: android.graphics.Bitmap) {
        if (!recordable(url)) return
        val file = iconFile(context, url) ?: return
        val size = 64
        val scaled = runCatching {
            if (icon.width <= size && icon.height <= size) icon
            else android.graphics.Bitmap.createScaledBitmap(icon, size, size, true)
        }.getOrNull() ?: return
        scope.launch {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.outputStream().use { scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }
        }
    }

    // History.

    /** A page was opened: to the top of history, its count up by one. */
    fun recordVisit(context: Context, url: String, title: String) {
        if (!recordable(url)) return
        val app = context.applicationContext
        val nowMs = System.currentTimeMillis()
        scope.launch {
            load(app)
            synchronized(lock) {
                val k = key(url)
                val now = _history.value
                val old = now.firstOrNull { key(it.url) == k }
                val entry = Visit(url, title.ifBlank { old?.title.orEmpty() }, nowMs, (old?.visits ?: 0) + 1)
                _history.value = (listOf(entry) + now.filterNot { key(it.url) == k }).take(HISTORY_MAX)
                saveHistory(app)
            }
        }
    }

    /** The page's title arrived after its visit was recorded. */
    fun updateTitle(context: Context, url: String, title: String) {
        if (title.isBlank() || !recordable(url)) return
        val app = context.applicationContext
        scope.launch {
            load(app)
            synchronized(lock) {
                val k = key(url)
                val now = _history.value
                if (now.none { key(it.url) == k && it.title != title }) return@synchronized
                _history.value = now.map { if (key(it.url) == k) it.copy(title = title) else it }
                saveHistory(app)
            }
        }
    }

    fun removeVisit(context: Context, url: String) {
        load(context)
        synchronized(lock) {
            val k = key(url)
            _history.value = _history.value.filterNot { key(it.url) == k }
            saveHistory(context)
        }
    }

    fun clearHistory(context: Context) {
        load(context)
        val app = context.applicationContext
        synchronized(lock) {
            _history.value = emptyList()
            historySave?.cancel()
        }
        scope.launch {
            synchronized(lock) { historyFile(app).delete() }
            // The icons of sites that are only in history go too; bookmarked and start page ones stay.
            val keep = synchronized(lock) {
                (_bookmarks.value.map { it.url } + _shortcuts.value.map { it.url })
                    .mapNotNull { iconFile(app, it)?.name }.toSet()
            }
            iconsDir(app).listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
        }
    }

    // What the start page and address bar show.

    private class MostVisitedCache(
        val history: List<Visit>,
        val shortcuts: List<Shortcut>,
        val limit: Int,
        val result: List<Visit>,
    )

    @Volatile private var mostVisitedCache: MostVisitedCache? = null

    /** The most visited pages, by site: one per site (its most visited page), [limit] of them,
     * sites already on the start page left out. */
    fun mostVisited(limit: Int = 8): List<Visit> {
        val h = _history.value
        val s = _shortcuts.value
        mostVisitedCache?.let { c ->
            if (c.history === h && c.shortcuts === s && c.limit == limit) return c.result
        }
        val computed = mostVisited(h, s, limit)
        mostVisitedCache = MostVisitedCache(h, s, limit, computed)
        return computed
    }

    internal fun mostVisited(history: List<Visit>, shortcuts: List<Shortcut>, limit: Int): List<Visit> {
        val marked = HashSet<String>(shortcuts.size * 2)
        for (s in shortcuts) marked.add(hostOf(s.url))
        val bestPerHost = HashMap<String, Visit>()
        for (v in history) {
            if (v.visits < 2) continue
            val host = hostOf(v.url)
            if (host in marked) continue
            val existing = bestPerHost[host]
            if (existing == null || v.visits > existing.visits) bestPerHost[host] = v
        }
        return bestPerHost.values.sortedByDescending { it.visits }.take(limit)
    }

    /** What the address bar offers for [query]: bookmarks first, then history (most visited
     * first), matched in the address or title, at most [limit]. */
    fun suggestions(query: String, limit: Int = 6): List<Suggestion> = suggest(query, _bookmarks.value, _history.value, limit)

    internal fun suggest(query: String, bookmarks: List<Bookmark>, history: List<Visit>, limit: Int): List<Suggestion> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        fun matches(url: String, title: String) =
            url.contains(q, ignoreCase = true) || title.contains(q, ignoreCase = true)
        val fromBookmarks = bookmarks.filter { matches(it.url, it.title) }.map { Suggestion(it.url, it.title, true) }
        val seen = fromBookmarks.map { key(it.url) }.toMutableSet()
        // Precompute host prefix match once per candidate instead of parsing URI on every comparator call.
        val fromHistory = history
            .mapNotNull { v ->
                if (!matches(v.url, v.title)) null
                else Triple(v, hostOf(v.url).startsWith(q, ignoreCase = true), key(v.url))
            }
            .sortedWith(compareByDescending<Triple<Visit, Boolean, String>> { it.second }.thenByDescending { it.first.visits })
            .mapNotNull { (v, _, k) -> if (seen.add(k)) Suggestion(v.url, v.title, false) else null }
        return (fromBookmarks + fromHistory).take(limit)
    }

    fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull()?.lowercase()?.removePrefix("www.") ?: url
}
