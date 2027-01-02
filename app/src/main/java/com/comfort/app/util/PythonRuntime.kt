package com.comfort.app.util

import android.content.Context
import android.system.Os
import com.comfort.app.data.GalleryDlPreferences
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Runs gallery_dl_wrapper.py / yt_dlp_wrapper.py as a real OS subprocess against a standalone
 * Python interpreter, replacing Chaquopy's JNI-embedded one. Chaquopy can't bundle curl_cffi —
 * TikTok's bot-detection bypass, the whole reason this exists — since every curl_cffi release
 * with an Android wheel needs cffi>=2.0.0, and no Android build of cffi exists on PyPI at any
 * version (confirmed by directly attempting the Chaquopy build, not just reading docs). See the
 * migration plan (C:\Users\domin\.claude\plans\rosy-soaring-sundae.md) for the full story.
 *
 * The interpreter itself, plus cffi/curl_cffi and their native dependency closure, come from
 * YTDLnis's own published "python" package (github.com/deniscerri/ytdlnis-packages), installed on
 * the device as a small standalone APK (HELPER_PACKAGE below — its only purpose is to carry
 * jniLibs; see that repo's PackageBase.kt/build_python.sh). Its jniLibs/<abi>/libpython.so (a
 * small NDK-built launcher, not a raw termux-built python binary — confirmed via `file`) runs
 * directly from *that app's own* nativeLibraryDir — real, on-disk, exec-permitted, the same trick
 * QuickJsRuntime/FfmpegRuntime already use for their own bundled binaries in this app — while
 * jniLibs/<abi>/libpython.zip.so (the stdlib + those native deps, zipped) gets unzipped once into
 * our own noBackupFilesDir. Loading C-extension .so's from *that* regular storage (not
 * nativeLibraryDir) was the one real unknown here — verified working on-device via a manual spike
 * (including a real curl_cffi-impersonated request against the exact TikTok URL that was 403ing)
 * before any of this was written.
 *
 * gallery-dl and yt-dlp themselves aren't part of that package (it only ships the interpreter and
 * a few native deps) — bundled here as plain pure-Python wheels in assets/python_packages/ and
 * unzipped alongside it instead.
 *
 * This is Phase 1 of the migration only: the interpreter/cffi/curl_cffi source is still YTDLnis's
 * published package, not a self-build (that's Phase 5, only if ever needed) — and DownloadWorker.kt
 * / GalleryDlListing.kt haven't been switched over to call this yet (Phase 2).
 */
object PythonRuntime {
    const val HELPER_PACKAGE = "com.deniscerri.ytdl.python"
    private const val RUNTIME_DIR_NAME = "python_runtime"
    private const val PROVISION_MARKER = "provisioned.txt"

    // Bump when a bundled engine wheel changes (gallery-dl, yt-dlp, Instaloader). That re-unpacks
    // everything, which also replaces any engine the user updated in-app with the bundled one. The
    // wrapper scripts don't need a bump: they're refreshed on every app install/update (see
    // SCRIPTS_MARKER), leaving the engines alone. Nor does libpython.zip.so: see RUNTIME_ZIP_VERSION.
    // 111: yt-dlp 2026.10.26, gallery-dl 1.32.19, Instaloader 4.16 (from 2026.08.19, 1.32.9, 4.15.3).
    private const val PROVISION_VERSION = "111"
    // Bump when libpython.zip.so changes and the engine wheels don't. The runtime is unpacked again
    // with the installed engines moved aside and put back (refreshRuntimeKeepingEngines), so an
    // engine updated in-app isn't rolled back to the bundled one. An install without the marker
    // (provisioned before it existed) counts as out of date.
    // 2: trimmed by tools/trim_runtime_zips.py (unstripped curl_cffi, test modules, Tcl/Tk… ~17 MB
    // less unpacked on arm64).
    // 3: curl_cffi.libs/libc++_shared back as it was: stripped, it didn't load (no impersonation).
    // 4: trimmed again: an unused libc++/libpng, the debugger/docs/test modules, pycryptodome's
    // elliptic curves and other unused ciphers (~4.3 MB less unpacked on arm64).
    // 5: a zstd tar instead of a zip (tools/runtime_zst.py; ~3.7 MB smaller APK per ABI), without
    // _decimal (decimal falls back to _pydecimal).
    // 6: cffi 2.0.0 + curl_cffi 0.17.1 (libcurl-impersonate 2.4.2) cross-compiled into armeabi-v7a
    // via tools/build-curl-cffi.sh so 32-bit phones get browser TLS impersonation too.
    // 7: arm64-v8a upgraded to curl_cffi 0.17.1 (libcurl-impersonate 2.4.2) with statically linked
    // libc++ via tools/build-curl-cffi.sh (drops 2 MB libc++_shared.so, newer browser profiles).
    private const val RUNTIME_ZIP_VERSION = "7"
    private const val RUNTIME_ZIP_MARKER = "runtime_zip.txt"

    /** ABIs whose bundled libpython.zip.so includes curl_cffi for browser TLS impersonation. */
    private val IMPERSONATE_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    /** Whether this device's bundled Python runtime includes curl_cffi (follows the primary ABI). */
    val isImpersonateSupported: Boolean
        get() = android.os.Build.SUPPORTED_ABIS.firstOrNull() in IMPERSONATE_ABIS
    // Top-level site-packages entries that are engines (package, .dist-info, .data), the ones
    // EngineUpdater can replace in-app.
    private val ENGINE_PREFIXES = listOf("yt_dlp", "gallery_dl", "instaloader")
    // Which app install the wrapper scripts were copied from (versionCode + install time).
    private const val SCRIPTS_MARKER = "scripts.txt"
    private val SCRIPTS = listOf(
        "gallery_dl_wrapper.py", "yt_dlp_wrapper.py", "yt_dlp_patches.py", "yt_dlp_postprocessors.py",
        "yt_dlp_extras.py", "yt_dlp_listing.py", "spotify_wrapper.py", "instaloader_wrapper.py",
        "py_server.py", "net_resilience.py", "comfort_events.py", "engine_sites.py", "lyrics.py", "music_tags.py", "cacert.pem",
        "custom_names.py", "engine_check.py", "browser_tls.py",
    )

    private fun runtimeRoot(context: Context) = File(context.noBackupFilesDir, RUNTIME_DIR_NAME)

    // internal, not private — EngineUpdater.kt reuses this to find/replace an installed engine's
    // package directory in place when the user updates yt-dlp/gallery-dl from Settings.
    internal fun sitePackagesDir(context: Context) =
        File(runtimeRoot(context), "usr/lib/python3.14/site-packages")

    /** Null if the app's own nativeLibraryDir can't be resolved. */
    private fun helperNativeLibDir(context: Context): File? {
        val dir = context.applicationInfo.nativeLibraryDir ?: return null
        return File(dir).takeIf { it.exists() && it.isDirectory }
    }

    // Guards the unpack-everything critical section below. Without this, two downloads starting
    // at once right after an app update (PROVISION_VERSION bumped, marker stale) both see the
    // stale marker, both proceed into root.deleteRecursively() + unzip concurrently, and clobber
    // each other's writes — a real corruption risk, not just a wasted duplicate unzip, since one
    // coroutine's deleteRecursively() can run while the other is mid-write into the same tree.
    private val provisionMutex = Mutex()

    /** Lets EngineUpdater share this same critical section when it replaces an engine's
     * site-packages contents in place — same corruption risk as two ensureProvisioned() calls
     * racing each other, just between an update's delete+unzip and a concurrent first-ever
     * provision instead of two provisions. */
    @Volatile private var provisionedReady = false

    suspend fun <T> withProvisionLock(block: suspend () -> T): T = provisionMutex.withLock {
        provisionedReady = false
        block()
    }

    /** True once the interpreter tree + our own packages are unpacked and ready to run. Cheap to
     * call repeatedly — only actually does work the first time (or after [PROVISION_VERSION]
     * changes). */
    suspend fun ensureProvisioned(context: Context): Boolean {
        if (provisionedReady) return true
        return provisionMutex.withLock {
            if (provisionedReady) return@withLock true
            val nativeLibDir = helperNativeLibDir(context) ?: return@withLock false
            val root = runtimeRoot(context)
            val marker = File(root, PROVISION_MARKER)
            val zipMarker = File(root, RUNTIME_ZIP_MARKER)
            val zipSo = File(nativeLibDir, "libpython.zip.so")
            // Also when a refresh was stopped part-way: the root may be gone, the engines in keptEnginesDir.
            val provisioned = runCatching { marker.readText() }.getOrNull() == PROVISION_VERSION ||
                runCatching { File(keptEnginesDir(context), KEPT_MARKER).readText() }.getOrNull() == PROVISION_VERSION
            if (provisioned) {
                if (!marker.exists() || runCatching { zipMarker.readText() }.getOrNull() != RUNTIME_ZIP_VERSION) {
                    if (!zipSo.exists()) return@withLock false
                    refreshRuntimeKeepingEngines(context, root, zipSo)
                }
                copyScriptsIfStale(context, root)
                recoverStaleEngineBackups(context)
                val restoredCurl = restoreMissingCurlCffiLocked(context, root, zipSo)
                val restoredEngines = restoreMissingEnginesLocked(context, sitePackagesDir(context))
                if (restoredCurl || restoredEngines) {
                    restartServer()
                }
                provisionedReady = true
                return@withLock true
            }

            if (!zipSo.exists()) return@withLock false
            // Engines kept from a refresh for an older PROVISION_VERSION: the bundled ones replace them.
            keptEnginesDir(context).deleteRecursively()

            val provisionStarted = System.currentTimeMillis()
            root.deleteRecursively()
            root.mkdirs()
            val includeCurlCffi = GalleryDlPreferences.isImpersonateEnabled(context)
            unpackRuntime(zipSo, root) { path -> includeCurlCffi || !isCurlCffiTarEntry(path) }
            fixBrokenSymlinks(File(root, "usr/lib"))

            val sitePackages = sitePackagesDir(context)
            for (engine in OFFLOADABLE_ENGINES) {
                if (GalleryDlPreferences.isEngineEnabled(context, engine)) {
                    unpackBundledEngineLocked(context, sitePackages, engine)
                }
            }

            // curl_cffi (bundled as part of the native runtime zip above) was previously deleted here —
            // it was suspected of causing Reddit's "Your IP address is unable to access the Reddit API"
            // block, since having a working impersonation backend available makes yt-dlp's Reddit
            // extractor request impersonation for one of its calls. Re-tested live with curl_cffi
            // restored (2026-09-01): got the exact same Reddit failure either way, conclusively ruling
            // out curl_cffi/impersonation as the differentiator for that error. So it's kept (not
            // deleted) again — Reddit's block is a separate, still-unresolved issue unrelated to this,
            // and TikTok genuinely needs curl_cffi's impersonation to get past its bot detection.

            copyScriptsIfStale(context, root, force = true)

            zipMarker.writeText(RUNTIME_ZIP_VERSION)
            marker.writeText(PROVISION_VERSION)
            // The engines are the bundled ones again, whatever was installed in-app before: check for
            // updates on the next launch instead of whenever the last check's interval runs out.
            GalleryDlPreferences.setEngineUpdateLastCheckMs(context, 0L)
            android.util.Log.i("PythonRuntime", "provisioned $PROVISION_VERSION in ${System.currentTimeMillis() - provisionStarted}ms")
            provisionedReady = true
            true
        }
    }

    internal fun recoverStaleEngineBackups(context: Context) {
        val sitePackages = sitePackagesDir(context)
        val parent = sitePackages.parentFile ?: return
        parent.listFiles { f -> f.isDirectory && f.name.startsWith(".backup-") && f.name !in stagingInUse }?.forEach { backupDir ->
            val engineName = backupDir.name.removePrefix(".backup-").substringBeforeLast('-')
            val currentEngine = File(sitePackages, engineName)
            if (!File(currentEngine, "__init__.py").isFile) {
                backupDir.listFiles()?.forEach { file ->
                    val target = File(sitePackages, file.name)
                    if (!file.renameTo(target)) file.copyRecursively(target, overwrite = true)
                }
            }
            backupDir.deleteRecursively()
        }
        // Only an update's leftovers: every Python start comes through here (a preview, a
        // download, another engine's update), and used to delete the folder an update was still
        // unpacking or compiling into, failing it (found live: "precompile yt_dlp: ok=false",
        // FileNotFoundError, as gallery-dl's update started).
        parent.listFiles { f -> f.isDirectory && f.name.startsWith(".update-") && f.name !in stagingInUse }
            ?.forEach { it.deleteRecursively() }
    }

    /** The names of the ".update-" and ".backup-" folders engine updates are working in now (EngineUpdater). */
    internal val stagingInUse: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun keptEnginesDir(context: Context) = File(context.noBackupFilesDir, "python_engines_kept")
    private const val KEPT_MARKER = ".provisioned"

    /** Unpacks a changed libpython.zip.so (see RUNTIME_ZIP_VERSION) without touching the engines:
     * they're moved out of site-packages into [keptEnginesDir] first and back in after, so one
     * updated in-app stays at its version. The scripts, PySocks and yt-dlp-ejs are copied again
     * (the root is new). Resumable: the PROVISION_VERSION marker goes into [keptEnginesDir] before
     * the root is deleted, and the root's markers are written last, so a stop part-way does it
     * again on the next start, from the engines already moved. */
    private fun refreshRuntimeKeepingEngines(context: Context, root: File, zipSo: File) {
        val started = System.currentTimeMillis()
        val sitePackages = sitePackagesDir(context)
        val keep = keptEnginesDir(context).apply { mkdirs() }
        val keptMarker = File(keep, KEPT_MARKER)
        if (!keptMarker.exists()) keptMarker.writeText(PROVISION_VERSION)
        sitePackages.listFiles { f -> ENGINE_PREFIXES.any { f.name.startsWith(it) } }?.forEach { entry ->
            val dest = File(keep, entry.name)
            if (!dest.exists() && !entry.renameTo(dest)) entry.copyRecursively(dest, overwrite = true)
        }
        root.deleteRecursively()
        root.mkdirs()
        val includeCurlCffi = GalleryDlPreferences.isImpersonateEnabled(context)
        unpackRuntime(zipSo, root) { path -> includeCurlCffi || !isCurlCffiTarEntry(path) }
        fixBrokenSymlinks(File(root, "usr/lib"))
        sitePackages.mkdirs()
        keep.listFiles { f -> f.name != KEPT_MARKER }?.forEach { entry ->
            val dest = File(sitePackages, entry.name)
            dest.deleteRecursively()
            if (!entry.renameTo(dest)) entry.copyRecursively(dest, overwrite = true)
        }
        copyScriptsIfStale(context, root, force = true)
        File(root, RUNTIME_ZIP_MARKER).writeText(RUNTIME_ZIP_VERSION)
        File(root, PROVISION_MARKER).writeText(keptMarker.readText())
        keep.deleteRecursively()
        android.util.Log.i("PythonRuntime", "runtime zip $RUNTIME_ZIP_VERSION unpacked, engines kept, in ${System.currentTimeMillis() - started}ms")
    }

    private const val PYCACHE_PRUNE_MARKER = "pycache_pruned_v1.txt"
    private const val CHALLENGE_SOLVER_MAX_FILES = 2

    /** Copies the wrapper scripts (and the CA bundle) out of the APK when this install's haven't been
     * yet — after every app install or update, without touching the runtime or the engines. They
     * used to be copied only with a full re-provision, so every script change needed a
     * PROVISION_VERSION bump, which threw away any engine the user had updated in-app.
     *
     * cacert.pem (Mozilla's CA bundle) rides along: aria2c's GnuTLS stack has no trust store of its
     * own here, so every aria2c HTTPS download failed with "not signed by known authorities" until
     * yt_dlp_wrapper.py started passing --ca-certificate=<this file>. */
    // Checked once per process: an app install or update always starts a new one.
    @Volatile private var scriptsCurrent = false

    private fun copyScriptsIfStale(context: Context, root: File, force: Boolean = false) {
        if (scriptsCurrent && !force) return
        val installId = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)}:${info.lastUpdateTime}"
        }.getOrDefault("unknown")
        val marker = File(root, SCRIPTS_MARKER)
        if (force || runCatching { marker.readText() }.getOrNull() != installId) {
            for (name in SCRIPTS) {
                context.assets.open("python_packages/$name").use { input ->
                    File(root, name).outputStream().use { input.copyTo(it) }
                }
            }
            // PySocks (pure Python, 17KB): SOCKS proxies for requests, so gallery-dl and
            // Instaloader, and net_resilience's urllib openers. Unpacked here rather than with
            // the engines so adding it didn't need a PROVISION_VERSION bump (which would have
            // rolled back every engine updated in-app).
            context.assets.open("python_packages/pysocks.tar.zst").use { unpackZstTar(it, sitePackagesDir(context)) }
            // yt-dlp-ejs 0.9.0 (pure Python, 48KB): the JS challenge solver's "lib" script, which
            // yt-dlp doesn't build in for QuickJS (only the core one) — without it YouTube's
            // challenges were skipped ("[jsc] ... was skipped"), losing formats. Must match the
            // bundled yt-dlp's EJS version (yt_dlp/extractor/youtube/jsc/_builtin/vendor/_info.py).
            // The one there before goes first: unpacked over it, the old version's dist-info stayed
            // beside the new one's (two versions installed), and any file it had that the new one
            // doesn't. A newer one EngineUpdater.ensureMatchingEjs put in for an updated yt-dlp is
            // fetched again on its next check.
            sitePackagesDir(context).listFiles { f -> f.name == "yt_dlp_ejs" || (f.name.startsWith("yt_dlp_ejs-") && f.name.endsWith(".dist-info")) }
                ?.forEach { it.deleteRecursively() }
            if (GalleryDlPreferences.isEngineEnabled(context, com.comfort.app.data.DownloadEngine.YT_DLP)) {
                context.assets.open("python_packages/yt_dlp_ejs.tar.zst").use { unpackZstTar(it, sitePackagesDir(context)) }
            }
            marker.writeText(installId)
            android.util.Log.i("PythonRuntime", "wrapper scripts copied for $installId")
        }
        scriptsCurrent = true
    }
    private val warmUpStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    // Outlives any one Activity (a rotation shouldn't cancel a half-done compile).
    private val backgroundScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Gets the runtime ready before the user needs it: unpacks it if an app update invalidated it,
     * prunes stale cached files (bloated unused extractor __pycache__ from earlier compileall runs
     * and old YouTube challenge-solver JS dumps), and starts the fork server. Starting the server
     * imports the hot engine core modules (yt_dlp, gallery_dl, instaloader) so Python writes .pyc
     * only for modules actually used (~3 MB) rather than precompiling 1,600+ unused site extractors
     * (~16 MB of dead bytecode on disk); individual site extractors compile lazily once on first
     * use. Delayed so it doesn't compete with the first screens. Safe to call on every launch. */
    fun warmUpInBackground(context: Context) {
        if (!warmUpStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        backgroundScope.launch {
            kotlinx.coroutines.delay(4_000)
            if (!ensureProvisioned(appContext)) return@launch
            pruneUnusedPycacheOnce(appContext)
            pruneChallengeSolverCache(appContext)
            startServer(appContext)
        }
    }

    /** One-time cleanup for existing installs whose earlier `compileall` wrote ~16 MB of unused
     * extractor/pycparser bytecode into site-packages. Hot core modules stay cached, and any
     * extractor actually used re-caches itself on first use. */
    private fun pruneUnusedPycacheOnce(context: Context) {
        val root = runtimeRoot(context)
        val marker = File(root, PYCACHE_PRUNE_MARKER)
        if (marker.exists()) return
        val sp = sitePackagesDir(context)
        val roots = listOf(
            File(sp, "yt_dlp/extractor"),
            File(sp, "gallery_dl/extractor"),
            File(sp, "pycparser"),
        )
        var removed = 0
        for (dir in roots) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isDirectory && it.name == "__pycache__" }.forEach { cache ->
                if (cache.deleteRecursively()) removed++
            }
        }
        runCatching { marker.writeText("1") }
        if (removed > 0) {
            android.util.Log.i("PythonRuntime", "pruned $removed unused __pycache__ dirs")
        }
    }

    /** yt-dlp caches every rotated YouTube player base.js (~4.7 MB each) under
     * cache/engine_cache/yt-dlp/challenge-solver without evicting older ones. Keep only the
     * newest [CHALLENGE_SOLVER_MAX_FILES] so the current player stays warm without unbounded
     * growth. */
    internal fun pruneChallengeSolverCache(context: Context) {
        val dir = File(context.cacheDir, "engine_cache/yt-dlp/challenge-solver")
        val files = dir.listFiles { f -> f.isFile } ?: return
        if (files.size <= CHALLENGE_SOLVER_MAX_FILES) return
        val stale = files.sortedByDescending { it.lastModified() }.drop(CHALLENGE_SOLVER_MAX_FILES)
        var freed = 0L
        for (file in stale) {
            val len = file.length()
            if (file.delete()) freed += len
        }
        if (freed > 0L) {
            android.util.Log.i("PythonRuntime", "pruned ${stale.size} stale challenge-solver cache files (${freed / 1024} KB)")
        }
    }

    // ---- Fork server (assets/python_packages/py_server.py) -------------------------------------
    // One long-lived interpreter with yt-dlp/gallery-dl/Instaloader already imported; each job is a
    // fork() of it. Measured on-device: a yt-dlp probe job went from ~550ms (2s+ cold) as its own
    // interpreter to ~100ms. Jobs are still separate processes, exactly as isolated as before; the
    // server is only an optimisation: whenever it isn't up (still starting, idled out after 10 min,
    // killed, or just restarted by an engine update), run() spawns the interpreter directly.

    // Briefly switched off over stalled downloads, but an in-app A/B test (same requests run
    // directly, forked, directly again) showed the direct runs stalling just the same: the cause
    // was the network dropping connections (see net_resilience.py), not the fork. Cancel was also
    // confirmed to kill a forked job together with its child process.
    private const val USE_FORK_SERVER = true
    private const val SERVER_SCRIPT = "py_server.py"
    private const val SERVER_SOCKET = "pyserver.sock"
    private const val SERVER_HANDSHAKE_TIMEOUT_MS = 10_000
    private const val SERVER_RETRY_COOLDOWN_NS = 5L * 60 * 1_000_000_000L
    private const val CONTROL = '\u0001'

    private val serverLock = Any()
    @Volatile private var server: Process? = null
    private val serverStarting = java.util.concurrent.atomic.AtomicBoolean(false)
    private val serverRestartPending = java.util.concurrent.atomic.AtomicBoolean(false)
    // Monotonic timestamp (System.nanoTime()) of the last real startup failure so a broken server
    // isn't retried alongside every job. 0L means no active cooldown.
    @Volatile private var serverFailedAtNanos = 0L
    // Incremented on restartServer() so a startServer() that launched before an engine swap won't
    // publish a stale pre-update server after restartServer() returns.
    private val serverGeneration = java.util.concurrent.atomic.AtomicInteger(0)

    private fun monotonicNowNonZero(): Long = System.nanoTime().let { if (it == 0L) 1L else it }

    internal fun isServerInCooldown(nowNanos: Long = System.nanoTime()): Boolean {
        val failedAt = serverFailedAtNanos
        return failedAt != 0L && (nowNanos - failedAt) < SERVER_RETRY_COOLDOWN_NS
    }

    /** Starts the fork server unless it's already running or starting. Returns once it's ready (or
     * has failed to start). When [retryIfBusy] is true (e.g. post-update warming) and another boot
     * is currently in flight, schedules one follow-up start once that boot finishes. */
    private suspend fun startServer(context: Context, retryIfBusy: Boolean = false) {
        if (!USE_FORK_SERVER) return
        if (server?.isRunning() == true || isServerInCooldown()) return
        if (!serverStarting.compareAndSet(false, true)) {
            if (retryIfBusy) serverRestartPending.set(true)
            return
        }
        val generation = serverGeneration.get()
        try {
            if (!ensureProvisioned(context)) {
                if (serverGeneration.get() == generation) {
                    serverFailedAtNanos = monotonicNowNonZero()
                }
                return
            }
            val root = runtimeRoot(context)
            val socketFile = File(root, SERVER_SOCKET)
            runCatching { socketFile.delete() }
            val process = pythonProcess(
                context,
                listOf(File(root, SERVER_SCRIPT).absolutePath, socketFile.absolutePath),
            ).start()
            // stdin is deliberately left open while running: the server exits when it closes, i.e.
            // when this app process dies, so it can never outlive the app.
            val started = System.currentTimeMillis()
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            var published = false
            try {
                // A coroutine timeout can't interrupt the blocking readLine() below, so a server
                // that hangs before "ready" is killed instead, which ends the read (null). It's
                // normally ready in under a second (714 ms on a Galaxy S24).
                val watchdog = Thread {
                    try {
                        Thread.sleep(15_000)
                        if (process.isRunning()) process.killNow()
                    } catch (_: InterruptedException) {
                    }
                }.apply { isDaemon = true; start() }
                val ready = try {
                    withContext(Dispatchers.IO) {
                        var line = reader.readLine()
                        while (line != null && line != "${CONTROL}ready") line = reader.readLine()
                        line != null
                    }
                } finally {
                    watchdog.interrupt()
                }
                val accepted = synchronized(serverLock) {
                    if (!ready || serverGeneration.get() != generation) {
                        if (!ready && serverGeneration.get() == generation) {
                            serverFailedAtNanos = monotonicNowNonZero()
                        }
                        false
                    } else {
                        server = process
                        serverFailedAtNanos = 0L
                        published = true
                        true
                    }
                }
                if (!accepted) {
                    if (!ready && serverGeneration.get() == generation) {
                        android.util.Log.w("PythonRuntime", "fork server exited or timed out before becoming ready")
                    } else {
                        android.util.Log.i("PythonRuntime", "discarding stale fork server started before engine swap")
                    }
                    return
                }
                android.util.Log.i("PythonRuntime", "fork server ready in ${System.currentTimeMillis() - started}ms")
                // Drain anything else it prints (warnings) so its pipe never fills, and forget it once
                // it exits (idle timeout, killed).
                backgroundScope.launch {
                    runCatching { reader.use { while (it.readLine() != null) Unit } }
                    runCatching { process.outputStream.close() }
                    synchronized(serverLock) {
                        if (server === process) server = null
                    }
                }
            } finally {
                if (!published) {
                    runCatching { reader.close() }
                    runCatching { process.outputStream.close() }
                    if (process.isRunning()) process.killNow()
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (serverGeneration.get() == generation) {
                serverFailedAtNanos = monotonicNowNonZero()
            }
            android.util.Log.w("PythonRuntime", "fork server failed to start", e)
        } finally {
            serverStarting.set(false)
            if (serverRestartPending.getAndSet(false) && server?.isRunning() != true) {
                val appContext = context.applicationContext
                backgroundScope.launch { startServer(appContext) }
            }
        }
    }

    /** Stops the fork server so the next job starts a fresh one. EngineUpdater calls this after
     * replacing an engine, whose old version the server still has in memory. Running jobs are
     * separate processes and are unaffected. */
    fun restartServer() {
        val old = synchronized(serverLock) {
            serverGeneration.incrementAndGet()
            serverFailedAtNanos = 0L
            server.also { server = null }
        }
        old?.let {
            runCatching { it.outputStream.close() }
            it.killNow()
        }
    }

    /** The proxy setting as the environment variables every HTTP client in a job reads on its
     * own: requests (gallery-dl, Instaloader, including the sessions Instaloader makes itself for
     * each query and file, which a proxy set on its main session never reached), urllib (the size
     * checks, Spotify's lookups, lyrics), yt-dlp when no --proxy is given, and the aria2c/ffmpeg a
     * download starts. Each job's own, never the fork server's: the setting can change any time.
     * Empty with no proxy. */
    private fun proxyEnvironment(context: Context): Map<String, String> {
        val proxy = GalleryDlPreferences.getEffectiveProxyUrl(context).trim()
        if (proxy.isEmpty()) return emptyMap()
        val env = LinkedHashMap<String, String>()
        for (name in listOf("http_proxy", "https_proxy", "all_proxy")) {
            env[name] = proxy
            env[name.uppercase()] = proxy
        }
        env["no_proxy"] = "localhost,127.0.0.1,::1"
        env["NO_PROXY"] = env.getValue("no_proxy")
        return env
    }

    private fun pythonProcess(context: Context, args: List<String>): ProcessBuilder {
        val nativeLibDir = helperNativeLibDir(context)
            ?: error("App nativeLibraryDir not found (this should never happen)")
        val root = runtimeRoot(context)
        return ProcessBuilder(listOf(File(nativeLibDir, "libpython.so").absolutePath) + args)
            .redirectErrorStream(true)
            .apply {
                environment()["PYTHONHOME"] = File(root, "usr").absolutePath
                environment()["LD_LIBRARY_PATH"] = File(root, "usr/lib").absolutePath
                environment()["PYTHONPATH"] = sitePackagesDir(context).absolutePath
                // The engines' own caches (yt-dlp's YouTube player functions, gallery-dl's): with
                // no HOME they went to the Termux home the bundled Python was built for,
                // /data/data/com.termux/files/home/.cache, which can't be written, so yt-dlp
                // worked YouTube's player out again on every extraction. The fork server's jobs
                // inherit it.
                environment()["XDG_CACHE_HOME"] = File(context.cacheDir, "engine_cache").absolutePath
                // A temp folder: newer Android sets TMPDIR for an app, Android 9 doesn't, and
                // Python's tempfile then found none (only the Termux one and "/"). yt-dlp's
                // QuickJS solver for YouTube's challenges writes its script to a temp file, so
                // there it failed and YouTube asked to confirm "you're not a bot" (Android 9
                // emulator).
                environment()["TMPDIR"] = context.cacheDir.absolutePath
            }
    }

    /** Parses a bootstrap/fork PID line (`\u0001pid <pid>`), returning the positive PID or `null`. */
    internal fun parsePidLine(line: String): Int? =
        line.takeIf { it.startsWith("${CONTROL}pid ") }
            ?.substringAfter(' ')
            ?.toIntOrNull()
            ?.takeIf { it > 0 }

    /** Parses a fork-server exit marker (`\u0001exit <code>`), including when the script's last
     * output lacked a trailing newline so the marker arrived glued to the end of that line.
     * Returns `(leadingOutputOrNull, exitCode)`, or `null` for ordinary output lines. */
    internal fun parseForkExitLine(line: String): Pair<String?, Int>? {
        val marker = "${CONTROL}exit "
        if (line.startsWith(marker)) {
            val code = line.substring(marker.length).toIntOrNull() ?: return null
            return null to code
        }
        val idx = line.lastIndexOf(marker)
        if (idx >= 0) {
            val code = line.substring(idx + marker.length).toIntOrNull() ?: return null
            return line.substring(0, idx).takeIf { it.isNotEmpty() } to code
        }
        return null
    }

    /** Runs a job through the fork server. Null if the server couldn't take it (nothing ran), in
     * which case the caller runs it directly instead. */
    private suspend fun runViaServer(
        context: Context,
        script: String,
        args: List<String>,
        onLine: suspend (String) -> Unit,
    ): Int? = withContext(Dispatchers.IO) {
        val socket = android.net.LocalSocket()
        try {
            var exitCode: Int? = null
            var accepted = false
            val jobPid = java.util.concurrent.atomic.AtomicInteger(0)
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            coroutineScope {
                // Covers both the handshake and the job loop: the blocking socket reads don't
                // suspend on their own, so closing the socket immediately on cancellation unblocks
                // a stalled handshake or running job, and once a pid is known its whole process
                // group is killed (taking down any ffmpeg/aria2c it started).
                val killer = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished.get()) {
                            jobPid.get().takeIf { it > 0 }?.let { pid ->
                                runCatching { Os.kill(-pid, android.system.OsConstants.SIGKILL) }
                                runCatching { Os.kill(pid, android.system.OsConstants.SIGKILL) }
                            }
                        }
                        runCatching { socket.close() }
                    }
                }
                try {
                    socket.connect(
                        android.net.LocalSocketAddress(
                            File(runtimeRoot(context), SERVER_SOCKET).absolutePath,
                            android.net.LocalSocketAddress.Namespace.FILESYSTEM,
                        ),
                    )
                    // Bound the handshake read so a stalled fork server falls back to runDirect()
                    // instead of hanging indefinitely. Cleared back to 0 once the job starts.
                    socket.soTimeout = SERVER_HANDSHAKE_TIMEOUT_MS
                    val request = org.json.JSONObject()
                        .put("script", script)
                        .put("args", org.json.JSONArray(args))
                        .put("env", org.json.JSONObject(proxyEnvironment(context) as Map<*, *>))
                    socket.outputStream.write("$request\n".toByteArray())
                    socket.outputStream.flush()

                    val reader = BufferedReader(InputStreamReader(socket.inputStream))
                    val pid = reader.readLine()
                        ?.takeIf { it.startsWith("${CONTROL}pid ") }
                        ?.substringAfter(' ')?.toIntOrNull()
                    if (pid != null) {
                        // From here on the job is running: its result is final, never retried directly.
                        jobPid.set(pid)
                        accepted = true
                        runCatching { socket.soTimeout = 0 }
                        var line = reader.readLine()
                        while (line != null) {
                            val parsedExit = parseForkExitLine(line)
                            if (parsedExit != null) {
                                parsedExit.first?.let { onLine(it) }
                                exitCode = parsedExit.second
                            } else {
                                onLine(line)
                            }
                            line = reader.readLine()
                        }
                        // Only a job that ran to its end counts as finished. Set in a finally, a
                        // failure in onLine (a Room write on a full disk, a stop mid-write) also
                        // counted, so the killer left the job and its ffmpeg/aria2c running.
                        finished.set(true)
                    }
                } catch (_: java.io.IOException) {
                    // Either the server timed out/rejected before accepting, or the socket was
                    // closed under us by the killer (cancellation, rethrown by coroutineScope).
                } finally {
                    killer.cancel()
                }
            }
            if (!accepted) return@withContext null
            android.util.Log.d("PythonRuntime", "$script ${args.firstOrNull()} via fork server: exit=$exitCode")
            // No exit line: the job was killed or crashed natively. Same as a direct run killed
            // by a signal — a nonzero code, which every caller already treats as a failure.
            exitCode ?: 137
        } finally {
            runCatching { socket.close() }
        }
    }

    /** Warms the fork server in the background after an engine update so the new engine's core
     * modules are imported and cached to .pyc without compiling hundreds of unused extractors. */
    fun warmServerInBackground(context: Context) {
        val appContext = context.applicationContext
        backgroundScope.launch { startServer(appContext, retryIfBusy = true) }
    }

    private const val SYNTAX_CHECK_SCRIPT =
        "import os, sys\n" +
        "try:\n" +
        "    os.nice(10)\n" +
        "except OSError:\n" +
        "    pass\n" +
        "root = sys.argv[1]\n" +
        "for dirpath, _, filenames in os.walk(root):\n" +
        "    for fn in filenames:\n" +
        "        if fn.endswith('.py'):\n" +
        "            p = os.path.join(dirpath, fn)\n" +
        "            with open(p, 'rb') as f:\n" +
        "                compile(f.read(), p, 'exec')\n"

    private const val SYNTAX_CHECK_TIMEOUT_MS = 60_000L

    /** Syntax-checks every `.py` file under [dir] in memory with the bundled interpreter without
     * writing unused `__pycache__` files to disk. Returns `null` when valid, or a short error
     * detail on failure. Launches `libpython.so` directly via [pythonProcess] (lowering priority
     * via `os.nice(10)` inside Python) instead of wrapping `/system/bin/nice`, which can fail or
     * be restricted on some Android devices. */
    suspend fun syntaxCheckProblem(context: Context, dir: File): String? = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        var output = ""
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        val result = runCatching {
            val process = pythonProcess(context, listOf("-B", "-c", SYNTAX_CHECK_SCRIPT, dir.absolutePath))
                .start()
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                var exitCode = -1
                coroutineScope {
                    val killer = launch {
                        try {
                            awaitCancellation()
                        } finally {
                            if (!finished.get() && process.isRunning()) process.killNow()
                        }
                    }
                    val timeoutJob = launch {
                        kotlinx.coroutines.delay(SYNTAX_CHECK_TIMEOUT_MS)
                        if (!finished.get() && process.isRunning()) {
                            timedOut.set(true)
                            process.killNow()
                        }
                    }
                    try {
                        process.outputStream.close()
                        output = process.inputStream.bufferedReader().use { it.readText() }
                        exitCode = process.waitFor()
                        finished.set(true)
                    } finally {
                        timeoutJob.cancel()
                        killer.cancel()
                    }
                }
                exitCode
            } finally {
                if (process.isRunning()) {
                    process.killNow()
                    runCatching { process.waitFor() }
                }
            }
        }
        val err = result.exceptionOrNull()
        if (err is kotlinx.coroutines.CancellationException) throw err
        val code = result.getOrNull()
        if (code == 0 && !timedOut.get()) {
            android.util.Log.i("PythonRuntime", "syntaxCheck ${dir.name}: ok=true in ${System.currentTimeMillis() - started}ms")
            return@withContext null
        }
        val detail = if (timedOut.get()) {
            "timed out after ${SYNTAX_CHECK_TIMEOUT_MS / 1000}s"
        } else {
            output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.take(160)
                ?: err?.message?.take(160)
                ?: "exit code $code"
        }
        android.util.Log.w(
            "PythonRuntime",
            "syntaxCheck ${dir.name}: ok=false code=$code timedOut=${timedOut.get()} err=$err in ${System.currentTimeMillis() - started}ms out=${output.take(400)}",
        )
        detail
    }

    suspend fun syntaxCheck(context: Context, dir: File): Boolean = syntaxCheckProblem(context, dir) == null

    // ---- Offloading unused optional components (curl_cffi) --------------------------------------
    // Kept bundled inside the APK (so restoring is offline and takes ~100 ms), but removed from
    // unpacked app storage when turned off so unused features don't sit on disk (~7 MB unpacked
    // for curl_cffi + cffi). Never removes files while a download is actively running; the startup
    // sweep ([sweepUnusedComponents]) catches anything deferred.

    private const val SITE_PACKAGES_TAR_PREFIX = "usr/lib/python3.14/site-packages/"

    internal fun isCurlCffiSiteEntry(name: String): Boolean {
        val clean = name.trimEnd('/')
        return clean == "cffi" || clean.startsWith("cffi-") ||
            clean.startsWith("_cffi_backend") ||
            clean == "curl_cffi" || clean.startsWith("curl_cffi-") ||
            clean == "curl_cffi.libs"
    }

    internal fun isCurlCffiTarEntry(path: String): Boolean {
        val normalized = path.removePrefix("./").trimEnd('/')
        if (!normalized.startsWith(SITE_PACKAGES_TAR_PREFIX)) return false
        val rel = normalized.removePrefix(SITE_PACKAGES_TAR_PREFIX)
        val top = rel.substringBefore('/')
        return isCurlCffiSiteEntry(top)
    }

    internal fun isCurlCffiPresent(sitePackages: File): Boolean =
        File(sitePackages, "curl_cffi/__init__.py").isFile &&
            File(sitePackages, "curl_cffi/_wrapper.abi3.so").isFile &&
            File(sitePackages, "cffi/__init__.py").isFile &&
            sitePackages.listFiles { f ->
                f.isFile && f.name.startsWith("_cffi_backend") && f.name.endsWith(".so")
            }?.isNotEmpty() == true

    private fun restoreMissingCurlCffiLocked(context: Context, root: File, zipSo: File): Boolean {
        if (!isImpersonateSupported || !GalleryDlPreferences.isImpersonateEnabled(context)) return false
        val sitePackages = sitePackagesDir(context)
        if (isCurlCffiPresent(sitePackages) || !zipSo.exists()) return false
        val started = System.currentTimeMillis()
        // Wipe any partial leftover from an interrupted delete/restore before unpacking cleanly.
        deleteCurlCffiLocked(sitePackages)
        unpackRuntime(zipSo, root) { path -> isCurlCffiTarEntry(path) }
        android.util.Log.i("PythonRuntime", "restored curl_cffi from bundled runtime in ${System.currentTimeMillis() - started}ms")
        return true
    }

    private fun deleteCurlCffiLocked(sitePackages: File): Long {
        if (!sitePackages.isDirectory) return 0L
        var freed = 0L
        sitePackages.listFiles { f -> isCurlCffiSiteEntry(f.name) }?.forEach { entry ->
            freed += dirSizeBytes(entry)
            entry.deleteRecursively()
        }
        return freed
    }

    private fun dirSizeBytes(file: File): Long =
        if (!file.exists()) 0L
        else if (file.isFile) file.length()
        else file.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // Counts in-flight PythonRuntime.run() calls (downloads, previews, lyrics, metadata lookups)
    // so offloading never deletes engine or curl_cffi files out from under an active job.
    private val activePythonJobs = java.util.concurrent.atomic.AtomicInteger(0)

    private suspend fun hasRunningDownloads(context: Context): Boolean = runCatching {
        com.comfort.app.data.AppDatabase.getDatabase(context).downloadDao().getRunningOnce().isNotEmpty()
    }.getOrDefault(false)

    internal suspend fun hasActivePythonWork(context: Context): Boolean =
        activePythonJobs.get() > 0 || hasRunningDownloads(context)

    /** Called when Settings › Advanced › Impersonate a browser is toggled. Immediately offloads
     * unpacked curl_cffi/cffi files when turned off (unless a download is running, in which case
     * [sweepUnusedComponents] cleans it up on a later launch), or restores them straight from the
     * bundled runtime when turned back on. */
    fun onImpersonateChanged(context: Context, enabled: Boolean) {
        provisionedReady = false
        val appContext = context.applicationContext
        backgroundScope.launch {
            runCatching {
                provisionMutex.withLock {
                    val root = runtimeRoot(appContext)
                    if (!File(root, PROVISION_MARKER).exists()) return@withLock
                    // Re-read the live preference under the lock so a rapid OFF -> ON toggle can't
                    // let the earlier OFF coroutine delete curl_cffi after ON already ran.
                    val currentlyEnabled = GalleryDlPreferences.isImpersonateEnabled(appContext)
                    if (currentlyEnabled) {
                        val zipSo = helperNativeLibDir(appContext)?.let { File(it, "libpython.zip.so") } ?: return@withLock
                        if (restoreMissingCurlCffiLocked(appContext, root, zipSo)) {
                            restartServer()
                        }
                    } else if (!hasActivePythonWork(appContext)) {
                        val freed = deleteCurlCffiLocked(sitePackagesDir(appContext))
                        if (freed > 0L) {
                            android.util.Log.i("PythonRuntime", "offloaded curl_cffi (${freed / 1024} KB freed)")
                            restartServer()
                        }
                    }
                }
            }.onFailure { android.util.Log.w("PythonRuntime", "onImpersonateChanged($enabled) failed", it) }
        }
    }

    private val OFFLOADABLE_ENGINES = listOf(
        com.comfort.app.data.DownloadEngine.GALLERY_DL,
        com.comfort.app.data.DownloadEngine.YT_DLP,
        com.comfort.app.data.DownloadEngine.INSTALOADER,
    )

    internal fun isEngineSiteEntry(engine: com.comfort.app.data.DownloadEngine, name: String): Boolean {
        val clean = name.trimEnd('/')
        return when (engine) {
            com.comfort.app.data.DownloadEngine.YT_DLP ->
                clean == "yt_dlp" || clean.startsWith("yt_dlp-") ||
                    clean == "yt_dlp_ejs" || clean.startsWith("yt_dlp_ejs-")
            com.comfort.app.data.DownloadEngine.GALLERY_DL ->
                clean == "gallery_dl" || clean.startsWith("gallery_dl-")
            com.comfort.app.data.DownloadEngine.INSTALOADER ->
                clean == "instaloader" || clean.startsWith("instaloader-")
            com.comfort.app.data.DownloadEngine.SPOTIFY -> false
        }
    }

    private fun enginePackageDirName(engine: com.comfort.app.data.DownloadEngine): String? = when (engine) {
        com.comfort.app.data.DownloadEngine.YT_DLP -> "yt_dlp"
        com.comfort.app.data.DownloadEngine.GALLERY_DL -> "gallery_dl"
        com.comfort.app.data.DownloadEngine.INSTALOADER -> "instaloader"
        com.comfort.app.data.DownloadEngine.SPOTIFY -> null
    }

    private fun isEnginePresent(sitePackages: File, engine: com.comfort.app.data.DownloadEngine): Boolean {
        val pkg = enginePackageDirName(engine) ?: return true
        return File(sitePackages, "$pkg/__init__.py").isFile
    }

    private fun unpackBundledEngineLocked(context: Context, sitePackages: File, engine: com.comfort.app.data.DownloadEngine) {
        val pkg = enginePackageDirName(engine) ?: return
        val parent = sitePackages.parentFile ?: sitePackages
        val staging = File(parent, ".update-bundled-$pkg-${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
        stagingInUse += staging.name
        try {
            when (engine) {
                com.comfort.app.data.DownloadEngine.GALLERY_DL ->
                    context.assets.open("python_packages/gallery_dl.tar.zst").use { unpackZstTar(it, staging) }
                com.comfort.app.data.DownloadEngine.YT_DLP -> {
                    context.assets.open("python_packages/yt_dlp.tar.zst").use { unpackZstTar(it, staging) }
                    context.assets.open("python_packages/yt_dlp_ejs.tar.zst").use { unpackZstTar(it, staging) }
                }
                com.comfort.app.data.DownloadEngine.INSTALOADER ->
                    context.assets.open("python_packages/instaloader.tar.zst").use { unpackZstTar(it, staging) }
                com.comfort.app.data.DownloadEngine.SPOTIFY -> return
            }
            if (!File(staging, "$pkg/__init__.py").isFile) {
                error("Bundled $engine unpack missing $pkg/__init__.py")
            }
            sitePackages.mkdirs()
            sitePackages.listFiles { f -> isEngineSiteEntry(engine, f.name) }?.forEach { it.deleteRecursively() }
            staging.listFiles { f -> isEngineSiteEntry(engine, f.name) }?.forEach { entry ->
                val target = File(sitePackages, entry.name)
                if (!entry.renameTo(target)) entry.copyRecursively(target, overwrite = true)
            }
        } finally {
            staging.deleteRecursively()
            stagingInUse -= staging.name
        }
    }

    private fun restoreMissingEnginesLocked(context: Context, sitePackages: File): Boolean {
        var restored = false
        for (engine in OFFLOADABLE_ENGINES) {
            if (GalleryDlPreferences.isEngineEnabled(context, engine) && !isEnginePresent(sitePackages, engine)) {
                val started = System.currentTimeMillis()
                unpackBundledEngineLocked(context, sitePackages, engine)
                android.util.Log.i("PythonRuntime", "restored bundled $engine in ${System.currentTimeMillis() - started}ms")
                restored = true
            }
        }
        return restored
    }

    private fun deleteEngineLocked(sitePackages: File, engine: com.comfort.app.data.DownloadEngine): Long {
        if (!sitePackages.isDirectory) return 0L
        val pkg = enginePackageDirName(engine) ?: return 0L
        if (stagingInUse.any { it.contains(pkg) }) return 0L
        var freed = 0L
        sitePackages.listFiles { f -> isEngineSiteEntry(engine, f.name) }?.forEach { entry ->
            freed += dirSizeBytes(entry)
            entry.deleteRecursively()
        }
        return freed
    }

    /** Called when an engine is switched on or off in Settings › Updates and engines. Turning an
     * engine off deletes its unpacked files from app storage (unless a download is running, in
     * which case [sweepUnusedComponents] cleans it up on a later launch). Turning it back on
     * restores the bundled engine immediately offline and checks for the latest update when
     * auto-update is enabled. */
    fun onEngineEnabledChanged(context: Context, engine: com.comfort.app.data.DownloadEngine, enabled: Boolean) {
        if (engine !in OFFLOADABLE_ENGINES) return
        provisionedReady = false
        val appContext = context.applicationContext
        backgroundScope.launch {
            var restoredFromBundle = false
            runCatching {
                provisionMutex.withLock {
                    val root = runtimeRoot(appContext)
                    if (!File(root, PROVISION_MARKER).exists()) return@withLock
                    val sitePackages = sitePackagesDir(appContext)
                    // Re-read the live preference under the lock so rapid OFF -> ON toggles can't
                    // let an out-of-order OFF coroutine delete an engine that's now enabled.
                    val currentlyEnabled = GalleryDlPreferences.isEngineEnabled(appContext, engine)
                    if (currentlyEnabled) {
                        if (!isEnginePresent(sitePackages, engine)) {
                            val started = System.currentTimeMillis()
                            unpackBundledEngineLocked(appContext, sitePackages, engine)
                            android.util.Log.i("PythonRuntime", "restored bundled $engine in ${System.currentTimeMillis() - started}ms")
                            GalleryDlPreferences.setEngineUpdateLastCheckMs(appContext, 0L)
                            restartServer()
                            restoredFromBundle = true
                        }
                    } else if (!hasActivePythonWork(appContext)) {
                        val freed = deleteEngineLocked(sitePackages, engine)
                        if (freed > 0L) {
                            android.util.Log.i("PythonRuntime", "offloaded $engine (${freed / 1024} KB freed)")
                            restartServer()
                        }
                    }
                }
            }.onFailure { android.util.Log.w("PythonRuntime", "onEngineEnabledChanged($engine, $enabled) failed", it) }
            if (restoredFromBundle && GalleryDlPreferences.isAutoUpdateEnginesEnabled(appContext)) {
                runCatching { EngineUpdater.checkAndAutoUpdate(appContext) }
            }
        }
    }

    /** Called at app start (after a short delay) to delete unpacked files of optional components
     * that are currently switched off (e.g. if a download was running when the user switched them
     * off, or if they were already off before offloading existed). */
    suspend fun sweepUnusedComponents(context: Context) {
        val appContext = context.applicationContext
        provisionMutex.withLock {
            val root = runtimeRoot(appContext)
            if (!File(root, PROVISION_MARKER).exists()) return
            if (hasActivePythonWork(appContext)) return
            val sitePackages = sitePackagesDir(appContext)
            var changed = false
            if (!GalleryDlPreferences.isImpersonateEnabled(appContext)) {
                val freed = deleteCurlCffiLocked(sitePackages)
                if (freed > 0L) {
                    android.util.Log.i("PythonRuntime", "swept unused curl_cffi (${freed / 1024} KB freed)")
                    changed = true
                }
            }
            for (engine in OFFLOADABLE_ENGINES) {
                if (!GalleryDlPreferences.isEngineEnabled(appContext, engine)) {
                    val freed = deleteEngineLocked(sitePackages, engine)
                    if (freed > 0L) {
                        android.util.Log.i("PythonRuntime", "swept unused $engine (${freed / 1024} KB freed)")
                        changed = true
                    }
                }
            }
            if (changed) restartServer()
        }
    }

    // internal, not private — EngineUpdater.kt reuses this to unpack a freshly downloaded engine
    // wheel the same way a bundled one gets unpacked here.
    internal fun unzipStreamTo(input: InputStream, destDir: File, include: (String) -> Boolean = { true }) {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalFile
        ZipInputStream(input).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                if (include(entry.name)) {
                    val outFile = File(destDir, entry.name)
                    val canonicalOut = outFile.canonicalFile
                    if (!canonicalOut.path.startsWith(canonicalDest.path + File.separator) && canonicalOut != canonicalDest) {
                        throw SecurityException("Zip entry is outside destination directory: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { zis.copyTo(it) }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun unpackZstTar(input: InputStream, destDir: File, include: (String) -> Boolean = { true }) {
        com.github.luben.zstd.ZstdInputStream(input.buffered(1 shl 16)).use { untarTo(it.buffered(1 shl 16), destDir, include) }
    }

    /** Unpacks the runtime file into [destDir]: a zstd-compressed tar (tools/runtime_zst.py), or a
     * zip as it was before RUNTIME_ZIP_VERSION 5, told apart by its first bytes. A symlink in the
     * tar is written as a small file naming its target, as the zip had it, for [fixBrokenSymlinks]. */
    private fun unpackRuntime(file: File, destDir: File, include: (String) -> Boolean = { true }) {
        val zstd = file.inputStream().use { input ->
            val head = ByteArray(4)
            input.read(head) == 4 && head.contentEquals(byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte()))
        }
        if (!zstd) {
            file.inputStream().use { unzipStreamTo(it, destDir, include) }
            return
        }
        file.inputStream().use { unpackZstTar(it, destDir, include) }
    }

    /** A plain POSIX (ustar) tar: files, directories and symlinks, nothing outside [destDir].
     * Entries for which [include] returns false are cleanly skipped in the stream without writing
     * anything to disk. */
    internal fun untarTo(input: InputStream, destDir: File, include: (String) -> Boolean = { true }) {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalFile
        val header = ByteArray(512)
        val buffer = ByteArray(1 shl 16)
        fun readFully(b: ByteArray, len: Int): Boolean {
            var n = 0
            while (n < len) {
                val r = input.read(b, n, len - n)
                // The end of the stream: fine between entries, not inside one.
                if (r < 0) {
                    if (n == 0) return false
                    throw java.io.EOFException("Tar cut short")
                }
                n += r
            }
            return true
        }
        fun drainBytes(bytes: Long, entryPath: String) {
            var left = bytes
            while (left > 0) {
                val r = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (r < 0) throw java.io.EOFException("Tar entry cut short: $entryPath")
                left -= r
            }
        }
        fun text(from: Int, len: Int): String {
            var end = from
            while (end < from + len && header[end] != 0.toByte()) end++
            return String(header, from, end - from, Charsets.UTF_8)
        }
        while (readFully(header, 512)) {
            val name = text(0, 100)
            if (name.isEmpty()) break // the end: two empty blocks
            val prefix = if (text(257, 5) == "ustar") text(345, 155) else ""
            val path = if (prefix.isEmpty()) name else "$prefix/$name"
            val size = text(124, 12).trim().ifEmpty { "0" }.toLong(8)
            val type = header[156].toInt().toChar()
            val pad = if (type == '0' || type == '\u0000') ((512 - size % 512) % 512).toInt() else 0
            if (!include(path)) {
                if (type == '0' || type == '\u0000') drainBytes(size + pad, path)
                continue
            }
            val outFile = File(destDir, path)
            val canonicalOut = outFile.canonicalFile
            if (!canonicalOut.path.startsWith(canonicalDest.path + File.separator) && canonicalOut != canonicalDest) {
                throw SecurityException("Tar entry is outside destination directory: $path")
            }
            when (type) {
                '5' -> outFile.mkdirs()
                '2' -> {
                    outFile.parentFile?.mkdirs()
                    outFile.writeText(text(157, 100))
                }
                '0', '\u0000' -> {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out ->
                        var left = size
                        while (left > 0) {
                            val r = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                            if (r < 0) throw java.io.EOFException("Tar entry cut short: $path")
                            out.write(buffer, 0, r)
                            left -= r
                        }
                    }
                }
                else -> throw java.io.IOException("Unexpected tar entry type '$type': $path")
            }
            // The entry's data is padded to a whole block.
            if (pad > 0 && !readFully(header, pad)) throw java.io.EOFException("Tar cut short after $path")
        }
    }

    /** ZipInputStream (and, confirmed via a manual on-device spike, Android's own `unzip` too) has
     * no symlink concept — a `zip --symlinks`-stored entry (e.g. `libz.so -> libz.so.1.3.2`) comes
     * out as a regular file whose tiny content is just the link target's name. A real .so is
     * always far bigger than that, so "suspiciously small file next to the target it names" is a
     * safe, narrow heuristic — confirmed against the actual broken entries during that spike. */
    // internal, not private — Aria2Runtime.kt reuses this for its own zip.so's broken-symlink
    // entries (identical artifact, same underlying zip/unzip limitation).
    internal fun fixBrokenSymlinks(libDir: File) {
        val files = libDir.listFiles() ?: return
        for (file in files) {
            if (!file.isFile || file.length() > 200) continue
            val target = runCatching { file.readText().trim() }.getOrNull() ?: continue
            if (target.isEmpty() || target.contains('/')) continue
            val targetFile = File(libDir, target)
            if (targetFile.exists() && targetFile != file) {
                file.delete()
                runCatching { Os.symlink(target, file.absolutePath) }
            }
        }
    }

    /** Runs one wrapper script's CLI entry point (see gallery_dl_wrapper.py's / yt_dlp_wrapper.py's
     * own `if __name__ == "__main__":` block) as a real subprocess, streaming its stdout back one
     * line at a time — same line-prefix protocol Chaquopy's callback used ([title]/[thumbnail]/
     * [size]/[progress]/[error]/[warning]/bare file paths), just delivered over a pipe instead of a
     * JNI-reentrant call. [onLine] runs on this function's own dispatcher (a suspend fun on
     * Dispatchers.IO) — no JNI reentrancy constraint, so unlike DownloadWorker's old callbackScope/
     * pendingJobs/joinAll() dance, a suspend DB write inside [onLine] is safe to call directly.
     *
     * [script] is "gallery_dl_wrapper.py" or "yt_dlp_wrapper.py"; [args] is that script's own CLI
     * argv (see each file's `__main__` block for the exact positional shape/`""`-for-null
     * convention). [onLine] is itself `suspend` — no JNI reentrancy here, unlike Chaquopy's old
     * callback, so a plain suspend DAO write is safe to call directly from it, no
     * launch-and-collect dance needed.
     *
     * Cancellation: this is a real OS process now, not a reentrant call into a shared interpreter,
     * so there's no cooperative should_cancel polling on the Python side anymore — Kotlin just
     * kills it. But the blocking `readLine()` loop below has no coroutine suspension point of its
     * own, so a cancelled parent Job (WorkManager stopping this download) can't interrupt it by
     * being cancelled alone — it would just sit there until the process exits by itself. Killing
     * the process the moment cancellation is *requested* (registered right after start, not
     * waited-for at a suspension point) is what makes Pause/Cancel take effect immediately. */
    suspend fun run(
        context: Context,
        script: String,
        args: List<String>,
        onLine: suspend (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        activePythonJobs.incrementAndGet()
        try {
            if (!ensureProvisioned(context)) {
                error("Failed to provision the Python runtime")
            }
            // The server only takes the engine wrappers (py_server.py refuses any other script). The
            // rest (music_tags.py, lyrics.py, engine_check.py, engine_sites.py) run as their own
            // process: sent to the server they were refused, and that read as the server failing,
            // so it was killed and rebuilt up to four times per song.
            val serverTakes = '/' !in script && (
                script.endsWith("_wrapper.py") || script == "lyrics.py" || script == "music_tags.py"
            )
            if (USE_FORK_SERVER && serverTakes && server?.isRunning() == true) {
                runViaServer(context, script, args, onLine)?.let { return@withContext it }
                restartServer() // it didn't take the job; start over below
            }
            // Not up: run this job directly first so it gets 100% CPU without fighting a concurrent
            // py_server.py boot, then bring the fork server up in the background for the next job.
            try {
                runDirect(context, script, args, onLine)
            } finally {
                if (USE_FORK_SERVER && server?.isRunning() != true) {
                    backgroundScope.launch { startServer(context.applicationContext) }
                }
            }
        } finally {
            activePythonJobs.decrementAndGet()
        }
    }

    /** One job as its own fresh interpreter process. */
    private suspend fun runDirect(
        context: Context,
        script: String,
        args: List<String>,
        onLine: suspend (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        val scriptFile = File(runtimeRoot(context), script)
        // Through DIRECT_BOOTSTRAP, not the script itself: the job gets its own process group and
        // reports its pid, so a cancel kills it *with* the ffmpeg/aria2c it started (they'd
        // otherwise keep running, orphaned, after Python itself was killed) — the same as a fork
        // server job (py_server.py does the setpgid there).
        val process = pythonProcess(context, listOf("-c", DIRECT_BOOTSTRAP, scriptFile.absolutePath) + args)
            .apply { environment().putAll(proxyEnvironment(context)) }
            .start()
        val groupPid = java.util.concurrent.atomic.AtomicInteger(0)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        fun killAll() {
            if (finished.get()) return
            groupPid.get().takeIf { it > 0 }?.let { pid ->
                runCatching { Os.kill(-pid, android.system.OsConstants.SIGKILL) }
            }
            if (process.isRunning()) {
                process.killNow()
                runCatching { process.waitFor() }
            }
        }

        try {
            var exitCode = 0
            coroutineScope {
                // A plain `invokeOnCompletion` on this coroutine's own Job does NOT work here — a
                // cancelled Job only reaches its terminal "Cancelled" state (what that callback
                // waits for) once its body actually finishes, and the body below is stuck in a
                // blocking readLine() with no suspension point of its own until the process dies.
                // Deadlock: waiting for the process to die to kill the process. A sibling coroutine
                // suspended in awaitCancellation(), by contrast, gets cancellation delivered to it
                // the moment this scope is cancelled — independent of whatever the *other* sibling
                // (the blocking read, right below) happens to be stuck doing — so its `finally`
                // kills the process immediately, which closes the pipe, which is what actually
                // unblocks the read loop. Standard idiom for cancelling a blocking call.
                val killer = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        killAll()
                    }
                }
                process.outputStream.close()
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        // Android's linker or Python can print startup warnings to stderr before
                        // DIRECT_BOOTSTRAP writes its pid line, so don't assume it's line 1.
                        if (groupPid.get() == 0) {
                            val pid = parsePidLine(line)
                            if (pid != null) {
                                groupPid.set(pid)
                                line = reader.readLine()
                                continue
                            }
                        }
                        onLine(line)
                        line = reader.readLine()
                    }
                }
                exitCode = process.waitFor()
                finished.set(true)
                killer.cancel()
            }
            exitCode
        } finally {
            if (process.isRunning()) killAll()
        }
    }

    /** Runs a script (argv[1]) the way `python script.py` would — as __main__, its folder first on
     * sys.path, argv shifted to match — in a process group of its own, and first prints its pid
     * after CONTROL, for [runDirect]. */
    private val DIRECT_BOOTSTRAP = listOf(
        "import os, sys, runpy",
        "os.setpgid(0, 0)",
        "sys.stdout.write('\\x01pid %d\\n' % os.getpid())",
        "sys.stdout.flush()",
        "sys.argv = sys.argv[1:]",
        "sys.path.insert(0, os.path.dirname(os.path.abspath(sys.argv[0])))",
        "runpy.run_path(sys.argv[0], run_name='__main__')",
    ).joinToString("\n")
}

/** Process.isAlive, which is API 26: on Android 7 (minSdk 24) it threw NoSuchMethodError. Before
 * 26, exitValue() throws while the process is still running. */
private fun Process.isRunning(): Boolean =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) isAlive
    else try { exitValue(); false } catch (e: IllegalThreadStateException) { true }

/** Process.destroyForcibly, also API 26. Android's destroy() already sends SIGKILL. */
private fun Process.killNow() {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) destroyForcibly() else destroy()
}
