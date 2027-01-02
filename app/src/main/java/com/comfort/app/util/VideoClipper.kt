package com.comfort.app.util

import android.content.Context
import com.comfort.app.ui.main.parseTimestampToMs
import java.io.File

/**
 * Cuts a downloaded video to the Configure sheet's trim ("00:10-00:20,01:00-01:30"), for a file no
 * engine cut: a carousel slide the in-app browser fetched, with a trim of its own. Copied, not
 * re-encoded, so a part starts at the keyframe before its start; several parts are joined.
 */
object VideoClipper {
    /** The ranges in [clipRange] as (start, end) milliseconds; empty when none parse. */
    internal fun ranges(clipRange: String): List<Pair<Long, Long>> = clipRange.split(',').mapNotNull { part ->
        val start = parseTimestampToMs(part.substringBefore('-', "")) ?: return@mapNotNull null
        val end = parseTimestampToMs(part.substringAfter('-', "")) ?: return@mapNotNull null
        (start to end).takeIf { end > start }
    }

    /** [video] cut to [clipRange], as a new file beside it; null if it couldn't be (then [video]
     * stays as it is). Blocking; an interrupt stops ffmpeg. */
    fun cut(context: Context, video: File, clipRange: String, redactLogs: Boolean = false): File? {
        val parts = ranges(clipRange).ifEmpty { return null }
        val ffmpeg = FfmpegRuntime.getExecutablePath(context) ?: return null
        val ext = video.extension.ifBlank { "mp4" }
        val work = File(video.parentFile, ".cut-${video.nameWithoutExtension.hashCode()}").apply { deleteRecursively(); mkdirs() }
        val output = File(video.parentFile, "${video.nameWithoutExtension} (cut).$ext")
        try {
            val pieces = parts.mapIndexed { i, (start, end) ->
                val piece = File(work, "$i.$ext")
                val ok = run(
                    listOf(
                        ffmpeg, "-hide_banner", "-nostats", "-y",
                        "-ss", seconds(start), "-i", video.absolutePath, "-t", seconds(end - start),
                        "-map", "0", "-c", "copy", "-avoid_negative_ts", "make_zero", piece.absolutePath,
                    ),
                    redactLogs = redactLogs,
                )
                if (!ok || !piece.isFile || piece.length() == 0L) return null
                piece
            }
            if (pieces.size == 1) {
                if (!pieces[0].renameTo(output)) return null
            } else {
                val staged = File(work, "joined.$ext")
                val list = File(work, "list.txt").apply {
                    writeText(pieces.joinToString("\n") { "file '${it.absolutePath.replace("'", "'\\''")}'" })
                }
                val ok = run(
                    listOf(
                        ffmpeg, "-hide_banner", "-nostats", "-y", "-f", "concat", "-safe", "0",
                        "-i", list.absolutePath, "-map", "0", "-c", "copy", staged.absolutePath,
                    ),
                    redactLogs = redactLogs,
                )
                if (!ok || !staged.isFile || staged.length() == 0L) {
                    staged.delete()
                    return null
                }
                if (!staged.renameTo(output)) {
                    runCatching { staged.copyTo(output, overwrite = true) }.onFailure {
                        output.delete()
                        return null
                    }
                }
            }
            return output
        } finally {
            work.deleteRecursively()
        }
    }

    private fun seconds(ms: Long) = String.format(java.util.Locale.US, "%.3f", ms / 1000.0)

    private fun run(cmd: List<String>, redactLogs: Boolean): Boolean {
        val process = ProcessBuilder(cmd).redirectErrorStream(true)
            // Not the app's LD_LIBRARY_PATH: see yt_dlp_wrapper.py's _ffmpeg_env.
            .apply { environment().remove("LD_LIBRARY_PATH") }
            .start()
        val out = StringBuilder()
        val reader = Thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { if (out.length < 4000) out.appendLine(it) } }
        }.apply { start() }
        try {
            val code = process.waitFor()
            reader.join(2000)
            if (code != 0) {
                if (redactLogs) android.util.Log.w("VideoClipper", "ffmpeg exited $code (redacted)")
                else android.util.Log.w("VideoClipper", "ffmpeg exited $code: ${out.takeLast(1500)}")
            }
            return code == 0
        } catch (e: InterruptedException) {
            killAndWait(process)
            throw e
        } finally {
            killAndWait(process)
        }
    }

    private fun killAndWait(process: Process) {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                process.destroyForcibly()
                process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
            } else {
                process.destroy()
            }
        }
    }
}
