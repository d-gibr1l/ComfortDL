package com.comfort.app.util

import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DownloadEngine
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.VideoSiteRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** One unpacked runtime/engine component inside Comfort's private app storage. */
enum class RuntimeComponentKind {
    PYTHON_CORE,
    YT_DLP,
    GALLERY_DL,
    INSTALOADER,
    CURL_CFFI,
    ARIA2,
}

data class RuntimeComponentUsage(
    val kind: RuntimeComponentKind,
    val bytes: Long,
    val installed: Boolean,
)

/** Total downloaded size for one canonical website (non-private Library items only). */
data class SiteStorageUsage(
    val siteName: String,
    val bytes: Long,
    val itemCount: Int,
)

/** Complete snapshot of storage used by Comfort and its downloads. */
data class StorageBreakdown(
    val downloadsBytes: Long,
    val downloadsCount: Int,
    val privateVaultBytes: Long,
    val privateVaultCount: Int,
    val enginesBytes: Long,
    val components: List<RuntimeComponentUsage>,
    val cacheBytes: Long,
    val cleanableCacheBytes: Long,
    val sites: List<SiteStorageUsage>,
    val deviceFreeBytes: Long,
    val deviceTotalBytes: Long,
) {
    val totalBytes: Long
        get() = downloadsBytes + privateVaultBytes + enginesBytes + cacheBytes
}

object StorageUsage {

    @Volatile
    var lastBreakdown: StorageBreakdown? = null
        private set

    @Volatile
    var lastScanNanos: Long = 0L
        private set

    private val initialScanMutex = Mutex()

    /** Returns the cached [lastBreakdown] immediately if available, or runs a single coalesced
     * initial scan so concurrent callers (background pre-warm + sheet tap) never scan twice. */
    suspend fun getOrScan(context: Context): StorageBreakdown {
        lastBreakdown?.let { return it }
        return initialScanMutex.withLock {
            lastBreakdown?.let { return@withLock it }
            scan(context)
        }
    }

    /** Scans Comfort's Library database, Private vault, unpacked Python/aria2 runtimes, and cache
     * directory off the main thread. Never reveals private item names or private sites. */
    suspend fun scan(context: Context): StorageBreakdown = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val allDownloads = runCatching { dao.getAllOnce() }.getOrDefault(emptyList())
        val activeIds = allDownloads
            .asSequence()
            .filter { it.status in ACTIVE_STATUSES }
            .mapTo(HashSet()) { it.id }
        val allKnownIds = allDownloads.mapTo(HashSet()) { it.id }

        val libraryItems = allDownloads.filter {
            it.status == DownloadStatus.FINISHED || it.status == DownloadStatus.SAVED
        }
        val publicItems = libraryItems.filterNot { it.isPrivate }
        val privateItems = libraryItems.filter { it.isPrivate }

        val downloadsBytes = publicItems.sumOf { it.totalBytes.coerceAtLeast(0L) }
        val privateDir = File(context.filesDir, "private")
        val privateVaultBytes = dirBytes(privateDir)
        val sites = summarizeSites(publicItems)

        val components = scanRuntimeComponents(context)
        val enginesBytes = components.sumOf { it.bytes }

        val (cacheBytes, cleanableCacheBytes) = scanCache(context.cacheDir, activeIds, allKnownIds)
        val (deviceFree, deviceTotal) = deviceSpace()

        StorageBreakdown(
            downloadsBytes = downloadsBytes,
            downloadsCount = publicItems.size,
            privateVaultBytes = privateVaultBytes,
            privateVaultCount = privateItems.size,
            enginesBytes = enginesBytes,
            components = components,
            cacheBytes = cacheBytes,
            cleanableCacheBytes = cleanableCacheBytes,
            sites = sites,
            deviceFreeBytes = deviceFree,
            deviceTotalBytes = deviceTotal,
        ).also { result ->
            lastBreakdown = result
            lastScanNanos = System.nanoTime()
        }
    }

    /** Clears all safe-to-remove files in [Context.getCacheDir] — preserving active download
     * staging/cookies and album artwork for items still in the Library — and returns a fresh
     * [StorageBreakdown]. */
    suspend fun clearCacheAndRescan(context: Context): StorageBreakdown = withContext(Dispatchers.IO) {
        runCatching {
            val dao = AppDatabase.getDatabase(context).downloadDao()
            val activeIds = dao.getActiveInQueueOrderOnce().mapTo(HashSet()) { it.id }
            val allKnownIds = dao.getAllOnce().mapTo(HashSet()) { it.id }
            val cacheRoot = context.cacheDir ?: return@runCatching
            val rootItems = cacheRoot.listFiles() ?: return@runCatching

            val nowMs = System.currentTimeMillis()
            val recentGraceMs = 3_600_000L
            for (item in rootItems) {
                when {
                    item.isDirectory && item.name == "gallery-dl-staging" -> {
                        item.listFiles()?.forEach { sub ->
                            if (sub.name !in activeIds) sub.deleteRecursively()
                        }
                    }
                    item.isDirectory && (item.name == "music_tags" || item.name == "lyrics") -> {
                        item.listFiles()?.forEach { f ->
                            val id = f.name.substringBefore('.')
                            if (id !in activeIds) f.deleteRecursively()
                        }
                    }
                    item.isDirectory && (item.name == "browser-recording" || item.name == "compress" || item.name.startsWith("compress-")) -> {
                        if (nowMs - item.lastModified() > recentGraceMs) item.deleteRecursively()
                    }
                    item.isFile && item.name.startsWith("cookies-normalized-") && item.name.endsWith(".txt") -> {
                        val fileDownloadId = item.name.removePrefix("cookies-normalized-").removeSuffix(".txt")
                        if (fileDownloadId !in activeIds) item.delete()
                    }
                    item.isFile && item.name.startsWith("cookies-listing-filtered-") && item.name.endsWith(".txt") -> {
                        if (nowMs - item.lastModified() > recentGraceMs) item.delete()
                    }
                    item.isDirectory && item.name == "audio_art" -> {
                        item.listFiles()?.forEach { artFile ->
                            val artId = artFile.nameWithoutExtension.substringBefore('_')
                            if (artId !in allKnownIds) artFile.delete()
                        }
                    }
                    else -> item.deleteRecursively()
                }
            }
        }
        scan(context)
    }

    internal fun summarizeSites(items: List<DownloadEntity>): List<SiteStorageUsage> {
        if (items.isEmpty()) return emptyList()
        val totals = LinkedHashMap<String, Pair<Long, Int>>()
        for (item in items) {
            val site = VideoSiteRouter.siteName(item.url, "").takeIf { it.isNotBlank() } ?: continue
            val prev = totals[site]
            val bytes = item.totalBytes.coerceAtLeast(0L)
            totals[site] = if (prev == null) bytes to 1 else (prev.first + bytes) to (prev.second + 1)
        }
        return totals.entries
            .map { (name, pair) -> SiteStorageUsage(name, pair.first, pair.second) }
            .filter { it.bytes > 0L || it.itemCount > 0 }
            .sortedWith(
                compareByDescending<SiteStorageUsage> { it.bytes }
                    .thenByDescending { it.itemCount }
                    .thenBy { it.siteName.lowercase() },
            )
    }

    /** Normalizes positive segment weights into proportions summing to 1f, giving any tiny non-zero
     * segment at least [minVisibleFraction] so it remains legible on the segmented bar. */
    internal fun normalizedBarFractions(
        values: List<Long>,
        minVisibleFraction: Float = 0.035f,
    ): List<Float> {
        val total = values.sumOf { it.coerceAtLeast(0L) }
        if (total <= 0L) return List(values.size) { 0f }
        val nonZero = values.count { it > 0L }
        if (nonZero == 0) return List(values.size) { 0f }
        val minFrac = minOf(minVisibleFraction, 1f / nonZero)
        val raw = values.map { if (it > 0L) it.toFloat() / total.toFloat() else 0f }
        val floored = raw.map { if (it > 0f) maxOf(it, minFrac) else 0f }
        val sum = floored.sum()
        return if (sum > 0f) floored.map { it / sum } else raw
    }

    private fun scanRuntimeComponents(context: Context): List<RuntimeComponentUsage> {
        val pyRoot = File(context.noBackupFilesDir, "python_runtime")
        val sitePackages = PythonRuntime.sitePackagesDir(context)

        var ytDlpBytes = 0L
        var galleryDlBytes = 0L
        var instaloaderBytes = 0L
        var curlCffiBytes = 0L

        if (sitePackages.isDirectory) {
            sitePackages.listFiles()?.forEach { entry ->
                val name = entry.name
                when {
                    PythonRuntime.isEngineSiteEntry(DownloadEngine.YT_DLP, name) -> ytDlpBytes += dirBytes(entry)
                    PythonRuntime.isEngineSiteEntry(DownloadEngine.GALLERY_DL, name) -> galleryDlBytes += dirBytes(entry)
                    PythonRuntime.isEngineSiteEntry(DownloadEngine.INSTALOADER, name) -> instaloaderBytes += dirBytes(entry)
                    PythonRuntime.isCurlCffiSiteEntry(name) -> curlCffiBytes += dirBytes(entry)
                }
            }
        }

        val pyTotal = dirBytes(pyRoot)
        val pyCoreBytes = (pyTotal - ytDlpBytes - galleryDlBytes - instaloaderBytes - curlCffiBytes).coerceAtLeast(0L)
        val aria2Dir = File(context.noBackupFilesDir, "aria2_runtime")
        val aria2Bytes = dirBytes(aria2Dir)

        return listOf(
            RuntimeComponentUsage(RuntimeComponentKind.PYTHON_CORE, pyCoreBytes, pyCoreBytes > 0L),
            RuntimeComponentUsage(
                RuntimeComponentKind.YT_DLP,
                ytDlpBytes,
                File(sitePackages, "yt_dlp/__init__.py").isFile,
            ),
            RuntimeComponentUsage(
                RuntimeComponentKind.GALLERY_DL,
                galleryDlBytes,
                File(sitePackages, "gallery_dl/__init__.py").isFile,
            ),
            RuntimeComponentUsage(
                RuntimeComponentKind.INSTALOADER,
                instaloaderBytes,
                File(sitePackages, "instaloader/__init__.py").isFile,
            ),
            RuntimeComponentUsage(
                RuntimeComponentKind.CURL_CFFI,
                curlCffiBytes,
                PythonRuntime.isCurlCffiPresent(sitePackages),
            ),
            RuntimeComponentUsage(
                RuntimeComponentKind.ARIA2,
                aria2Bytes,
                Aria2Runtime.isReady(context),
            ),
        )
    }

    private fun scanCache(
        cacheRoot: File?,
        activeIds: Set<String>,
        allKnownIds: Set<String>,
    ): Pair<Long, Long> {
        if (cacheRoot == null || !cacheRoot.isDirectory) return 0L to 0L
        var total = 0L
        var cleanable = 0L
        val nowMs = System.currentTimeMillis()
        val recentGraceMs = 3_600_000L
        cacheRoot.listFiles()?.forEach { item ->
            when {
                item.isDirectory && item.name == "gallery-dl-staging" -> {
                    item.listFiles()?.forEach { sub ->
                        val size = dirBytes(sub)
                        total += size
                        if (sub.name !in activeIds) cleanable += size
                    }
                }
                item.isDirectory && (item.name == "music_tags" || item.name == "lyrics") -> {
                    item.listFiles()?.forEach { f ->
                        val size = dirBytes(f)
                        total += size
                        val id = f.name.substringBefore('.')
                        if (id !in activeIds) cleanable += size
                    }
                }
                item.isDirectory && (item.name == "browser-recording" || item.name == "compress" || item.name.startsWith("compress-")) -> {
                    val size = dirBytes(item)
                    total += size
                    if (nowMs - item.lastModified() > recentGraceMs) cleanable += size
                }
                item.isFile && item.name.startsWith("cookies-normalized-") && item.name.endsWith(".txt") -> {
                    val size = item.length()
                    total += size
                    val id = item.name.removePrefix("cookies-normalized-").removeSuffix(".txt")
                    if (id !in activeIds) cleanable += size
                }
                item.isFile && item.name.startsWith("cookies-listing-filtered-") && item.name.endsWith(".txt") -> {
                    val size = item.length()
                    total += size
                    if (nowMs - item.lastModified() > recentGraceMs) cleanable += size
                }
                item.isDirectory && item.name == "audio_art" -> {
                    item.listFiles()?.forEach { art ->
                        val size = art.length()
                        total += size
                        val id = art.nameWithoutExtension.substringBefore('_')
                        if (id !in allKnownIds) cleanable += size
                    }
                }
                else -> {
                    val size = dirBytes(item)
                    total += size
                    cleanable += size
                }
            }
        }
        return total to cleanable
    }

    private fun deviceSpace(): Pair<Long, Long> = runCatching {
        val stat = StatFs(Environment.getDataDirectory().path)
        stat.availableBytes to stat.totalBytes
    }.getOrDefault(0L to 0L)

    private fun isSymbolicLink(file: File): Boolean = runCatching {
        val st = android.system.Os.lstat(file.path)
        android.system.OsConstants.S_ISLNK(st.st_mode)
    }.getOrElse {
        runCatching { file.canonicalFile != file.absoluteFile }.getOrDefault(false)
    }

    private fun dirBytes(file: File): Long {
        if (!file.exists() || isSymbolicLink(file)) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(file)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val children = cur.listFiles() ?: continue
            for (child in children) {
                if (isSymbolicLink(child)) continue
                if (child.isDirectory) stack.add(child)
                else if (child.isFile) total += child.length()
            }
        }
        return total
    }

    private val ACTIVE_STATUSES = setOf(
        DownloadStatus.RUNNING,
        DownloadStatus.QUEUED,
        DownloadStatus.SCHEDULED,
        DownloadStatus.PAUSED,
    )
}
