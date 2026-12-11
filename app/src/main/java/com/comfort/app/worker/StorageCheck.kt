package com.comfort.app.worker

import java.io.File

/** The free-space check before a download starts: enough for the file (when its size is known)
 * plus room to merge and move it, and never less than [MIN_FREE_BYTES]. */
object StorageCheck {
    const val MIN_FREE_BYTES = 500L * 1024 * 1024

    /** Bytes a download of [expectedBytes] (0 when unknown) needs free before it starts. A merge
     * writes the joined file beside its parts, so a fifth more than the file itself. */
    fun neededBytes(expectedBytes: Long): Long = maxOf(MIN_FREE_BYTES, expectedBytes + expectedBytes / 5)

    /** The free bytes where [dir] lives when they're short of what's needed; null when there's
     * room, or when the free space can't be read (the download goes ahead as before). */
    fun shortfall(dir: File, expectedBytes: Long): Long? {
        val free = runCatching { dir.usableSpace }.getOrNull()?.takeIf { it > 0 } ?: return null
        return free.takeIf { it < neededBytes(expectedBytes) }
    }
}
