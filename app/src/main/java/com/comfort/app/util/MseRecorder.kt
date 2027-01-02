package com.comfort.app.util

import android.content.Context
import android.net.Uri
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * "Record while it plays" in the in-app browser, for players that build their video from pieces
 * through MediaSource (a blob: source) and leave no link to download — the approach of cat-catch's
 * catch.js. MediaSniffer's page script copies every piece the page appends to each of its
 * SourceBuffers ([append]); each buffer is one track (video, audio, or both together) written to
 * its own file in arrival order: its initialization segment and then its media segments, which
 * together are a valid fragmented MP4 or WebM. [finish] puts the tracks into one file with ffmpeg
 * (a stream copy, nothing re-encoded) and saves it like a download.
 *
 * A recording only gets what the player actually loads, so the video has to play through; the
 * page is reloaded when recording starts so the first pieces (which carry the initialization) are
 * caught too. A player switching quality mid-way appends a second initialization segment, which
 * ffmpeg may not follow — stay on one quality while recording. DRM-protected video records as
 * encrypted data that won't play (MediaSniffer.protected says when a page asked for DRM).
 */
class MseRecorder(private val workDir: File) {
    data class State(val recording: Boolean = false, val bytes: Long = 0, val ended: Boolean = false)

    private class Track(val mime: String, val file: File, val out: FileOutputStream, var bytes: Long = 0)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    @Volatile var isActive = false
        private set

    private val tracks = LinkedHashMap<String, Track>()
    private var totalBytes = 0L
    @Volatile private var activeProcess: Process? = null

    fun start() {
        cancel()
        workDir.deleteRecursively()
        workDir.mkdirs()
        totalBytes = 0L
        isActive = true
        _state.value = State(recording = true)
    }

    /** One appended piece of the SourceBuffer [id] (on WebView's JavaBridge thread). */
    fun append(id: String, mime: String, data: ByteArray) {
        if (!isActive || data.isEmpty() || data.size > MAX_CHUNK_BYTES) return
        synchronized(tracks) {
            if (!isActive) return
            if (totalBytes + data.size > MAX_TOTAL_BYTES) return
            val free = workDir.usableSpace
            if (workDir.exists() && free < MIN_FREE_BYTES) return
            val track = tracks[id] ?: run {
                if (tracks.size >= MAX_TRACKS) return
                val file = File(workDir, "track${tracks.size}")
                val out = runCatching { FileOutputStream(file, true) }.getOrNull() ?: return
                Track(mime, file, out).also { tracks[id] = it }
            }
            runCatching { track.out.write(data) }.onSuccess {
                track.bytes += data.size
                totalBytes += data.size
            }
            _state.value = _state.value.copy(bytes = totalBytes)
        }
    }

    fun markEnded() {
        if (isActive) _state.value = _state.value.copy(ended = true)
    }

    fun cancel() {
        isActive = false
        val running = activeProcess
        activeProcess = null
        running?.let { killProcess(it) }
        synchronized(tracks) {
            tracks.values.forEach { runCatching { it.out.close() } }
            tracks.clear()
            totalBytes = 0L
        }
        val dirToClean = workDir
        cleanupScope.launch { runCatching { dirToClean.deleteRecursively() } }
        _state.value = State()
    }

    companion object {
        internal const val MAX_TRACKS = 16
        internal const val MAX_CHUNK_BYTES = 16 * 1024 * 1024
        internal const val MAX_BASE64_CHUNK_CHARS = (MAX_CHUNK_BYTES / 3 + 2) * 4
        internal const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
        private const val MIN_FREE_BYTES = 64L * 1024 * 1024
        private const val FFMPEG_TIMEOUT_MINUTES = 5L
        private const val MAX_LOG_CHARS = 32 * 1024
        private val cleanupScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

        private fun killProcess(process: Process) {
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) process.destroyForcibly()
                else process.destroy()
            }
        }

        /** Sweeps orphaned `cacheDir/browser-recording` subdirectories left behind if the app was
         * killed mid-recording. Safe at startup because no recording survives process death. */
        fun sweepStaleDirs(context: Context) {
            val root = File(context.cacheDir, "browser-recording")
            root.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        }
    }

    /** Merges what was recorded into one file, saves it to the gallery and adds it to the
     * Library as [title] from [pageUrl]. Null when nothing usable was recorded or ffmpeg failed. */
    suspend fun finish(context: Context, title: String, pageUrl: String): Uri? = withContext(Dispatchers.IO) {
        isActive = false
        val recorded = synchronized(tracks) {
            tracks.values.forEach { runCatching { it.out.close() } }
            tracks.values.filter { it.bytes > 0 }.toList().also { tracks.clear() }
        }
        try {
            val video = recorded.filter { it.mime.startsWith("video/", ignoreCase = true) }.maxByOrNull { it.bytes }
            val audio = recorded.filter { it.mime.startsWith("audio/", ignoreCase = true) }.maxByOrNull { it.bytes }
            if (video == null && audio == null) return@withContext null
            val ffmpeg = FfmpegRuntime.getExecutablePath(context) ?: return@withContext null
            val webm = listOfNotNull(video, audio).any { it.mime.contains("webm", ignoreCase = true) }
            val ext = when {
                video == null -> if (webm) "opus" else "m4a"
                webm -> "mkv"
                else -> "mp4"
            }
            val site = runCatching { java.net.URI(pageUrl).host }.getOrNull()?.removePrefix("www.").orEmpty()
            val name = listOf(site, title.trim()).filter { it.isNotBlank() }.joinToString(" - ")
                .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").take(150).ifBlank { "Recording" }
            val output = File(workDir, "$name.$ext")
            val inputs = listOfNotNull(video, audio)
            val cmd = buildList {
                add(ffmpeg); add("-hide_banner"); add("-y")
                inputs.forEach { add("-i"); add(it.file.absolutePath) }
                if (video != null && audio != null) {
                    addAll(listOf("-map", "0:v:0", "-map", "1:a:0"))
                } else {
                    addAll(listOf("-map", "0"))
                }
                addAll(listOf("-c", "copy"))
                if (ext == "mp4" || ext == "m4a") addAll(listOf("-movflags", "+faststart"))
                add(output.absolutePath)
            }
            val process = ProcessBuilder(cmd).redirectErrorStream(true).apply {
                // Not the app's LD_LIBRARY_PATH: see yt_dlp_wrapper.py's _ffmpeg_env.
                environment().remove("LD_LIBRARY_PATH")
            }.start()
            activeProcess = process
            val log = StringBuilder()
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            val logReader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().forEachLine { line ->
                        if (log.length < MAX_LOG_CHARS) log.appendLine(line)
                    }
                }
            }.apply { isDaemon = true; start() }
            val code = try {
                kotlinx.coroutines.coroutineScope {
                    val killer = launch {
                        try {
                            kotlinx.coroutines.awaitCancellation()
                        } finally {
                            if (!finished.get()) killProcess(process)
                        }
                    }
                    try {
                        val completed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            process.waitFor(FFMPEG_TIMEOUT_MINUTES, java.util.concurrent.TimeUnit.MINUTES)
                        } else {
                            process.waitFor()
                            true
                        }
                        if (!completed) {
                            killProcess(process)
                            -1
                        } else {
                            process.exitValue()
                        }
                    } finally {
                        finished.set(true)
                        killer.cancel()
                    }
                }
            } finally {
                if (activeProcess === process) activeProcess = null
                killProcess(process)
                runCatching { logReader.join(2_000) }
            }
            if (code != 0 || !output.isFile || output.length() == 0L) {
                android.util.Log.w("MseRecorder", "ffmpeg failed (code=$code): ${log.takeLast(1500)}")
                return@withContext null
            }
            val saved = MediaStoreHelper.saveMediaToGallery(context, output, forceAudioMime = video == null)
                ?: return@withContext null
            val now = System.currentTimeMillis()
            AppDatabase.getDatabase(context).downloadDao().insert(
                DownloadEntity(
                    id = UUID.randomUUID().toString(),
                    url = pageUrl,
                    title = name,
                    // A song's thumbnailPath is its cover art (none here) and mediaUri the file;
                    // a video's thumbnailPath is the file itself.
                    thumbnailPath = if (video == null) null else saved.toString(),
                    mediaUri = if (video == null) saved.toString() else null,
                    status = DownloadStatus.FINISHED,
                    finishedAt = System.currentTimeMillis(),
                    progress = 1f,
                    downloadedItems = 1,
                    totalItems = 1,
                    speedMbs = 0f,
                    etaSeconds = 0,
                    errorMessage = null,
                    dateAdded = now,
                    downloadStartTime = now,
                    totalBytes = output.length(),
                    isAudio = video == null,
                    urlKey = com.comfort.app.data.UrlKey.of(pageUrl),
                ),
            )
            saved
        } finally {
            workDir.deleteRecursively()
            _state.value = State()
        }
    }
}
