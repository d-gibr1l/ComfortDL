package com.comfort.app.util

import android.content.Context
import android.util.Log
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.CookieStore
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.GalleryDlPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Disk cache paths, per-run filtered cookie copies, and startup cache/cookie sweeps shared by
 * [GalleryDlListing] and [com.comfort.app.worker.DownloadWorker].
 */
internal object PreviewCacheStore {

    private data class FilteredCookieCache(
        val lastModified: Long,
        val length: Long,
        val disabled: Set<String>,
        val content: String,
    )

    @Volatile private var filteredCookieCache: FilteredCookieCache? = null

    /** Same cookies.txt every real download reads (see DownloadWorker's own identical
     * exists()/length()>0 check for why "empty" counts as "absent") — but filtered through the
     * Cookies & Login screen's per-site toggle first, same as DownloadWorker's own per-download
     * normalized copy, so a preview never shows content a toggled-off site's cookies would have
     * unlocked when the real download wouldn't actually send them either. Always a temp copy, even
     * with nothing toggled off: the engines write their cookie jar back to the file they're given,
     * and a preview running beside a download could empty the shared cookies.txt. */
    fun effectiveCookiesPath(context: Context): Pair<String, File?> {
        val cookiesPath = CookieStore.file(context)
        if (!cookiesPath.exists() || cookiesPath.length() <= 0) return "" to null
        val disabledDomains = GalleryDlPreferences.getDisabledCookieDomains(context)
        val mtime = cookiesPath.lastModified()
        val len = cookiesPath.length()
        val cached = filteredCookieCache
        val filtered = if (cached != null && cached.lastModified == mtime && cached.length == len && cached.disabled == disabledDomains) {
            cached.content
        } else {
            GalleryDlPreferences.filterCookiesByDisabledDomains(
                cookiesPath.readText().replace("\r\n", "\n"), disabledDomains,
            ).also { filteredCookieCache = FilteredCookieCache(mtime, len, disabledDomains, it) }
        }
        // Unique per call, not a fixed name - two listing calls (e.g. a paste and a share-sheet
        // open) can genuinely run concurrently, and a shared filename would let one overwrite the
        // other mid-read. Returned back to the caller so it can be deleted after the Python run.
        val tempFile = File(context.cacheDir, "cookies-listing-filtered-${System.nanoTime()}.txt")
        tempFile.writeText(filtered)
        return tempFile.absolutePath to tempFile
    }

    /** Deletes per-run cookie copies left in cacheDir by runs that never reached their `finally`:
     * the listing copies above and DownloadWorker's `cookies-normalized-<id>.txt`. Both are
     * deleted in a `finally` normally, but not when the app process is killed mid-run (swiped
     * away, killed in the background, reinstalled) — dozens had built up. They hold live session
     * tokens, so they shouldn't outlive their run. Anything older than an hour goes, except a
     * download copy whose download is still RUNNING (a long download legitimately keeps its own).
     * Never reads the files. Called once per launch. */
    suspend fun sweepStaleCookieCopies(context: Context) = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
        val stale = context.cacheDir.listFiles { f ->
            f.isFile && f.lastModified() < cutoff &&
                (f.name.startsWith("cookies-listing-filtered-") || f.name.startsWith("cookies-normalized-")) &&
                f.name.endsWith(".txt")
        } ?: return@withContext
        if (stale.isEmpty()) return@withContext
        val dao = AppDatabase.getDatabase(context).downloadDao()
        var deleted = 0
        for (file in stale) {
            if (file.name.startsWith("cookies-normalized-")) {
                val downloadId = file.name.removePrefix("cookies-normalized-").removeSuffix(".txt")
                if (dao.getById(downloadId)?.status == DownloadStatus.RUNNING) continue
            }
            if (file.delete()) deleted++
        }
        Log.i("GalleryDlListing", "deleted $deleted stale cookie copies")
    }

    /** Deletes cache files nothing will read again: previews' saved extractions (ytdlp-info,
     * instaloader-info) over an hour old — the download only reuses one for 20 minutes — and
     * downloaded app updates that are already installed (app_update.apk is an older build's name
     * for them), and the sign-in browser's HTTP cache. Called once per launch. */
    suspend fun sweepStaleCache(context: Context) = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
        for (dir in listOf("ytdlp-info", "instaloader-info", "music_tags", "lyrics")) {
            File(context.cacheDir, dir).listFiles { f -> f.isFile && f.lastModified() < cutoff }?.forEach { it.delete() }
        }
        // Spotify track → YouTube match (spotify_wrapper.py): kept a month, since the same songs
        // tend to come back.
        val monthAgo = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        File(context.cacheDir, "spotify-match").listFiles { f -> f.isFile && f.lastModified() < monthAgo }?.forEach { it.delete() }
        File(context.cacheDir, "app_update.apk").delete()
        // The sign-in browser's saved pages and images. Logins aren't in here — WebView keeps
        // cookies in the app's data folder (app_webview) — so they survive this. At process
        // start no WebView is open yet to be using it.
        File(context.cacheDir, "WebView/Default/HTTP Cache").deleteRecursively()
        val installed = AppUpdater.installedVersion(context)
        context.cacheDir.listFiles { f -> f.isFile && f.name.startsWith("Comfort-") && f.name.endsWith(".apk") }?.forEach { apk ->
            val version = apk.name.removePrefix("Comfort-").removeSuffix(".apk")
            if (!AppUpdater.isNewer(version, installed)) apk.delete()
        }
    }

    fun ytDlpInfoCacheFile(context: Context, url: String): File = previewCacheFile(context, "ytdlp-info", url)

    fun instaloaderInfoCacheFile(context: Context, url: String): File = previewCacheFile(context, "instaloader-info", url)

    private fun previewCacheFile(context: Context, dir: String, url: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(context.cacheDir, "$dir/$name.json")
    }
}
