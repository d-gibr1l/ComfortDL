package com.comfort.app.ui.comic

import android.content.Context
import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.File
import java.util.zip.ZipFile

/** Ref-counted LRU pool of open [ZipFile] handles so Coil page reads reuse the parsed central
 * directory without leaking file descriptors or closing an archive while a concurrent decode reads it. */
internal object ComicZipPool {
    private const val MAX_OPEN = 4

    internal class Entry(val key: String, val zip: ZipFile) {
        var refs = 0
        var evicted = false
    }

    class Lease internal constructor(private val entry: Entry) {
        val zip: ZipFile get() = entry.zip
        private val released = java.util.concurrent.atomic.AtomicBoolean(false)
        fun release() {
            if (!released.compareAndSet(false, true)) return
            releaseEntry(entry)
        }
    }

    private val lock = Any()
    private val cache = LinkedHashMap<String, Entry>(8, 0.75f, true)

    fun acquire(file: File): Lease {
        val key = file.absolutePath
        synchronized(lock) {
            val existing = cache[key]
            if (existing != null && !existing.evicted) {
                existing.refs++
                return Lease(existing)
            }
        }
        val opened = ZipFile(file)
        var duplicateToClose: ZipFile? = null
        var evictedToClose: ZipFile? = null
        val lease = synchronized(lock) {
            val existing = cache[key]
            val entry = if (existing != null && !existing.evicted) {
                duplicateToClose = opened
                existing
            } else {
                val created = Entry(key, opened)
                cache[key] = created
                if (cache.size > MAX_OPEN) {
                    val it = cache.entries.iterator()
                    if (it.hasNext()) {
                        val eldest = it.next().value
                        if (eldest !== created) {
                            it.remove()
                            eldest.evicted = true
                            if (eldest.refs == 0) evictedToClose = eldest.zip
                        }
                    }
                }
                created
            }
            entry.refs++
            Lease(entry)
        }
        duplicateToClose?.let { runCatching { it.close() } }
        evictedToClose?.let { runCatching { it.close() } }
        return lease
    }

    private fun releaseEntry(entry: Entry) {
        val toClose = synchronized(lock) {
            entry.refs = (entry.refs - 1).coerceAtLeast(0)
            if (entry.evicted && entry.refs == 0) entry.zip else null
        }
        if (toClose != null) runCatching { toClose.close() }
    }

    fun evict(file: File) {
        val toClose = synchronized(lock) {
            val e = cache.remove(file.absolutePath) ?: return@synchronized null
            e.evicted = true
            if (e.refs == 0) e.zip else null
        }
        if (toClose != null) runCatching { toClose.close() }
    }

    fun evictPrefix(prefix: String) {
        val toClose = synchronized(lock) {
            val matching = cache.keys.filter { it.startsWith(prefix) }
            matching.mapNotNull { key ->
                val e = cache.remove(key) ?: return@mapNotNull null
                e.evicted = true
                if (e.refs == 0) e.zip else null
            }
        }
        toClose.forEach { runCatching { it.close() } }
    }
}

/** Closes any pooled open handles to Private Vault comic archives (e.g. on vault auto-lock). */
internal fun evictPrivateComicArchives(context: Context) {
    ComicZipPool.evictPrefix(com.comfort.app.data.PrivateVault.dir(context).absolutePath + File.separator)
}

/** One page of a comic, for Coil: [entry] inside the archive copied to [file]. */
@androidx.compose.runtime.Immutable
data class ComicPage(val file: File, val entry: String)

private const val MAX_COMIC_ARCHIVE_BYTES = 512L * 1024L * 1024L
private const val MAX_COMIC_PAGE_BYTES = 80L * 1024L * 1024L
private const val MAX_COMIC_ENTRIES = 4_000
private val COMIC_IMAGE_EXT = Regex("""\.(jpe?g|png|webp|gif|avif|bmp)$""", RegexOption.IGNORE_CASE)

/** Coil reads a [ComicPage] straight out of its pooled archive without buffering the whole file. */
class ComicPageFetcher(private val page: ComicPage, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val lease = ComicZipPool.acquire(page.file)
        try {
            val zipEntry = lease.zip.getEntry(page.entry) ?: error("No page ${page.entry}")
            if (zipEntry.size > MAX_COMIC_PAGE_BYTES) error("Comic page exceeds size limit")
            val stream = lease.zip.getInputStream(zipEntry)
            val source = object : okio.ForwardingSource(stream.source()) {
                private var readSoFar = 0L
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    val n = super.read(sink, byteCount)
                    if (n > 0L) {
                        readSoFar += n
                        if (readSoFar > MAX_COMIC_PAGE_BYTES) {
                            throw java.io.IOException("Comic page exceeds decompressed size limit")
                        }
                    }
                    return n
                }
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        lease.release()
                    }
                }
            }.buffer()
            SourceResult(
                source = ImageSource(source, options.context),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        } catch (t: Throwable) {
            lease.release()
            throw t
        }
    }

    class Factory : Fetcher.Factory<ComicPage> {
        override fun create(data: ComicPage, options: Options, imageLoader: ImageLoader): Fetcher = ComicPageFetcher(data, options)
    }

    class PageKeyer : Keyer<ComicPage> {
        override fun key(data: ComicPage, options: Options): String =
            "comic:${data.file.name}:${data.file.length()}:${data.file.lastModified()}:${data.entry}"
    }
}

internal data class ComicArchive(
    val file: File,
    val pages: List<String>,
)

/** The archive copied into the app's cache (once per comic) so pages can be read from it at random,
 * and its pages in reading order ("2.jpg" before "10.jpg"). Bounds for vertical mode are loaded
 * lazily only when [ReadingMode.VERTICAL] is active so paged reading opens instantaneously. */
internal suspend fun openComic(context: Context, uri: Uri): ComicArchive = withContext(Dispatchers.IO) {
    // Private comics stay inside PrivateVault: open directly instead of copying into cacheDir/comics.
    val privateFile = com.comfort.app.data.PrivateVault.fileFor(context, uri)?.takeIf { it.isFile && it.length() > 0L }
    val file = if (privateFile != null) {
        privateFile
    } else {
        val dir = File(context.cacheDir, "comics").apply { mkdirs() }
        // Clean up any leftover .tmp files from an interrupted earlier copy.
        dir.listFiles { f -> f.isFile && f.name.endsWith(".tmp") }?.forEach { it.delete() }
        val meta = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.SIZE, android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val s = if (!c.isNull(0)) c.getLong(0) else -1L
                    val m = if (c.columnCount > 1 && !c.isNull(1)) c.getLong(1) else -1L
                    "$s:$m"
                } else ""
            }
        }.getOrNull().orEmpty()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${uri}|$meta".toByteArray())
            .take(12)
            .joinToString("") { "%02x".format(it) }
        val cached = File(dir, "$digest.cbz")
        if (!cached.isFile || cached.length() == 0L) {
            val tmp = File(dir, "${cached.name}.${System.nanoTime()}.tmp")
            try {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            copied += n
                            if (copied > MAX_COMIC_ARCHIVE_BYTES) {
                                throw java.io.IOException("Comic archive exceeds 512 MB limit")
                            }
                            out.write(buf, 0, n)
                        }
                    }
                }
                ComicZipPool.evict(cached)
                if (!tmp.renameTo(cached)) {
                    tmp.copyTo(cached, overwrite = true)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }
        // A few comics kept, not every one ever read.
        dir.listFiles()?.filter { it.name.endsWith(".cbz") && it != cached }?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach {
            ComicZipPool.evict(it)
            it.delete()
        }
        cached.setLastModified(System.currentTimeMillis())
        cached
    }
    val lease = ComicZipPool.acquire(file)
    val names = try {
        lease.zip.entries().asSequence()
            .take(MAX_COMIC_ENTRIES)
            .filter { !it.isDirectory && COMIC_IMAGE_EXT.containsMatchIn(it.name) && !it.name.startsWith("__MACOSX") }
            .map { it.name }
            .toList()
    } finally {
        lease.release()
    }
    ComicArchive(file, sortNatural(names))
}

/** Reads image bounds from the pooled archive for vertical-mode layout sizing. */
internal suspend fun loadComicAspectRatios(file: File, pages: List<String>): Map<String, Float> = withContext(Dispatchers.IO) {
    val aspectRatios = HashMap<String, Float>(pages.size)
    val lease = ComicZipPool.acquire(file)
    try {
        val boundsOpts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        for (name in pages) {
            val entry = lease.zip.getEntry(name) ?: continue
            runCatching {
                boundsOpts.outWidth = 0
                boundsOpts.outHeight = 0
                lease.zip.getInputStream(entry).use { android.graphics.BitmapFactory.decodeStream(it, null, boundsOpts) }
                if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
                    aspectRatios[name] = (boundsOpts.outWidth.toFloat() / boundsOpts.outHeight.toFloat()).coerceIn(0.1f, 5f)
                }
            }
        }
    } finally {
        lease.release()
    }
    aspectRatios
}

/** "page2" before "page10": numbers compared as numbers, pre-tokenized once per string in O(N). */
private val NATURAL_PARTS = Regex("""\d+|\D+""")

private sealed interface NaturalToken {
    class Num(val value: java.math.BigInteger) : NaturalToken
    class Text(val value: String) : NaturalToken
}

internal fun sortNatural(names: List<String>): List<String> {
    if (names.size <= 1) return names
    val keyed = names.map { name ->
        val tokens = NATURAL_PARTS.findAll(name.lowercase()).map { m ->
            val s = m.value
            if (s[0].isDigit()) NaturalToken.Num(s.toBigInteger()) else NaturalToken.Text(s)
        }.toList()
        name to tokens
    }
    return keyed.sortedWith { (_, x), (_, y) ->
        val n = minOf(x.size, y.size)
        for (i in 0 until n) {
            val p = x[i]
            val q = y[i]
            val c = when {
                p is NaturalToken.Num && q is NaturalToken.Num -> p.value.compareTo(q.value)
                p is NaturalToken.Text && q is NaturalToken.Text -> p.value.compareTo(q.value)
                p is NaturalToken.Num && q is NaturalToken.Text -> p.value.toString().compareTo(q.value)
                p is NaturalToken.Text && q is NaturalToken.Num -> p.value.compareTo(q.value.toString())
                else -> 0
            }
            if (c != 0) return@sortedWith c
        }
        x.size - y.size
    }.map { it.first }
}
