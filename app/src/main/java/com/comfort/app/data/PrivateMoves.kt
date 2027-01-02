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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * The Library's "Move to private" and "Unhide": a finished download's files go into the private
 * folder (PrivateVault) and out of the gallery, or back. Each file is copied first and its old copy
 * deleted only once every file of the download made it, so a download is never left half moved;
 * its saved Uris (saved_files, thumbnail, media) follow.
 */
object PrivateMoves {
    data class Outcome(val moved: Int, val skipped: Int, val cancelled: Boolean = false)

    data class Progress(
        val toPrivate: Boolean,
        val completedItems: Int,
        val totalItems: Int,
        val bytesCopied: Long = 0L,
        val totalBytes: Long = 0L,
        val finalizing: Boolean = false,
    ) {
        val fraction: Float?
            get() = when {
                finalizing -> null
                totalBytes > 0L -> (bytesCopied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                totalItems > 0 -> (completedItems.toFloat() / totalItems.toFloat()).coerceIn(0f, 1f)
                else -> null
            }

        val percent: Int?
            get() = fraction?.let { (it * 100f).toInt().coerceIn(0, 100) }
    }

    private val _progress = MutableStateFlow<Progress?>(null)
    /** Live progress of an active Move to Private / Unhide job, or null when idle. */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private data class StagedPrivate(
        val directDone: Map<String, Map<String, String>>,
        val consentDone: Map<String, Map<String, String>>,
        val consentUris: List<Uri>,
        val skipped: Int,
    )

    // The app's, not a screen's: backing out of the app (or closing the Library) used to cut a
    // move off midway. Android can still end the process in the background; then what was copied
    // and not yet recorded is left over, and removeLeftovers clears it.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val moveMutex = kotlinx.coroutines.sync.Mutex()
    private val moving = java.util.concurrent.atomic.AtomicInteger(0)
    // Download IDs currently being moved in/out of Private: prevents scanForDeletedMedia() from
    // misclassifying a download as DELETED right when Android's createDeleteRequest removes the
    // old gallery copy before finish() commits the new PrivateVault URIs.
    private val activeIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private const val LEFTOVER_MIN_AGE_MS = 60_000L

    fun isMoving(id: String): Boolean = id in activeIds

    /** [makePrivate] (private) or [unhide], to the end whatever the screens do; [onDone] on the
     * main thread. When moving restored or other-install gallery files into Private on Android 11+,
     * copies them into Private first and calls [onNeedConsent] so the UI can show Android's delete
     * confirmation for the old gallery copies before committing (or cleaning up if denied). */
    fun start(
        context: Context,
        ids: Set<String>,
        private: Boolean,
        onNeedConsent: ((uris: List<Uri>, onResult: (Boolean) -> Unit) -> Unit)? = null,
        onDone: (Outcome) -> Unit,
    ) {
        val app = context.applicationContext
        moving.incrementAndGet()
        activeIds.addAll(ids)
        scope.launch {
            try {
                val outcome = moveMutex.withLock {
                    if (ids.isNotEmpty()) {
                        _progress.value = Progress(toPrivate = private, completedItems = 0, totalItems = ids.size)
                    }
                    try {
                        if (private) makePrivateWithConsent(app, ids, onNeedConsent) else unhide(app, ids)
                    } catch (e: Exception) {
                        // Storage full, the database refusing: what didn't move stays where it was
                        // (finish records all or nothing). An exception here used to end the app, or
                        // leave the cards hidden as leaving until it restarted.
                        android.util.Log.e("PrivateMoves", "move failed", e)
                        Outcome(0, ids.size)
                    } finally {
                        if (moving.get() <= 1) _progress.value = null
                    }
                }
                withContext(Dispatchers.Main) { onDone(outcome) }
                delay(1500)
            } finally {
                DeletedFiles.leaving.value = DeletedFiles.leaving.value - ids
                activeIds.removeAll(ids)
                if (moving.decrementAndGet() <= 0) {
                    _progress.value = null
                }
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
        if (moving.get() > 0 || PrivateVault.hasActiveSaves() || dao.countRunningOrQueued() > 0) return@withContext
        val usedFiles = (dao.allSavedFileUris() + dao.allFileUris()).mapNotNull { uri -> PrivateVault.fileFor(context, Uri.parse(uri)) }
        val used = usedFiles.mapTo(HashSet()) { it.canonicalPath }
        // Nor a used file's lyrics, subtitles or info, which aren't recorded (PrivateVault.companionsOf):
        // a private song's .lrc and a private video's subtitles were deleted at the next start.
        val bases = usedFiles.mapTo(HashSet()) { it.nameWithoutExtension }
        val cutoff = System.currentTimeMillis() - LEFTOVER_MIN_AGE_MS
        val left = PrivateVault.dir(context).listFiles()
            ?.filter {
                it.isFile &&
                    it.lastModified() < cutoff &&
                    it.canonicalPath !in used &&
                    !PrivateVault.isCompanionName(it.name, bases)
            }.orEmpty()
        if (left.isEmpty()) return@withContext
        if (moving.get() > 0 || PrivateVault.hasActiveSaves() || dao.countRunningOrQueued() > 0) return@withContext
        left.forEach { it.delete() }
        android.util.Log.i("PrivateMoves", "removed ${left.size} left over")
    }

    /** Into the private folder without prompting for Android delete consent (skips files owned
     * by another install). */
    suspend fun makePrivate(context: Context, ids: Collection<String>): Outcome =
        makePrivateWithConsent(context, ids, onNeedConsent = null)

    /** Into the private folder, copying files first and requesting Android 11+ delete consent via
     * [onNeedConsent] for any gallery copies owned by another install/backup before finalizing. */
    private suspend fun makePrivateWithConsent(
        context: Context,
        ids: Collection<String>,
        onNeedConsent: ((uris: List<Uri>, onResult: (Boolean) -> Unit) -> Unit)?,
    ): Outcome = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val allowConsent = onNeedConsent != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
        val staged = stageMakePrivate(context, db, ids, allowConsent)
        if (staged.consentUris.isEmpty() || onNeedConsent == null) {
            if (staged.directDone.isNotEmpty()) {
                _progress.value = _progress.value?.copy(finalizing = true)
            }
            finish(db, staged.directDone, private = true) {
                MediaStoreHelper.deleteSavedFiles(context, staged.directDone.values.flatMap { it.keys }.map(Uri::parse))
            }
            return@withContext Outcome(staged.directDone.size, staged.skipped)
        }

        _progress.value = _progress.value?.copy(finalizing = true)
        val granted = suspendCancellableCoroutine<Boolean> { cont ->
            scope.launch(Dispatchers.Main) {
                if (!cont.isActive) return@launch
                onNeedConsent(staged.consentUris) { ok ->
                    if (cont.isActive) cont.resume(ok)
                }
            }
        }

        if (granted) {
            // Android's createDeleteRequest already deleted consentUris; delete any remaining
            // app-owned gallery copies (directDone items + companions) after committing the DB.
            val consentStrings = staged.consentUris.mapTo(HashSet()) { it.toString() }
            val allDone = linkedMapOf<String, Map<String, String>>().apply {
                putAll(staged.directDone)
                putAll(staged.consentDone)
            }
            finish(db, allDone, private = true) {
                val remaining = allDone.values.flatMap { it.keys }.filter { it !in consentStrings }.map(Uri::parse)
                if (remaining.isNotEmpty()) MediaStoreHelper.deleteSavedFiles(context, remaining)
            }
            Outcome(allDone.size, staged.skipped)
        } else {
            // User denied or system couldn't prompt: delete the staged private copies so nothing
            // is duplicated, and still commit any directly-owned items from the same selection.
            for (copies in staged.consentDone.values) {
                copies.values.forEach { PrivateVault.delete(context, Uri.parse(it)) }
            }
            if (staged.directDone.isNotEmpty()) {
                finish(db, staged.directDone, private = true) {
                    MediaStoreHelper.deleteSavedFiles(context, staged.directDone.values.flatMap { it.keys }.map(Uri::parse))
                }
            }
            Outcome(staged.directDone.size, staged.skipped + staged.consentDone.size, cancelled = true)
        }
    }

    private suspend fun stageMakePrivate(
        context: Context,
        db: AppDatabase,
        ids: Collection<String>,
        allowConsent: Boolean,
    ): StagedPrivate {
        val dao = db.downloadDao()
        val directDone = linkedMapOf<String, Map<String, String>>()
        val consentDone = linkedMapOf<String, Map<String, String>>()
        val consentUris = linkedSetOf<Uri>()
        var skipped = 0
        // Every download's files: a companion is never one of them (another download's item).
        val recorded = (dao.allSavedFileUris() + dao.allFileUris()).mapNotNullTo(HashSet()) { mediaId(it) }
        // Companions taken by a download before in this move: once, not copied for each.
        val claimed = HashSet<String>()
        val itemsList = ids.toList()
        val totalItems = itemsList.size
        // Pre-resolve file sizes so even moving a single large video shows smooth byte progress.
        val urisById = LinkedHashMap<String, List<String>>(totalItems)
        var totalBytes = 0L
        for (id in itemsList) {
            val entity = dao.getById(id) ?: continue
            if (entity.isPrivate) continue
            val uris = filesOf(entity, dao.savedFiles(id).map { it.uri })
                .filter { isGalleryUri(context, it) && MediaStoreHelper.exists(context, it, failOpen = false) }
            urisById[id] = uris
            for (u in uris) {
                totalBytes += contentSize(context, Uri.parse(u))
            }
        }
        var completedItems = 0
        var copiedBytes = 0L
        var lastEmitAt = 0L
        fun report(force: Boolean = false) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && now - lastEmitAt < 60L) return
            lastEmitAt = now
            _progress.value = Progress(
                toPrivate = true,
                completedItems = completedItems,
                totalItems = totalItems,
                bytesCopied = copiedBytes,
                totalBytes = totalBytes,
            )
        }
        report(force = true)
        for (id in itemsList) {
            val entity = dao.getById(id) ?: continue
            if (entity.isPrivate) continue
            val uris = urisById[id].orEmpty()
            if (uris.isEmpty()) {
                skipped++
                completedItems++
                report(force = true)
                continue
            }
            val needConsent = MediaStoreHelper.needsDeleteConsent(context, uris.map(Uri::parse))
            if (needConsent.isNotEmpty() && !allowConsent) {
                skipped++
                completedItems++
                report(force = true)
                continue
            }
            // Its lyrics, subtitles and info files too (not recorded): left in the gallery, their
            // names gave the private item away, and a song's lyrics were deleted.
            val companions = galleryCompanions(context, uris, recorded).filterKeys { it !in claimed }
            val copies = linkedMapOf<String, String>()
            var lost = 0
            // Each file's name without extension, as it was and as it's saved: a companion follows
            // its file's ("clip (1).en.vtt" beside "clip (1).mp4", for players to pair them).
            val renamed = hashMapOf<String, String>()
            for (old in uris + companions.keys) {
                val uri = Uri.parse(old)
                val shown = displayName(context, uri)
                val name = companions[old]?.let { (base, of) -> renamed[of]?.let { shown?.replaceFirst(base, it) } } ?: shown
                    ?: "${entity.id}-${copies.size + 1}"
                val source = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                // A companion that's gone (deleted in a file manager, the gallery not told) is
                // left: failing the move for it, the download could never be made private. One
                // that couldn't be written (a full phone) fails it, as left in the gallery its
                // name would give the private item away.
                if (source == null && old in companions) { lost++; continue }
                val trackBytes = old !in companions
                val copy = source?.let {
                    PrivateVault.saveStream(context, it, name) { n ->
                        if (trackBytes) {
                            copiedBytes += n
                            report()
                        }
                    }
                } ?: break
                copies[old] = copy.toString()
                if (shown != null) PrivateVault.fileFor(context, copy)?.let { renamed[old] = it.nameWithoutExtension }
            }
            if (copies.size != uris.size + companions.size - lost) {
                copies.values.forEach { PrivateVault.delete(context, Uri.parse(it)) }
                skipped++
                completedItems++
                report(force = true)
                continue
            }
            claimed += copies.keys
            if (needConsent.isEmpty()) {
                directDone[id] = copies
            } else {
                consentDone[id] = copies
                consentUris += needConsent
            }
            completedItems++
            report(force = true)
        }
        return StagedPrivate(directDone, consentDone, consentUris.toList(), skipped)
    }

    /** Back to the gallery (or the folder picked in Settings), as a new download's files would go. */
    suspend fun unhide(context: Context, ids: Collection<String>): Outcome = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.downloadDao()
        val staging = File(context.cacheDir, "unhide/${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
        // id -> its files' old Uri -> new
        val done = linkedMapOf<String, Map<String, String>>()
        // Each gallery copy's file time as saved, for publishing it (pending till then).
        val savedAt = hashMapOf<String, Long>()
        var skipped = 0
        // Every download's private files: a companion is never one of them.
        val usedPrivate = (dao.allSavedFileUris() + dao.allFileUris()).filterTo(HashSet()) { PrivateVault.isPrivateUri(context, it) }
        // Their names without extension: a companion goes with the file whose name it starts
        // with the most of (PrivateVault.ownerBase), and only once in a move.
        val usedBases = usedPrivate.mapNotNullTo(HashSet()) { PrivateVault.fileFor(context, Uri.parse(it))?.nameWithoutExtension }
        val claimed = HashSet<String>()
        val itemsList = ids.toList()
        val totalItems = itemsList.size
        // Pre-compute private file sizes for smooth byte-level progress.
        val filesById = LinkedHashMap<String, Pair<List<String>, List<Pair<String, File>>>>(totalItems)
        var totalBytes = 0L
        for (id in itemsList) {
            val entity = dao.getById(id) ?: continue
            if (!entity.isPrivate) continue
            val privateUris = filesOf(entity, dao.savedFiles(id).map { it.uri }).filter { PrivateVault.isPrivateUri(context, it) }
            val resolved = privateUris.mapNotNull { old -> PrivateVault.fileFor(context, Uri.parse(old))?.takeIf { it.isFile }?.let { old to it } }
            filesById[id] = privateUris to resolved
            if (resolved.isNotEmpty() && resolved.size >= privateUris.size) {
                totalBytes += resolved.sumOf { it.second.length() }
            }
        }
        var completedItems = 0
        var copiedBytes = 0L
        var lastEmitAt = 0L
        fun report(force: Boolean = false) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && now - lastEmitAt < 60L) return
            lastEmitAt = now
            _progress.value = Progress(
                toPrivate = false,
                completedItems = completedItems,
                totalItems = totalItems,
                bytesCopied = copiedBytes,
                totalBytes = totalBytes,
            )
        }
        report(force = true)
        for (id in itemsList) {
            val entity = dao.getById(id) ?: continue
            if (!entity.isPrivate) continue
            val (private, files) = filesById[id] ?: continue
            // Not with a file gone (cleared, or a backup restored without them): it was marked not
            // private and showed in the Library pointing at nothing.
            if (files.isEmpty() || files.size < private.size) {
                skipped++
                completedItems++
                report(force = true)
                continue
            }
            // Its lyrics, subtitles and info files too, after it (see makePrivate): each companion
            // with the name of its file without extension, as it was.
            val companions = linkedMapOf<String, Pair<String, String>>()
            for ((old, file) in files) {
                for (c in PrivateVault.companionsOf(file, usedBases)) {
                    val uri = PrivateVault.uriFor(context, c).toString()
                    if (uri !in usedPrivate && uri !in companions && uri !in claimed) {
                        companions[uri] = file.nameWithoutExtension to old
                    }
                }
            }
            val allFiles = files + companions.keys.mapNotNull { old -> PrivateVault.fileFor(context, Uri.parse(old))?.let { old to it } }
            // Each file's name without extension as it's saved to the gallery.
            val renamed = hashMapOf<String, String>()
            val saved = linkedMapOf<String, String>()
            for ((old, file) in allFiles) {
                // A copy: saving may rewrite the file (an MP4's dates) and moves it on some paths.
                val follow = companions[old]?.let { (base, of) -> renamed[of]?.let { file.name.replaceFirst(base, it) } }
                val temp = File(staging, follow ?: file.name)
                val trackBytes = old !in companions
                val uri = runCatching {
                    file.copyTo(temp, overwrite = true)
                    MediaStoreHelper.saveMediaToGallery(
                        context, temp,
                        forceAudioMime = entity.isAudio && old == entity.mediaUri,
                        savedAt = entity.libraryDate,
                        // Unseen in the gallery till it's recorded (finish): cut off before
                        // then, it never shows there (Android drops it in about a week).
                        pending = true,
                        onBytesCopied = if (trackBytes) { n -> copiedBytes += n; report() } else null,
                    )
                }.getOrNull()
                if (uri != null) savedAt[uri.toString()] = temp.lastModified()
                temp.delete()
                if (uri == null) break
                saved[old] = uri.toString()
                displayName(context, uri)?.let { renamed[old] = it.substringBeforeLast('.') }
            }
            if (saved.size != allFiles.size) {
                MediaStoreHelper.deleteSavedFiles(context, saved.values.map(Uri::parse))
                skipped++
                completedItems++
                report(force = true)
                continue
            }
            claimed += companions.keys
            done[id] = saved
            completedItems++
            report(force = true)
        }
        if (done.isNotEmpty()) {
            _progress.value = _progress.value?.copy(finalizing = true)
        }
        finish(db, done, private = false, beforeRecording = {
            for (new in done.values.flatMap { it.values }) MediaStoreHelper.publishPending(context, Uri.parse(new), savedAt[new] ?: 0L)
        }) {
            for (old in done.values.flatMap { it.keys }) PrivateVault.delete(context, Uri.parse(old))
        }
        Outcome(done.size, skipped)
        } finally {
            staging.deleteRecursively()
        }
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

    /** [uri]'s MediaStore id, for telling whether two Uris of different collections are the same
     * file (images/media/12 and files/12). Null for another provider's. */
    private fun mediaId(uri: String): Long? = runCatching {
        Uri.parse(uri).takeIf { it.authority == MediaStore.AUTHORITY }?.let { android.content.ContentUris.parseId(it) }
    }.getOrNull()?.takeIf { it >= 0 }

    /**
     * The gallery files that go with [uris] (a download's) without being recorded: lyrics,
     * subtitles, info (.json, .description) and tags, named after one of them ("clip.en.vtt" for
     * "clip.mp4"), in any of Comfort's folders with the same site and playlist folders
     * (subtitles go in Videos, lyrics in Music, info in Other). Those this app saved, and none
     * that's a download's own file ([recorded], MediaStore ids). Each companion's Uri -> the name
     * without extension it shares, and its file's Uri. Android 10+ (where folders are known); a
     * picked folder's (Settings) aren't looked for.
     */
    private fun galleryCompanions(context: Context, uris: List<String>, recorded: Set<Long>): Map<String, Pair<String, String>> {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return emptyMap()
        val resolver = context.contentResolver
        val filesUri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val own = uris.mapNotNullTo(HashSet()) { mediaId(it) }
        val found = linkedMapOf<String, Pair<String, String>>()
        for (of in uris) {
            val uri = Uri.parse(of)
            if (uri.authority != MediaStore.AUTHORITY) continue
            val (name, folder) = runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
            }.getOrNull() ?: continue
            if (name.isNullOrBlank() || folder.isNullOrBlank()) continue
            val base = name.substringBeforeLast('.').takeIf { it.isNotBlank() && it != name } ?: continue
            val sub = subfolders(folder) ?: continue
            val folders = (MediaStoreHelper.COMPANION_CATEGORIES.map { "${MediaStoreHelper.RELATIVE_DIR}/$it/$sub" } +
                "${MediaStoreHelper.MUSIC_RELATIVE_DIR}/$sub" + "${MediaStoreHelper.RELATIVE_DIR}/$sub").distinct()
            val like = base.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + ".%"
            runCatching {
                resolver.query(
                    filesUri,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} IN (${folders.joinToString { "?" }}) AND " +
                        "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\' AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
                    (folders + like + context.packageName).toTypedArray(),
                    null,
                )?.use { c ->
                    val rows = buildList { while (c.moveToNext()) add(c.getLong(0) to (c.getString(1) ?: continue)) }
                    // The downloads' own files here, named after this one ("clip.v2.mp4" beside
                    // "clip.mp4"): what starts with their names is theirs ("clip.v2.en.vtt").
                    val bases = rows.filter { (id, _) -> id in own || id in recorded }
                        .mapNotNullTo(hashSetOf(base)) { (_, n) -> n.substringBeforeLast('.').takeIf { it != n } }
                    for ((id, n) in rows) {
                        // LIKE ignores case; the name must start with the file's exactly.
                        if (id in own || id in recorded || PrivateVault.ownerBase(n, bases) != base) continue
                        val companion = android.content.ContentUris.withAppendedId(filesUri, id).toString()
                        if (companion !in found) found[companion] = base to of
                    }
                }
            }
        }
        return found
    }

    /** The site's and playlist's folders in a Comfort folder ("a/b/" in
     * "Download/Comfort/Videos/a/b/", "" in "Music/Comfort/"); null outside Comfort's. */
    private fun subfolders(folder: String): String? {
        val f = if (folder.endsWith("/")) folder else "$folder/"
        if (f.startsWith("${MediaStoreHelper.MUSIC_RELATIVE_DIR}/")) return f.removePrefix("${MediaStoreHelper.MUSIC_RELATIVE_DIR}/")
        if (!f.startsWith("${MediaStoreHelper.RELATIVE_DIR}/")) return null
        val rest = f.removePrefix("${MediaStoreHelper.RELATIVE_DIR}/")
        val first = rest.substringBefore('/')
        return if (first in MediaStoreHelper.COMPANION_CATEGORIES) rest.removePrefix("$first/") else rest
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun contentSize(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L }
    }.getOrNull()?.takeIf { it > 0L } ?: 0L
}
