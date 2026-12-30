package com.comfort.app.ui.main

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import com.comfort.app.ui.icons.outlined.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import com.comfort.app.theme.HeaderFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reading the phone's photos, videos and music. Android lets an app open only the media files it
 * saved itself; downloads brought back by a restore were saved by another install (a reinstall,
 * another phone, the side-by-side build), so without this they show nothing and don't play.
 * Asked for only then (see [MediaAccessCard]).
 */
object MediaAccess {
    val permissions: Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun granted(context: Context): Boolean = permissions.all { has(context, it) } ||
        // Android 14+: "Allow selected photos" also counts (the user's choice of what to share).
        (Build.VERSION.SDK_INT >= 34 && has(context, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"))

    private fun has(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private const val PREFS = "media_access"
    private const val KEY_COMICS_TREE_URI = "comics_tree_uri"
    private val COVER_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")

    fun savedComicsTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_COMICS_TREE_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val persisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        return if (persisted) uri else null
    }

    fun initialComicsFolderUri(): Uri =
        Uri.parse("content://com.android.externalstorage.documents/document/primary:Download%2FComfort%2FComics")

    private fun isComicRow(mediaUri: String?, thumbPath: String?, downloadPath: String?, savedPaths: List<String> = emptyList()): Boolean =
        thumbPath?.contains("/comic_covers/") == true ||
            com.comfort.app.data.ComicSites.isComicFile(downloadPath, null) ||
            com.comfort.app.data.ComicSites.isComicFile(mediaUri, null) ||
            savedPaths.any { com.comfort.app.data.ComicSites.isComicFile(it, null) }

    private fun isReadableThumbFile(thumbPath: String?): Boolean {
        if (thumbPath.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(thumbPath) }.getOrNull() ?: return false
        if (uri.scheme == "file") {
            val f = uri.path?.let { java.io.File(it) } ?: return false
            return f.isFile && f.canRead() && f.length() > 0L
        }
        return false
    }

    /** Extracts the first image page from a readable `.cbz` URI into this install's own
     * `filesDir/comic_covers/<downloadId>.<ext>` and returns its `file://` URI. */
    private fun extractComicCover(context: Context, downloadId: String, cbzUri: Uri): String? = runCatching {
        val isPrivate = com.comfort.app.data.PrivateVault.isPrivateUri(context, cbzUri)
        val coverDir = if (isPrivate) {
            java.io.File(com.comfort.app.data.PrivateVault.dir(context), ".covers").apply { mkdirs() }
        } else {
            java.io.File(context.filesDir, "comic_covers").apply { mkdirs() }
        }
        context.contentResolver.openInputStream(cbzUri)?.use { raw ->
            java.util.zip.ZipInputStream(java.io.BufferedInputStream(raw)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val ext = entry.name.substringAfterLast('.', "").lowercase()
                    if (ext !in COVER_IMAGE_EXTS) continue
                    val outFile = java.io.File(coverDir, "$downloadId.$ext")
                    outFile.outputStream().buffered().use { out -> zis.copyTo(out) }
                    if (outFile.isFile && outFile.length() > 0L) {
                        return@runCatching if (isPrivate) {
                            com.comfort.app.data.PrivateVault.uriFor(context, outFile).toString()
                        } else {
                            Uri.fromFile(outFile).toString()
                        }
                    }
                }
            }
        }
        null
    }.getOrNull()

    /** Regenerates missing/unreadable `comic_covers/` thumbnails for any comic whose `.cbz` URI
     * is currently readable by this install (e.g. after reinstall on API <29 or after SAF relink). */
    suspend fun regenerateMissingComicCovers(context: Context): Int = withContext(Dispatchers.IO) {
        val room = com.comfort.app.data.AppDatabase.getDatabase(context)
        val db = room.openHelper.writableDatabase
        val updates = ArrayList<Pair<String, String>>()
        db.query("SELECT id, mediaUri, thumbnailPath, downloadPath FROM downloads WHERE mediaUri IS NOT NULL").use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val mediaStr = c.getString(1) ?: continue
                val thumb = c.getString(2)
                val dlPath = c.getString(3)
                if (!isComicRow(mediaStr, thumb, dlPath)) continue
                if (isReadableThumbFile(thumb)) continue
                val mediaUri = runCatching { Uri.parse(mediaStr) }.getOrNull() ?: continue
                if (lockedOut(context, mediaUri)) continue
                val newThumb = extractComicCover(context, id, mediaUri) ?: continue
                updates += id to newThumb
            }
        }
        if (updates.isNotEmpty()) {
            room.runInTransaction {
                for ((id, thumb) in updates) {
                    db.execSQL("UPDATE downloads SET thumbnailPath = ? WHERE id = ?", arrayOf(thumb, id))
                }
            }
        }
        updates.size
    }

    /** Relinks restored `.cbz` downloads whose MediaStore `Downloads` URI is locked out to this
     * install by matching them against `.cbz` files inside a user-granted SAF folder (such as
     * `Download/Comfort/Comics` or `Download/Comfort`), and regenerates their cover thumbnails. */
    suspend fun rehomeComicsFromTree(context: Context, treeUri: Uri): Int = withContext(Dispatchers.IO) {
        runCatching {
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }.onFailure {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_COMICS_TREE_URI, treeUri.toString()).apply()

        val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext 0
        val byExactName = HashMap<String, Uri>()
        val byStem = HashMap<String, Uri>()
        fun scanDir(dir: androidx.documentfile.provider.DocumentFile, depth: Int) {
            for (child in dir.listFiles()) {
                if (child.isDirectory) {
                    if (depth < 2) scanDir(child, depth + 1)
                    continue
                }
                val name = child.name ?: continue
                if (!com.comfort.app.data.ComicSites.isComicFile(name, child.type)) continue
                val lower = name.lowercase()
                byExactName.putIfAbsent(lower, child.uri)
                val stem = lower.replace(Regex("""(\s*\(\d+\))?\.cbz(\s*\(\d+\))?$"""), "").trim()
                if (stem.isNotEmpty()) byStem.putIfAbsent(stem, child.uri)
            }
        }
        scanDir(root, 0)
        if (byExactName.isEmpty()) return@withContext 0

        val room = com.comfort.app.data.AppDatabase.getDatabase(context)
        val db = room.openHelper.writableDatabase
        val savedByDownload = HashMap<String, MutableList<Pair<String, String?>>>()
        db.query("SELECT downloadId, uri, path FROM saved_files").use { c ->
            while (c.moveToNext()) {
                val dlId = c.getString(0) ?: continue
                val uri = c.getString(1) ?: continue
                val path = c.getString(2)
                savedByDownload.getOrPut(dlId) { ArrayList() } += uri to path
            }
        }

        val updates = ArrayList<Triple<String, String?, Uri>>() // (downloadId, oldMediaUri, newDocUri)
        val thumbUpdates = ArrayList<Pair<String, String>>()
        db.query("SELECT id, title, mediaUri, thumbnailPath, downloadPath FROM downloads").use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val title = c.getString(1).orEmpty()
                val mediaStr = c.getString(2)
                val thumb = c.getString(3)
                val dlPath = c.getString(4)
                val savedList = savedByDownload[id].orEmpty()
                val savedNames = savedList.mapNotNull { it.second?.substringAfterLast('/')?.takeIf(String::isNotBlank) }
                if (!isComicRow(mediaStr, thumb, dlPath, savedNames)) continue

                val existingUri = mediaStr?.let { runCatching { Uri.parse(it) }.getOrNull() }
                val needsRelink = existingUri == null ||
                    lockedOut(context, existingUri) ||
                    com.comfort.app.util.MediaStoreHelper.reallyGone(context, existingUri)
                if (!needsRelink) continue

                val matchedUri: Uri? = savedNames.firstNotNullOfOrNull { n -> byExactName[n.lowercase()] }
                    ?: dlPath?.substringAfterLast('/')?.lowercase()?.let { byExactName[it] }
                    ?: byExactName["${title.lowercase()}.cbz"]
                    ?: savedNames.firstNotNullOfOrNull { n ->
                        val s = n.lowercase().replace(Regex("""(\s*\(\d+\))?\.cbz(\s*\(\d+\))?$"""), "").trim()
                        byStem[s]
                    }
                    ?: byStem[title.lowercase().trim()]

                if (matchedUri != null) {
                    updates += Triple(id, mediaStr, matchedUri)
                    if (!isReadableThumbFile(thumb)) {
                        extractComicCover(context, id, matchedUri)?.let { thumbUpdates += id to it }
                    }
                }
            }
        }

        if (updates.isNotEmpty() || thumbUpdates.isNotEmpty()) {
            room.runInTransaction {
                for ((id, oldUri, newUri) in updates) {
                    val newStr = newUri.toString()
                    db.execSQL("UPDATE downloads SET mediaUri = ? WHERE id = ?", arrayOf(newStr, id))
                    if (oldUri != null && oldUri != newStr) {
                        db.execSQL("UPDATE OR IGNORE saved_files SET uri = ? WHERE downloadId = ? AND uri = ?", arrayOf(newStr, id, oldUri))
                        db.execSQL("DELETE FROM saved_files WHERE downloadId = ? AND uri = ?", arrayOf(id, oldUri))
                    }
                }
                for ((id, newThumb) in thumbUpdates) {
                    db.execSQL("UPDATE downloads SET thumbnailPath = ? WHERE id = ?", arrayOf(newThumb, id))
                }
            }
        }
        updates.size + thumbUpdates.size
    }

    /** Whether any restored `.cbz` comic download is locked out of Android's MediaStore Downloads
     * collection for this install (and therefore needs a SAF folder grant to read and open). */
    suspend fun anyLockedOutComics(context: Context, downloads: List<DownloadEntity>): Boolean = withContext(Dispatchers.IO) {
        downloads.asSequence()
            .filter { isComicRow(it.mediaUri, it.thumbnailPath, it.downloadPath) }
            .any { item ->
                val uri = item.mediaUri?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return@any true
                lockedOut(context, uri) || com.comfort.app.util.MediaStoreHelper.reallyGone(context, uri)
            }
    }

    /** Android stops showing the prompt after it's been turned down twice: then Allow access opens
     * the app's own settings page instead of doing nothing. */
    fun promptBlocked(activity: android.app.Activity): Boolean =
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("asked", false) &&
            permissions.none { androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }

    fun markAsked(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("asked", true).apply()

    /**
     * With access allowed, points the restored downloads at links this app can open. Comfort saves
     * through MediaStore's Downloads collection, and a Downloads link opens only for the app that
     * saved the file, whatever the permissions; the same file's link in the Images / Video / Audio
     * collection (the same row id) opens with them. Each link that's refused is swapped, in the
     * downloads and their saved files. Returns how many were.
     */
    suspend fun rehome(context: Context): Int = withContext(Dispatchers.IO) {
        if (!granted(context)) return@withContext 0
        val room = com.comfort.app.data.AppDatabase.getDatabase(context)
        val db = room.openHelper.writableDatabase
        val uris = HashSet<String>()
        db.query("SELECT mediaUri, thumbnailPath FROM downloads").use { c ->
            while (c.moveToNext()) { c.getString(0)?.let(uris::add); c.getString(1)?.let(uris::add) }
        }
        db.query("SELECT uri FROM saved_files").use { c -> while (c.moveToNext()) c.getString(0)?.let(uris::add) }
        val moves = HashMap<String, String>()
        for (old in uris) {
            val uri = Uri.parse(old)
            if (uri.authority != MediaStore.AUTHORITY || "downloads" !in uri.pathSegments) continue
            if (!lockedOut(context, uri)) continue
            val id = uri.lastPathSegment?.toLongOrNull() ?: continue
            val type = runCatching {
                context.contentResolver.query(
                    MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE),
                    "${MediaStore.MediaColumns._ID} = ?", arrayOf(id.toString()), null,
                )?.use { if (it.moveToFirst()) it.getInt(0) else null }
            }.getOrNull() ?: continue
            val collection = when (type) {
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> continue
            }
            val new = android.content.ContentUris.withAppendedId(collection, id)
            if (lockedOut(context, new)) continue
            moves[old] = new.toString()
        }
        // Files restored from another phone (copied over, so under new ids there) or moved by an
        // app that copied them: their old links lead nowhere; found again by their saved name now
        // that the phone's media can be seen (BackupRestore.relinkByName).
        // Not onto a file another download already has: a deleted download whose file was
        // downloaded again under the same name took the new one too, and came back from Deleted
        // as a second card for it (seen on an Android 9 emulator).
        val taken = HashSet<String>()
        db.query("SELECT uri FROM saved_files").use { c -> while (c.moveToNext()) c.getString(0)?.let { taken += it } }
        db.query("SELECT uri, path FROM saved_files WHERE path IS NOT NULL").use { c ->
            while (c.moveToNext()) {
                val old = c.getString(0) ?: continue
                if (old in moves) continue
                val uri = runCatching { Uri.parse(old) }.getOrNull() ?: continue
                if (uri.authority != MediaStore.AUTHORITY || !com.comfort.app.util.MediaStoreHelper.reallyGone(context, uri)) continue
                val name = c.getString(1).substringAfterLast('/').takeIf { it.isNotBlank() } ?: continue
                com.comfort.app.data.BackupRestore.relinkByName(context, old, name)?.takeIf { it != old && it !in taken }?.let {
                    moves[old] = it
                    taken += it
                }
            }
        }
        // In Room's own transaction, so the Library's lists see the change at once (written
        // straight to the database, they kept the old links until the app restarted).
        if (moves.isNotEmpty()) room.runInTransaction {
            for ((old, n) in moves) {
                if (old == n) continue
                db.execSQL("UPDATE downloads SET mediaUri = ? WHERE mediaUri = ?", arrayOf(n, old))
                db.execSQL("UPDATE downloads SET thumbnailPath = ? WHERE thumbnailPath = ?", arrayOf(n, old))
                // UPDATE OR IGNORE + DELETE deduplicates if a second backup restore left a stale
                // old-URI row alongside an already-relinked (downloadId, n) primary key.
                db.execSQL("UPDATE OR IGNORE saved_files SET uri = ? WHERE uri = ?", arrayOf(n, old))
                db.execSQL("DELETE FROM saved_files WHERE uri = ?", arrayOf(old))
            }
        }
        // The music player's queue, if a song in it was on one of these links.
        if (moves.isNotEmpty()) withContext(Dispatchers.Main) { com.comfort.app.music.MusicPlayer.relink(moves) }
        moves.size
    }

    private fun lockedOut(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.close()
        false
    } catch (_: SecurityException) {
        true
    } catch (_: Exception) {
        false
    }

    /** Whether this launch has looked for moved files yet (see MediaAccessCard). */
    @Volatile var relinkedThisRun = false

    /** Checks the live database for any finished `.cbz` comic download whose URI is still locked
     * out or missing — avoids reading a stale Compose `downloads` snapshot right after
     * [rehomeComicsFromTree] updates Room. */
    suspend fun anyLockedOutComicsInDb(context: Context): Boolean = withContext(Dispatchers.IO) {
        val db = com.comfort.app.data.AppDatabase.getDatabase(context).openHelper.readableDatabase
        db.query("SELECT mediaUri, thumbnailPath, downloadPath FROM downloads WHERE status = 'FINISHED'").use { c ->
            while (c.moveToNext()) {
                val mediaUri = c.getString(0)
                val thumbPath = c.getString(1)
                val downloadPath = c.getString(2)
                if (!isComicRow(mediaUri, thumbPath, downloadPath)) continue
                val uri = mediaUri?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return@use true
                if (lockedOut(context, uri) || com.comfort.app.util.MediaStoreHelper.reallyGone(context, uri)) {
                    return@use true
                }
            }
            false
        }
    }

    /** Whether any of [downloads]' media files (photos/videos/audio) is on the phone but closed to this app. */
    suspend fun anyLockedOut(context: Context, downloads: List<DownloadEntity>): Boolean = withContext(Dispatchers.IO) {
        downloads.asSequence()
            .filterNot { isComicRow(it.mediaUri, it.thumbnailPath, it.downloadPath) }
            .mapNotNull { (it.mediaUri ?: it.thumbnailPath)?.let(Uri::parse) }
            .filter { it.authority == MediaStore.AUTHORITY }
            .take(30)
            .any { uri ->
                try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.close()
                    false
                } catch (_: SecurityException) {
                    true
                } catch (_: Exception) {
                    false
                }
            }
    }
}

/** Over the Library while restored downloads can't be opened: what's wrong, and Allow access. */
@Composable
internal fun MediaAccessCard(downloads: List<DownloadEntity>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(MediaAccess.granted(context)) }
    var lockedOut by remember { mutableStateOf(false) }
    var lockedOutComics by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Allowed in Android's settings meanwhile: seen on coming back.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) granted = MediaAccess.granted(context)
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(downloads.size, granted) {
        val closed = MediaAccess.anyLockedOut(context, downloads)
        // Allowed: once a launch, links that lead nowhere looked for by name too (a restore from
        // another phone, whose files came over under new ids), not only the closed ones.
        if (granted && (closed || !MediaAccess.relinkedThisRun)) {
            MediaAccess.relinkedThisRun = true
            // Allowed (here or in Android's settings) but still on links that stay closed: moved
            // over, and every picture and player built while they were closed built again.
            if (MediaAccess.rehome(context) > 0) (context as? android.app.Activity)?.recreate()
        }
        // Automatically relink comics if the user already granted the Comics folder previously,
        // and regenerate any missing comic_covers/ thumbnails for readable .cbz downloads.
        val savedComicsTree = MediaAccess.savedComicsTreeUri(context)
        if (savedComicsTree != null && MediaAccess.anyLockedOutComics(context, downloads)) {
            MediaAccess.rehomeComicsFromTree(context, savedComicsTree)
        }
        MediaAccess.regenerateMissingComicCovers(context)
        lockedOut = closed && !granted
        lockedOutComics = MediaAccess.anyLockedOutComicsInDb(context)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        MediaAccess.markAsked(context)
        granted = MediaAccess.granted(context)
        if (granted) scope.launch {
            MediaAccess.rehome(context)
            (context as? android.app.Activity)?.recreate()
        }
    }
    val comicsTreeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) scope.launch {
            MediaAccess.rehomeComicsFromTree(context, treeUri)
            lockedOutComics = MediaAccess.anyLockedOutComicsInDb(context)
        }
    }
    if (!lockedOut && !lockedOutComics) return
    Column(modifier = modifier.fillMaxWidth()) {
        if (lockedOut) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.media_access_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = HeaderFontFamily),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.media_access_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            val activity = context as? android.app.Activity
                            if (activity != null && MediaAccess.promptBlocked(activity)) {
                                // The prompt won't show again: the app's settings, where Permissions are.
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                                    )
                                }
                            } else {
                                launcher.launch(MediaAccess.permissions)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Text(stringResource(R.string.media_access_allow), fontFamily = HeaderFontFamily)
                    }
                }
            }
        }
        if (lockedOutComics) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.comics_access_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = HeaderFontFamily),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.comics_access_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { comicsTreeLauncher.launch(MediaAccess.initialComicsFolderUri()) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Text(stringResource(R.string.comics_access_allow), fontFamily = HeaderFontFamily)
                    }
                }
            }
        }
    }
}
