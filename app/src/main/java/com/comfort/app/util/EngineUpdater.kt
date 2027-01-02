package com.comfort.app.util

import android.content.Context
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.EngineUpdateChannel
import com.comfort.app.data.GalleryDlPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** Checks for newer yt-dlp/gallery-dl/Instaloader releases than whatever's currently unpacked in the bundled
 * Python runtime's site-packages, and can install one in place — the in-app equivalent of
 * `pip install --upgrade yt-dlp`. Needed because both engines are bundled as static wheels in
 * assets/python_packages/ (see PythonRuntime's own doc comment) and only get refreshed when this
 * app itself ships a new APK version — but site extractors (Instagram, TikTok, ...) break against
 * the live site far more often than that, so this lets the engines be updated independently,
 * without waiting on an app release.
 *
 * Each engine can be checked/updated from one of two channels (per-engine preference, see
 * [GalleryDlPreferences.getYtDlpUpdateChannel]/[GalleryDlPreferences.getGalleryDlUpdateChannel]):
 * STABLE (the official tagged release, from PyPI — same as before this channel concept existed)
 * or BLEEDING_EDGE, whose actual source differs per engine since neither project publishes the
 * same *kind* of pre-release artifact:
 *  - yt-dlp: yt-dlp/yt-dlp-nightly-builds' own dated GitHub Releases (rebuilt from master roughly
 *    daily) — see [fetchLatestYtDlpNightly].
 *  - gallery-dl: there's no nightly build at all (confirmed live: mikf/gallery-dl's GitHub
 *    Releases ship zero assets now — development moved to Codeberg, see that release's own body
 *    text) — the closest equivalent is its live, unreleased Master branch source, fetched
 *    straight from Codeberg. See [fetchLatestGalleryDlMaster].
 *
 * Neither of those is a wheel, so [update] installs them differently — unpacking just the
 * relevant package directory out of a source tarball/zip and synthesizing a minimal dist-info
 * directory for it (a real `pip install` would build the wheel itself; there's no build backend
 * available on-device to do that, so this is a source-copy install instead).
 *
 * Caveat worth knowing: PythonRuntime.ensureProvisioned() re-unpacks the runtime from the bundled
 * assets whenever PROVISION_VERSION changes — now only when the runtime or a bundled engine wheel
 * changes, not for wrapper-script edits (those are refreshed on their own). An engine updated
 * in-app reverts to the bundled one at that point; the re-unpack resets the last-check time, so
 * [checkAndAutoUpdate] reinstalls the update on the next launch when auto-update is on. */
object EngineUpdater {
    data class EngineInfo(
        val displayName: String,
        val pypiName: String,
        // The on-disk package/dist-info name — PyPI's own "name" field is hyphenated ("yt-dlp"),
        // but the installed dist-info directory and the importable package itself use
        // underscores ("yt_dlp"), the same PEP 503 normalization a real `pip install` produces.
        val packageDirName: String,
    )

    val YT_DLP = EngineInfo("yt-dlp", "yt-dlp", "yt_dlp")
    val GALLERY_DL = EngineInfo("gallery-dl", "gallery-dl", "gallery_dl")
    // Instagram posts/reels (see VideoSiteRouter.resolveEngine). STABLE is its PyPI wheel, same as
    // the other two; BLEEDING_EDGE is its GitHub master branch source — see fetchLatestInstaloaderMaster.
    val INSTALOADER = EngineInfo("Instaloader", "instaloader", "instaloader")
    val ALL = listOf(YT_DLP, GALLERY_DL, INSTALOADER)

    enum class ArtifactKind { WHEEL, TAR_GZ_SOURCE, GIT_ZIP_SOURCE }

    data class VersionStatus(
        val engine: EngineInfo,
        val channel: EngineUpdateChannel,
        val installedVersion: String?,
        val latestVersion: String?,
        val artifactUrl: String?,
        val artifactKind: ArtifactKind?,
        val sha256: String?,
    ) {
        // null-vs-null (both unknown) is deliberately NOT "update available" — there's no target
        // version to offer installing. But installedVersion == null with a real latestVersion is
        // NOT the same case and must still count as available: it means installedVersion() found
        // no ".dist-info" directory at all for this engine (reproduced live — gallery-dl's own
        // originally-bundled install only ever produced a ".data" directory, never ".dist-info",
        // so this read null from day one), not that the two versions genuinely match. The old
        // `installedVersion != null && ...` form silently rendered that as "Up to date" — a false
        // claim with nothing behind it — and since nothing ever treated it as an available update,
        // gallery-dl could never self-heal via auto-update either, unlike yt-dlp (whose bundled
        // install happened to already carry a real dist-info to begin with).
        val updateAvailable: Boolean
            get() = latestVersion != null && (installedVersion == null || installedVersion != latestVersion)
    }

    private data class FetchResult(
        val version: String,
        val artifactUrl: String,
        val artifactKind: ArtifactKind,
        val sha256: String?,
    )

    /** Reads the version straight off the installed dist-info directory's own name (e.g.
     * "yt_dlp-2026.8.19.dist-info" -> "2026.8.19") — the actual live version, which can be newer
     * than whatever's named in assets/python_packages/ once [update] has run at least once. */
    fun installedVersion(context: Context, engine: EngineInfo): String? {
        val dir = PythonRuntime.sitePackagesDir(context)
        val prefix = "${engine.packageDirName}-"
        // The newest if there are several (an install interrupted part-way can leave two); listFiles'
        // order is unspecified, so the first one found could be the old version.
        return dir.listFiles { f -> f.isDirectory && f.name.startsWith(prefix) && f.name.endsWith(".dist-info") }
            ?.maxByOrNull { it.lastModified() }
            ?.name
            ?.removePrefix(prefix)
            ?.removeSuffix(".dist-info")
    }

    internal fun isAllowedUpdateUrl(urlStr: String): Boolean {
        val u = runCatching { URL(urlStr) }.getOrNull() ?: return false
        if (!u.protocol.equals("https", ignoreCase = true)) return false
        val host = u.host.lowercase()
        return host == "pypi.org" ||
            host == "files.pythonhosted.org" ||
            host == "api.github.com" ||
            host == "github.com" ||
            host == "codeload.github.com" ||
            host == "codeberg.org" ||
            host.endsWith(".githubusercontent.com")
    }

    private suspend fun httpGetText(urlStr: String, retries: Int = 3): String? {
        if (!isAllowedUpdateUrl(urlStr)) return null
        for (attempt in 1..retries) {
            val result = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Comfort-App-Updater")
                    setRequestProperty("Accept", "application/vnd.github.v3+json, application/json, text/plain, */*")
                }
                conn.run {
                    try {
                        val code = responseCode
                        if (code in 200..299 && isAllowedUpdateUrl(url.toString())) {
                            inputStream.bufferedReader().use { it.readText() }
                        } else {
                            null
                        }
                    } finally {
                        disconnect()
                    }
                }
            }.getOrNull()
            if (result != null) return result
            if (attempt < retries) {
                kotlinx.coroutines.delay(attempt * 1000L)
            }
        }
        return null
    }

    private suspend fun downloadArtifactWithRetry(urlStr: String, destFile: File, retries: Int = 3): Boolean {
        if (!isAllowedUpdateUrl(urlStr)) return false
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        for (attempt in 1..retries) {
            val success = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Comfort-App-Updater")
                }
                conn.run {
                    try {
                        val code = responseCode
                        if (code in 200..299 && isAllowedUpdateUrl(url.toString())) {
                            inputStream.buffered(16 * 1024).use { input ->
                                partFile.outputStream().buffered(16 * 1024).use { output ->
                                    input.copyTo(output, 16 * 1024)
                                }
                            }
                            if (partFile.length() > 0) {
                                destFile.delete()
                                partFile.renameTo(destFile)
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    } finally {
                        disconnect()
                    }
                }
            }.getOrDefault(false)
            if (success && destFile.isFile && destFile.length() > 0) return true
            partFile.delete()
            if (attempt < retries) {
                kotlinx.coroutines.delay(attempt * 1500L)
            }
        }
        return false
    }

    /** Hits PyPI's own JSON API for the latest published release plus its wheel's direct download
     * URL and sha256 — the same source `pip install --upgrade` itself resolves against. Streams
     * with [android.util.JsonReader] and skips the multi-MB `releases` object completely. Null on
     * any network/parse failure or if this release has no wheel (source-only) — callers treat
     * that the same as "nothing new to report right now", not a hard error. */
    private suspend fun fetchLatestStable(engine: EngineInfo): FetchResult? {
        val urlStr = "https://pypi.org/pypi/${engine.pypiName}/json"
        for (attempt in 1..3) {
            val parsed = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Comfort-App-Updater")
                    setRequestProperty("Accept", "application/json")
                }
                conn.run {
                    try {
                        if (responseCode !in 200..299) return@runCatching null
                        android.util.JsonReader(inputStream.bufferedReader()).use { reader ->
                            var version: String? = null
                            var wheelUrl: String? = null
                            var wheelSha256: String? = null
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "info" -> {
                                        reader.beginObject()
                                        while (reader.hasNext()) {
                                            if (reader.nextName() == "version" && reader.peek() == android.util.JsonToken.STRING) {
                                                version = reader.nextString()
                                            } else {
                                                reader.skipValue()
                                            }
                                        }
                                        reader.endObject()
                                    }
                                    "urls" -> {
                                        reader.beginArray()
                                        while (reader.hasNext()) {
                                            if (wheelUrl != null) {
                                                reader.skipValue()
                                                continue
                                            }
                                            var pkgType: String? = null
                                            var entryUrl: String? = null
                                            var entrySha256: String? = null
                                            reader.beginObject()
                                            while (reader.hasNext()) {
                                                when (reader.nextName()) {
                                                    "packagetype" -> pkgType = if (reader.peek() == android.util.JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                                                    "url" -> entryUrl = if (reader.peek() == android.util.JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                                                    "digests" -> {
                                                        if (reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                                                            reader.beginObject()
                                                            while (reader.hasNext()) {
                                                                if (reader.nextName() == "sha256" && reader.peek() == android.util.JsonToken.STRING) {
                                                                    entrySha256 = reader.nextString()
                                                                } else {
                                                                    reader.skipValue()
                                                                }
                                                            }
                                                            reader.endObject()
                                                        } else {
                                                            reader.skipValue()
                                                        }
                                                    }
                                                    else -> reader.skipValue()
                                                }
                                            }
                                            reader.endObject()
                                            if (pkgType == "bdist_wheel" && !entryUrl.isNullOrBlank()) {
                                                wheelUrl = entryUrl
                                                wheelSha256 = entrySha256?.takeIf { it.isNotBlank() }
                                            }
                                        }
                                        reader.endArray()
                                    }
                                    else -> reader.skipValue()
                                }
                                if (version != null && wheelUrl != null) break
                            }
                            if (version != null && wheelUrl != null) {
                                FetchResult(version!!, wheelUrl!!, ArtifactKind.WHEEL, wheelSha256)
                            } else {
                                null
                            }
                        }
                    } finally {
                        disconnect()
                    }
                }
            }.getOrNull()
            if (parsed != null) return parsed
            if (attempt < 3) kotlinx.coroutines.delay(attempt * 1000L)
        }
        return null
    }

    /** yt-dlp's own Nightly channel: a separate repo (yt-dlp/yt-dlp-nightly-builds) that rebuilds
     * from master and cuts a new dated GitHub Release roughly daily — confirmed live there's no
     * wheel asset published there (only standalone binaries + a source tarball), unlike PyPI's
     * stable releases, so this is installed from `yt-dlp.tar.gz` (a plain source tree, `yt-dlp/
     * yt_dlp/...`) rather than a wheel. `SHA2-256SUMS` (a published checksums file, same shape as
     * `sha256sum`'s own output) is fetched alongside it purely to verify that tarball the same way
     * PyPI's own published digest verifies a stable wheel. [repo] yt-dlp/yt-dlp-master-builds is
     * the Master channel: the same files, built from every commit to master. */
    private suspend fun fetchLatestYtDlpNightly(repo: String = "yt-dlp/yt-dlp-nightly-builds"): FetchResult? {
        val json = httpGetText("https://api.github.com/repos/$repo/releases/latest")
        if (json != null) {
            val parsed = runCatching {
                val root = JSONObject(json)
                val version = root.getString("tag_name")
                val assets = root.getJSONArray("assets")
                var tarUrl: String? = null
                var sumsUrl: String? = null
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    when (asset.optString("name")) {
                        "yt-dlp.tar.gz" -> tarUrl = asset.getString("browser_download_url")
                        "SHA2-256SUMS" -> sumsUrl = asset.getString("browser_download_url")
                    }
                }
                val artifactUrl = tarUrl ?: return@runCatching null
                val sha256 = sumsUrl?.let { httpGetText(it) }
                    ?.lineSequence()
                    ?.firstOrNull { it.trim().endsWith("yt-dlp.tar.gz") }
                    ?.trim()?.substringBefore(' ')
                    ?.takeIf { it.isNotBlank() }
                FetchResult(version, artifactUrl, ArtifactKind.TAR_GZ_SOURCE, sha256)
            }.getOrNull()
            if (parsed != null) return parsed
        }

        // Web redirect fallback when GitHub API is rate-limited (HTTP 403) or unauthenticated
        return runCatching {
            val conn = (URL("https://github.com/$repo/releases/latest").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "Comfort-App-Updater")
            }
            val location = try { conn.getHeaderField("Location") } finally { conn.disconnect() } ?: return@runCatching null
            val tag = location.substringAfterLast("/tag/", "").takeIf { it.isNotBlank() } ?: return@runCatching null
            val artifactUrl = "https://github.com/$repo/releases/download/$tag/yt-dlp.tar.gz"
            val sumsUrl = "https://github.com/$repo/releases/download/$tag/SHA2-256SUMS"
            val sha256 = httpGetText(sumsUrl)
                ?.lineSequence()
                ?.firstOrNull { it.trim().endsWith("yt-dlp.tar.gz") }
                ?.trim()?.substringBefore(' ')
                ?.takeIf { it.isNotBlank() }
            FetchResult(tag, artifactUrl, ArtifactKind.TAR_GZ_SOURCE, sha256)
        }.getOrNull()
    }

    /** gallery-dl's closest equivalent to a "bleeding edge" channel — it has no nightly build at
     * all (see this object's own doc comment), so this reads the live HEAD commit of its Master
     * branch straight from Codeberg (where development actually happens now — GitHub's own
     * mirror's releases ship zero assets, confirmed live) and installs directly from that commit's
     * source zip. No published checksum exists for this endpoint the way PyPI/GitHub Releases
     * publish one for their own artifacts — sha256 is null here, same as PyPI already treats a
     * source-only release with no digest; verification falls back to plain HTTPS transport
     * integrity for this one channel. [version] is the commit's own short hash rather than a
     * package version string (gallery_dl/version.py's own `__version__`, e.g. "1.32.12-dev", would
     * need a second fetch after already knowing which commit to read it from) — good enough to
     * tell "still on the commit I last installed" from "there's a newer one," which is all a
     * Master channel promises anyway. */
    private suspend fun fetchLatestGalleryDlMaster(): FetchResult? = runCatching {
        val json = httpGetText("https://codeberg.org/api/v1/repos/mikf/gallery-dl/branches/master")
            ?: return@runCatching null
        val fullSha = JSONObject(json).getJSONObject("commit").getString("id")
            .takeIf { it.matches(Regex("[0-9a-fA-F]{40}")) } ?: return@runCatching null
        val version = "master-${fullSha.take(10)}"
        // That commit's zip, not the moving "master.zip": a commit landing between this check and
        // the download (up to a minute) installed newer code than the version shown.
        FetchResult(version, "https://codeberg.org/mikf/gallery-dl/archive/$fullSha.zip", ArtifactKind.GIT_ZIP_SOURCE, null)
    }.getOrNull()

    /** Instaloader's own "bleeding edge": its GitHub master branch (development happens there; its
     * releases are cut from it onto PyPI). Same shape as [fetchLatestGalleryDlMaster] — a source
     * zip with no published checksum — but pinned to the exact commit just read rather than the
     * moving "master" ref, so what gets installed is guaranteed to be the version shown. GitHub
     * wraps it as `instaloader-<sha>/instaloader/...`, which [installFromGitZip] already handles. */
    private suspend fun fetchLatestInstaloaderMaster(): FetchResult? {
        val json = httpGetText("https://api.github.com/repos/instaloader/instaloader/branches/master")
        if (json != null) {
            val parsed = runCatching {
                val fullSha = JSONObject(json).getJSONObject("commit").getString("sha")
                    .takeIf { it.matches(Regex("[0-9a-fA-F]{40}")) } ?: return@runCatching null
                FetchResult(
                    "master-${fullSha.take(10)}",
                    "https://github.com/instaloader/instaloader/archive/$fullSha.zip",
                    ArtifactKind.GIT_ZIP_SOURCE,
                    null,
                )
            }.getOrNull()
            if (parsed != null) return parsed
        }

        // Atom feed fallback when GitHub API is rate-limited
        return runCatching {
            val atom = httpGetText("https://github.com/instaloader/instaloader/commits/master.atom") ?: return@runCatching null
            val match = Regex("""Commit/([0-9a-fA-F]{40})""").find(atom)
            val fullSha = match?.groupValues?.get(1) ?: return@runCatching null
            FetchResult(
                "master-${fullSha.take(10)}",
                "https://github.com/instaloader/instaloader/archive/$fullSha.zip",
                ArtifactKind.GIT_ZIP_SOURCE,
                null,
            )
        }.getOrNull()
    }

    /** A fork's repository: [host] github.com or codeberg.org. */
    data class Fork(val host: String, val owner: String, val repo: String) {
        val label: String get() = "$owner/$repo"
        val address: String get() = "$host/$owner/$repo"
    }

    private val FORK_NAME = Regex("""[A-Za-z0-9_.-]+""")

    /** "https://github.com/owner/repo", "codeberg.org/owner/repo.git", "owner/repo" (GitHub), or
     * null for anything else: only GitHub and Codeberg. */
    fun parseFork(text: String): Fork? {
        var t = text.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
        t = t.removeSuffix(".git")
        val parts = t.split('/')
        val (host, owner, repo) = when {
            parts.size >= 3 && parts[0].equals("github.com", ignoreCase = true) -> Triple("github.com", parts[1], parts[2])
            parts.size >= 3 && parts[0].equals("codeberg.org", ignoreCase = true) -> Triple("codeberg.org", parts[1], parts[2])
            parts.size == 2 && !parts[0].contains('.') -> Triple("github.com", parts[0], parts[1])
            else -> return null
        }
        if (!FORK_NAME.matches(owner) || !FORK_NAME.matches(repo)) return null
        if (owner == "." || owner == ".." || repo == "." || repo == "..") return null
        return Fork(host, owner, repo)
    }

    /** [version] as shown: a fork's build as "owner/repo@1a2b3c4". */
    fun displayVersion(context: Context, engine: EngineInfo, version: String): String {
        val fork = forkOf(context, engine)
        return if (version.startsWith("custom-") && fork != null) "${fork.label}@${version.removePrefix("custom-").take(7)}" else version
    }

    /** The fork set for [engine]'s Custom channel, or null. */
    fun forkOf(context: Context, engine: EngineInfo): Fork? =
        parseFork(GalleryDlPreferences.getEngineFork(context, engine.packageDirName))

    /** A fork's [branch] (its default one when blank): its newest commit's source zip, pinned to
     * that commit like the Master channels. No checksum is published for these. */
    private suspend fun fetchLatestFork(fork: Fork, branch: String): FetchResult? = runCatching {
        val github = fork.host == "github.com"
        val api = if (github) "https://api.github.com/repos/${fork.owner}/${fork.repo}" else "https://codeberg.org/api/v1/repos/${fork.owner}/${fork.repo}"
        val name = branch.trim().ifBlank {
            JSONObject(httpGetText(api) ?: return@runCatching null).getString("default_branch")
        }
        val json = httpGetText("$api/branches/${java.net.URLEncoder.encode(name, "UTF-8")}") ?: return@runCatching null
        val commit = JSONObject(json).getJSONObject("commit")
        val sha = (if (github) commit.getString("sha") else commit.getString("id")).takeIf { it.matches(Regex("[0-9a-fA-F]{40}")) }
            ?: return@runCatching null
        FetchResult("custom-${sha.take(10)}", "https://${fork.address}/archive/$sha.zip", ArtifactKind.GIT_ZIP_SOURCE, null)
    }.getOrNull()

    private fun channelFor(context: Context, engine: EngineInfo): EngineUpdateChannel = when (engine) {
        YT_DLP -> GalleryDlPreferences.getYtDlpUpdateChannel(context)
        INSTALOADER -> GalleryDlPreferences.getInstaloaderUpdateChannel(context)
        else -> GalleryDlPreferences.getGalleryDlUpdateChannel(context)
    }

    suspend fun checkAll(context: Context): List<VersionStatus> = withContext(Dispatchers.IO) {
        // The three metadata endpoints (PyPI, GitHub and Codeberg) are independent. Fetch them
        // concurrently so a slow host cannot hold up the other engines' update status.
        coroutineScope {
            ALL.map { engine ->
                async {
                    val checkStart = System.currentTimeMillis()
                    val channel = channelFor(context, engine)
                    val installed = installedVersion(context, engine)
                    val latest = when (channel) {
                        EngineUpdateChannel.CUSTOM -> forkOf(context, engine)?.let {
                            fetchLatestFork(it, GalleryDlPreferences.getEngineForkBranch(context, engine.packageDirName))
                        }
                        EngineUpdateChannel.STABLE -> fetchLatestStable(engine)
                        EngineUpdateChannel.BLEEDING_EDGE -> when (engine) {
                            YT_DLP -> fetchLatestYtDlpNightly()
                            INSTALOADER -> fetchLatestInstaloaderMaster()
                            else -> fetchLatestGalleryDlMaster()
                        }
                        // Offered for yt-dlp only (EngineChannelPicker); for the others it's what
                        // BLEEDING_EDGE already is.
                        EngineUpdateChannel.MASTER -> when (engine) {
                            YT_DLP -> fetchLatestYtDlpNightly("yt-dlp/yt-dlp-master-builds")
                            INSTALOADER -> fetchLatestInstaloaderMaster()
                            else -> fetchLatestGalleryDlMaster()
                        }
                    }
                    android.util.Log.i("EngineUpdater", "checked ${engine.displayName} ($channel): ${latest?.version} in ${System.currentTimeMillis() - checkStart} ms")
                    VersionStatus(engine, channel, installed, latest?.version, latest?.artifactUrl, latest?.artifactKind, latest?.sha256)
                }
            }.awaitAll()
        }
    }

    /** Checks every engine and, with Settings > Updates > Auto-update on, installs what the check
     * found — the one place that does this, for the launch check, the Settings screen and the
     * Updates page alike (the Updates page used to only report, so it showed "Update" buttons even
     * with auto-update on). Records the result (the update-available flag and the check time) and
     * returns the statuses as they are after any installs; a failed install leaves that engine
     * outdated, still shown as such.
     *
     * Waits for the runtime to be provisioned first: a first launch after an app update used to
     * read the engines' versions moments *before* the runtime was re-unpacked, record "up to date",
     * then have those updated engines replaced by the bundled ones with no re-check for hours. */
    // One check-and-install at a time: the launch check and the (always-composed) Settings section
    // both run at app start, and used to install the same engines side by side. The second one now
    // waits, then finds them up to date.
    private val autoUpdateMutex = Mutex()
    // One install per engine at a time, so an auto-update and a tapped Update can't swap the same
    // engine twice; different engines install side by side (each in its own staging folder; the
    // swap itself is under PythonRuntime's provision lock).
    private val installMutexes = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /** [onUpdated] hears about each engine it installs a new version of (name, new version). */
    /** [onStarting] as an engine's install begins, then [onUpdated] or [onFailed] as it ends. */
    suspend fun checkAndAutoUpdate(
        context: Context,
        onUpdated: (VersionStatus, String) -> Unit = { _, _ -> },
        onStarting: (VersionStatus) -> Unit = {},
        onFailed: (VersionStatus, String?) -> Unit = { _, _ -> },
    ): List<VersionStatus> =
        autoUpdateMutex.withLock { checkAndAutoUpdateLocked(context, onUpdated, onStarting, onFailed) }

    private suspend fun checkAndAutoUpdateLocked(
        context: Context,
        onUpdated: (VersionStatus, String) -> Unit,
        onStarting: (VersionStatus) -> Unit,
        onFailed: (VersionStatus, String?) -> Unit,
    ): List<VersionStatus> = withContext(Dispatchers.IO) {
        PythonRuntime.ensureProvisioned(context)
        // Also after an app update, which copies its bundled scripts back in over newer ones a
        // yt-dlp updated in-app may need.
        if (ensureMatchingEjs(context) == EjsSync.REPLACED) PythonRuntime.restartServer()
        var statuses = checkAll(context)
        val deferredDueToRunning = java.util.concurrent.atomic.AtomicBoolean(false)
        val autoUpdate = GalleryDlPreferences.isAutoUpdateEnginesEnabled(context)
        // Put off for a download (a tapped update too): installed now even with auto-update off.
        val putOff = GalleryDlPreferences.getEngineUpdatesPutOff(context)
        // One that's no longer offered (installed meanwhile, or switched off) isn't waited for.
        statuses.filter { it.engine.packageDirName in putOff && !(it.updateAvailable && isOn(context, it.engine)) }
            .forEach { GalleryDlPreferences.setEngineUpdatePutOff(context, it.engine.packageDirName, false) }
        if (autoUpdate || putOff.isNotEmpty()) {
            // All of them at once, not one after another.
            statuses = coroutineScope { statuses.map { status -> async {
                if (status.updateAvailable && status.artifactUrl != null && isOn(context, status.engine) &&
                    (autoUpdate || status.engine.packageDirName in putOff)
                ) {
                    val isRunning = AppDatabase.getDatabase(context).downloadDao().getRunningOnce().isNotEmpty()
                    if (isRunning) {
                        deferredDueToRunning.set(true)
                        putOffForDownloads(context, status.engine)
                        status
                    } else {
                        onStarting(status)
                        val res = update(context, status)
                        res.getOrNull()?.let { newVersion ->
                            onUpdated(status, newVersion)
                            status.copy(installedVersion = newVersion)
                        } ?: run {
                            // A download started meanwhile (the message is translated, so not
                            // matched on its words: it never matched, and showed as a failure).
                            if (res.exceptionOrNull() is DownloadRunningException) {
                                deferredDueToRunning.set(true)
                                // Not a failure: it waits for the download to end.
                                onUpdated(status, "")
                            } else {
                                onFailed(status, res.exceptionOrNull()?.message)
                            }
                            status
                        }
                    }
                } else {
                    status
                }
            } }.awaitAll() }
        }
        GalleryDlPreferences.setEngineUpdateAvailable(context, statuses.any { it.updateAvailable && isOn(context, it.engine) })
        if (!deferredDueToRunning.get()) {
            GalleryDlPreferences.setEngineUpdateLastCheckMs(context, System.currentTimeMillis())
        }
        statuses
    }

    enum class EjsSync { MATCHING, REPLACED, FAILED }

    /**
     * yt-dlp-ejs, YouTube's JS challenge solver scripts, at the version the installed yt-dlp asks
     * for (VERSION in its jsc/_builtin/vendor/_info.py; it checks the scripts' hashes too, and
     * skips them when they differ). The app bundles the version its own yt-dlp asks for, but a
     * yt-dlp updated in-app can ask for a newer one: 1.6.0 shipped yt-dlp 2026.12.06 (wants 0.9.0)
     * with 0.8.0, the challenges went unsolved, and YouTube answered some downloads with 403.
     * That version's wheel from PyPI, checked against PyPI's sha256, swapped in for the old one.
     * Not while a download runs (yt-dlp loads the scripts as it needs them): the next check does it.
     */
    suspend fun ensureMatchingEjs(context: Context): EjsSync = withContext(Dispatchers.IO) {
        runCatching {
            val sitePackages = PythonRuntime.sitePackagesDir(context)
            val info = File(sitePackages, "yt_dlp/extractor/youtube/jsc/_builtin/vendor/_info.py")
            if (!info.isFile) return@runCatching EjsSync.MATCHING
            val wanted = Regex("""^VERSION\s*=\s*['"]([0-9A-Za-z.]+)['"]""", RegexOption.MULTILINE)
                .find(info.readText())?.groupValues?.get(1) ?: return@runCatching EjsSync.MATCHING
            fun installedEjs() = sitePackages.listFiles { f -> f.name.startsWith("yt_dlp_ejs-") && f.name.endsWith(".dist-info") }
                ?.map { it.name.removePrefix("yt_dlp_ejs-").removeSuffix(".dist-info") }.orEmpty()
            if (installedEjs() == listOf(wanted)) return@runCatching EjsSync.MATCHING
            if (PythonRuntime.hasActivePythonWork(context)) return@runCatching EjsSync.FAILED

            val json = httpGetText("https://pypi.org/pypi/yt-dlp-ejs/$wanted/json") ?: return@runCatching EjsSync.FAILED
            val urls = JSONObject(json).getJSONArray("urls")
            val wheel = (0 until urls.length()).map { urls.getJSONObject(it) }
                .firstOrNull { it.optString("packagetype") == "bdist_wheel" } ?: return@runCatching EjsSync.FAILED
            val sha256 = wheel.optJSONObject("digests")?.optString("sha256")?.takeIf { it.isNotBlank() }
                ?: return@runCatching EjsSync.FAILED
            val tempFile = File(context.cacheDir, "yt_dlp_ejs_update-${System.nanoTime()}.download")
            val staging = File(sitePackages.parentFile, ".update-yt_dlp_ejs-${System.nanoTime()}")
            PythonRuntime.stagingInUse += staging.name
            try {
                if (!downloadArtifactWithRetry(wheel.getString("url"), tempFile)) return@runCatching EjsSync.FAILED
                if (!sha256Of(tempFile).equals(sha256, ignoreCase = true)) return@runCatching EjsSync.FAILED
                staging.mkdirs()
                tempFile.inputStream().use {
                    PythonRuntime.unzipStreamTo(it, staging) { name ->
                        val segments = name.replace('\\', '/').split('/')
                        if (segments.any { seg -> seg == ".." }) return@unzipStreamTo false
                        val top = segments.firstOrNull().orEmpty()
                        top == "yt_dlp_ejs" || (top.startsWith("yt_dlp_ejs-") && top.endsWith(".dist-info"))
                    }
                }
                if (!File(staging, "yt_dlp_ejs/__init__.py").isFile ||
                    !File(staging, "yt_dlp_ejs-$wanted.dist-info").isDirectory
                ) return@runCatching EjsSync.FAILED
                PythonRuntime.withProvisionLock {
                    if (PythonRuntime.hasActivePythonWork(context)) return@withProvisionLock EjsSync.FAILED
                    sitePackages.listFiles { f -> f.name == "yt_dlp_ejs" || (f.name.startsWith("yt_dlp_ejs-") && f.name.endsWith(".dist-info")) }
                        ?.forEach { it.deleteRecursively() }
                    staging.listFiles { f ->
                        f.name == "yt_dlp_ejs" || (f.name.startsWith("yt_dlp_ejs-") && f.name.endsWith(".dist-info"))
                    }?.forEach { entry ->
                        val target = File(sitePackages, entry.name)
                        if (!entry.renameTo(target)) entry.copyRecursively(target, overwrite = true)
                    }
                    android.util.Log.i("EngineUpdater", "yt-dlp-ejs $wanted in, for the installed yt-dlp")
                    EjsSync.REPLACED
                }
            } finally {
                staging.deleteRecursively()
                PythonRuntime.stagingInUse -= staging.name
                tempFile.delete()
            }
        }.getOrElse {
            android.util.Log.w("EngineUpdater", "yt-dlp-ejs couldn't be matched to yt-dlp", it)
            EjsSync.FAILED
        }
    }

    /** An update put off because a download is running (replacing an engine under it would crash
     * it): not a failure; it's tried again once downloads are done. */
    class DownloadRunningException(message: String) : IllegalStateException(message)

    /** Which app engine [info] is — for its on/off switch. */
    fun downloadEngineOf(info: EngineInfo): com.comfort.app.data.DownloadEngine = when (info) {
        YT_DLP -> com.comfort.app.data.DownloadEngine.YT_DLP
        INSTALOADER -> com.comfort.app.data.DownloadEngine.INSTALOADER
        else -> com.comfort.app.data.DownloadEngine.GALLERY_DL
    }

    fun isOn(context: Context, info: EngineInfo) = GalleryDlPreferences.isEngineEnabled(context, downloadEngineOf(info))

    private fun sha256Of(file: File): String = file.inputStream().use { stream ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var read: Int
        while (stream.read(buffer).also { read = it } != -1) digest.update(buffer, 0, read)
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Downloads [status]'s artifact, verifies it against its published sha256 when there is one,
     * then replaces whatever's currently installed for [status]'s engine in site-packages with the
     * new artifact's contents. A wheel is just a zip with the package directory and its dist-info
     * at the top level — the same shape PythonRuntime.ensureProvisioned() already unpacks bundled
     * wheels from, just against a freshly downloaded one here instead of an asset. A source tarball
     * or repo zip (BLEEDING_EDGE channels) carries no dist-info of its own, so one's synthesized
     * here afterward purely so [installedVersion] keeps working the same way regardless of channel. */
    suspend fun update(context: Context, status: VersionStatus): Result<String> =
        installMutexes.computeIfAbsent(status.engine.packageDirName) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            val result = runCatching {
                // Already in (a put-off update installed by the background run and by the app's
                // own retry both): not downloaded and swapped a second time.
                status.latestVersion?.let { latest ->
                    if (installedVersion(context, status.engine) == latest) return@runCatching latest
                }
                val artifactUrl = status.artifactUrl ?: error("Nothing to install")
                val artifactKind = status.artifactKind ?: error("Nothing to install")
                val version = status.latestVersion ?: error("Nothing to install")
                val engine = status.engine

                // Refuse outright rather than let it race an active download: Python lazy-loads
                // modules (yt-dlp's extractors especially), so deleting and replacing an engine's
                // package directory out from under a running download crashes it with a
                // ModuleNotFoundError the instant it next tries to import anything from here.
                // Checked fresh right before acting (not cached), since "no downloads running" can
                // stop being true between when the user opened this screen and when they tapped
                // Update.
                if (PythonRuntime.hasActivePythonWork(context)) {
                    throw DownloadRunningException(context.getString(com.comfort.app.R.string.engine_update_download_running))
                }
                if (!PythonRuntime.ensureProvisioned(context)) error("Python runtime isn't provisioned yet")
                // Declared here for the finally below; set once the staging folder exists.
                var stagingName: String? = null

                val tempFile = File(context.cacheDir, "${engine.packageDirName}_update.download")
                if (!downloadArtifactWithRetry(artifactUrl, tempFile)) {
                    error("Failed to download update for ${engine.displayName}")
                }

                // Require checksum on all PyPI wheels and release tarballs.
                if ((artifactKind == ArtifactKind.TAR_GZ_SOURCE || artifactKind == ArtifactKind.WHEEL) && status.sha256.isNullOrBlank()) {
                    tempFile.delete()
                    error(context.getString(com.comfort.app.R.string.engine_update_no_checksum))
                }
                if (!status.sha256.isNullOrBlank()) {
                    val actual = sha256Of(tempFile)
                    if (!actual.equals(status.sha256, ignoreCase = true)) {
                        tempFile.delete()
                        error(context.getString(com.comfort.app.R.string.engine_update_checksum_mismatch))
                    }
                }

                val sitePackages = PythonRuntime.sitePackagesDir(context)
                // A failed earlier attempt's leftovers, this engine's only: another engine may be
                // installing into its own staging folder right now. A ".previous-" folder is from
                // before the load check moved ahead of the swap (an app stopped mid-check).
                sitePackages.parentFile?.listFiles { f ->
                    f.name.startsWith(".update-${engine.packageDirName}-") || f.name.startsWith(".previous-${engine.packageDirName}-")
                }?.forEach { it.deleteRecursively() }
                val staging = File(sitePackages.parentFile, ".update-${engine.packageDirName}-${System.nanoTime()}").apply {
                    deleteRecursively()
                    mkdirs()
                }
                // Not swept away by a Python start meanwhile (PythonRuntime.recoverStaleEngineBackups).
                stagingName = staging.name.also { PythonRuntime.stagingInUse += it }
                try {
                    when (artifactKind) {
                        ArtifactKind.WHEEL -> tempFile.inputStream().use {
                            PythonRuntime.unzipStreamTo(it, staging) { name ->
                                val normalized = name.replace('\\', '/')
                                val segments = normalized.split('/')
                                if (segments.any { seg -> seg == ".." }) return@unzipStreamTo false
                                val top = segments.firstOrNull().orEmpty()
                                top == engine.packageDirName ||
                                    (top.startsWith("${engine.packageDirName}-") && top.endsWith(".dist-info"))
                            }
                        }
                        ArtifactKind.TAR_GZ_SOURCE -> installFromTarGz(tempFile, staging, engine.packageDirName)
                        ArtifactKind.GIT_ZIP_SOURCE -> installFromGitZip(tempFile, staging, engine.packageDirName)
                    }
                    if (artifactKind != ArtifactKind.WHEEL) {
                        val safeVersion = version.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }.ifEmpty { "0" }
                        File(staging, "${engine.packageDirName}-$safeVersion.dist-info").mkdirs()
                    }
                    val pkgDir = File(staging, engine.packageDirName)
                    if (!File(pkgDir, "__init__.py").isFile) {
                        error(context.getString(com.comfort.app.R.string.engine_update_missing_package, engine.displayName))
                    }

                    // Syntax-check on staging first (in memory, without writing unused extractor
                    // __pycache__ files): if the downloaded package has syntax errors or is corrupt,
                    // fail here before touching the working installation.
                    PythonRuntime.syntaxCheckProblem(context, pkgDir)?.let { problem ->
                        error("Syntax check failed for ${engine.displayName} update ($problem)")
                    }

                    // It has to load the way Comfort uses it, through its wrapper: a fork (or a
                    // broken release) that changed what the wrapper relies on, or needs native code
                    // the app doesn't have, never goes in. Checked from the staging folder, before
                    // the swap: checked after it, a download starting in between ran on the new
                    // version, and taking it out again swapped the engine under that download.
                    loadProblem(context, engine, staging)?.let { problem ->
                        android.util.Log.w("EngineUpdater", "${engine.displayName} $version doesn't load: $problem")
                        error(context.getString(com.comfort.app.R.string.engine_update_wont_load, engine.displayName, problem))
                    }

                    // Atomic swap with automatic rollback protection
                    var obsoleteBackupDir: File? = null
                    try {
                        PythonRuntime.withProvisionLock {
                            if (PythonRuntime.hasActivePythonWork(context)) {
                                throw DownloadRunningException(context.getString(com.comfort.app.R.string.engine_update_download_running))
                            }

                            val backupDir = File(sitePackages.parentFile, ".backup-${engine.packageDirName}-${System.nanoTime()}").apply {
                                PythonRuntime.stagingInUse += name
                                deleteRecursively()
                                mkdirs()
                            }
                            obsoleteBackupDir = backupDir

                            val currentFiles = sitePackages.listFiles { f ->
                                f.name == engine.packageDirName || (f.name.startsWith("${engine.packageDirName}-") && f.name.endsWith(".dist-info"))
                            }.orEmpty()

                            // Move existing working version to backupDir instead of deleting upfront
                            for (file in currentFiles) {
                                val backupTarget = File(backupDir, file.name)
                                if (!file.renameTo(backupTarget)) {
                                    if (file.copyRecursively(backupTarget, overwrite = true)) {
                                        file.deleteRecursively()
                                    }
                                }
                            }

                            var swapSuccess = false
                            try {
                                staging.listFiles { f ->
                                    f.name == engine.packageDirName ||
                                        (f.name.startsWith("${engine.packageDirName}-") && f.name.endsWith(".dist-info"))
                                }?.forEach { entry ->
                                    val target = File(sitePackages, entry.name)
                                    if (target.exists()) target.deleteRecursively()
                                    if (!entry.renameTo(target)) {
                                        entry.copyRecursively(target, overwrite = true)
                                    }
                                }
                                if (File(sitePackages, "${engine.packageDirName}/__init__.py").isFile) {
                                    swapSuccess = true
                                }
                            } finally {
                                if (!swapSuccess) {
                                    // Rollback: drop both the package dir and any newly copied .dist-info
                                    // before restoring backup so installedVersion() never reports the failed version.
                                    File(sitePackages, engine.packageDirName).deleteRecursively()
                                    sitePackages.listFiles { f ->
                                        f.name.startsWith("${engine.packageDirName}-") && f.name.endsWith(".dist-info")
                                    }?.forEach { it.deleteRecursively() }
                                    backupDir.listFiles()?.forEach { entry ->
                                        val target = File(sitePackages, entry.name)
                                        if (!entry.renameTo(target)) {
                                            entry.copyRecursively(target, overwrite = true)
                                        }
                                    }
                                    obsoleteBackupDir = backupDir
                                } else {
                                    // Defer recursive deletion of the old package outside withProvisionLock.
                                    obsoleteBackupDir = backupDir
                                }
                            }
                            if (!swapSuccess) {
                                error(context.getString(com.comfort.app.R.string.engine_update_missing_package, engine.displayName))
                            }
                        }
                    } finally {
                        obsoleteBackupDir?.let { dir ->
                            try {
                                dir.deleteRecursively()
                            } finally {
                                PythonRuntime.stagingInUse -= dir.name
                            }
                        }
                    }
                } finally {
                    staging.deleteRecursively()
                    stagingName?.let { PythonRuntime.stagingInUse -= it }
                    tempFile.delete()
                }
                // A new yt-dlp can ask for newer challenge solver scripts than the ones in.
                if (engine == YT_DLP) ensureMatchingEjs(context)
                // The fork server still has the old version imported; restart and warm it so the
                // updated engine's core modules are imported and cached to .pyc without compiling
                // hundreds of unused site extractors.
                PythonRuntime.restartServer()
                PythonRuntime.warmServerInBackground(context)

                installedVersion(context, engine) ?: error(context.getString(com.comfort.app.R.string.engine_update_version_unreadable))
            }
            result.exceptionOrNull()?.let { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
            }
            // Waiting for downloads, or done with (installed, or a real failure, not retried).
            if (result.exceptionOrNull() is DownloadRunningException) putOffForDownloads(context, status.engine)
            else GalleryDlPreferences.setEngineUpdatePutOff(context, status.engine.packageDirName, false)
            result
        }
    }

    /** Marks [engine]'s update as waiting for downloads, and has EngineUpdateWorker install it once
     * they're done, with the app open or not. */
    private fun putOffForDownloads(context: Context, engine: EngineInfo) {
        GalleryDlPreferences.setEngineUpdatePutOff(context, engine.packageDirName, true)
        com.comfort.app.worker.EngineUpdateWorker.installWhenIdle(context)
    }

    /** Why [engine], just installed, doesn't load through Comfort's wrapper (the last line of the
     * error), or null when it does, or when the check itself couldn't run (that's no reason to
     * take the new version out). */
    private suspend fun loadProblem(context: Context, engine: EngineInfo, staging: File): String? {
        val wrapper = when (engine) {
            YT_DLP -> "yt_dlp_wrapper"
            INSTALOADER -> "instaloader_wrapper"
            else -> "gallery_dl_wrapper"
        }
        val lines = mutableListOf<String>()
        val code = runCatching { PythonRuntime.run(context, "engine_check.py", listOf(wrapper, staging.absolutePath)) { lines += it } }
            .getOrElse { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                return null
            }
        if (code == 0 && lines.any { it.startsWith("ENGINE_OK") }) return null
        return lines.lastOrNull { it.startsWith("ENGINE_FAILED ") }?.removePrefix("ENGINE_FAILED ")?.take(200)
            ?: "exit code $code"
    }

    /** A GitHub/Codeberg source zip wraps everything in one top-level directory named after the
     * repo (confirmed live for mikf/gallery-dl's Codeberg archive) — this pulls out just the
     * `<topDir>/<packageDirName>/` subtree (skipping docs/tests/etc. entirely) into
     * `sitePackages/<packageDirName>/`, detecting the actual top-level directory name from the
     * first entry rather than hardcoding it, in case that ever changes upstream. */
    private fun installFromGitZip(zipFile: File, sitePackages: File, packageDirName: String) {
        val pkgRoot = File(sitePackages, packageDirName).canonicalFile
        val pkgPrefix = pkgRoot.path + File.separator
        val copyBuf = ByteArray(16 * 1024)
        ZipInputStream(BufferedInputStream(zipFile.inputStream(), 16 * 1024)).use { zis ->
            var topDir: String? = null
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (topDir == null && name.contains('/')) topDir = name.substringBefore('/')
                val packagePrefix = "${topDir.orEmpty()}/$packageDirName/"
                if (topDir != null && name.startsWith(packagePrefix)) {
                    val relative = name.removePrefix(packagePrefix)
                    if (relative.isNotEmpty()) {
                        val outFile = containedFile(pkgRoot, pkgPrefix, relative)
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().buffered(16 * 1024).use { output ->
                                while (true) {
                                    val n = zis.read(copyBuf)
                                    if (n < 0) break
                                    output.write(copyBuf, 0, n)
                                }
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    /** Minimal POSIX/GNU tar reader — just enough to pull `<topDir>/<packageDirName>/...` out of a
     * gzipped source tarball (yt-dlp's own nightly `yt-dlp.tar.gz`, confirmed live shaped as
     * `yt-dlp/yt_dlp/...` alongside its docs/tests/etc.) the same way [installFromGitZip] does for
     * a zip, without pulling in a whole archive library for one artifact shape. No `java.util.zip`
     * equivalent of ZipInputStream exists for tar, so this walks the format directly: a sequence of
     * 512-byte headers, each followed by that entry's data padded up to the next 512-byte boundary.
     * Handles the ustar `prefix` field (a long path split across `name`+`prefix`) since yt-dlp's own
     * longest path already comes close to plain `name`'s 100-char limit; doesn't handle GNU
     * long-name entries (typeflag 'L') — none exist in this tarball today (confirmed live, longest
     * entry is 84 chars), and one appearing would just silently skip that single file's data rather
     * than misparse the rest of the archive, since its own recorded size still advances the reader
     * correctly either way. */
    private fun installFromTarGz(tarGzFile: File, sitePackages: File, packageDirName: String) {
        val pkgRoot = File(sitePackages, packageDirName).canonicalFile
        val pkgPrefix = pkgRoot.path + File.separator
        val copyBuf = ByteArray(16 * 1024)
        BufferedInputStream(GZIPInputStream(BufferedInputStream(tarGzFile.inputStream(), 16 * 1024), 16 * 1024), 16 * 1024).use { input ->
            var topDir: String? = null
            val header = ByteArray(512)
            while (true) {
                val read = readFully(input, header)
                if (read < 512 || header.all { it == ZERO_BYTE }) break

                val name = header.tarField(0, 100)
                if (name.isEmpty()) break
                val prefix = header.tarField(345, 155)
                val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name

                val sizeField = header.tarField(124, 12).trim()
                val size = if (sizeField.isBlank()) 0L else sizeField.toLong(8)
                val typeflag = header[156].toInt().toChar()
                val paddedSize = ((size + 511) / 512) * 512

                if (topDir == null && fullName.contains('/')) topDir = fullName.substringBefore('/')
                val packagePrefix = "${topDir.orEmpty()}/$packageDirName/"

                if ((typeflag == '0' || typeflag == '\u0000') && topDir != null && fullName.startsWith(packagePrefix)) {
                    val relative = fullName.removePrefix(packagePrefix)
                    val outFile = containedFile(pkgRoot, pkgPrefix, relative)
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().buffered(16 * 1024).use { output -> copyExactly(input, output, size, copyBuf) }
                    skipFully(input, paddedSize - size, copyBuf)
                } else {
                    skipFully(input, paddedSize, copyBuf)
                }
            }
        }
    }

    /** [relative] under [root], refusing a path that leaves it ("../", an absolute path) — the
     * same guard PythonRuntime.unzipStreamTo has for wheels. These archives are a source zip with
     * no published checksum (gallery-dl/Instaloader Master) or a nightly tarball, and one crafted
     * entry name would otherwise write anywhere in the app's private storage. */
    private fun containedFile(root: File, canonicalRootPrefix: String, relative: String): File {
        val out = File(root, relative)
        val canonicalOut = out.canonicalFile
        if (!canonicalOut.path.startsWith(canonicalRootPrefix)) {
            throw SecurityException("Archive entry is outside the install folder: $relative")
        }
        return out
    }

    private const val ZERO_BYTE: Byte = 0

    // A tar header field is a fixed-width byte range, terminated by a zero byte (and often further
    // zero- or space-padded after that) rather than a plain fixed-length string — this stops at
    // the first zero byte within the field instead of including the padding as literal characters.
    private fun ByteArray.tarField(offset: Int, length: Int): String {
        var end = offset
        val limit = offset + length
        while (end < limit && this[end] != ZERO_BYTE) end++
        return String(this, offset, end - offset, Charsets.US_ASCII)
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n == -1) break
            total += n
        }
        return total
    }

    // InputStream.skip() isn't guaranteed to skip everything it's asked to in one call (especially
    // through a GZIPInputStream) — this loops a real read until [count] bytes are actually gone.
    private fun skipFully(input: InputStream, count: Long, buffer: ByteArray) {
        var remaining = count
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n == -1) break
            remaining -= n
        }
    }

    private fun copyExactly(input: InputStream, output: OutputStream, count: Long, buffer: ByteArray) {
        var remaining = count
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n == -1) break
            output.write(buffer, 0, n)
            remaining -= n
        }
    }
}
