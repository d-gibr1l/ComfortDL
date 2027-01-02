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
    private const val PRIVATE_PREFIX = "priv-"
    private const val PRIVATE_HEADER = "#private"
    // A download that failed can be retried; not for ever with someone's session in it.
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    data class ResolvedCookies(
        val cookiesTxt: String?,
        val isPrivateSession: Boolean,
    )

    private fun dir(context: Context) = File(context.noBackupFilesDir, DIR)

    private fun hash(url: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun file(context: Context, url: String): File =
        File(dir(context), "${hash(url)}.txt")

    private fun privateFile(context: Context, url: String): File =
        File(dir(context), "$PRIVATE_PREFIX${hash(url)}.txt")

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${System.nanoTime()}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun sanitizeLinePart(value: String): String =
        value.replace(Regex("[\\t\\r\\n]"), "").trim()

    /** Keeps [cookies] (host to the browser's Cookie header for it) for the download of [url].
     * When [privateSession] is true, stores them under an isolated private-session marker (even if
     * [cookies] is empty) so the download skips normal Settings cookies and scrubs these cookies
     * as soon as it finishes or fails. */
    fun save(context: Context, url: String, cookies: Map<String, String>, privateSession: Boolean = false) {
        val cleaned = cookies.entries.mapNotNull { (host, header) ->
            val h = sanitizeLinePart(host)
            val c = sanitizeLinePart(header)
            if (h.isNotEmpty() && c.isNotEmpty()) h to c else null
        }
        if (privateSession) {
            val content = buildString {
                append(PRIVATE_HEADER)
                for ((host, header) in cleaned) {
                    append('\n').append(host).append('\t').append(header)
                }
            }
            writeAtomically(privateFile(context, url), content)
            return
        }
        if (cleaned.isEmpty()) return
        val content = cleaned.joinToString("\n") { (host, header) -> "$host\t$header" }
        writeAtomically(file(context, url), content)
    }

    /** Merges multiple host cookie headers into [cookiesTxt] without letting sibling subdomains of
     * the same registrable site (e.g. www.patreon.com + cdn.patreon.com) wipe each other's cookies. */
    internal fun mergeHostCookies(cookiesTxt: String, cookiesByHost: List<Pair<String, String>>): String {
        if (cookiesByHost.isEmpty()) return cookiesTxt
        // Partition into site-wide cookies (grouped by registrable domain) and host-only __Host-
        // cookies (grouped by exact clean host).
        val siteCookies = LinkedHashMap<String, LinkedHashMap<String, String>>()
        val hostOnlyCookies = LinkedHashMap<String, LinkedHashMap<String, String>>()
        for ((rawHost, header) in cookiesByHost) {
            val cleanHost = rawHost.removePrefix(".").removePrefix("www.").substringBefore(':').lowercase()
            if (cleanHost.isBlank()) continue
            val site = CookieStore.registrableDomain(cleanHost)
            for (pair in header.split(';')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val name = sanitizeLinePart(pair.substring(0, idx))
                val value = sanitizeLinePart(pair.substring(idx + 1))
                if (name.isEmpty()) continue
                if (name.startsWith("__Host-")) {
                    hostOnlyCookies.getOrPut(cleanHost) { LinkedHashMap() }[name] = value
                } else {
                    siteCookies.getOrPut(site) { LinkedHashMap() }[name] = value
                }
            }
        }
        var merged = cookiesTxt
        for ((site, pairs) in siteCookies) {
            val combinedHeader = pairs.entries.joinToString("; ") { (k, v) -> "$k=$v" }
            if (combinedHeader.isNotBlank()) merged = mergeNetscapeCookies(merged, site, combinedHeader)
        }
        for ((host, pairs) in hostOnlyCookies) {
            val combinedHeader = pairs.entries.joinToString("; ") { (k, v) -> "$k=$v" }
            if (combinedHeader.isNotBlank()) {
                val expiry = (System.currentTimeMillis() / 1000L) + 60L * 60 * 24 * 365 * 5
                val extraLines = pairs.entries.map { (k, v) -> "$host\tFALSE\t/\tTRUE\t$expiry\t$k\t$v" }
                val existing = merged.lineSequence().filterNot { line ->
                    val data = line.trimEnd('\r').removePrefix("#HttpOnly_")
                    val cols = data.split('\t')
                    cols.size >= 6 && cols[0].equals(host, ignoreCase = true) && cols[5] in pairs
                }.toList()
                val headerLine = if (existing.any { it.startsWith("# Netscape") }) emptyList() else listOf("# Netscape HTTP Cookie File")
                merged = (headerLine + existing + extraLines).joinToString("\n").trim()
            }
        }
        return merged
    }

    private fun parseCookieFile(f: File): List<Pair<String, String>> =
        f.readLines().mapNotNull { line ->
            if (line.isBlank() || line == PRIVATE_HEADER) return@mapNotNull null
            val host = line.substringBefore('\t')
            val header = line.substringAfter('\t', "")
            if (host.isNotBlank() && header.isNotBlank()) host to header else null
        }

    /** Resolves effective Netscape cookies for a download of [url]. If queued from a private
     * browser tab, normal [savedCookies] are NOT included so signed-in normal accounts never leak. */
    fun resolveForDownload(context: Context, url: String, savedCookies: String?): ResolvedCookies {
        val priv = privateFile(context, url)
        if (priv.isFile) {
            val entries = runCatching { parseCookieFile(priv) }.getOrDefault(emptyList())
            val merged = if (entries.isEmpty()) null else mergeHostCookies("", entries).takeIf { it.isNotBlank() }
            return ResolvedCookies(merged, isPrivateSession = true)
        }
        val merged = mergeInto(context, url, savedCookies.orEmpty())
        return ResolvedCookies(merged ?: savedCookies, isPrivateSession = false)
    }

    /** [cookiesTxt] (Netscape format, maybe empty) with the browser's cookies for [url] merged
     * in, or null when the browser kept none for it. */
    fun mergeInto(context: Context, url: String, cookiesTxt: String): String? {
        val f = file(context, url)
        if (!f.isFile) return null
        val entries = runCatching { parseCookieFile(f) }.getOrDefault(emptyList())
        if (entries.isEmpty()) return null
        return mergeHostCookies(cookiesTxt, entries)
    }

    /** The download of [url] is over for good (finished). */
    fun forget(context: Context, url: String) {
        file(context, url).delete()
        privateFile(context, url).delete()
    }

    /** Deletes temporary private-tab cookies for [url] immediately when a download finishes or fails. */
    fun forgetPrivate(context: Context, url: String) {
        privateFile(context, url).delete()
    }

    /** At launch: cookies kept for downloads nothing will run again (finished, or gone from the
     * history, a file without its link) or older than a week. Never reads a cookie. */
    suspend fun sweep(context: Context) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val files = dir(context).listFiles { f -> f.isFile } ?: return@withContext
        if (files.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val waiting = AppDatabase.getDatabase(context).downloadDao().getAllOnce()
            .filter { it.status != DownloadStatus.FINISHED && it.status != DownloadStatus.DELETED }
            .flatMap { listOf(file(context, it.url).name, privateFile(context, it.url).name) }
            .toSet()
        for (f in files) {
            if (f.name !in waiting || now - f.lastModified() > MAX_AGE_MS) f.delete()
        }
    }
}
