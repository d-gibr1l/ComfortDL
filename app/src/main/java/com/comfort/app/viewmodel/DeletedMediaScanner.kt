package com.comfort.app.viewmodel

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.comfort.app.data.DeletedFiles
import com.comfort.app.data.DownloadDao
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.PrivateMoves
import com.comfort.app.data.SavedFile
import com.comfort.app.util.MediaStoreHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Checks finished downloads against MediaStore / storage to move externally deleted items into
 * [DownloadStatus.DELETED] and restore items recovered from trash back into [DownloadStatus.FINISHED].
 */
internal object DeletedMediaScanner {

    /** The first of [downloadId]'s saved files still on the phone (in its order), if any.
     * [visibleOnly]: one this app can see; otherwise one merely hidden from it counts too. */
    suspend fun firstFileLeft(
        context: Context,
        dao: DownloadDao,
        downloadId: String,
        visibleOnly: Boolean,
        preloadedFiles: List<SavedFile>? = null,
        presenceByVolume: Map<String, MediaStoreHelper.MediaStorePresence> = emptyMap(),
    ): String? {
        val files = preloadedFiles ?: dao.savedFiles(downloadId)
        if (files.isEmpty()) return null
        val effectivePresence = if (preloadedFiles != null && presenceByVolume.isNotEmpty()) {
            presenceByVolume
        } else {
            val byVolume = HashMap<String, MutableList<Long>>()
            for (file in files) {
                val uri = runCatching { Uri.parse(file.uri) }.getOrNull() ?: continue
                if (uri.authority != MediaStore.AUTHORITY) continue
                val id = uri.lastPathSegment?.toLongOrNull() ?: continue
                val volume = uri.pathSegments.firstOrNull() ?: "external"
                byVolume.getOrPut(volume) { ArrayList() } += id
            }
            byVolume.mapValues { (volume, ids) ->
                MediaStoreHelper.queryMediaStorePresence(context, volume, ids)
            }
        }
        return files.sortedBy { it.position }.firstOrNull { file ->
            val uri = runCatching { Uri.parse(file.uri) }.getOrNull() ?: return@firstOrNull false
            if (uri.authority != MediaStore.AUTHORITY) return@firstOrNull MediaStoreHelper.exists(context, file.uri, failOpen = false)
            val id = uri.lastPathSegment?.toLongOrNull()
            val volume = uri.pathSegments.firstOrNull() ?: "external"
            val presence = effectivePresence[volume]
            if (id != null && presence != null && presence.readable) {
                if (id in presence.present) return@firstOrNull true
                if (id in presence.trashed) return@firstOrNull false
                return@firstOrNull !visibleOnly && !MediaStoreHelper.reallyGone(context, uri)
            }
            val seen = runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
            }.getOrDefault(false)
            seen || (!visibleOnly && !MediaStoreHelper.reallyGone(context, uri))
        }?.uri
    }

    suspend fun scanOnce(context: Context, dao: DownloadDao, cleanupScope: CoroutineScope) {
        val candidates = dao.getHistoryWithThumbnailOnce()
        val deleted = dao.getDeletedOnce()
        if (candidates.isEmpty() && deleted.isEmpty()) return
        withContext(Dispatchers.IO) {
            // Batch-load saved_files for already-deleted multi-item downloads so we can check
            // them in the same MediaStore query instead of issuing O(N) SQL + IPC calls per scan.
            val deletedSavedByDownload = if (deleted.isEmpty()) {
                emptyMap()
            } else {
                deleted.map { it.id }.chunked(500).flatMap { dao.savedFiles(it) }.groupBy { it.downloadId }
            }

            val idsByVolume = HashMap<String, MutableList<Long>>()
            fun collectMediaStoreUri(uriStr: String?) {
                if (uriStr == null) return
                val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return
                if (uri.authority != MediaStore.AUTHORITY) return
                val id = uri.lastPathSegment?.toLongOrNull() ?: return
                val volume = uri.pathSegments.firstOrNull() ?: "external"
                idsByVolume.getOrPut(volume) { ArrayList() } += id
            }
            candidates.forEach { collectMediaStoreUri(it.mediaUri ?: it.thumbnailPath) }
            deleted.forEach { collectMediaStoreUri(it.mediaUri ?: it.thumbnailPath) }
            deletedSavedByDownload.values.forEach { files -> files.forEach { collectMediaStoreUri(it.uri) } }

            val presenceByVolume = idsByVolume.mapValues { (volume, ids) ->
                MediaStoreHelper.queryMediaStorePresence(context, volume, ids)
            }

            val gone = ArrayList<String>()
            candidates.forEach { entity ->
                if (PrivateMoves.isMoving(entity.id)) return@forEach
                val uriStr = entity.mediaUri ?: entity.thumbnailPath ?: return@forEach
                val uri = runCatching { Uri.parse(uriStr) }.getOrNull()
                val exists = if (uri?.authority == MediaStore.AUTHORITY) {
                    val id = uri.lastPathSegment?.toLongOrNull()
                    val volume = uri.pathSegments.firstOrNull() ?: "external"
                    val presence = presenceByVolume[volume]
                    when {
                        presence == null || !presence.readable -> true // fail open
                        id != null && id in presence.present -> true
                        id != null && id in presence.trashed -> false
                        // Absent from MediaStore: either permanently gone, or hidden from the app
                        // (e.g. saved before a reinstall without media permission).
                        else -> !MediaStoreHelper.reallyGone(context, uri)
                    }
                } else {
                    MediaStoreHelper.exists(context, uriStr)
                }
                if (!exists) {
                    // A multi-item download whose card picture went but whose other files
                    // are still there isn't deleted: its card shows the first one left.
                    val left = firstFileLeft(context, dao, entity.id, visibleOnly = false)
                    if (left != null) {
                        dao.setThumbnail(entity.id, left)
                        if (entity.mediaUri == uriStr) dao.setMediaUri(entity.id, left)
                    } else {
                        gone += entity.id
                    }
                }
            }
            // Marked leaving first, so their cards fade out as the list drops them.
            val stillGone = gone.filterNot { PrivateMoves.isMoving(it) }
            if (stillGone.isNotEmpty()) {
                DeletedFiles.leaving.update { it + stillGone }
                delay(50)
                stillGone.chunked(500).forEach { dao.updateStatuses(it, DownloadStatus.DELETED) }
                cleanupScope.launch {
                    delay(1500)
                    DeletedFiles.leaving.update { it - stillGone.toSet() }
                }
            }

            val restored = ArrayList<String>()
            deleted.forEach { entity ->
                val uriStr = entity.mediaUri ?: entity.thumbnailPath ?: return@forEach
                val uri = runCatching { Uri.parse(uriStr) }.getOrNull()
                val exists = if (uri?.authority == MediaStore.AUTHORITY) {
                    val id = uri.lastPathSegment?.toLongOrNull()
                    val volume = uri.pathSegments.firstOrNull() ?: "external"
                    val presence = presenceByVolume[volume]
                    presence != null && presence.readable && id != null && id in presence.present
                } else {
                    MediaStoreHelper.exists(context, uriStr, failOpen = false)
                }
                if (exists) {
                    restored += entity.id
                } else {
                    // Its card picture gone, but other files of it still on the phone: back
                    // in the Library, the card on the first of them.
                    val savedFiles = deletedSavedByDownload[entity.id].orEmpty()
                    if (savedFiles.isNotEmpty()) {
                        val left = firstFileLeft(
                            context,
                            dao,
                            entity.id,
                            visibleOnly = true,
                            preloadedFiles = savedFiles,
                            presenceByVolume = presenceByVolume,
                        )
                        if (left != null) {
                            dao.setThumbnail(entity.id, left)
                            if (entity.mediaUri == uriStr) dao.setMediaUri(entity.id, left)
                            restored += entity.id
                        }
                    }
                }
            }
            if (restored.isNotEmpty()) {
                restored.chunked(500).forEach { dao.updateStatuses(it, DownloadStatus.FINISHED) }
            }
        }
    }
}
