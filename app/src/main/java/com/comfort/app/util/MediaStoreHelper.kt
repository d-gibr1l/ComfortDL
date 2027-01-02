package com.comfort.app.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.comfort.app.data.GalleryDlPreferences
import java.io.File
import java.net.URLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object MediaStoreHelper {

    /** Where every download goes by default, sorted into [subfolderFor]'s folders. The Download
     * folder takes any file type (Music/ refuses anything that isn't audio, so a song's .lrc
     * lyrics couldn't sit beside it there), and galleries and music players still index the media
     * in it. */
    const val RELATIVE_DIR = "Download/Comfort"
    /** Songs go in Android's own Music folder instead, where music players look (after Vmratef's
     * fork, 6d1d9f1). Their lyrics (.lrc) stay in Download/Comfort/Music on Android 10+, which takes
     * only audio into Music/; older Android saves them beside the song. */
    const val MUSIC_RELATIVE_DIR = "Music/Comfort"

    /** Android 7-9 save into the public Downloads folder directly ([saveToMediaStore]'s legacy
     * path), which needs WRITE_EXTERNAL_STORAGE — a runtime permission there, declared in the
     * manifest (maxSdkVersion 28) but never asked for, so every save failed and every download
     * ended with nothing saved. True when it still has to be asked for; the app's screens ask
     * (MainActivity, ShareActivity). A custom download folder doesn't need it, but the default
     * one, the audio/video folders' fallback, does. */
    fun needsLegacyStoragePermission(context: Context): Boolean =
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Whether [uriString] is a file this app saved, as far as the gallery can tell: true for
     * anything that isn't a gallery (MediaStore) Uri — a custom folder's document, the app's own
     * cached cover — and for a gallery file under Download/Comfort (or the older Pictures/,
     * Movies/, Music/Comfort folders). False for a gallery Uri that's missing or elsewhere.
     *
     * For a restored backup's history (BackupRestore): gallery ids are per phone, so on a new phone
     * an old entry's content://media/.../1234 is whatever unrelated file has that id there — the
     * Library showed it, opened it and offered to delete it. By folder, not owner: Android clears
     * a file's owner when the app is uninstalled, so after a reinstall on the same phone the app's
     * own files would fail an owner check. */
    fun isComfortMediaFile(context: Context, uriString: String): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        if (uri.authority != MediaStore.AUTHORITY) return true
        val path = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            } else {
                @Suppress("DEPRECATION")
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    ?.substringAfter("/0/", "")
            }
        }.getOrNull()
            // Unreadable: one of this app's own files from before a reinstall, hidden from it
            // without media permission (then it's there, but not readable), is kept; only a file
            // that isn't there at all counts as not the app's. Unlinking the hidden ones lost a
            // restored Library's songs and pictures (reported).
            ?: return !reallyGone(context, uri)
        return isComfortRelativePath(path)
    }

    internal fun isComfortRelativePath(path: String): Boolean {
        val folder = path.trimStart('/')
        return folder.startsWith("$RELATIVE_DIR/") || OLD_RELATIVE_DIRS.any { folder.startsWith(it) }
    }

    /** Where downloads went before they moved to [RELATIVE_DIR] — [organizeSavedFiles] moves them.
     * Music/Comfort is one again: today's songs ([MUSIC_RELATIVE_DIR]). */
    private val OLD_RELATIVE_DIRS = listOf("Pictures/Comfort/", "Movies/Comfort/", "Music/Comfort/", "Download/Comfort/")
    // What organizeSavedFiles moves: not Music/Comfort, where songs are saved now.
    private val MOVED_RELATIVE_DIRS = OLD_RELATIVE_DIRS - "$MUSIC_RELATIVE_DIR/"

    /** Renames files saved under the old naming to today's (see [OldNames.tidy]) — the poster
     * no longer repeated, no links, X files named after their poster rather than "twitter".
     * [urlFor] gives the link a file was downloaded from, for the poster of an X file. A rename
     * keeps the file's MediaStore row, so the Library's links keep working; only files this app
     * owns can be renamed. Returns how many were. */
    suspend fun tidyOldNames(context: Context, urlFor: suspend (String) -> String?): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        val resolver = context.contentResolver
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val rows = mutableListOf<Pair<Long, String>>()
        runCatching {
            resolver.query(
                files,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
                arrayOf("$RELATIVE_DIR/%", context.packageName),
                null,
            )?.use { c -> while (c.moveToNext()) c.getString(1)?.let { rows += c.getLong(0) to it } }
        }
        // An X file's poster, by its "[id]" — sidecars (.json) share the id but have no record.
        val idOf = Regex(""" \[([^\[\]]+)]""")
        val posters = HashMap<String, String>()
        for ((_, name) in rows) {
            if (!name.startsWith("twitter - ", ignoreCase = true)) continue
            val id = idOf.find(name)?.groupValues?.get(1) ?: continue
            if (id in posters) continue
            OldNames.xPoster(urlFor(name))?.let { posters[id] = it }
        }
        var renamed = 0
        for ((id, name) in rows) {
            val poster = idOf.find(name)?.groupValues?.get(1)?.let { posters[it] }
            val tidied = OldNames.tidy(name, poster) ?: continue
            val uri = android.content.ContentUris.withAppendedId(files, id)
            // A same-named file already there makes the rename fail: try "name (1).ext" and so on.
            val dot = tidied.lastIndexOf('.')
            val base = if (dot > 0) tidied.substring(0, dot) else tidied
            val ext = if (dot > 0) tidied.substring(dot) else ""
            for (attempt in 0..20) {
                val candidate = if (attempt == 0) tidied else "$base ($attempt)$ext"
                val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, candidate) }
                if (runCatching { resolver.update(uri, values, null, null) }.getOrDefault(0) > 0) {
                    renamed++
                    break
                }
            }
        }
        return renamed
    }

    /** Renames the files this app saved under a name starting with a dot (before
     * [OldNames.visibleName]): Android hid them, so they had no thumbnail or duration, the Gallery
     * left them out, and another app (a second Comfort install) couldn't open them. The row is
     * kept, so the Library's links keep working, and it's read again as the video or picture it
     * is. Only files this app owns can be renamed. Returns how many were. */
    fun unhideSavedFiles(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        val resolver = context.contentResolver
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val rows = mutableListOf<Pair<Long, String>>()
        runCatching {
            resolver.query(
                files,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "(${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?) AND " +
                    "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND " +
                    "(${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '.%' OR ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ' %')",
                arrayOf("$RELATIVE_DIR/%", "$MUSIC_RELATIVE_DIR/%", context.packageName),
                null,
            )?.use { c -> while (c.moveToNext()) c.getString(1)?.let { rows += c.getLong(0) to it } }
        }
        var renamed = 0
        for ((id, name) in rows) {
            val visible = OldNames.visibleName(name).takeIf { it != name } ?: continue
            val uri = android.content.ContentUris.withAppendedId(files, id)
            // A same-named file already there makes the rename fail: try "name (1).ext" and so on.
            val dot = visible.lastIndexOf('.')
            val base = if (dot > 0) visible.substring(0, dot) else visible
            val ext = if (dot > 0) visible.substring(dot) else ""
            for (attempt in 0..20) {
                val candidate = if (attempt == 0) visible else "$base ($attempt)$ext"
                val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, candidate) }
                if (runCatching { resolver.update(uri, values, null, null) }.getOrDefault(0) > 0) {
                    renamed++
                    android.util.Log.i("MediaStoreHelper", "unhid a saved file: $candidate")
                    break
                }
            }
        }
        return renamed
    }

    /** The [RELATIVE_DIR] subfolder a file goes in: by type, with sidecars beside what they
     * belong to — subtitles with the videos, .lrc lyrics with the songs, so players find them —
     * and info files (.json, .description) in Other. */
    /** [subfolderFor]'s folders: where a file and the files that go with it (its lyrics, subtitles,
     * info) can each be. */
    val COMPANION_CATEGORIES = listOf("Pictures", "Videos", "Music", "Comics", "Other")

    internal fun subfolderFor(name: String, mimeType: String?): String {
        val ext = name.trim().substringAfterLast('.', "").trim().lowercase()
        val mime = mimeType?.trim().orEmpty()
        return when {
            ext == "lrc" -> "Music"
            ext == "srt" || ext == "vtt" -> "Videos"
            ext == "cbz" -> "Comics"
            mime.startsWith("image/") -> "Pictures"
            mime.startsWith("video/") -> "Videos"
            mime.startsWith("audio/") -> "Music"
            else -> "Other"
        }
    }

    /** [name] as one folder name: no path separators or characters Android's storage refuses,
     * no leading or trailing dots or spaces, at most 80 characters. Null when nothing is left. */
    internal fun folderName(name: String?): String? {
        val cleaned = name.orEmpty()
            .replace(Regex("[\\\\/:*?\"<>|\u0000-\u001F]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim().trim('.', ' ')
        if (cleaned.isEmpty()) return null
        // By code points, so an emoji isn't cut in half.
        val cut = if (cleaned.codePointCount(0, cleaned.length) > 80) cleaned.substring(0, cleaned.offsetByCodePoints(0, 80)) else cleaned
        return cut.trim().trim('.', ' ').ifEmpty { null }
    }

    /** "Site/Playlist" from the parts given (null or blank ones left out), each a [folderName]:
     * the folders a download's files go in below their usual one. Null when there are none. */
    fun subPath(vararg parts: String?): String? =
        parts.mapNotNull { folderName(it) }.joinToString("/").ifEmpty { null }

    /** Moves downloads saved before the Download/Comfort layout (Pictures/, Movies/ and Music/
     * Comfort, or Download/Comfort's top level) into their [subfolderFor] folders. A MediaStore
     * move keeps each file's row, so the Library's links to them keep working. Only files this
     * app owns can be moved; others (saved by an earlier install) stay where they are. Returns
     * how many moved. */
    fun organizeSavedFiles(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        val resolver = context.contentResolver
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val rows = mutableListOf<Triple<Long, String, String?>>()
        runCatching {
            resolver.query(
                files,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE),
                "${MediaStore.MediaColumns.RELATIVE_PATH} IN (${MOVED_RELATIVE_DIRS.joinToString { "?" }}) AND " +
                    "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
                (MOVED_RELATIVE_DIRS + context.packageName).toTypedArray(),
                null,
            )?.use { c ->
                while (c.moveToNext()) c.getString(1)?.let { rows += Triple(c.getLong(0), it, c.getString(2)) }
            }
        }
        var moved = 0
        for ((id, name, mime) in rows) {
            val uri = android.content.ContentUris.withAppendedId(files, id)
            val target = "$RELATIVE_DIR/${subfolderFor(name, mime)}/"
            // A same-named file already there makes the move fail: try "name (1).ext" and so on.
            val dot = name.lastIndexOf('.')
            val base = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            for (attempt in 0..20) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, target)
                    if (attempt > 0) put(MediaStore.MediaColumns.DISPLAY_NAME, "$base ($attempt)$ext")
                }
                if (runCatching { resolver.update(uri, values, null, null) }.getOrDefault(0) > 0) {
                    moved++
                    break
                }
            }
        }
        return moved
    }

    /** Whether the Uri a download saved still resolves to a real file — false once the user has
     * deleted it from their gallery (or the SAF folder) outside the app. Errors fail open (return
     * true) since wrongly flagging a still-live file as deleted is worse than occasionally missing
     * a real deletion. [failOpen] false reverses that, for confirming a file is really back. */
    /** Batch MediaStore lookup result for a set of row ids in one volume: [present] are live rows,
     * [trashed] are rows moved to Android 11+ Trash (treated as deleted without calling
     * [reallyGone], since the owning app may still be able to open its own trashed file), and
     * [readable] is false if any chunk query failed. */
    data class MediaStorePresence(
        val present: Set<Long>,
        val trashed: Set<Long>,
        val readable: Boolean,
    )

    /** Batch-checks MediaStore row [ids] in [volume] (e.g. `"external"` or `"external_primary"`).
     * On Android 11+ (API 30+), includes trashed rows so we can tell a trashed file apart from a
     * hidden foreign-owned file without slow per-item `openFileDescriptor` probes. */
    fun queryMediaStorePresence(
        context: Context,
        volume: String,
        ids: Collection<Long>,
    ): MediaStorePresence {
        if (ids.isEmpty()) return MediaStorePresence(emptySet(), emptySet(), readable = true)
        val resolver = context.contentResolver
        val contentUri = MediaStore.Files.getContentUri(volume)
        val present = HashSet<Long>(ids.size)
        val trashed = HashSet<Long>()
        var readable = true
        val distinctIds = ids.distinct()
        for (chunk in distinctIds.chunked(500)) {
            val selection = "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }})"
            val selectionArgs = chunk.map { it.toString() }.toTypedArray()
            val ok = runCatching {
                val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val args = android.os.Bundle().apply {
                        putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                        putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    }
                    resolver.query(
                        contentUri,
                        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED),
                        args,
                        null,
                    )
                } else {
                    resolver.query(
                        contentUri,
                        arrayOf(MediaStore.MediaColumns._ID),
                        selection,
                        selectionArgs,
                        null,
                    )
                }
                cursor?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val isTrashed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && c.getInt(1) != 0
                        if (isTrashed) trashed += id else present += id
                    }
                    true
                } ?: false
            }.getOrDefault(false)
            if (!ok) {
                readable = false
                break
            }
        }
        return MediaStorePresence(present = present, trashed = trashed, readable = readable)
    }

    /** Whether a gallery file the app can't see ([uri] missing from its MediaStore queries) is
     * really gone, or only hidden from the app: after a reinstall it no longer owns the files it
     * saved before, and without media permission Android leaves them out of its queries. Opening
     * it tells them apart: a file that's gone can't be found; a hidden one is there but refused.
     * True for "gone". */
    fun reallyGone(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.close()
        false
    } catch (_: java.io.FileNotFoundException) {
        true
    } catch (_: SecurityException) {
        false
    } catch (_: Exception) {
        false
    }

    fun exists(context: Context, uriString: String, failOpen: Boolean = true): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return failOpen
        if (com.comfort.app.data.PrivateVault.isPrivateUri(context, uri)) return com.comfort.app.data.PrivateVault.exists(context, uri)
        return runCatching {
            if (uri.authority == MediaStore.AUTHORITY) {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
                    ?.use { it.moveToFirst() } ?: false
            } else {
                DocumentFile.fromSingleUri(context, uri)?.exists() ?: false
            }
        }.getOrDefault(failOpen)
    }

    /** Of [uris], the gallery files Android deletes only with the user's OK (Android 11+): one
     * another app (or an earlier install) saved, whatever its owner. A file whose owner can't be
     * read counts when it's on the phone but closed to this app. */
    fun needsDeleteConsent(context: Context, uris: Collection<Uri>): List<Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) return emptyList()
        val mediaUris = uris.filter { it.authority == MediaStore.AUTHORITY }
        if (mediaUris.isEmpty()) return emptyList()

        val resolver = context.contentResolver
        val ownPkg = context.packageName
        val byVolume = HashMap<String, MutableList<Pair<Uri, Long>>>()
        val fallbackUris = ArrayList<Uri>()
        for (uri in mediaUris) {
            val id = uri.lastPathSegment?.toLongOrNull()
            val volume = uri.pathSegments.firstOrNull()
            if (id != null && volume != null) {
                byVolume.getOrPut(volume) { ArrayList() } += uri to id
            } else {
                fallbackUris += uri
            }
        }

        val ownerByVolumeId = HashMap<Pair<String, Long>, String?>()
        val foundIds = HashSet<Pair<String, Long>>()
        for ((volume, entries) in byVolume) {
            val contentUri = MediaStore.Files.getContentUri(volume)
            val distinctIds = entries.map { it.second }.distinct()
            for (chunk in distinctIds.chunked(500)) {
                val selection = "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }})"
                val selectionArgs = chunk.map { it.toString() }.toTypedArray()
                runCatching {
                    resolver.query(
                        contentUri,
                        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                        selection,
                        selectionArgs,
                        null,
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val key = volume to c.getLong(0)
                            foundIds += key
                            ownerByVolumeId[key] = c.getString(1)
                        }
                    }
                }
            }
        }

        val result = ArrayList<Uri>()
        for (uri in mediaUris) {
            val id = uri.lastPathSegment?.toLongOrNull()
            val volume = uri.pathSegments.firstOrNull()
            val key = if (id != null && volume != null) volume to id else null
            val needs = if (key != null && key in foundIds) {
                ownerByVolumeId[key] != ownPkg
            } else {
                val foreign = runCatching {
                    resolver.query(uri, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) != ownPkg else null }
                }.getOrNull()
                foreign ?: !reallyGone(context, uri)
            }
            if (needs) result += uri
        }
        return result
    }

    /** Deletes saved files from the phone (the Library's "Delete from phone"): a gallery file
     * through MediaStore, one in a folder the user picked through that folder's grant. Returns the
     * gallery files Android won't let the app delete on its own — ones it didn't create, such as
     * from before a reinstall — which need the user's OK (MediaStore.createDeleteRequest). A file
     * that's already gone, or in a folder whose grant was taken back, is left as it is. */
    fun deleteSavedFiles(context: Context, uris: Collection<Uri>): List<Uri> {
        val needConsent = mutableListOf<Uri>()
        for (uri in uris) {
            try {
                if (uri.authority == MediaStore.AUTHORITY) {
                    // Android 9 and older: MediaStore deletes an image's or a video's file with its
                    // row, but only the row for a song (the old MediaProvider leaves audio files),
                    // so a deleted song stayed in Music/Comfort. Its file is deleted here too
                    // (the app holds the storage permission there).
                    val legacyPath = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        @Suppress("DEPRECATION")
                        runCatching {
                            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        }.getOrNull()
                    } else null
                    // A song's name, for its .lrc lyrics (saved apart from it, not recorded with the
                    // download): deleted with the song, not left behind in Download/Comfort/Music.
                    // With its folder (Android 10+), which has the site's and playlist's folders in
                    // it when those were on: its lyrics are in the same ones.
                    val song = runCatching {
                        val columns = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.RELATIVE_PATH)
                        } else {
                            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE)
                        }
                        context.contentResolver.query(uri, columns, null, null, null)?.use {
                            if (it.moveToFirst() && it.getString(1)?.startsWith("audio/") == true) {
                                it.getString(0) to (if (columns.size > 2) it.getString(2) else null)
                            } else null
                        }
                    }.getOrNull()
                    val rows = context.contentResolver.delete(uri, null, null)
                    if (legacyPath != null) {
                        val f = File(legacyPath)
                        if (f.exists() && !f.delete()) android.util.Log.w("MediaStoreHelper", "Couldn't delete $legacyPath")
                    }
                    if (song != null && rows > 0) deleteLyricsOf(context, song.first, song.second, legacyPath)
                    // Nothing deleted, no error, the file still there: one MediaStore won't let this
                    // app delete quietly (not its own to it). The user's OK is asked for, as on Android
                    // 11+'s SecurityException.
                    if (rows == 0 && !reallyGone(context, uri)) needConsent += uri
                    android.util.Log.i("MediaStoreHelper", "delete $uri: $rows row(s)")
                } else if (com.comfort.app.data.PrivateVault.isPrivateUri(context, uri)) {
                    com.comfort.app.data.PrivateVault.delete(context, uri)
                } else if (android.provider.DocumentsContract.isDocumentUri(context, uri)) {
                    android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
                }
            } catch (e: SecurityException) {
                if (uri.authority == MediaStore.AUTHORITY) needConsent += uri
            } catch (e: Exception) {
                android.util.Log.w("MediaStoreHelper", "Couldn't delete $uri", e)
            }
        }
        return needConsent
    }

    /** Deletes the .lrc lyrics saved for the song named [songName] (DownloadWorker saves it to
     * Download/Comfort/Music under the song's name), if this app saved one there. */
    /** [songFolder]: the song's RELATIVE_PATH (Android 10+), [songPath] its file (Android 9 and
     * older), when known. */
    private fun deleteLyricsOf(context: Context, songName: String, songFolder: String? = null, songPath: String? = null) {
        val lrcName = songName.substringBeforeLast('.') + ".lrc"
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // A song in Music/Comfort/<folders>/ has its lyrics in Download/Comfort/Music/<folders>/;
                // one Music/ refused is in Download/Comfort/Music/<folders>/ itself.
                val lrcFolder = when {
                    songFolder == null -> "$RELATIVE_DIR/Music/"
                    songFolder.startsWith("$MUSIC_RELATIVE_DIR/") -> "$RELATIVE_DIR/Music/" + songFolder.removePrefix("$MUSIC_RELATIVE_DIR/")
                    else -> songFolder
                }
                context.contentResolver.delete(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                        "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
                    arrayOf(lrcFolder, lrcName, context.packageName),
                )
            } else {
                // Beside the song (Music/Comfort, and its folders), or in Download/Comfort/Music
                // (where they went before).
                @Suppress("DEPRECATION")
                val places = listOfNotNull(
                    songPath?.let { File(File(it).parentFile, lrcName) },
                    File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC), "Comfort/$lrcName"),
                    File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Comfort/Music/$lrcName"),
                ).distinct()
                for (f in places) {
                    @Suppress("DEPRECATION")
                    context.contentResolver.delete(MediaStore.Files.getContentUri("external"), "${MediaStore.MediaColumns.DATA} = ?", arrayOf(f.absolutePath))
                    f.delete()
                }
            }
        }.onFailure { android.util.Log.w("MediaStoreHelper", "Couldn't delete $lrcName", it) }
    }

    /** Copies [sourceFile] into the user's configured download location — a custom SAF folder if
     * one is set, otherwise Download/Comfort's subfolder for its type — and returns its
     * content Uri. */
    /** [savedAt]: the date the file is saved with (its time in the gallery), now when null — a
     * download's file fetched again ("Download missing items") keeps the download's own. */
    /** [subPath]: folders below the usual one ([subPath] of the site and playlist), or null. */
    /** [private]: into the app's own private folder (PrivateVault) instead, out of the gallery. */
    /**
     * [pending]: a MediaStore copy is left pending (IS_PENDING), unseen by other apps, until
     * [publishPending]; Android drops one never published after about a week. For Unhide
     * (PrivateMoves), so one cut off midway never shows private files in the gallery. A copy in a
     * folder picked in Settings can't be pending: it's published as usual.
     */
    private fun copyStream(input: java.io.InputStream, output: java.io.OutputStream, onBytesCopied: ((Long) -> Unit)?) {
        if (onBytesCopied == null) {
            input.copyTo(output)
            return
        }
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            if (n > 0) onBytesCopied(n.toLong())
        }
    }

    fun saveMediaToGallery(context: Context, sourceFile: File, forceAudioMime: Boolean = false, savedAt: Long? = null, subPath: String? = null, private: Boolean = false, pending: Boolean = false, onBytesCopied: ((Long) -> Unit)? = null): Uri? {
        val at = savedAt ?: System.currentTimeMillis()
        // Whatever the engine left as this file's mtime (a server's Last-Modified = upload time,
        // for Redgifs) must not become the saved file's date: copies made by some gallery/profile
        // setups (Secure Folder) keep the source's timestamp rather than stamping a new one.
        sourceFile.setLastModified(at)
        val ext = sourceFile.name.substringAfterLast('.', "").lowercase()
        if (ext == "mp4" || ext == "m4v" || ext == "mov") {
            remuxIfUnreadable(context, sourceFile)
            rewriteMp4CreationTime(sourceFile, at)
        }
        // The app's own list first, then Android's: Android 9's calls .mkv "audio/x-matroska", and a
        // video was saved and indexed as a song (into Music/Comfort, seen on an Android 9 emulator).
        var mimeType = when (ext) {
                "mp4", "m4v" -> "video/mp4"
                "mov" -> "video/quicktime"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mka" -> "audio/x-matroska"
                "mp3" -> "audio/mpeg"
                // A comic chapter (ComicSites): the comic-book archive type readers open.
                "cbz" -> com.comfort.app.data.ComicSites.MIME
                "m4a" -> "audio/mp4"
                "flac" -> "audio/flac"
                "wav" -> "audio/wav"
                "ogg", "oga", "opus" -> "audio/ogg"
                "aac" -> "audio/aac"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "avif" -> "image/avif"
                // yt-dlp's own subtitle sidecar files ("Download Subtitles" in Settings) —
                // MimeTypeMap doesn't reliably recognize either on every Android version, and
                // falling all the way through this chain used to default to "image/jpeg" for
                // *anything* unmatched, which defeated collectionFor()'s own image/video/audio/
                // other split below: a subtitle "recognized" as an image still got routed into the
                // Images collection incorrectly, the exact failure this whole chain exists to fix.
                "vtt" -> "text/vtt"
                "srt" -> "application/x-subrip"
                else -> null
            }
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: URLConnection.guessContentTypeFromName(sourceFile.name)
            // Honest "unknown binary" instead of the previous blanket "image/jpeg" guess — lets
            // collectionFor()'s own else branch (Files collection, accepts any type) correctly
            // catch whatever this still doesn't recognize, rather than silently mislabeling it.
            ?: "application/octet-stream"
        // Overrides a video/* guess for a file the caller already knows is audio-only —
        // needed for Spotify's own opus/vorbis-sourced tracks, which this app's stripped
        // ffmpeg build can only remux into a bare .webm container (see yt_dlp_wrapper.py's
        // ACODECS remap and DownloadWorker.kt's own isAudioFile comment). Without this, such
        // a track's real MIME guess ("video/webm", MimeTypeMap's own mapping for the
        // extension) would index it as a video instead of a song, and send it to the video
        // folder setting — extension-only detection can't tell an audio-only webm apart from
        // a real video one, so the caller's own already-established audio/video knowledge
        // is trusted here instead.
        if (forceAudioMime && mimeType.startsWith("video/")) {
            // An audio-only .mkv keeps a Matroska type that matches its name.
            mimeType = if (ext == "mkv") "audio/x-matroska" else "audio/webm"
        }
        // Kept honest here (a real .mkv file reported as "video/x-matroska", not lied about) —
        // saveToMediaStore() itself falls back to "video/mp4" only if MediaStore actually rejects
        // the real type, rather than always lying about it. The previous unconditional override
        // (see "Fix MKV Android MediaStore rejection") was a real, necessary fix at the time — an
        // honest x-matroska insert really was getting rejected outright — but it silently
        // corrupted the DISPLAY_NAME/MIME_TYPE pairing for *every* .mkv save from then on: a file
        // genuinely named "*.mkv" registered with MediaStore as "video/mp4" reads as a mismatch
        // that some launchers/file managers resolve by appending the MIME-implied extension,
        // producing the "*.mkv.mp4" double-extension name reported live once MKV became a real,
        // visible user choice instead of an always-forced internal default nobody was looking at
        // closely. The file itself was never actually broken — it played fine — this was a
        // display-only symptom of the MIME lie.

        if (private) return com.comfort.app.data.PrivateVault.save(context, sourceFile)

        // Imported from YTDLnis's own separate music/video folder settings — checked first, each
        // falling back to the shared "download location" (then the built-in default) when unset,
        // so someone who only ever sets the one shared folder sees no change in behavior.
        val customTreeUri = when {
            mimeType.startsWith("audio/") -> GalleryDlPreferences.getAudioLocationUri(context)
                ?: GalleryDlPreferences.getDownloadLocationUri(context)
            mimeType.startsWith("video/") -> GalleryDlPreferences.getVideoLocationUri(context)
                ?: GalleryDlPreferences.getDownloadLocationUri(context)
            mimeType.startsWith("image/") -> GalleryDlPreferences.getPicturesLocationUri(context)
                ?: GalleryDlPreferences.getDownloadLocationUri(context)
            else -> GalleryDlPreferences.getDownloadLocationUri(context)
        }
        if (customTreeUri != null) {
            saveToCustomTree(context, customTreeUri, sourceFile, mimeType, subPath, onBytesCopied)?.let { return it }
            // Permission revoked or the folder was deleted outside the app — fall back to the
            // default location rather than silently losing the download.
        }

        return saveToMediaStore(context, sourceFile, mimeType, subPath, pending, onBytesCopied)
    }

    /** Pulls the cover art embedded in an audio file's own metadata (ID3/MP4 "covr" atom/etc,
     * whatever mutagen wrote via yt_dlp_wrapper.py's EmbedThumbnail postprocessor) out to a
     * standalone cached image file, and returns a URI for it — or null if the file has no
     * embedded art, or isn't readable as media at all.
     *
     * Needed because DownloadWorker.kt's own thumbnail display just hands a download's saved
     * MediaStore Uri straight to Coil's AsyncImage: that works for a video Uri (Coil/Android can
     * pull a frame straight from it) but an audio Uri has no frame to pull — Coil has
     * nothing built in for "decode this MP4/M4A container's embedded album art as the image",
     * so it silently renders nothing. MediaMetadataRetriever.getEmbeddedPicture() is the standard
     * Android API for exactly this extraction; FileProvider (already declared in the manifest,
     * exposing all of cacheDir — see file_paths.xml) turns the resulting cache file back into a
     * content:// Uri so both Coil (in-process) and the Library screen's own share/open intents
     * (out-of-process) can read it the same way any other thumbnailPath already works. */
    fun extractAudioArtworkUri(context: Context, savedUri: Uri, downloadId: String, sourceFile: File? = null): Uri? {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            // The downloaded file itself when it's still there: read through its MediaStore row,
            // older Android could hand back another song's (a playlist's songs all with one cover).
            if (sourceFile != null && sourceFile.isFile && sourceFile.length() > 0) {
                retriever.setDataSource(sourceFile.absolutePath)
            } else {
                retriever.setDataSource(context, savedUri)
            }
            val art = retriever.embeddedPicture ?: return null
            val dir = File(context.cacheDir, "audio_art").apply { mkdirs() }
            // One per song, not per download: a playlist's songs used to share "<id>.jpg", each
            // overwriting the last, so the Library tile ended up showing the last song's cover.
            // "<downloadId>_<song>": FoldersSettings' Clear cache keeps it by the part before "_"
            // (download ids are UUIDs, no "_").
            val song = savedUri.lastPathSegment?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
            val file = File(dir, if (song != null) "${downloadId}_$song.jpg" else "$downloadId.jpg")
            writeDownscaledArtwork(art, file, maxDim = 1024)
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    /** Writes [art] to [target], downscaling only when either edge exceeds [maxDim] px so multi-megapixel
     * embedded PNG/JPEG covers don't bloat cache or trigger large bitmap spikes on load. */
    private fun writeDownscaledArtwork(art: ByteArray, target: File, maxDim: Int) {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || (w <= maxDim && h <= maxDim)) {
            target.writeBytes(art)
            return
        }
        var sample = 1
        while (w / (sample * 2) >= maxDim || h / (sample * 2) >= maxDim) {
            sample *= 2
        }
        val decoded = android.graphics.BitmapFactory.decodeByteArray(
            art, 0, art.size,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
        )
        if (decoded == null) {
            target.writeBytes(art)
            return
        }
        var outBmp = decoded
        try {
            val longest = maxOf(decoded.width, decoded.height)
            if (longest > maxDim) {
                val scale = maxDim.toFloat() / longest.toFloat()
                val nw = (decoded.width * scale).toInt().coerceAtLeast(1)
                val nh = (decoded.height * scale).toInt().coerceAtLeast(1)
                outBmp = android.graphics.Bitmap.createScaledBitmap(decoded, nw, nh, true)
            }
            target.outputStream().buffered().use { out ->
                outBmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
            }
        } finally {
            if (outBmp !== decoded) outBmp.recycle()
            decoded.recycle()
        }
    }

    private fun saveToCustomTree(context: Context, treeUri: Uri, sourceFile: File, mimeType: String, subPath: String? = null, onBytesCopied: ((Long) -> Unit)? = null): Uri? {
        var dir = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (!dir.canWrite()) return null
        // The site's and playlist's folders, made when missing.
        subPath?.split('/')?.filter { it.isNotEmpty() }?.forEach { part ->
            val existing = dir.findFile(part)
            dir = when {
                existing != null && existing.isDirectory -> existing
                else -> dir.createDirectory(part) ?: return null
            }
        }

        val name = uniqueName(dir, OldNames.visibleName(sourceFile.name))
        val doc = dir.createFile(mimeType, name) ?: return null
        // A copy that fails part-way (storage full, the folder's access taken back) mustn't leave a
        // truncated file in the user's folder: it's removed, and the failure still goes up.
        val copied = try {
            context.contentResolver.openOutputStream(doc.uri)?.use { out ->
                sourceFile.inputStream().use { copyStream(it, out, onBytesCopied) }
                true
            } ?: false
        } catch (e: Exception) {
            runCatching { doc.delete() }
            throw e
        }
        if (!copied) {
            doc.delete()
            return null
        }
        return doc.uri
    }

    /** SAF doesn't dedupe display names the way MediaStore does, so avoid silently overwriting
     * an existing file when two items would otherwise land on the same name. */
    private fun uniqueName(dir: DocumentFile, name: String): String {
        if (dir.findFile(name) == null) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (index in 1..1000) {
            val candidate = "$base ($index)$ext"
            if (dir.findFile(candidate) == null) return candidate
        }
        return "$base (${System.currentTimeMillis()})$ext"
    }

    /** Same dedup as [uniqueName] above, against a plain public directory instead of a
     * DocumentFile — for the legacy API 24-28 path in [saveToMediaStore], which (unlike API 29+'s
     * MediaStore insert() and this same uniqueName() on the SAF custom-folder path) used to write
     * straight to `File(publicDir, sourceFile.name)` with no existence check at all: a filename
     * collision silently overwrote the older file's bytes in place, then inserted a *second*
     * MediaStore row pointing at that same now-shared path — a duplicate gallery entry sitting on
     * top of clobbered content instead of its own. */
    private fun uniqueFile(dir: File, name: String): File {
        val candidate0 = File(dir, name)
        if (!candidate0.exists()) return candidate0
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (index in 1..1000) {
            val candidate = File(dir, "$base ($index)$ext")
            if (!candidate.exists()) return candidate
        }
        return File(dir, "$base (${System.currentTimeMillis()})$ext")
    }

    private fun saveToMediaStore(context: Context, sourceFile: File, mimeType: String, subPath: String? = null, pending: Boolean = false, onBytesCopied: ((Long) -> Unit)? = null): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Real .mkv used to get flat-out rejected by MediaStore's own insert() with its honest
            // "video/x-matroska" type — try it as given first (correct on modern Android, avoiding
            // the DISPLAY_NAME/MIME_TYPE mismatch described in saveMediaToGallery's own comment),
            // and only fall back to lying about the type if that actually fails, keeping the
            // original fix's safety net for whatever device/OS combination still needs it.
            insertIntoMediaStore(context, sourceFile, mimeType, subPath = subPath, pending = pending, onBytesCopied = onBytesCopied)
                // A song Music/ wouldn't take: where everything else goes.
                ?: (if (mimeType.startsWith("audio/")) insertIntoMediaStore(context, sourceFile, mimeType, inDownloads = true, subPath = subPath, pending = pending, onBytesCopied = onBytesCopied) else null)
                ?: when (mimeType) {
                    "video/x-matroska" -> insertIntoMediaStore(context, sourceFile, "video/mp4", subPath = subPath, pending = pending, onBytesCopied = onBytesCopied)
                    // "audio/webm" isn't a MIME MediaStore's Audio collection reliably accepts on
                    // every device (reproduced live: a Spotify opus/webm track's insert came back
                    // null, silently — see insertIntoMediaStore's own runCatching — turning a
                    // previously-working download into "No downloadable content found at this
                    // link"). Falling back to the plain, always-accepted "video/webm" guess trades
                    // away its indexing as a song, but a download that succeeds as a "video"
                    // beats one that fails outright.
                    "audio/webm" -> insertIntoMediaStore(context, sourceFile, "video/webm", inDownloads = true, subPath = subPath, pending = pending, onBytesCopied = onBytesCopied)
                    else -> null
                }
        } else {
            // Pre-scoped-storage devices (API 24-28): write straight into the public dir, then index it.
            val collection = legacyCollectionFor(mimeType)
            // A song's .lrc lyrics beside it in Music/Comfort, where music players look for them:
            // Android 10+ takes only audio into Music/, older Android writes any file there.
            val isSong = mimeType.startsWith("audio/") || sourceFile.extension.equals("lrc", ignoreCase = true)
            @Suppress("DEPRECATION")
            val publicRoot = Environment.getExternalStoragePublicDirectory(if (isSong) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_DOWNLOADS)
            val publicDir = File(publicRoot, (if (isSong) "Comfort" else "Comfort/${subfolderFor(sourceFile.name, mimeType)}") + (subPath?.let { "/$it" } ?: ""))
            if (!publicDir.exists()) publicDir.mkdirs()
            val destFile = uniqueFile(publicDir, OldNames.visibleName(sourceFile.name))
            try {
                sourceFile.inputStream().use { input ->
                    destFile.outputStream().use { output -> copyStream(input, output, onBytesCopied) }
                }
            } catch (e: Exception) {
                // No truncated file left in Downloads (see saveToCustomTree).
                runCatching { destFile.delete() }
                throw e
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, destFile.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                // Music apps on Android 7-9 list only rows marked as music.
                if (mimeType.startsWith("audio/")) put(MediaStore.Audio.AudioColumns.IS_MUSIC, 1)
                @Suppress("DEPRECATION")
                put(MediaStore.MediaColumns.DATA, destFile.absolutePath)
            }
            // The row first, so a slow scan never makes a saved file look like a failed save; then
            // the media scanner reads the file itself. A row with only its path had no title,
            // artist, album or length (checked on Android 9: "<unknown>", duration NULL, and not
            // marked as music), so music players showed bare file names or didn't list the songs.
            // From Vmratef's fork (078c8ec9).
            val inserted = runCatching { context.contentResolver.insert(collection, values) }.getOrNull()
            scanLegacyFiles(context, listOf(destFile), waitMs = 5_000)
            inserted
        }
    }

    /** Android 7-9: has the media scanner read [files] (their tags, length, size), as it does
     * for files it finds itself. Waits up to [waitMs] for the scan when given. */
    private fun scanLegacyFiles(context: Context, files: List<File>, waitMs: Long = 0) {
        if (files.isEmpty()) return
        val done = java.util.concurrent.CountDownLatch(files.size)
        runCatching {
            android.media.MediaScannerConnection.scanFile(
                context.applicationContext,
                files.map { it.absolutePath }.toTypedArray(),
                null,
            ) { _, _ -> done.countDown() }
        }.onFailure { return }
        if (waitMs > 0) runCatching { done.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** Once, on Android 7-9: everything already saved to Music/Comfort and Download/Comfort,
     * through the media scanner (see the save above): songs saved before had no tags or length in
     * MediaStore and weren't marked as music. */
    fun rescanLegacySavedFiles(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
        @Suppress("DEPRECATION")
        val roots = listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Comfort"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Comfort"),
        )
        val files = roots.filter { it.isDirectory }.flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() }
        files.chunked(200).forEach { scanLegacyFiles(context, it, waitMs = 60_000) }
        // The scanner fills in tags and length but leaves an existing row's IS_MUSIC empty
        // (checked on Android 9), and music apps list only IS_MUSIC != 0.
        val marked = ContentValues().apply { put(MediaStore.Audio.AudioColumns.IS_MUSIC, 1) }
        runCatching {
            @Suppress("DEPRECATION")
            context.contentResolver.update(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, marked,
                "${MediaStore.MediaColumns.DATA} LIKE ? AND (${MediaStore.Audio.AudioColumns.IS_MUSIC} IS NULL OR ${MediaStore.Audio.AudioColumns.IS_MUSIC} = 0)",
                arrayOf("%/Comfort/%"),
            )
        }
    }

    // Pre-Q only: the collection a file's row goes in, by type. MediaStore rejects a MIME type
    // inserted into a mismatched collection, and anything that isn't image/video/audio (yt-dlp's
    // .vtt/.srt subtitles) goes to the generic Files collection, which accepts any type.
    private fun legacyCollectionFor(mimeType: String): Uri = when {
        mimeType.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        mimeType.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        mimeType.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> MediaStore.Files.getContentUri("external")
    }

    /** Android 10+ MediaStore deduplicates colliding filenames by appending ` (N)` *after* the
     * extension when [MimeTypeMap] doesn't recognize the extension (e.g. `chapter.cbz (2)` instead
     * of `chapter (2).cbz`). Pre-deduping unknown extensions keeps the real `.cbz` suffix intact
     * for both Comfort and external readers/file managers. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun uniqueMediaStoreName(context: Context, relativePath: String, name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return name
        val extNoDot = name.substring(dot + 1).lowercase()
        if (android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extNoDot) != null) return name
        val folder = if (relativePath.endsWith("/")) relativePath else "$relativePath/"
        val existing = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(folder),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.lowercase()?.let { existing += it }
                }
            }
        }
        if (name.lowercase() !in existing) return name
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        for (index in 1..1000) {
            val candidate = "$base ($index)$ext"
            if (candidate.lowercase() !in existing) return candidate
        }
        return "$base (${System.currentTimeMillis()})$ext"
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun insertIntoMediaStore(context: Context, sourceFile: File, mimeType: String, inDownloads: Boolean = false, subPath: String? = null, pending: Boolean = false, onBytesCopied: ((Long) -> Unit)? = null): Uri? {
        val resolver = context.contentResolver
        // A song: the Audio collection, in Music/Comfort ([MUSIC_RELATIVE_DIR]). Anything else (or
        // a song Music/ refused): the Downloads collection, the one that accepts Download/ paths,
        // for any file type; the media scanner still files each row by its MIME type.
        val toMusic = !inDownloads && mimeType.startsWith("audio/")
        val collection = if (toMusic) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val relativePath = (if (toMusic) MUSIC_RELATIVE_DIR else "$RELATIVE_DIR/${subfolderFor(sourceFile.name, mimeType)}") + (subPath?.let { "/$it" } ?: "")
        val displayName = uniqueMediaStoreName(context, relativePath, OldNames.visibleName(sourceFile.name))
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        val copied = runCatching {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { copyStream(it, out, onBytesCopied) }
                true
            } ?: false
        }.getOrDefault(false)
        if (!copied) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        if (pending) return uri
        publish(context, uri, sourceFile.lastModified())
        return uri
    }

    /** A copy [saveMediaToGallery] left pending, into the gallery; [at]: the saved file's time
     * then. Nothing for any other Uri (a picked folder's, a private one). */
    fun publishPending(context: Context, uri: Uri, at: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || uri.authority != MediaStore.AUTHORITY) return
        runCatching { publish(context, uri, at) }.onFailure { android.util.Log.w("MediaStoreHelper", "couldn't publish $uri", it) }
    }

    private fun publish(context: Context, uri: Uri, sourceTime: Long) {
        val resolver = context.contentResolver
        val values = ContentValues()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        // An older date (the upload date, or a download's own for a file fetched again): the
        // gallery copy is written now, so its file time is now. Android (11+) ignores an app's
        // DATE_TAKEN ("Ignoring mutation of datetaken") and galleries then go by the file's time,
        // so that's what is set, on the copy itself, and the copy scanned again to pick it up.
        // saveMediaToGallery left that date as the source's file time; now, unless it's older.
        val at = sourceTime
        if (at > 0 && at < System.currentTimeMillis() - 60_000 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val path = runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            if (path != null && runCatching { File(path).setLastModified(at) }.getOrDefault(false)) {
                android.media.MediaScannerConnection.scanFile(context.applicationContext, arrayOf(path), null, null)
            } else {
                android.util.Log.w("MediaStoreHelper", "couldn't date $path")
            }
        }
        // Clearing IS_PENDING has MediaStore index the file, which copies "date taken" out of its
        // own metadata when it has one (an MP4's creation_time, a photo's EXIF date): when the
        // uploader recorded/encoded it, not when it was downloaded. Galleries sort by that, so
        // such a download (seen with YouTube and Redgifs videos; most files carry no date) landed
        // months back among older items instead of with today's. Stamped after that update, since
        // indexing would overwrite it otherwise.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // The time saveMediaToGallery gave the file (now, or the download's own for a file
            // fetched again).
            val takenAt = sourceTime.takeIf { it > 0 } ?: System.currentTimeMillis()
            stampDateTaken(resolver, uri, takenAt)
            // Indexing after IS_PENDING=0 isn't always finished by the time that returns (seen on
            // device: every download since the first fix had datetaken NULL, i.e. the stamp above
            // was overwritten by a later scan, and the gallery then fell back to the file's own
            // embedded creation date again). Re-check a few times and re-apply if it got reset.
            val appContext = context.applicationContext
            restampScope.launch {
                for (waitMs in RESTAMP_DELAYS_MS) {
                    delay(waitMs)
                    val (exists, current) = runCatching {
                        appContext.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)
                            ?.use { c ->
                                if (!c.moveToFirst()) false to null
                                else true to if (c.isNull(0)) null else c.getLong(0)
                            } ?: (false to null)
                    }.getOrNull() ?: return@launch
                    if (!exists) return@launch
                    if (current != takenAt) stampDateTaken(appContext.contentResolver, uri, takenAt)
                }
            }
        }
    }

    private val restampScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val RESTAMP_DELAYS_MS = longArrayOf(1_500, 4_000, 10_000)

    /** An MP4 the phone's own media reader can't read, remuxed by the bundled ffmpeg (a copy:
     * nothing re-encoded) into one it reads. Seen with X's "GIFs" (its "vork" muxer: a movie clock
     * of 100 ticks a second, labelled iso5/iso6): Samsung's reader gave nothing for them, so Android
     * indexed no duration, size or thumbnail, and the Library and the Gallery showed a blank tile
     * (it played, in Comfort's own player). Any remux fixed it; patching only the brand didn't.
     * Staging file only, like [rewriteMp4CreationTime]. */
    private fun remuxIfUnreadable(context: Context, file: File) {
        val readable = runCatching {
            android.media.MediaMetadataRetriever().run {
                try {
                    setDataSource(file.absolutePath)
                    extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION) != null
                } finally {
                    release()
                }
            }
        }.getOrDefault(true)
        if (readable) return
        val ffmpeg = FfmpegRuntime.getExecutablePath(context) ?: return
        val out = File(file.parentFile, file.nameWithoutExtension + ".remux.mp4")
        runCatching {
            val process = ProcessBuilder(
                ffmpeg, "-hide_banner", "-nostats", "-loglevel", "error", "-y", "-i", file.absolutePath,
                "-map", "0", "-c", "copy", "-movflags", "+faststart", out.absolutePath,
            ).redirectErrorStream(true).apply {
                // Not the app's LD_LIBRARY_PATH: see yt_dlp_wrapper.py's _ffmpeg_env.
                environment().remove("LD_LIBRARY_PATH")
            }.start()
            val logBuf = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { r ->
                        logBuf.append(r.readText())
                    }
                }
            }.apply { isDaemon = true; start() }
            val done = process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) {
                process.destroy()
                if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
            }
            reader.join(2_000L)
            val log = logBuf.toString()
            if (done && process.exitValue() == 0 && out.length() > 0) {
                out.copyTo(file, overwrite = true)
                android.util.Log.i("MediaStoreHelper", "Remuxed ${file.name}: the phone's media reader couldn't read it")
            } else {
                android.util.Log.w("MediaStoreHelper", "Couldn't remux ${file.name}: $log")
            }
        }.onFailure { android.util.Log.w("MediaStoreHelper", "Couldn't remux ${file.name}", it) }
        out.delete()
    }

    /** Rewrites an MP4/MOV's own creation/modification times (mvhd, tkhd, mdhd) to now, in place.
     * Redgifs and similar videos carry the upload date there, and MediaStore copies it into DATE_TAKEN
     * when indexing — which Secure Folder's MediaProvider then refuses to let us overwrite afterwards
     * (update() returns 0 rows), so the gallery showed the upload date. Only touches non-zero fields;
     * does nothing for anything that isn't a plain MP4 box structure. Staging file only (never the
     * user's copy), so editing in place is safe. */
    private fun rewriteMp4CreationTime(file: File, nowMs: Long) {
        runCatching {
            val secs = nowMs / 1000 + 2082844800L // Unix epoch -> MP4's 1904 epoch
            java.io.RandomAccessFile(file, "rw").use { f ->
                fun patch(start: Long, end: Long) {
                    var pos = start
                    while (pos + 8 <= end) {
                        f.seek(pos)
                        var size = f.readInt().toLong() and 0xFFFFFFFFL
                        val type = ByteArray(4).also { f.readFully(it) }.toString(Charsets.ISO_8859_1)
                        var header = 8L
                        if (size == 1L) {
                            if (pos + 16 > end) return
                            size = f.readLong()
                            header = 16L
                        }
                        if (size == 0L) size = end - pos
                        if (size < header || size > (end - pos)) return
                        when (type) {
                            "moov", "trak", "mdia" -> patch(pos + header, pos + size)
                            "mvhd", "tkhd", "mdhd" -> {
                                val body = pos + header
                                if (body + 12 <= pos + size) {
                                    f.seek(body)
                                    val version = f.readUnsignedByte()
                                    val fieldStart = body + 4
                                    if (version == 1) {
                                        if (fieldStart + 16 <= pos + size) {
                                            f.seek(fieldStart); f.writeLong(secs); f.writeLong(secs)
                                        }
                                    } else {
                                        if (fieldStart + 8 <= pos + size) {
                                            f.seek(fieldStart); f.writeInt(secs.toInt()); f.writeInt(secs.toInt())
                                        }
                                    }
                                }
                            }
                        }
                        pos += size
                    }
                }
                patch(0, f.length())
            }
        }
    }

    private fun stampDateTaken(resolver: android.content.ContentResolver, uri: Uri, takenAt: Long) {
        runCatching {
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.DATE_TAKEN, takenAt)
            }, null, null)
        }
    }
}
