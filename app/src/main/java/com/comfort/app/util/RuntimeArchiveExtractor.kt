package com.comfort.app.util

import android.system.Os
import com.github.luben.zstd.ZstdInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Archive extraction (ZIP, POSIX ustar tar, zstd-compressed tar) and broken-symlink repair used by
 * [PythonRuntime], [EngineUpdater], and [Aria2Runtime].
 */
internal object RuntimeArchiveExtractor {

    fun unzipStreamTo(input: InputStream, destDir: File, include: (String) -> Boolean = { true }) {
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

    fun unpackZstTar(input: InputStream, destDir: File, include: (String) -> Boolean = { true }) {
        ZstdInputStream(input.buffered(1 shl 16)).use { untarTo(it.buffered(1 shl 16), destDir, include) }
    }

    /** Unpacks the runtime file into [destDir]: a zstd-compressed tar (tools/runtime_zst.py), or a
     * zip as it was before RUNTIME_ZIP_VERSION 5, told apart by its first bytes. A symlink in the
     * tar is written as a small file naming its target, as the zip had it, for [fixBrokenSymlinks]. */
    fun unpackRuntime(file: File, destDir: File, include: (String) -> Boolean = { true }) {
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
    fun untarTo(input: InputStream, destDir: File, include: (String) -> Boolean = { true }) {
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
                    throw EOFException("Tar cut short")
                }
                n += r
            }
            return true
        }
        fun drainBytes(bytes: Long, entryPath: String) {
            var left = bytes
            while (left > 0) {
                val r = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (r < 0) throw EOFException("Tar entry cut short: $entryPath")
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
                            if (r < 0) throw EOFException("Tar entry cut short: $path")
                            out.write(buffer, 0, r)
                            left -= r
                        }
                    }
                }
                else -> throw IOException("Unexpected tar entry type '$type': $path")
            }
            // The entry's data is padded to a whole block.
            if (pad > 0 && !readFully(header, pad)) throw EOFException("Tar cut short after $path")
        }
    }

    /** ZipInputStream (and Android's own `unzip`) has no symlink concept — a `zip --symlinks`
     * entry (e.g. `libz.so -> libz.so.1.3.2`) comes out as a regular file whose tiny content is
     * just the link target's name. Replaces such small placeholder files with real symlinks. */
    fun fixBrokenSymlinks(libDir: File) {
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
}
