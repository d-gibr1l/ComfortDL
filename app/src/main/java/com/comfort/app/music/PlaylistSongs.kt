package com.comfort.app.music

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.SavedFile
import com.comfort.app.util.AudioCover
import com.comfort.app.util.thumbnailCacheKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val SONG_CACHE_MAX_SIZE = 4096
private val songFileCache = object : LinkedHashMap<String, Song>(256, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Song>?) = size > SONG_CACHE_MAX_SIZE
}

private data class MediaRowMeta(
    val mimeType: String?,
    val displayName: String?,
    val dataPath: String?,
)

/** Session-cache key for a playlist track extracted from [uri] under [downloadId]. */
internal fun playlistSongCacheKey(downloadId: String, uri: String): String = "$downloadId|$uri"

/** Media ID of track [index] within a multi-song download: track 0 keeps [downloadId]. */
internal fun playlistTrackId(downloadId: String, index: Int): String =
    if (index == 0) downloadId else "$downloadId#$index"

/** Returns [song] with its id adjusted if an earlier file was deleted and shifted [index]. */
internal fun adaptCachedSongId(song: Song, downloadId: String, index: Int): Song {
    val expectedId = playlistTrackId(downloadId, index)
    return if (song.id == expectedId) song else song.copy(id = expectedId)
}

/** Evicts any cached playlist tracks whose file Uri moved (e.g. after [MusicPlayer.relink]). */
internal fun evictPlaylistSongCache(uris: Collection<String>) {
    if (uris.isEmpty()) return
    val targets = uris.toHashSet()
    synchronized(songFileCache) {
        if (songFileCache.isEmpty()) return
        val it = songFileCache.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.uri.toString() in targets) it.remove()
        }
    }
}

/**
 * The songs in [downloads], in order: a single song as itself ([Song.from]), and a playlist or an
 * album — one download, several files — as every one of its songs. Those are found as the media
 * viewer finds a carousel's files: the ones recorded as they were saved (SavedFile), else, for a
 * download from before that, its files by name. Each one's title, artist and album come from its
 * own tags: the download's are the playlist's, not the song's. Files deleted since are left out.
 */
internal suspend fun songsFor(context: Context, downloads: List<DownloadEntity>): List<Song> =
    resolveSongsGrouped(context, downloads).flatten()

/**
 * Resolves [before] and [after] audio downloads in one batched DB pass so background queue
 * splicing around an already-started album never repeats `getByIds(...)` or `savedFiles(...)`.
 */
internal suspend fun songsForSplit(
    context: Context,
    before: List<DownloadEntity>,
    after: List<DownloadEntity>,
): Pair<List<Song>, List<Song>> {
    val beforeAudio = before.filter { it.isAudio }
    val afterAudio = after.filter { it.isAudio }
    if (beforeAudio.isEmpty() && afterAudio.isEmpty()) return emptyList<Song>() to emptyList()
    val combined = ArrayList<DownloadEntity>(beforeAudio.size + afterAudio.size).apply {
        addAll(beforeAudio)
        addAll(afterAudio)
    }
    val grouped = resolveSongsGrouped(context, combined)
    val beforeSongs = grouped.subList(0, beforeAudio.size).flatten()
    val afterSongs = grouped.subList(beforeAudio.size, grouped.size).flatten()
    return beforeSongs to afterSongs
}

private suspend fun resolveSongsGrouped(
    context: Context,
    downloads: List<DownloadEntity>,
): List<List<Song>> = withContext(Dispatchers.IO) {
    val audio = downloads.filter { it.isAudio }
    if (audio.isEmpty()) return@withContext emptyList()
    val dao = AppDatabase.getDatabase(context).downloadDao()

    // As the Library has it now: what was handed over can be a stale copy (Home's Recently
    // downloaded opens from a snapshot before the Library loads), which took an album for one
    // song and played only its first, under the album's name. Batch into chunked IN queries
    // instead of loading the entire downloads table or running N+1 per-row lookups.
    val needsRefresh = audio.filter { it.downloadedItems <= 1 }
    val refreshedById: Map<String, DownloadEntity> = when (needsRefresh.size) {
        0 -> emptyMap()
        1 -> {
            val id = needsRefresh[0].id
            dao.getById(id)?.let { mapOf(id to it) } ?: emptyMap()
        }
        else -> {
            val map = HashMap<String, DownloadEntity>(needsRefresh.size)
            needsRefresh.map { it.id }.distinct().chunked(500).forEach { chunk ->
                ensureActive()
                dao.getByIds(chunk).forEach { map[it.id] = it }
            }
            map
        }
    }
    ensureActive()

    val resolved = audio.map { given ->
        if (given.downloadedItems <= 1) refreshedById[given.id] ?: given else given
    }

    // Batch-fetch SavedFile rows for every multi-song download (chunked for SQLite's bind limit).
    val multiIds = resolved.asSequence()
        .filter { it.downloadedItems > 1 }
        .map { it.id }
        .distinct()
        .toList()
    val savedFilesByDownloadId: Map<String, List<SavedFile>> = when (multiIds.size) {
        0 -> emptyMap()
        1 -> mapOf(multiIds[0] to dao.savedFiles(multiIds[0]))
        else -> {
            val map = HashMap<String, MutableList<SavedFile>>(multiIds.size)
            multiIds.chunked(500).forEach { chunk ->
                ensureActive()
                dao.savedFiles(chunk).forEach { saved ->
                    map.getOrPut(saved.downloadId) { ArrayList() }.add(saved)
                }
            }
            map
        }
    }

    resolved.map { download ->
        ensureActive()
        if (download.downloadedItems <= 1) {
            listOfNotNull(Song.from(download))
        } else {
            val recorded = savedFilesByDownloadId[download.id].orEmpty().map { Uri.parse(it.uri) }
            val files = recorded.takeIf { it.size > 1 }
                ?: filesByName(context, dao.downloadedFileNames(download.id))
            if (files.size <= 1) {
                listOfNotNull(Song.from(download))
            } else {
                val uncachedUris = files.filter { uri ->
                    val key = playlistSongCacheKey(download.id, uri.toString())
                    synchronized(songFileCache) { !songFileCache.containsKey(key) }
                }
                val batchMeta = batchMediaMeta(context, uncachedUris)
                files.mapIndexedNotNull { index, uri ->
                    ensureActive()
                    songFromFile(context, download, uri, index, batchMeta[uri])
                }.ifEmpty { listOfNotNull(Song.from(download)) }
            }
        }
    }
}

/** Batch-loads MIME_TYPE, DISPLAY_NAME (and DATA on Android <= 9) for MediaStore content URIs. */
private fun batchMediaMeta(context: Context, uris: List<Uri>): Map<Uri, MediaRowMeta> {
    if (uris.size < 2) return emptyMap()
    val byCollection = HashMap<Uri, MutableList<Pair<Long, Uri>>>()
    for (uri in uris) {
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) continue
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0L } ?: continue
        val raw = uri.toString()
        val slash = raw.lastIndexOf('/')
        if (slash <= 0) continue
        val collection = Uri.parse(raw.substring(0, slash))
        byCollection.getOrPut(collection) { ArrayList() }.add(id to uri)
    }
    if (byCollection.isEmpty()) return emptyMap()
    val legacyData = android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.P
    val projection = if (legacyData) {
        arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATA,
        )
    } else {
        arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DISPLAY_NAME,
        )
    }
    val out = HashMap<Uri, MediaRowMeta>(uris.size)
    for ((collection, pairs) in byCollection) {
        val uriById = HashMap<Long, Uri>(pairs.size)
        for ((id, uri) in pairs) uriById[id] = uri
        for (chunk in pairs.map { it.first }.distinct().chunked(500)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val args = Array(chunk.size) { chunk[it].toString() }
            runCatching {
                context.contentResolver.query(
                    collection,
                    projection,
                    "${MediaStore.MediaColumns._ID} IN ($placeholders)",
                    args,
                    null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val uri = uriById[id] ?: continue
                        val mime = c.getString(1)
                        val name = c.getString(2)
                        val data = if (legacyData) c.getString(3)?.takeIf { it.isNotBlank() } else null
                        out[uri] = MediaRowMeta(mime, name, data)
                    }
                }
            }
        }
    }
    return out
}

/** One song of a playlist download, from the file's own tags. Null if the file is gone. */
private fun songFromFile(
    context: Context,
    download: DownloadEntity,
    uri: Uri,
    index: Int,
    meta: MediaRowMeta? = null,
): Song? {
    val file = uri.toString()
    val cacheKey = playlistSongCacheKey(download.id, file)
    synchronized(songFileCache) { songFileCache[cacheKey] }?.let { cached ->
        return adaptCachedSongId(cached, download.id, index)
    }
    // A playlist's download can hold other files too (its .lrc lyrics, a cover picture).
    val mime = meta?.mimeType ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
    if (mime != null && !mime.startsWith("audio/")) return null
    val retriever = MediaMetadataRetriever()
    val tags = try {
        // On Android 9/EMUI, reading consecutive playlist tracks through their MediaStore
        // content URIs can return stale metadata/artwork from a previously scanned row. Resolve
        // the exact row to its filesystem path and read that file directly; retain the URI path
        // for newer scoped-storage Android versions and as a safe fallback.
        val sourcePath = if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.P) {
            meta?.dataPath ?: runCatching {
                context.contentResolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
                }
            }.getOrNull()
        } else null
        if (sourcePath != null) retriever.setDataSource(sourcePath) else retriever.setDataSource(context, uri)
        Triple(
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
        )
    } catch (e: Exception) {
        return null // deleted from the phone since, or unreadable
    } finally {
        runCatching { retriever.release() }
    }
    val (title, artist, album) = tags
    // The first song keeps the download's id: that's what the Library's tile plays from.
    val id = playlistTrackId(download.id, index)
    val fallbackTitle = title?.takeIf { it.isNotBlank() }
        ?: meta?.displayName?.substringBeforeLast('.')
        ?: fileTitle(context, uri)
        ?: download.title
    val song = Song(
        id = id,
        uri = uri,
        title = Song.trackTitle(fallbackTitle, artist),
        artist = artist?.takeIf { it.isNotBlank() } ?: download.artist,
        album = album?.takeIf { it.isNotBlank() } ?: download.album,
        // Its own embedded cover (the download's thumbnail is the playlist's).
        cover = AudioCover(file, null),
        placeholderKey = thumbnailCacheKey(download.id),
        artworkUri = uri,
    )
    synchronized(songFileCache) { songFileCache[cacheKey] = song }
    return song
}

/** The file's name without its extension, for a song with no title tag. */
private fun fileTitle(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
    }
}.getOrNull()

/** These saved files, by display name, in the given order (the newest of a name). */
private fun filesByName(context: Context, names: List<String>): List<Uri> {
    if (names.isEmpty()) return emptyList()
    val collection = MediaStore.Files.getContentUri("external")
    val found = HashMap<String, Uri>()
    names.distinct().chunked(500).forEach { chunk ->
        runCatching {
            context.contentResolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.DISPLAY_NAME} IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray(),
                "${MediaStore.MediaColumns._ID} ASC",
            )?.use { c ->
                while (c.moveToNext()) found[c.getString(1)] = ContentUris.withAppendedId(collection, c.getLong(0))
            }
        }
    }
    return names.mapNotNull { found[it] }.distinct()
}
