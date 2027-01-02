package com.comfort.app.util

import android.content.Context
import java.io.File

/**
 * A downloaded video made into a GIF (the Configure sheet's GIF format, for a video or a trimmed
 * part of one up to [MAX_LENGTH_MS]): [WIDTH_PX] wide at most, [FPS] frames a second, silent,
 * looping. Two passes in one ffmpeg run: the clip's own 256-colour palette first, then the frames
 * mapped onto it, as a GIF made with ffmpeg's default palette bands and blotches.
 */
object GifMaker {
    /** The longest video (or trimmed part) the sheet offers as a GIF. */
    const val MAX_LENGTH_MS = 30_000L
    const val WIDTH_PX = 480
    const val MAX_HEIGHT_PX = 854
    const val FPS = 15
    private const val TIMEOUT_MINUTES = 2L

    /** The ffmpeg arguments after the executable, for [input] to [output]. */
    internal fun arguments(input: String, output: String): List<String> = listOf(
        "-hide_banner", "-nostats", "-y", "-i", input,
        // A trimmed download is cut already; this only stops a longer one from making a huge GIF.
        "-t", (MAX_LENGTH_MS / 1000).toString(),
        "-map", "0:v:0", "-an",
        "-vf",
        // Never larger than the video; cap extreme portrait heights too; even dimensions. diff:
        // the palette from what moves, rather than a still background's colours taking it all.
        "fps=$FPS,scale='min($WIDTH_PX,iw)':-2:flags=lanczos,scale=-2:'min($MAX_HEIGHT_PX,ih)':flags=lanczos,split[a][b];" +
            "[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle",
        "-loop", "0",
        output,
    )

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

    /** Makes [video] into [gif]. False (and no [gif] left) if ffmpeg couldn't. Blocking; an
     * interrupt stops ffmpeg and returns false. */
    fun convert(context: Context, video: File, gif: File, redactLogs: Boolean = false): Boolean {
        val ffmpeg = FfmpegRuntime.getExecutablePath(context) ?: return false
        val process = ProcessBuilder(listOf(ffmpeg) + arguments(video.absolutePath, gif.absolutePath))
            .redirectErrorStream(true)
            // Not the app's LD_LIBRARY_PATH: see yt_dlp_wrapper.py's _ffmpeg_env.
            .apply { environment().remove("LD_LIBRARY_PATH") }
            .start()
        val output = StringBuilder()
        // Read on a thread of its own, so a stop (an interrupt) ends waitFor below.
        val reader = Thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { if (output.length < 4000) output.appendLine(it) } }
        }.apply { isDaemon = true; start() }
        var ok = false
        return try {
            val completed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                process.waitFor(TIMEOUT_MINUTES, java.util.concurrent.TimeUnit.MINUTES)
            } else {
                process.waitFor()
                true
            }
            if (!completed) killAndWait(process)
            val code = if (completed) process.exitValue() else -1
            reader.join(2000)
            ok = completed && code == 0 && gif.isFile && gif.length() > 0L
            if (!ok) {
                if (redactLogs) android.util.Log.w("GifMaker", "ffmpeg exited $code (redacted)")
                else android.util.Log.w("GifMaker", "ffmpeg exited $code: ${output.takeLast(1500)}")
            }
            ok
        } catch (e: InterruptedException) {
            killAndWait(process)
            throw e
        } finally {
            killAndWait(process)
            if (!ok) gif.delete()
        }
    }
}
