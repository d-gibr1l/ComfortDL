package com.comfort.app.util

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.graphics.drawable.toDrawable
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.VideoFrameDecoder
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import coil.size.pxOrElse
import okhttp3.Dispatcher
import okio.buffer
import okio.source
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

object AppImageLoader {
    /** A request parameter: the video's own first frame (VideoFrameDecoder), not its MediaStore
     * thumbnail — which for a download with an embedded cover is that cover (the site's thumbnail),
     * nothing like the video. The viewer's stand-in until playback starts uses it. */
    const val PARAM_VIDEO_FRAME = "comfort.video_frame"

    /** Coil's default OkHttp dispatcher caps at 5 concurrent requests per host, which throttles
     * the share picker badly — a dozen-plus preview thumbnails all come from the same CDN host,
     * so most of them just queue behind the first 5 instead of loading in parallel. */
    private fun buildClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            var request = chain.request()
            var response = chain.proceed(request)
            var redirects = 0
            while (response.code in setOf(301, 302, 303, 307, 308) && redirects < 5) {
                val location = response.header("Location") ?: break
                val nextUrl = request.url.resolve(location) ?: break
                if (nextUrl.scheme != "http" && nextUrl.scheme != "https") break
                val sameOrigin = nextUrl.host.equals(request.url.host, ignoreCase = true) &&
                    nextUrl.port == request.url.port &&
                    (nextUrl.scheme == request.url.scheme || nextUrl.scheme == "https")
                response.close()
                val nextBuilder = request.newBuilder().url(nextUrl)
                if (!sameOrigin) {
                    nextBuilder.removeHeader("Cookie")
                    nextBuilder.removeHeader("Authorization")
                }
                if (response.code == 303 || ((response.code == 301 || response.code == 302) && request.method != "GET" && request.method != "HEAD")) {
                    nextBuilder.method("GET", null)
                }
                request = nextBuilder.build()
                response = chain.proceed(request)
                redirects++
            }
            response
        }
        // IPv4 addresses first. A network can hand out IPv6 addresses it can't route (the PC
        // hotspot the phone was on: an IPv6 ping to i.ytimg.com lost every packet, IPv4 was
        // fine), Android lists IPv6 first then, and OkHttp 4 tries each address in turn,
        // waiting out a dead one's whole connect timeout: every YouTube thumbnail (search
        // results, playlist and channel lists, the preview card) stayed blank. The Python
        // side has had the same fix for its own requests (net_resilience.py). IPv6 stays in
        // the list, so an IPv6-only network still works.
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String) =
                okhttp3.Dns.SYSTEM.lookup(hostname).sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
        })
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 16
            }
        )
        .build()

    private val installed = java.util.concurrent.atomic.AtomicBoolean(false)

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        Coil.setImageLoader(
            ImageLoader.Builder(appContext)
                // Built on Coil's first network request (off the main thread), not here: install
                // runs in MainActivity.onCreate before the first frame, and building an OkHttpClient
                // loads the platform's TLS setup and trust store — a cost every cold start paid,
                // though Library and Home thumbnails never touch the network.
                .okHttpClient { buildClient() }
                .components {
                    // First in line for gallery (MediaStore) items — see MediaStoreThumbnailFetcher.
                    add(MediaStoreThumbnailFetcher.Factory())
                    // A song's cover (AudioCover) — see AudioCoverFetcher.
                    add(AudioCoverFetcher.Factory())
                    add(AudioCoverFetcher.Keyer())
                    // A comic's pages, read out of its .cbz (ui/comic/ComicReader).
                    add(com.comfort.app.ui.comic.ComicPageFetcher.Factory())
                    add(com.comfort.app.ui.comic.ComicPageFetcher.PageKeyer())
                    // Registers frame extraction for video thumbnails (gallery-dl downloads are
                    // all images, but yt-dlp ones are video — without this decoder, a video's
                    // MediaStore thumbnail Uri just renders blank instead of a preview frame).
                    // Still the fallback below Android 10 and for anything the system thumbnail
                    // lookup can't serve.
                    add(VideoFrameDecoder.Factory())
                    // Animated GIFs (and animated WebP/HEIF from Android 9) play: Coil's own
                    // decoder gave only the first frame. Full size only (the viewer's page):
                    // small pictures (the viewer's filmstrip) played too, each its own way, and
                    // the strip flickered (recorded). Library tiles are MediaStore's thumbnails.
                    add(FullSizeOnly(
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) coil.decode.ImageDecoderDecoder.Factory()
                        else coil.decode.GifDecoder.Factory()
                    ))
                }
                // Coil's default lets downloaded images (previews' and the queue's remote
                // thumbnails) take 2% of the phone's storage, up to 250 MB — it had grown to 150 MB.
                // Library thumbnails don't use it (MediaStoreThumbnailFetcher), so a smaller cache
                // only means an old preview's picture is fetched again.
                .diskCache {
                    coil.disk.DiskCache.Builder()
                        .directory(appContext.cacheDir.resolve("image_cache"))
                        .maxSizeBytes(50L * 1024 * 1024)
                        .build()
                }
                .build()
        )
        // A cache already over that size (from before the limit) only shrinks once Coil next writes
        // to it; clear it instead, once, rather than leaving it at its old size until then.
        @OptIn(coil.annotation.ExperimentalCoilApi::class)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            kotlinx.coroutines.delay(5_000)
            runCatching {
                val cache = Coil.imageLoader(appContext).diskCache ?: return@runCatching
                if (cache.size > cache.maxSize) cache.clear()
            }
        }
    }
}

/** [this] (a software bitmap from ContentResolver.loadThumbnail) as a hardware one, when the request
 * would get one from Coil's own decoding (options.config: allowHardware, not off for this request).
 *
 * Coil only does that conversion for what it decodes itself; these fetchers hand it a finished
 * bitmap, so every Library and Home thumbnail stayed a software bitmap — which the RenderThread has
 * to upload to the GPU when it's drawn, and again whenever the GPU's texture cache has let it go.
 * With both pages of the slide into the Library on screen (dozens of tiles), that's where its
 * ~10-11 ms a frame went (TODO: Library opening, the rest). A hardware bitmap is uploaded once,
 * here, on the fetcher's background thread, and drawn from GPU memory after that. */
private fun android.graphics.Bitmap.forDrawing(options: Options): android.graphics.Bitmap {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return this
    if (options.config != android.graphics.Bitmap.Config.HARDWARE || config == android.graphics.Bitmap.Config.HARDWARE) return this
    val hardware = runCatching { copy(android.graphics.Bitmap.Config.HARDWARE, false) }.getOrNull() ?: return this
    recycle()
    return hardware
}

/** Library thumbnails point at the real saved file's MediaStore Uri. Loading that through Coil's
 * normal path decodes the full-resolution photo — or, for a video, extracts a frame with
 * MediaMetadataRetriever — for every tile that scrolls into view, which is what made scrolling
 * the Library stutter while thumbnails were loading (reported live). ContentResolver.loadThumbnail
 * (Android 10+) returns the system's own cached, already-downscaled thumbnail at the size the tile
 * actually needs, for images and videos alike. Returning null on any failure hands the request
 * back to the normal fetch/decode path, so this can only make a thumbnail faster, never missing. */
private class MediaStoreThumbnailFetcher(
    private val uri: Uri,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        // Thumbnail-sized requests only: full-screen requests use the original media.
        val width = options.size.width.pxOrElse { return null }
        val height = options.size.height.pxOrElse { return null }
        if (width <= 0 || height <= 0 || width > MAX_PX || height > MAX_PX) return null
        val resolver = options.context.contentResolver
        val bitmap = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.loadThumbnail(uri, android.util.Size(width, height), null)
            } else {
                // Android 7–9 lack loadThumbnail(); use MediaStore's cached thumbnail tables
                // instead of decoding the full-resolution file while the Library scrolls.
                val mediaId = android.content.ContentUris.parseId(uri)
                when {
                    resolver.getType(uri)?.startsWith("image/") == true -> {
                        @Suppress("DEPRECATION")
                        MediaStore.Images.Thumbnails.getThumbnail(
                            resolver, mediaId, MediaStore.Images.Thumbnails.MINI_KIND, null,
                        )
                    }
                    resolver.getType(uri)?.startsWith("video/") == true -> {
                        @Suppress("DEPRECATION")
                        MediaStore.Video.Thumbnails.getThumbnail(
                            resolver, mediaId, MediaStore.Video.Thumbnails.MINI_KIND, null,
                        )
                    }
                    else -> null
                }
            }
        }.getOrNull() ?: return null
        return DrawableResult(
            drawable = bitmap.forDrawing(options).toDrawable(options.context.resources),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == "content" && data.authority == MediaStore.AUTHORITY &&
                options.parameters.value<Boolean>(AppImageLoader.PARAM_VIDEO_FRAME) != true
            ) {
                MediaStoreThumbnailFetcher(data, options)
            } else {
                null
            }
    }

    private companion object {
        // A thumbnail, not a full-screen image — anything larger goes through the normal path.
        const val MAX_PX = 1024
    }
}

/**
 * A song's cover, for a Library or Home thumbnail. [storedArt] is the cover the download pulled out
 * of the file (MediaStoreHelper.extractAudioArtworkUri) — kept in the app's cache, so Android can
 * clear it (Settings > Storage > Clear cache, or when space runs low) — and [audioUri] the song.
 */
@androidx.compose.runtime.Immutable
data class AudioCover(val audioUri: String?, val storedArt: String?)

/** The memory-cache key a download's Library/Home thumbnail is kept under. The media viewer shows
 * it at once as the placeholder for the download's first page (whose id is the download's) while
 * the full picture, the video's first frame, or the song's cover loads. By id, not file: a post's
 * first page isn't always the very file its thumbnail was made from. */
fun thumbnailCacheKey(downloadId: String): String = "thumb:$downloadId"

/** The memory-cache key a viewer page's filmstrip preview is kept under: the stand-in for any
 * page with no Library thumbnail of its own (a carousel's later files), so a page jumped to from
 * the strip shows its picture at once, softly, instead of black while the full one decodes. */
fun filmstripCacheKey(itemId: String): String = "strip:$itemId"

/** [thumbnailCacheKey] if that's in memory, else [filmstripCacheKey] if that is: the page's
 * placeholder. Null if neither. */
fun viewerPlaceholderKey(context: android.content.Context, itemId: String): String? {
    val cache = coil.Coil.imageLoader(context).memoryCache ?: return null
    return listOf(thumbnailCacheKey(itemId), filmstripCacheKey(itemId))
        .firstOrNull { cache[coil.memory.MemoryCache.Key(it)] != null }
}

/** What a download's thumbnail loads: its cover for a song (an AudioCover), else thumbnailPath. */
fun com.comfort.app.data.DownloadEntity.thumbnailModel(): Any? =
    if (isAudio) {
        // mediaUri is set only when a cover was pulled out; without one, thumbnailPath is the song.
        AudioCover(audioUri = mediaUri ?: thumbnailPath, storedArt = thumbnailPath.takeIf { mediaUri != null })
    } else {
        thumbnailPath
    }

/** The cover pulled out when the song was saved; failing that (cleared, or never there), the
 * system's thumbnail for the song (its embedded cover), then the embedded cover read directly.
 * No cover at all is an error, so the tile shows its music-note placeholder. */
private class AudioCoverFetcher(
    private val data: AudioCover,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val context = options.context
        val resolver = context.contentResolver
        data.storedArt?.let { art ->
            val stream = runCatching { resolver.openInputStream(Uri.parse(art)) }.getOrNull()
            if (stream != null) {
                return coil.fetch.SourceResult(
                    source = coil.decode.ImageSource(stream.source().buffer(), context),
                    mimeType = null,
                    dataSource = DataSource.DISK,
                )
            }
        }
        val audio = data.audioUri?.let(Uri::parse) ?: throw java.io.IOException("no song")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && audio.authority == MediaStore.AUTHORITY) {
            val width = options.size.width.pxOrElse { 512 }.coerceIn(1, 1024)
            val height = options.size.height.pxOrElse { 512 }.coerceIn(1, 1024)
            val bitmap = runCatching { resolver.loadThumbnail(audio, android.util.Size(width, height), null) }.getOrNull()
            if (bitmap != null) {
                return DrawableResult(bitmap.forDrawing(options).toDrawable(context.resources), isSampled = true, dataSource = DataSource.DISK)
            }
        }
        val embedded = android.media.MediaMetadataRetriever().let { retriever ->
            try {
                // On Android 9, resolve the exact MediaStore row to its path before reading
                // embedded artwork; the URI-based retriever can return a previous playlist row.
                val sourcePath = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                    audio.scheme == "content" && audio.authority == MediaStore.AUTHORITY
                ) {
                    runCatching {
                        resolver.query(audio, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null }
                    }.getOrNull()
                } else null
                if (sourcePath != null) retriever.setDataSource(sourcePath) else retriever.setDataSource(context, audio)
                retriever.embeddedPicture
            } catch (e: Exception) {
                null
            } finally {
                retriever.release()
            }
        } ?: throw java.io.IOException("no cover")
        return coil.fetch.SourceResult(
            source = coil.decode.ImageSource(okio.Buffer().write(embedded), context),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    class Factory : Fetcher.Factory<AudioCover> {
        override fun create(data: AudioCover, options: Options, imageLoader: ImageLoader): Fetcher =
            AudioCoverFetcher(data, options)
    }

    /** Lets the memory cache keep covers (a custom type has no cache key otherwise). */
    class Keyer : coil.key.Keyer<AudioCover> {
        override fun key(data: AudioCover, options: Options): String = "audio-cover:${data.audioUri}|${data.storedArt}"
    }
}

/** [inner] for viewer-sized requests (Size.ORIGINAL or larger than thumbnail MAX_PX) only;
 * small thumbnails (filmstrip, Library tiles, minimap) go on to Coil's still decoder. */
internal fun shouldAnimateRequest(size: coil.size.Size): Boolean {
    if (size == coil.size.Size.ORIGINAL) return true
    val w = size.width.pxOrElse { Int.MAX_VALUE }
    val h = size.height.pxOrElse { Int.MAX_VALUE }
    return w > 1024 || h > 1024
}

private class FullSizeOnly(private val inner: coil.decode.Decoder.Factory) : coil.decode.Decoder.Factory {
    override fun create(result: coil.fetch.SourceResult, options: Options, imageLoader: ImageLoader): coil.decode.Decoder? =
        if (shouldAnimateRequest(options.size)) inner.create(result, options, imageLoader) else null
}
