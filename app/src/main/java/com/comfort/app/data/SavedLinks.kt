package com.comfort.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Links saved to download later ("Save for later" in the preview sheet, Home's link field and the
 * browser), newest first, in a small JSON file. A link leaves the list once it's queued, from
 * anywhere: DownloadDispatcher tells [downloaded] (matched by [UrlKey], so a copy of the same post
 * with other tracking counts too).
 */
object SavedLinks {
    @Serializable
    data class Link(val url: String, val title: String = "", val addedAt: Long)

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile private var loaded = false

    private val _links = MutableStateFlow<List<Link>>(emptyList())
    val links: StateFlow<List<Link>> = _links.asStateFlow()

    private fun file(context: Context) = File(context.applicationContext.filesDir, "saved_links.json")

    fun load(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val f = file(context)
            _links.value = runCatching {
                if (f.isFile) json.decodeFromString(ListSerializer(Link.serializer()), f.readText()) else emptyList()
            }.onFailure { android.util.Log.w("SavedLinks", "couldn't read the saved links", it) }.getOrDefault(emptyList())
            loaded = true
        }
    }

    // The list as each save finds it once it has the lock, not as it was when the save was asked
    // for: saves run in any order, and an older list written last brought back a link that had
    // been downloaded or removed.
    private fun save(context: Context) {
        val app = context.applicationContext
        scope.launch {
            synchronized(lock) {
                val value = _links.value
                runCatching {
                    val f = file(app)
                    val tmp = File(f.parentFile, f.name + ".tmp")
                    tmp.writeText(json.encodeToString(ListSerializer(Link.serializer()), value))
                    if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                }.onFailure { android.util.Log.w("SavedLinks", "couldn't save the saved links", it) }
            }
        }
    }

    /** Saved at the top. False when it was already there (it moves to the top, its title kept
     * unless this one has a title and that didn't). */
    fun add(context: Context, url: String, title: String = ""): Boolean {
        load(context)
        val clean = url.trim()
        if (clean.isEmpty()) return false
        // In one step (update): DownloadDispatcher's downloaded() can change the list at the same
        // time from another thread, and one of the two changes was lost.
        var isNew = false
        val now = System.currentTimeMillis()
        _links.update { list -> added(list, clean, title.trim(), now).also { isNew = it.second }.first }
        save(context)
        return isNew
    }

    fun remove(context: Context, urls: Collection<String>) {
        load(context)
        val keys = urls.map { UrlKey.of(it) }.toSet()
        _links.update { list -> list.filterNot { UrlKey.of(it.url) in keys } }
        save(context)
    }

    fun clear(context: Context) {
        load(context)
        _links.value = emptyList()
        save(context)
    }

    /** [url] was queued: it's no longer waiting. */
    fun downloaded(context: Context, url: String) {
        load(context)
        val key = UrlKey.of(url)
        if (_links.value.none { UrlKey.of(it.url) == key }) return
        _links.update { list -> list.filterNot { UrlKey.of(it.url) == key } }
        save(context)
    }

    internal fun added(list: List<Link>, url: String, title: String, now: Long): Pair<List<Link>, Boolean> {
        val key = UrlKey.of(url)
        val old = list.firstOrNull { UrlKey.of(it.url) == key }
        val entry = Link(url = url, title = title.ifBlank { old?.title.orEmpty() }, addedAt = now)
        return (listOf(entry) + list.filterNot { UrlKey.of(it.url) == key }) to (old == null)
    }
}
