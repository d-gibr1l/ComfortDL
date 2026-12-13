package com.comfort.app.data

import androidx.room.withTransaction
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.comfort.app.util.MediaStoreHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Library's "Move to private" and "Unhide": a finished download's files go into the private
 * folder (PrivateVault) and out of the gallery, or back. Each file is copied first and its old copy
 * deleted only once every file of the download made it, so a download is never left half moved;
 * its saved Uris (saved_files, thumbnail, media) follow.
 */
object PrivateMoves {
    data class Outcome(val moved: Int, val skipped: Int)

    /** Into the private folder. A download whose files Android deletes only with the user's OK
     * (saved by another app or an earlier install) is skipped: it would end up in both places. */
    suspend fun makePrivate(context: Context, ids: Collection<String>): Outcome = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.downloadDao()
        var moved = 0
        var skipped = 0
        for (id in ids) {
            val entity = dao.getById(id) ?: continue
            if (entity.isPrivate) continue
            val uris = filesOf(entity, dao.savedFiles(id).map { it.uri })
                .filter { isGalleryUri(context, it) && MediaStoreHelper.exists(context, it, failOpen = false) }
            if (uris.isEmpty() || MediaStoreHelper.needsDeleteConsent(context, uris.map(Uri::parse)).isNotEmpty()) {
                skipped++
                continue
            }
            val copies = linkedMapOf<String, String>()
            for (old in uris) {
                val uri = Uri.parse(old)
                val name = displayName(context, uri) ?: "${entity.id}-${copies.size + 1}"
                val copy = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                    ?.let { PrivateVault.saveStream(context, it, name) }
                if (copy == null) break
                copies[old] = copy.toString()
            }
            if (copies.size != uris.size) {
                copies.values.forEach { PrivateVault.delete(context, Uri.parse(it)) }
                skipped++
                continue
            }
            MediaStoreHelper.deleteSavedFiles(context, uris.map(Uri::parse))
            leaving(id)
            // In one change, so the list sees the card go, not first its thumbnail switch to the
            // moved file (it flickered as it reloaded, reported).
            db.withTransaction {
                for ((old, new) in copies) replace(dao, id, old, new)
                dao.setPrivate(id, true)
            }
            moved++
        }
        Outcome(moved, skipped)
    }

    /** Back to the gallery (or the folder picked in Settings), as a new download's files would go. */
    suspend fun unhide(context: Context, ids: Collection<String>): Outcome = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.downloadDao()
        val staging = File(context.cacheDir, "unhide").apply { mkdirs() }
        var moved = 0
        var skipped = 0
        for (id in ids) {
            val entity = dao.getById(id) ?: continue
            if (!entity.isPrivate) continue
            val files = filesOf(entity, dao.savedFiles(id).map { it.uri })
                .mapNotNull { old -> PrivateVault.fileFor(context, Uri.parse(old))?.takeIf { it.isFile }?.let { old to it } }
            val saved = linkedMapOf<String, String>()
            for ((old, file) in files) {
                // A copy: saving may rewrite the file (an MP4's dates) and moves it on some paths.
                val temp = File(staging, file.name)
                val uri = runCatching {
                    file.copyTo(temp, overwrite = true)
                    MediaStoreHelper.saveMediaToGallery(
                        context, temp,
                        forceAudioMime = entity.isAudio && old == entity.mediaUri,
                        savedAt = entity.libraryDate,
                    )
                }.getOrNull()
                temp.delete()
                if (uri == null) break
                saved[old] = uri.toString()
            }
            if (saved.size != files.size) {
                MediaStoreHelper.deleteSavedFiles(context, saved.values.map(Uri::parse))
                skipped++
                continue
            }
            leaving(id)
            // In one change, as makePrivate's.
            db.withTransaction {
                for ((old, new) in saved) replace(dao, id, old, new)
                dao.setPrivate(id, false)
            }
            for (old in saved.keys) PrivateVault.delete(context, Uri.parse(old))
            moved++
        }
        Outcome(moved, skipped)
    }

    /**
     * Its card about to leave the list it's in (the Library's, or its Private filter's): marked
     * leaving first, as a delete does, so the card fades out and the rest close up, and the viewer's
     * page shrinks away (DeletedFiles.leaving). Only once its files have moved, so one that's
     * skipped stays put. The caller (DownloadsViewModel.setPrivate) clears the mark after.
     */
    private suspend fun leaving(id: String) {
        DeletedFiles.leaving.value = DeletedFiles.leaving.value + id
        // As the delete's: the viewer's page fading out before the list drops it.
        kotlinx.coroutines.delay(120)
    }

    private suspend fun replace(dao: DownloadDao, id: String, old: String, new: String) {
        dao.replaceSavedFileUri(id, old, new)
        dao.replaceThumbnail(id, old, new)
        dao.replaceMediaUri(id, old, new)
    }

    /** A download's files: those it recorded, and its media and thumbnail (older downloads have
     * only those). */
    internal fun filesOf(entity: DownloadEntity, saved: List<String>): List<String> =
        (saved + listOfNotNull(entity.mediaUri, entity.thumbnailPath)).filter { it.isNotBlank() }.distinct()

    /** A file in the gallery or a picked folder: not a private one, nor a cover picture the app
     * keeps in its cache for a song. */
    private fun isGalleryUri(context: Context, uri: String): Boolean {
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return false
        return parsed.authority == MediaStore.AUTHORITY || android.provider.DocumentsContract.isDocumentUri(context, parsed)
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
