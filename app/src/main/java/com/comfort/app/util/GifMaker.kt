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
    const val FPS = 15

    /** The ffmpeg arguments after the executable, for [input] to [output]. */
    internal fun arguments(input: String, output: String): List<String> = listOf(
        "-hide_banner", "-nostats", "-y", "-i", input,
        // A trimmed download is cut already; this only stops a longer one from making a huge GIF.
        "-t", (MAX_LENGTH_MS / 1000).toString(),
        "-map", "0:v:0", "-an",
        "-vf",
        // Never larger than the video; an even height. diff: the palette from what moves, rather
        // than a still background's colours taking it all.
        "fps=$FPS,scale='min($WIDTH_PX,iw)':-2:flags=lanczos,split[a][b];" +
            "[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle",
        "-loop", "0",
        output,
    )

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
        }.apply { start() }
        return try {
            val code = process.waitFor()
            reader.join(2000)
            val ok = code == 0 && gif.isFile && gif.length() > 0L
            if (!ok) {
                if (redactLogs) android.util.Log.w("GifMaker", "ffmpeg exited $code (redacted)")
                else android.util.Log.w("GifMaker", "ffmpeg exited $code: ${output.takeLast(1500)}")
                gif.delete()
            }
            ok
        } catch (e: InterruptedException) {
            process.destroy()
            process.waitFor()
            gif.delete()
            throw e
        } finally {
            process.destroy()
        }
    }
}
