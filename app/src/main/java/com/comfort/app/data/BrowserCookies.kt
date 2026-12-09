package com.comfort.app.data

import android.content.Context
import java.io.File

/**
 * The in-app browser's cookies for one download it caught (WebBrowser.queueCaught): kept for that
 * download alone and merged into its own cookies copy when it runs (DownloadWorker), never added
 * to the cookie list in Settings. They were merged into that list before, so every site a caught
 * file came from (its page's, its server's) showed up there without being added, and its cookies
 * went with every later download from it (reported 2026-12-09).
 *
 * One file per download, keyed by the file's link (known before the download is queued, so the
 * worker can't start before it's written), in no-backup storage: it holds live session tokens.
 * Gone once the download finishes, and swept at launch once nothing will run it again.
 */
object BrowserCookies {
    private const val DIR = "browser-cookies"
    // A download that failed can be retried; not for ever with someone's session in it.
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private fun dir(context: Context) = File(context.noBackupFilesDir, DIR)

    private fun file(context: Context, url: String): File {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return File(dir(context), digest.joinToString("") { "%02x".format(it) } + ".txt")
    }

    /** Keeps [cookies] (host to the browser's Cookie header for it) for the download of [url]. */
    fun save(context: Context, url: String, cookies: Map<String, String>) {
        val lines = cookies.filter { (host, header) -> host.isNotBlank() && header.isNotBlank() && '\n' !in header }
        if (lines.isEmpty()) return
        val f = file(context, url)
        f.parentFile?.mkdirs()
        f.writeText(lines.entries.joinToString("\n") { (host, header) -> "$host\t$header" })
    }

    /** [cookiesTxt] (Netscape format, maybe empty) with the browser's cookies for [url] merged
     * in, or null when the browser kept none for it. */
    fun mergeInto(context: Context, url: String, cookiesTxt: String): String? {
        val f = file(context, url)
        if (!f.isFile) return null
        var merged = cookiesTxt
        for (line in f.readLines()) {
            val host = line.substringBefore('\t')
            val header = line.substringAfter('\t', "")
            if (host.isNotBlank() && header.isNotBlank()) merged = mergeNetscapeCookies(merged, host, header)
        }
        return merged
    }

    /** The download of [url] is over for good (finished). */
    fun forget(context: Context, url: String) {
        file(context, url).delete()
    }

    /** At launch: cookies kept for downloads nothing will run again (finished, or gone from the
     * history, a file without its link) or older than a week. Never reads a cookie. */
    suspend fun sweep(context: Context) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val files = dir(context).listFiles { f -> f.isFile } ?: return@withContext
        if (files.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val waiting = AppDatabase.getDatabase(context).downloadDao().getAllOnce()
            .filter { it.status != DownloadStatus.FINISHED && it.status != DownloadStatus.DELETED }
            .map { file(context, it.url).name }
            .toSet()
        for (f in files) {
            if (f.name !in waiting || now - f.lastModified() > MAX_AGE_MS) f.delete()
        }
    }
}
