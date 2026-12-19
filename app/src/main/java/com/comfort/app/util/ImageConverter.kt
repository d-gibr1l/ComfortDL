package com.comfort.app.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import com.comfort.app.data.ImageSaveFormat
import java.io.File

/** Converts downloaded still pictures between formats: "Save WebP pictures as JPG"
 * (Settings > Processing) and the multiple-picture Configure sheet's per-download "Save as" pick.
 * Animated GIFs/WebPs, videos, and non-image files are always left untouched. */
object ImageConverter {

    private val STILL_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "avif", "heic", "heif")

    /** Converts a still .webp to a .jpg beside it and deletes the original; returns the .jpg, or
     * [file] unchanged when it isn't a still WebP or anything goes wrong. An animated WebP is kept:
     * a JPEG would hold only its first frame. */
    fun webpToJpg(file: File): File {
        if (!file.extension.equals("webp", ignoreCase = true) || isAnimatedWebp(file)) return file
        return convertStillImage(file, ImageSaveFormat.JPG)
    }

    /** Converts a still image to [target] (JPG, PNG, or WebP) beside it and deletes the original;
     * returns [file] unchanged for videos, audio, GIFs, animated WebPs, files already in that
     * format, or if decoding/encoding fails. */
    fun convertImage(file: File, target: ImageSaveFormat): File {
        if (target != ImageSaveFormat.JPG && target != ImageSaveFormat.PNG && target != ImageSaveFormat.WEBP) {
            return file
        }
        val ext = file.extension.lowercase()
        if (ext !in STILL_IMAGE_EXTENSIONS) return file
        if (ext == "webp" && isAnimatedWebp(file)) return file
        val alreadyTarget = when (target) {
            ImageSaveFormat.JPG -> ext == "jpg" || ext == "jpeg"
            ImageSaveFormat.PNG -> ext == "png"
            ImageSaveFormat.WEBP -> ext == "webp"
            else -> true
        }
        if (alreadyTarget) return file
        return convertStillImage(file, target)
    }

    private fun convertStillImage(file: File, target: ImageSaveFormat): File {
        val targetExt = when (target) {
            ImageSaveFormat.JPG -> "jpg"
            ImageSaveFormat.PNG -> "png"
            ImageSaveFormat.WEBP -> "webp"
            else -> return file
        }
        val out = File(file.parentFile, "${file.nameWithoutExtension}.$targetExt")
        return runCatching {
            val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return file
            // JPEG has no transparency: transparent pixels would turn black, so they go on white.
            val bitmap = if (target == ImageSaveFormat.JPG && decoded.hasAlpha()) {
                Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888).also {
                    Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(decoded, 0f, 0f, null) }
                    decoded.recycle()
                }
            } else decoded
            val compressFormat = when (target) {
                ImageSaveFormat.JPG -> Bitmap.CompressFormat.JPEG
                ImageSaveFormat.PNG -> Bitmap.CompressFormat.PNG
                ImageSaveFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                else -> Bitmap.CompressFormat.JPEG
            }
            val quality = when (target) {
                ImageSaveFormat.JPG -> 95
                ImageSaveFormat.PNG -> 100
                ImageSaveFormat.WEBP -> 92
                else -> 95
            }
            out.outputStream().use { bitmap.compress(compressFormat, quality, it) }
            bitmap.recycle()
            if (out.length() > 0) {
                file.delete()
                out
            } else {
                out.delete()
                file
            }
        }.getOrElse {
            out.delete()
            file
        }
    }

    /** A WebP's extended header (VP8X chunk) carries an "animation" flag, bit 1 of its first byte. */
    private fun isAnimatedWebp(file: File): Boolean = runCatching {
        val header = ByteArray(21)
        file.inputStream().use { if (it.read(header) < header.size) return false }
        String(header, 12, 4, Charsets.US_ASCII) == "VP8X" && (header[20].toInt() and 0x02) != 0
    }.getOrDefault(false)
}
