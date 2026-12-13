package com.comfort.app.data

import androidx.room.withTransaction
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.comfort.app.util.MediaStoreHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    // The app's, not a screen's: backing out of the app (or closing the Library) used to cut a
    // move off midway. Android can still end the process in the background; then what was copied
    // and not yet recorded is left over, and removeLeftovers clears it.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val moving = java.util.concurrent.atomic.AtomicInteger(0)

    /** [makePrivate] (private) or [unhide], to the end whatever the screens do; [onDone] on the
     * main thread. The cards marked leaving as they moved are cleared once they've faded out. */
    fun start(context: Context, ids: Set<String>, private: Boolean, onDone: (Outcome) -> Unit) {
        val app = context.applicationContext
        moving.incrementAndGet()
        scope.launch {
            try {
                val outcome = if (private) makePrivate(app, ids) else unhide(app, ids)
                withContext(Dispatchers.Main) { onDone(outcome) }
                delay(1500)
                DeletedFiles.leaving.value = DeletedFiles.leaving.value - ids
            } finally {
                moving.decrementAndGet()
            }
        }
    }

    /**
     * Files in the private folder no download uses: what a move cut off midway (the process
     * ended) had already copied. Not while a move or a download is going, which may have saved a
     * file it hasn't recorded yet. Run as the app starts.
     */
    suspend fun removeLeftovers(context: Context) = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        if (moving.get() > 0 || dao.countRunningOrQueued() > 0) return@withContext
        val used = (dao.allSavedFileUris() + dao.allFileUris())
            .mapNotNullTo(HashSet()) { uri -> PrivateVault.fileFor(context, Uri.parse(uri))?.canonicalPath }
        val left = PrivateVault.dir(context).listFiles()?.filter { it.isFile && it.canonicalPath !in used }.orEmpty()
        if (moving.get() > 0) return@withContext
        left.forEach { it.delete() }
        if (left.isNotEmpty()) android.util.Log.i("PrivateMoves", "removed ${left.size} left over")
    }

    /** Into the private folder. A download whose files Android deletes only with the user's OK
     * (saved by another app or an earlier install) is skipped: it would end up in both places. */
    suspend fun makePrivate(context: Context, ids: Collection<String>): Outcome = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.downloadDao()
        // id -> its files' old Uri -> new
        val done = linkedMapOf<String, Map<String, String>>()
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
            done[id] = copies
        }
        // All of them at once (finish): the gallery's copies deleted only after.
        finish(db, done, private = true) {
            MediaStoreHelper.deleteSavedFiles(context, done.values.flatMap { it.keys }.map(Uri::parse))
        }
        Outcome(done.size, skipped)
    }

    /** Back to the gallery (or the folder picked in Settings), as a new download's files would go. */
    suspend fun unhide(context: Context, ids: Collection<String>): Outcome = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.downloadDao()
        val staging = File(context.cacheDir, "unhide").apply { mkdirs() }
        // id -> its files' old Uri -> new
        val done = linkedMapOf<String, Map<String, String>>()
        // Each gallery copy's file time as saved, for publishing it (pending till then).
        val savedAt = hashMapOf<String, Long>()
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
                        // Unseen in the gallery till it's recorded (finish): cut off before
                        // then, it never shows there (Android drops it in about a week).
                        pending = true,
                    )
                }.getOrNull()
                if (uri != null) savedAt[uri.toString()] = temp.lastModified()
                temp.delete()
                if (uri == null) break
                saved[old] = uri.toString()
            }
            if (saved.size != files.size) {
                MediaStoreHelper.deleteSavedFiles(context, saved.values.map(Uri::parse))
                skipped++
                continue
            }
            done[id] = saved
        }
        finish(db, done, private = false, beforeRecording = {
            for (new in done.values.flatMap { it.values }) MediaStoreHelper.publishPending(context, Uri.parse(new), savedAt[new] ?: 0L)
        }) {
            for (old in done.values.flatMap { it.keys }) PrivateVault.delete(context, Uri.parse(old))
        }
        Outcome(done.size, skipped)
    }

    /**
     * The moved downloads' cards leaving the list they're in (the Library's, or its Private
     * filter's): marked leaving first, as a delete does, so they fade out and the rest close up,
     * and the viewer's page shrinks away (DeletedFiles.leaving). Only those whose files moved, so one that's
     * skipped stays put. The caller (DownloadsViewModel.setPrivate) clears the mark after.
     */
    private suspend fun finish(
        db: AppDatabase,
        done: Map<String, Map<String, String>>,
        private: Boolean,
        beforeRecording: suspend () -> Unit = {},
        afterRecording: suspend () -> Unit,
    ) = withContext(NonCancellable) {
        // Not stopped partway once begun (NonCancellable): the copies published, recorded and the
        // old ones deleted, all or none.
        if (done.isEmpty()) return@withContext
        // Every card at once, once all their files have moved: one by one, as each finished, the
        // list kept closing up and refilling for seconds over a big selection (reported).
        DeletedFiles.leaving.value = DeletedFiles.leaving.value + done.keys
        // As the delete's: the viewer's page fading out before the list drops it.
        delay(120)
        // In one change, so the list sees the cards go, not first their thumbnails switch to the
        // moved files (they flickered as they reloaded, reported).
        beforeRecording()
        val dao = db.downloadDao()
        db.withTransaction {
            for ((id, files) in done) {
                for ((old, new) in files) replace(dao, id, old, new)
                dao.setPrivate(id, private)
            }
        }
        afterRecording()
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
