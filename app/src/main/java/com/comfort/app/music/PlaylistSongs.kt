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
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val SONG_CACHE_MAX_SIZE = 4096
private val songFileCache = ConcurrentHashMap<String, Song>()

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
    if (uris.isEmpty() || songFileCache.isEmpty()) return
    val targets = uris.toHashSet()
    val it = songFileCache.entries.iterator()
    while (it.hasNext()) {
        if (it.next().value.uri.toString() in targets) it.remove()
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
 * splicing around an already-started album never repeats `getAllOnce()` or `savedFiles(...)`.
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
    // song and played only its first, under the album's name. Batch into one query instead of
    // running N+1 per-row `getById` lookups.
    val needsRefresh = audio.filter { it.downloadedItems <= 1 }
    val refreshedById: Map<String, DownloadEntity> = when (needsRefresh.size) {
        0 -> emptyMap()
        1 -> {
            val id = needsRefresh[0].id
            dao.getById(id)?.let { mapOf(id to it) } ?: emptyMap()
        }
        else -> dao.getAllOnce().associateBy { it.id }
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
                files.mapIndexedNotNull { index, uri ->
                    ensureActive()
                    songFromFile(context, download, uri, index)
                }.ifEmpty { listOfNotNull(Song.from(download)) }
            }
        }
    }
}

/** One song of a playlist download, from the file's own tags. Null if the file is gone. */
private fun songFromFile(context: Context, download: DownloadEntity, uri: Uri, index: Int): Song? {
    val file = uri.toString()
    val cacheKey = playlistSongCacheKey(download.id, file)
    songFileCache[cacheKey]?.let { cached ->
        return adaptCachedSongId(cached, download.id, index)
    }
    // A playlist's download can hold other files too (its .lrc lyrics, a cover picture).
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    if (mime != null && !mime.startsWith("audio/")) return null
    val retriever = MediaMetadataRetriever()
    val tags = try {
        // On Android 9/EMUI, reading consecutive playlist tracks through their MediaStore
        // content URIs can return stale metadata/artwork from a previously scanned row. Resolve
        // the exact row to its filesystem path and read that file directly; retain the URI path
        // for newer scoped-storage Android versions and as a safe fallback.
        val sourcePath = if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.P) {
            runCatching {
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
    val song = Song(
        id = id,
        uri = uri,
        title = Song.trackTitle(title?.takeIf { it.isNotBlank() } ?: fileTitle(context, uri) ?: download.title, artist),
        artist = artist?.takeIf { it.isNotBlank() } ?: download.artist,
        album = album?.takeIf { it.isNotBlank() } ?: download.album,
        // Its own embedded cover (the download's thumbnail is the playlist's).
        cover = AudioCover(file, null),
        placeholderKey = thumbnailCacheKey(download.id),
        artworkUri = uri,
    )
    if (songFileCache.size >= SONG_CACHE_MAX_SIZE) songFileCache.clear()
    songFileCache[cacheKey] = song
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
