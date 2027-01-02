@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.comic

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.composed
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import android.content.Context
import androidx.compose.ui.res.vectorResource
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.input.key.type
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.Options
import coil.size.Dimension
import coil.size.Size
import com.comfort.app.R
import com.comfort.app.theme.HeaderFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.File
import java.util.zip.ZipFile

/** A comic to read: its .cbz ([uri]) and what to call it. */
@androidx.compose.runtime.Immutable
data class ComicRequest(val uri: Uri, val title: String)

/** The comic open in the reader, over everything (MainActivity draws it): from the Library, or a
 * .cbz opened with Comfort from another app. */
object ComicReaderRequest {
    var request by mutableStateOf<ComicRequest?>(null)
}

/** Hosts [ComicReader] with smooth enter/exit transitions and interactive predictive back support,
 * keeping the comic mounted until its closing animation completes. */
@Composable
fun ComicReaderHost() {
    val context = LocalContext.current
    val active = ComicReaderRequest.request
    val vaultUnlocked by com.comfort.app.data.PrivateVault.unlocked.collectAsState()
    var shown by remember { mutableStateOf<ComicRequest?>(null) }
    var closing by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    val enterProgress = remember { Animatable(0f) }
    val backProgress = remember { Animatable(0f) }
    var backFromRight by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(active) {
        if (active != null) {
            shown = active
            closing = false
            settingsOpen = false
            backProgress.snapTo(0f)
            enterProgress.snapTo(0f)
            enterProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
            )
        } else if (shown != null) {
            val lockedPrivate = !com.comfort.app.data.PrivateVault.unlocked.value &&
                com.comfort.app.data.PrivateVault.isPrivateUri(context, shown!!.uri)
            if (lockedPrivate) {
                enterProgress.snapTo(0f)
                backProgress.snapTo(0f)
                shown = null
                closing = false
            } else if (!closing) {
                closing = true
                enterProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                )
                backProgress.snapTo(0f)
                shown = null
                closing = false
            }
        }
    }

    // Separate from open/close animation so vault auto-lock drops locked private comics immediately
    // without cancelling a non-private comic's close animation.
    LaunchedEffect(vaultUnlocked, shown) {
        val current = shown ?: return@LaunchedEffect
        if (!vaultUnlocked && com.comfort.app.data.PrivateVault.isPrivateUri(context, current.uri)) {
            enterProgress.snapTo(0f)
            backProgress.snapTo(0f)
            shown = null
            closing = false
        }
    }

    fun requestClose() {
        if (closing || shown == null) return
        closing = true
        scope.launch {
            enterProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
            )
            backProgress.snapTo(0f)
            ComicReaderRequest.request = null
            shown = null
            closing = false
        }
    }

    val current = shown ?: return
    // Registered only while a comic is open so it always sits above MainScreen's tabBack/queueBack
    // in OnBackPressedDispatcher. Stays enabled while closing so a rapid second swipe can't leak
    // through and pop Library back to Home.
    PredictiveBackHandler(enabled = !settingsOpen) { progressFlow ->
        try {
            progressFlow.collect { event ->
                if (!closing) {
                    backFromRight = event.swipeEdge == BackEventCompat.EDGE_RIGHT
                    backProgress.snapTo(event.progress.coerceIn(0f, 1f))
                }
            }
            requestClose()
        } catch (_: kotlinx.coroutines.CancellationException) {
            if (!closing) {
                backProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
                )
            }
        }
    }

    val density = LocalDensity.current
    val enter = enterProgress.value.coerceIn(0f, 1f)
    val back = backProgress.value.coerceIn(0f, 1f)
    val isTransitioning = enter < 0.999f || back > 0.001f

    Box(modifier = Modifier.fillMaxSize()) {
        // Soft backdrop scrim behind the reader during enter/exit and predictive back.
        if (isTransitioning) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = (0.55f * enter * (1f - back * 0.5f)).coerceIn(0f, 1f))),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val enterScale = 0.94f + 0.06f * enter
                    val backScale = 1f - 0.12f * back
                    val scale = enterScale * backScale
                    scaleX = scale
                    scaleY = scale
                    translationY = with(density) { ((1f - enter) * 24.dp.toPx()) }
                    val dir = if (backFromRight) -1f else 1f
                    translationX = with(density) { (back * 24.dp.toPx() * dir) }
                    alpha = enter
                    if (isTransitioning) {
                        val radius = ((1f - enter) * 24f + back * 28f).coerceAtMost(32f)
                        shape = RoundedCornerShape(radius.dp)
                        clip = true
                    }
                },
        ) {
            key(current) {
                ComicReader(
                    request = current,
                    onClose = ::requestClose,
                    handleBack = false,
                    onSettingsOpenChange = { settingsOpen = it },
                )
            }
        }
    }
}

/** Ref-counted LRU pool of open [ZipFile] handles so Coil page reads reuse the parsed central
 * directory without leaking file descriptors or closing an archive while a concurrent decode reads it. */
private object ComicZipPool {
    private const val MAX_OPEN = 4

    internal class Entry(val key: String, val zip: ZipFile) {
        var refs = 0
        var evicted = false
    }

    class Lease internal constructor(private val entry: Entry) {
        val zip: ZipFile get() = entry.zip
        private val released = java.util.concurrent.atomic.AtomicBoolean(false)
        fun release() {
            if (!released.compareAndSet(false, true)) return
            releaseEntry(entry)
        }
    }

    private val lock = Any()
    private val cache = LinkedHashMap<String, Entry>(8, 0.75f, true)

    fun acquire(file: File): Lease {
        val key = file.absolutePath
        synchronized(lock) {
            val existing = cache[key]
            if (existing != null && !existing.evicted) {
                existing.refs++
                return Lease(existing)
            }
        }
        val opened = ZipFile(file)
        var duplicateToClose: ZipFile? = null
        var evictedToClose: ZipFile? = null
        val lease = synchronized(lock) {
            val existing = cache[key]
            val entry = if (existing != null && !existing.evicted) {
                duplicateToClose = opened
                existing
            } else {
                val created = Entry(key, opened)
                cache[key] = created
                if (cache.size > MAX_OPEN) {
                    val it = cache.entries.iterator()
                    if (it.hasNext()) {
                        val eldest = it.next().value
                        if (eldest !== created) {
                            it.remove()
                            eldest.evicted = true
                            if (eldest.refs == 0) evictedToClose = eldest.zip
                        }
                    }
                }
                created
            }
            entry.refs++
            Lease(entry)
        }
        duplicateToClose?.let { runCatching { it.close() } }
        evictedToClose?.let { runCatching { it.close() } }
        return lease
    }

    private fun releaseEntry(entry: Entry) {
        val toClose = synchronized(lock) {
            entry.refs = (entry.refs - 1).coerceAtLeast(0)
            if (entry.evicted && entry.refs == 0) entry.zip else null
        }
        if (toClose != null) runCatching { toClose.close() }
    }

    fun evict(file: File) {
        val toClose = synchronized(lock) {
            val e = cache.remove(file.absolutePath) ?: return@synchronized null
            e.evicted = true
            if (e.refs == 0) e.zip else null
        }
        if (toClose != null) runCatching { toClose.close() }
    }

    fun evictPrefix(prefix: String) {
        val toClose = synchronized(lock) {
            val matching = cache.keys.filter { it.startsWith(prefix) }
            matching.mapNotNull { key ->
                val e = cache.remove(key) ?: return@mapNotNull null
                e.evicted = true
                if (e.refs == 0) e.zip else null
            }
        }
        toClose.forEach { runCatching { it.close() } }
    }
}

/** Closes any pooled open handles to Private Vault comic archives (e.g. on vault auto-lock). */
internal fun evictPrivateComicArchives(context: Context) {
    ComicZipPool.evictPrefix(com.comfort.app.data.PrivateVault.dir(context).absolutePath + File.separator)
}

/** One page of a comic, for Coil: [entry] inside the archive copied to [file]. */
@androidx.compose.runtime.Immutable
data class ComicPage(val file: File, val entry: String)

private const val MAX_COMIC_ARCHIVE_BYTES = 512L * 1024L * 1024L
private const val MAX_COMIC_PAGE_BYTES = 80L * 1024L * 1024L
private const val MAX_COMIC_ENTRIES = 4_000

/** Coil reads a [ComicPage] straight out of its pooled archive without buffering the whole file. */
class ComicPageFetcher(private val page: ComicPage, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val lease = ComicZipPool.acquire(page.file)
        try {
            val zipEntry = lease.zip.getEntry(page.entry) ?: error("No page ${page.entry}")
            if (zipEntry.size > MAX_COMIC_PAGE_BYTES) error("Comic page exceeds size limit")
            val stream = lease.zip.getInputStream(zipEntry)
            val source = object : okio.ForwardingSource(stream.source()) {
                private var readSoFar = 0L
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    val n = super.read(sink, byteCount)
                    if (n > 0L) {
                        readSoFar += n
                        if (readSoFar > MAX_COMIC_PAGE_BYTES) {
                            throw java.io.IOException("Comic page exceeds decompressed size limit")
                        }
                    }
                    return n
                }
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        lease.release()
                    }
                }
            }.buffer()
            SourceResult(
                source = ImageSource(source, options.context),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        } catch (t: Throwable) {
            lease.release()
            throw t
        }
    }

    class Factory : Fetcher.Factory<ComicPage> {
        override fun create(data: ComicPage, options: Options, imageLoader: ImageLoader): Fetcher = ComicPageFetcher(data, options)
    }

    class PageKeyer : Keyer<ComicPage> {
        override fun key(data: ComicPage, options: Options): String =
            "comic:${data.file.name}:${data.file.length()}:${data.file.lastModified()}:${data.entry}"
    }
}

/** How the pages turn: a manga's right to left, a western comic's left to right, or a webtoon's
 * one long strip scrolled down. */
enum class ReadingMode { RIGHT_TO_LEFT, LEFT_TO_RIGHT, VERTICAL }

/** How long a double-tap zoom takes. */
private const val ZOOM_MS = 320

/** Zoom threshold above which a comic page upgrades from native screen fit to full Size.ORIGINAL. */
internal const val COMIC_FULL_RES_ZOOM_THRESHOLD = 1.25f

/** Minimum and maximum pinch-zoom scales in the comic viewer (0.5x lets users zoom out with bars). */
internal const val COMIC_MIN_ZOOM = 0.5f
internal const val COMIC_MAX_ZOOM = 5f

/** Scale threshold below which pinching is considered entering zoom-out (triggers a haptic tick). */
internal const val COMIC_ZOOM_OUT_HAPTIC_THRESHOLD = 0.99f

/** Double-tap target scale: snaps back to 100% if zoomed in or zoomed out, otherwise zooms to 2.5x. */
internal fun comicDoubleTapTargetScale(currentScale: Float): Float =
    if (kotlin.math.abs(currentScale - 1f) > 0.01f) 1f else 2.5f

/** Maximum pan offset along an axis for a given viewport size and scale (0 when at or below 100%). */
internal fun comicMaxOffset(viewportPx: Int, scale: Float): Float =
    (viewportPx * (scale - 1f) / 2f).coerceAtLeast(0f)

/** True when a pinch gesture crosses from normal/zoomed-in into zoomed-out (< 100%). */
internal fun crossedIntoZoomOut(previousScale: Float, newScale: Float): Boolean =
    previousScale >= COMIC_ZOOM_OUT_HAPTIC_THRESHOLD && newScale < COMIC_ZOOM_OUT_HAPTIC_THRESHOLD

/** Extra pinch ratio required to push past 1.0x (normal size) when arriving from the opposite side. */
internal const val COMIC_NORMAL_DETENT_RATIO = 1.22f

internal enum class ComicZoomHaptic { NONE, SNAP_NORMAL, BREAK_FREE, BOUNDARY }

internal data class ComicZoomStep(
    val scale: Float,
    val haptic: ComicZoomHaptic,
)

private fun performComicZoomHaptic(
    view: android.view.View,
    haptics: androidx.compose.ui.hapticfeedback.HapticFeedback,
    kind: ComicZoomHaptic,
) {
    when (kind) {
        ComicZoomHaptic.NONE -> Unit
        ComicZoomHaptic.SNAP_NORMAL ->
            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        ComicZoomHaptic.BREAK_FREE -> {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                view.performHapticFeedback(android.view.HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE)
            } else {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            }
        }
        ComicZoomHaptic.BOUNDARY ->
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }
}

/** Per-gesture pinch-zoom state adding a tactile detent at 1.0x when crossing from >1x down to 1x
 * or from <1x up to 1x, so the reader naturally lands on normal size before continuing past it. */
internal class ComicZoomDetent {
    private var holdDir = 0
    private var accum = 1f

    fun reset() {
        holdDir = 0
        accum = 1f
    }

    fun step(currentScale: Float, zoomChange: Float): ComicZoomStep {
        if (zoomChange == 1f) return ComicZoomStep(currentScale, ComicZoomHaptic.NONE)
        if (holdDir == -1) {
            if (zoomChange > 1f) {
                reset()
                return ComicZoomStep((1f * zoomChange).coerceIn(COMIC_MIN_ZOOM, COMIC_MAX_ZOOM), ComicZoomHaptic.NONE)
            }
            accum *= zoomChange
            val threshold = 1f / COMIC_NORMAL_DETENT_RATIO
            if (accum <= threshold) {
                val overflow = accum / threshold
                reset()
                return ComicZoomStep((1f * overflow).coerceIn(COMIC_MIN_ZOOM, COMIC_MAX_ZOOM), ComicZoomHaptic.BREAK_FREE)
            }
            return ComicZoomStep(1f, ComicZoomHaptic.NONE)
        }
        if (holdDir == 1) {
            if (zoomChange < 1f) {
                reset()
                return ComicZoomStep((1f * zoomChange).coerceIn(COMIC_MIN_ZOOM, COMIC_MAX_ZOOM), ComicZoomHaptic.NONE)
            }
            accum *= zoomChange
            if (accum >= COMIC_NORMAL_DETENT_RATIO) {
                val overflow = accum / COMIC_NORMAL_DETENT_RATIO
                reset()
                return ComicZoomStep((1f * overflow).coerceIn(COMIC_MIN_ZOOM, COMIC_MAX_ZOOM), ComicZoomHaptic.BREAK_FREE)
            }
            return ComicZoomStep(1f, ComicZoomHaptic.NONE)
        }

        val candidate = (currentScale * zoomChange).coerceIn(COMIC_MIN_ZOOM, COMIC_MAX_ZOOM)
        if (currentScale > 1.001f && candidate <= 1f) {
            holdDir = -1
            accum = candidate
            val threshold = 1f / COMIC_NORMAL_DETENT_RATIO
            if (accum <= threshold) {
                val overflow = accum / threshold
                reset()
                return ComicZoomStep((1f * overflow).coerceIn(COMIC_MIN_ZOOM, COMIC_MAX_ZOOM), ComicZoomHaptic.BREAK_FREE)
            }
            return ComicZoomStep(1f, ComicZoomHaptic.SNAP_NORMAL)
        }
        if (currentScale < 0.999f && candidate >= 1f) {
            holdDir = 1
            accum = candidate
            if (accum >= COMIC_NORMAL_DETENT_RATIO) {
                val overflow = accum / COMIC_NORMAL_DETENT_RATIO
                reset()
                return ComicZoomStep((1f * overflow).coerceIn(COMIC_MIN_ZOOM, COMIC_MAX_ZOOM), ComicZoomHaptic.BREAK_FREE)
            }
            return ComicZoomStep(1f, ComicZoomHaptic.SNAP_NORMAL)
        }
        val hitMin = currentScale > COMIC_MIN_ZOOM + 0.001f && candidate <= COMIC_MIN_ZOOM + 0.001f
        val hitMax = currentScale < COMIC_MAX_ZOOM - 0.001f && candidate >= COMIC_MAX_ZOOM - 0.001f
        val haptic = when {
            crossedIntoZoomOut(currentScale, candidate) -> ComicZoomHaptic.SNAP_NORMAL
            hitMin || hitMax -> ComicZoomHaptic.BOUNDARY
            else -> ComicZoomHaptic.NONE
        }
        return ComicZoomStep(candidate, haptic)
    }
}

/** Horizontal padding on each side of the vertical comic strip for [scale]: equals [baseMargin]
 * at 100% or zoomed in, and widens symmetrically when zoomed out (< 100%) so only left/right bars
 * appear while the strip fills the full screen height. */
internal fun verticalZoomOutHorizontalPadding(viewportWidth: Float, baseMargin: Float, scale: Float): Float {
    val contentWidth = (viewportWidth - baseMargin * 2f).coerceAtLeast(0f)
    val effectiveWidth = contentWidth * scale.coerceIn(COMIC_MIN_ZOOM, 1f)
    return ((viewportWidth - effectiveWidth) / 2f).coerceAtLeast(baseMargin)
}

/** Maps a vertical-mode [LazyColumn] position (where index `0` is the Starting card, `1..totalPages`
 * are comic pages, and `totalPages + 1` is the Ending card) to a 0-based comic page index in
 * `0 until totalPages`, excluding both boundary cards from `N` and clamping to `0` (`1 / N`) at the
 * start and `totalPages - 1` (`N / N`) at the bottom/end. */
internal fun verticalComicPageIndex(firstVisibleIndex: Int, atBottom: Boolean, totalPages: Int): Int {
    if (totalPages <= 0) return 0
    if (atBottom) return totalPages - 1
    return (firstVisibleIndex - 1).coerceIn(0, totalPages - 1)
}

/** Asymptotic rubber-band displacement for vertical comic overscroll (bounce-only, no action). */
internal fun rubberBandDisplacement(rawPullPx: Float, maxDisplacementPx: Float): Float {
    if (rawPullPx == 0f || maxDisplacementPx <= 0f) return 0f
    val absPull = kotlin.math.abs(rawPullPx)
    val displaced = maxDisplacementPx * (1f - 1f / (1f + absPull / (maxDisplacementPx * 1.6f)))
    return if (rawPullPx >= 0f) displaced else -displaced
}

/** Builds a Coil [ImageRequest] for a comic page:
 * - In vertical (webtoon) mode at 1x, requests exact rendered pixel width with [Dimension.Undefined]
 *   height so tall vertical strips are never squashed down to the screen height and stretched back up.
 * - In paged modes at 1x, requests the native screen longest edge ([displayMaxPx]).
 * - When [loadFullRes] is true (zoomed in past [COMIC_FULL_RES_ZOOM_THRESHOLD] or Original scale),
 *   upgrades seamlessly to [Size.ORIGINAL] using the 1x cache entry as a zero-flicker placeholder. */
internal fun buildComicPageRequest(
    context: Context,
    page: ComicPage,
    fitWidthPx: Int,
    displayMaxPx: Int,
    isVertical: Boolean,
    loadFullRes: Boolean,
): ImageRequest {
    val baseKey = "comic:${page.file.name}:${page.file.length()}:${page.file.lastModified()}:${page.entry}"
    val fitKey = if (isVertical) "comic-vfit:$fitWidthPx:$baseKey" else "comic-pfit:$displayMaxPx:$baseKey"
    val origKey = "comic-orig:$baseKey"
    return ImageRequest.Builder(context)
        .data(page)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .crossfade(false)
        .apply {
            if (loadFullRes) {
                // Cap full-res zoom edge to stay within GPU texture & RAM limits on tall strips / large scans.
                if (isVertical) {
                    size(Size(Dimension.Pixels(minOf((fitWidthPx * 2).coerceAtLeast(2160), 4096)), Dimension.Undefined))
                } else {
                    size(4096)
                }
                memoryCacheKey(origKey)
                placeholderMemoryCacheKey(fitKey)
            } else {
                if (isVertical) {
                    size(Size(Dimension.Pixels(fitWidthPx.coerceAtLeast(360)), Dimension.Undefined))
                } else {
                    size(displayMaxPx.coerceAtLeast(1080))
                }
                memoryCacheKey(fitKey)
            }
        }
        .build()
}

private const val PREFS = "comic_reader"
private val IMAGE = Regex("""\.(jpe?g|png|webp|gif|avif|bmp)$""", RegexOption.IGNORE_CASE)

private data class ComicArchive(
    val file: File,
    val pages: List<String>,
)

/** The archive copied into the app's cache (once per comic) so pages can be read from it at random,
 * and its pages in reading order ("2.jpg" before "10.jpg"). Bounds for vertical mode are loaded
 * lazily only when [ReadingMode.VERTICAL] is active so paged reading opens instantaneously. */
private suspend fun openComic(context: Context, uri: Uri): ComicArchive = withContext(Dispatchers.IO) {
    // Private comics stay inside PrivateVault: open directly instead of copying into cacheDir/comics.
    val privateFile = com.comfort.app.data.PrivateVault.fileFor(context, uri)?.takeIf { it.isFile && it.length() > 0L }
    val file = if (privateFile != null) {
        privateFile
    } else {
        val dir = File(context.cacheDir, "comics").apply { mkdirs() }
        // Clean up any leftover .tmp files from an interrupted earlier copy.
        dir.listFiles { f -> f.isFile && f.name.endsWith(".tmp") }?.forEach { it.delete() }
        val meta = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.SIZE, android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val s = if (!c.isNull(0)) c.getLong(0) else -1L
                    val m = if (c.columnCount > 1 && !c.isNull(1)) c.getLong(1) else -1L
                    "$s:$m"
                } else ""
            }
        }.getOrNull().orEmpty()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${uri}|$meta".toByteArray())
            .take(12)
            .joinToString("") { "%02x".format(it) }
        val cached = File(dir, "$digest.cbz")
        if (!cached.isFile || cached.length() == 0L) {
            val tmp = File(dir, "${cached.name}.${System.nanoTime()}.tmp")
            try {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            copied += n
                            if (copied > MAX_COMIC_ARCHIVE_BYTES) {
                                throw java.io.IOException("Comic archive exceeds 512 MB limit")
                            }
                            out.write(buf, 0, n)
                        }
                    }
                }
                ComicZipPool.evict(cached)
                if (!tmp.renameTo(cached)) {
                    tmp.copyTo(cached, overwrite = true)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }
        // A few comics kept, not every one ever read.
        dir.listFiles()?.filter { it.name.endsWith(".cbz") && it != cached }?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach {
            ComicZipPool.evict(it)
            it.delete()
        }
        cached.setLastModified(System.currentTimeMillis())
        cached
    }
    val lease = ComicZipPool.acquire(file)
    val names = try {
        lease.zip.entries().asSequence()
            .take(MAX_COMIC_ENTRIES)
            .filter { !it.isDirectory && IMAGE.containsMatchIn(it.name) && !it.name.startsWith("__MACOSX") }
            .map { it.name }
            .toList()
    } finally {
        lease.release()
    }
    ComicArchive(file, sortNatural(names))
}

/** Reads image bounds from the pooled archive for vertical-mode layout sizing. */
private suspend fun loadComicAspectRatios(file: File, pages: List<String>): Map<String, Float> = withContext(Dispatchers.IO) {
    val aspectRatios = HashMap<String, Float>(pages.size)
    val lease = ComicZipPool.acquire(file)
    try {
        val boundsOpts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        for (name in pages) {
            val entry = lease.zip.getEntry(name) ?: continue
            runCatching {
                boundsOpts.outWidth = 0
                boundsOpts.outHeight = 0
                lease.zip.getInputStream(entry).use { android.graphics.BitmapFactory.decodeStream(it, null, boundsOpts) }
                if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
                    aspectRatios[name] = (boundsOpts.outWidth.toFloat() / boundsOpts.outHeight.toFloat()).coerceIn(0.1f, 5f)
                }
            }
        }
    } finally {
        lease.release()
    }
    aspectRatios
}

/** "page2" before "page10": numbers compared as numbers, pre-tokenized once per string in O(N). */
private val NATURAL_PARTS = Regex("""\d+|\D+""")

private sealed interface NaturalToken {
    class Num(val value: java.math.BigInteger) : NaturalToken
    class Text(val value: String) : NaturalToken
}

private fun sortNatural(names: List<String>): List<String> {
    if (names.size <= 1) return names
    val keyed = names.map { name ->
        val tokens = NATURAL_PARTS.findAll(name.lowercase()).map { m ->
            val s = m.value
            if (s[0].isDigit()) NaturalToken.Num(s.toBigInteger()) else NaturalToken.Text(s)
        }.toList()
        name to tokens
    }
    return keyed.sortedWith { (_, x), (_, y) ->
        val n = minOf(x.size, y.size)
        for (i in 0 until n) {
            val p = x[i]
            val q = y[i]
            val c = when {
                p is NaturalToken.Num && q is NaturalToken.Num -> p.value.compareTo(q.value)
                p is NaturalToken.Text && q is NaturalToken.Text -> p.value.compareTo(q.value)
                p is NaturalToken.Num && q is NaturalToken.Text -> p.value.toString().compareTo(q.value)
                p is NaturalToken.Text && q is NaturalToken.Num -> p.value.compareTo(q.value.toString())
                else -> 0
            }
            if (c != 0) return@sortedWith c
        }
        x.size - y.size
    }.map { it.first }
}

/**
 * The comic reader: a .cbz's pages, full screen. Right to left (manga, the default), left to right,
 * or one long vertical strip (webtoons), picked from the top bar and remembered. Pinch or
 * double-tap a page to zoom, a tap shows and hides the bars, and the slider at the bottom jumps
 * through the pages. The page reached is kept for next time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComicReader(
    request: ComicRequest,
    onClose: () -> Unit,
    handleBack: Boolean = true,
    onSettingsOpenChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    // The reader's settings (ComicReaderSettings), changed from its sheet and kept.
    var settings by remember { mutableStateOf(ReaderSettings.load(context)) }
    fun update(new: ReaderSettings) { settings = new; new.save(context) }
    val mode = settings.mode
    var settingsOpen by remember { mutableStateOf(false) }
    LaunchedEffect(settingsOpen) { onSettingsOpenChange(settingsOpen) }
    var bars by remember { mutableStateOf(true) }
    ReaderWindow(settings, bars)
    var failed by remember { mutableStateOf(false) }
    val comic by produceState<ComicArchive?>(null, request.uri) {
        value = runCatching { openComic(context, request.uri) }.onFailure { failed = true }.getOrNull()
    }
    val keySuffix = if (com.comfort.app.data.PrivateVault.isPrivateUri(context, request.uri)) {
        "private:${request.uri.toString().hashCode().toUInt()}"
    } else {
        request.uri.toString()
    }
    val progressKey = "page:$keySuffix"
    val verticalIndexKey = "vindex:$keySuffix"
    val verticalOffsetKey = "voffset:$keySuffix"
    if (handleBack) {
        BackHandler(onBack = onClose)
    }

    // Volume keys turn pages (when on): handled by whichever mode is showing.
    var volumeStep by remember { mutableStateOf<((Int) -> Unit)?>(null) }
    // Through KeySink: the reader taking focus itself scrolled the Library when it closed.
    com.comfort.app.ui.main.KeySink.Keys { e ->
        if (!settings.volumeKeys) return@Keys false
        val step = when (e.nativeKeyEvent.keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            android.view.KeyEvent.KEYCODE_VOLUME_UP -> -1
            else -> return@Keys false
        }
        if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) volumeStep?.invoke(step)
        true
    }
    Box(
        Modifier.fillMaxSize().background(settings.background.color),
    ) {
        val loaded = comic
        when {
            failed -> Text(stringResource(R.string.comic_cant_open), color = Color.White, modifier = Modifier.align(Alignment.Center).padding(24.dp))
            loaded == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            loaded.pages.isEmpty() -> Text(stringResource(R.string.comic_no_pages), color = Color.White, modifier = Modifier.align(Alignment.Center))
            else -> {
                val file = loaded.file
                val pages = loaded.pages
                var aspectRatios by remember(file) { mutableStateOf<Map<String, Float>>(emptyMap()) }
                LaunchedEffect(file, mode) {
                    if (mode == ReadingMode.VERTICAL && aspectRatios.isEmpty()) {
                        aspectRatios = loadComicAspectRatios(file, pages)
                    }
                }
                val start = remember(progressKey, pages.size) { prefs.getInt(progressKey, 0).coerceIn(0, pages.lastIndex) }
                var current by remember { mutableIntStateOf(start) }
                LaunchedEffect(current) { prefs.edit().putInt(progressKey, current).apply() }
                val scope = rememberCoroutineScope()
                val displayMaxPx = remember(context) {
                    val dm = context.resources.displayMetrics
                    maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1080)
                }
                if (mode == ReadingMode.VERTICAL) {
                    // Index 0 is the compact Starting card (so opening at page 1 starts with it at
                    // the top and page 1 visible below); resuming restores the exact saved vertical
                    // item index and pixel offset (including partway down Page 1 or a tall strip).
                    val savedVerticalIndex = remember(verticalIndexKey) { prefs.getInt(verticalIndexKey, -1) }
                    val savedVerticalOffset = remember(verticalOffsetKey) { prefs.getInt(verticalOffsetKey, 0).coerceAtLeast(0) }
                    val initialItemIndex = when {
                        savedVerticalIndex >= 0 -> savedVerticalIndex.coerceIn(0, pages.size + 1)
                        start == 0 -> 0
                        else -> start + 1
                    }
                    val initialItemOffset = if (savedVerticalIndex >= 0) savedVerticalOffset else 0
                    val listState = rememberLazyListState(
                        initialFirstVisibleItemIndex = initialItemIndex,
                        initialFirstVisibleItemScrollOffset = initialItemOffset,
                    )
                    DisposableEffect(listState, verticalIndexKey, verticalOffsetKey) {
                        onDispose {
                            prefs.edit()
                                .putInt(verticalIndexKey, listState.firstVisibleItemIndex)
                                .putInt(verticalOffsetKey, listState.firstVisibleItemScrollOffset)
                                .apply()
                        }
                    }
                    LaunchedEffect(listState, verticalIndexKey, verticalOffsetKey) {
                        snapshotFlow {
                            listState.isScrollInProgress to (listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
                        }.collect { (scrolling, pos) ->
                            if (!scrolling) {
                                prefs.edit()
                                    .putInt(verticalIndexKey, pos.first)
                                    .putInt(verticalOffsetKey, pos.second)
                                    .apply()
                            }
                        }
                    }
                    val webtoonScale = remember { mutableFloatStateOf(1f) }
                    val rubberBandRawPull = remember { Animatable(0f) }
                    var scrubJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                    LaunchedEffect(listState, pages.size) {
                        snapshotFlow {
                            val info = listState.layoutInfo
                            val atBottom = !listState.canScrollForward &&
                                info.visibleItemsInfo.any { it.index >= pages.size }
                            verticalComicPageIndex(
                                firstVisibleIndex = listState.firstVisibleItemIndex,
                                atBottom = atBottom,
                                totalPages = pages.size,
                            )
                        }.collect { current = it }
                    }
                    volumeStep = { step -> scope.launch { listState.animateScrollBy(step * listState.layoutInfo.viewportSize.height * 0.85f) } }
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                    val margin = maxWidth * (settings.sidePadding / 100f)
                    val horizontalPadding by remember(maxWidth, margin) {
                        derivedStateOf {
                            verticalZoomOutHorizontalPadding(
                                viewportWidth = maxWidth.value,
                                baseMargin = margin.value,
                                scale = webtoonScale.floatValue,
                            ).dp
                        }
                    }
                    val density = LocalDensity.current
                    val maxBouncePx = remember(density) { with(density) { 96.dp.toPx() } }
                    val fitWidthPx = remember(maxWidth, margin, density) {
                        with(density) { (maxWidth - margin * 2).roundToPx() }.coerceAtLeast(360)
                    }
                    // Keep the exposed rubber-band overscroll gap pure black behind the strip
                    // (matching the Starting/Ending cards without bleeding into the side bars).
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val bounceY = rubberBandDisplacement(rubberBandRawPull.value, maxBouncePx)
                                val padPx = horizontalPadding.toPx()
                                val stripWidth = (size.width - padPx * 2f).coerceAtLeast(0f)
                                if (bounceY > 0f) {
                                    drawRect(
                                        color = Color.Black,
                                        topLeft = Offset(padPx, 0f),
                                        size = androidx.compose.ui.geometry.Size(stripWidth, bounceY + 12f),
                                    )
                                } else if (bounceY < 0f) {
                                    drawRect(
                                        color = Color.Black,
                                        topLeft = Offset(padPx, size.height + bounceY - 12f),
                                        size = androidx.compose.ui.geometry.Size(stripWidth, -bounceY + 12f),
                                    )
                                }
                            },
                    ) {
                    val bounceConnection = remember(scope, maxBouncePx) {
                        object : NestedScrollConnection {
                            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                if (source != NestedScrollSource.UserInput || webtoonScale.floatValue > 1.01f) return Offset.Zero
                                val currentPull = rubberBandRawPull.value
                                // Pulling back toward neutral while overscrolled consumes delta first.
                                if (currentPull != 0f && (currentPull > 0f) != (available.y > 0f)) {
                                    val next = if (currentPull > 0f) {
                                        (currentPull + available.y).coerceAtLeast(0f)
                                    } else {
                                        (currentPull + available.y).coerceAtMost(0f)
                                    }
                                    val consumedY = next - currentPull
                                    scope.launch { rubberBandRawPull.snapTo(next) }
                                    return Offset(0f, consumedY)
                                }
                                return Offset.Zero
                            }

                            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                                if (source != NestedScrollSource.UserInput || webtoonScale.floatValue > 1.01f) return Offset.Zero
                                if (available.y != 0f) {
                                    val next = (rubberBandRawPull.value + available.y)
                                        .coerceIn(-maxBouncePx * 6f, maxBouncePx * 6f)
                                    scope.launch { rubberBandRawPull.snapTo(next) }
                                    return Offset(0f, available.y)
                                }
                                return Offset.Zero
                            }

                            override suspend fun onPreFling(available: Velocity): Velocity {
                                val pulled = rubberBandRawPull.value
                                if (pulled != 0f) {
                                    scope.launch {
                                        rubberBandRawPull.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                    }
                                    return Velocity(0f, available.y)
                                }
                                return Velocity.Zero
                            }

                            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                                if (rubberBandRawPull.value != 0f) {
                                    scope.launch {
                                        rubberBandRawPull.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                    }
                                }
                                return Velocity.Zero
                            }
                        }
                    }
                    LaunchedEffect(file, pages, current, fitWidthPx) {
                        val loader = Coil.imageLoader(context)
                        for (idx in listOf(current - 1, current + 1, current + 2)) {
                            if (idx in pages.indices) {
                                loader.enqueue(
                                    buildComicPageRequest(
                                        context = context,
                                        page = ComicPage(file, pages[idx]),
                                        fitWidthPx = fitWidthPx,
                                        displayMaxPx = displayMaxPx,
                                        isVertical = true,
                                        loadFullRes = false,
                                    ),
                                )
                            }
                        }
                    }
                    LazyColumn(
                        state = listState,
                        overscrollEffect = null,
                        contentPadding = PaddingValues(horizontal = horizontalPadding),
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(bounceConnection)
                            .webtoonZoom(
                                listState = listState,
                                scaleState = webtoonScale,
                                extraTranslationY = { rubberBandDisplacement(rubberBandRawPull.value, maxBouncePx) },
                                onTap = { bars = !bars },
                            ),
                    ) {
                        item(key = "comic-start-card", contentType = "boundary") {
                            VerticalBoundaryCard(isStart = true)
                        }
                        items(pages.size, key = { "page-$it-${pages[it]}" }, contentType = { "page" }) { i ->
                            val page = remember(file, pages[i]) { ComicPage(file, pages[i]) }
                            var loadFullRes by remember(file, pages[i]) { mutableStateOf(webtoonScale.floatValue > COMIC_FULL_RES_ZOOM_THRESHOLD) }
                            LaunchedEffect(file, pages[i]) {
                                snapshotFlow { webtoonScale.floatValue }.collectLatest { s ->
                                    if (!loadFullRes && s > COMIC_FULL_RES_ZOOM_THRESHOLD) {
                                        loadFullRes = true
                                    } else if (loadFullRes && s <= 1.05f) {
                                        kotlinx.coroutines.delay(600)
                                        loadFullRes = false
                                    }
                                }
                            }
                            val pageRequest = remember(page, fitWidthPx, displayMaxPx, loadFullRes) {
                                buildComicPageRequest(
                                    context = context,
                                    page = page,
                                    fitWidthPx = fitWidthPx,
                                    displayMaxPx = displayMaxPx,
                                    isVertical = true,
                                    loadFullRes = loadFullRes,
                                )
                            }
                            val pageAspect = aspectRatios[pages[i]]
                            coil.compose.AsyncImage(
                                model = pageRequest,
                                contentDescription = null,
                                contentScale = ContentScale.FillWidth,
                                filterQuality = FilterQuality.High,
                                modifier = if (pageAspect != null) {
                                    Modifier.fillMaxWidth().aspectRatio(pageAspect)
                                } else {
                                    Modifier.fillMaxWidth().heightIn(min = 120.dp)
                                },
                            )
                        }
                        item(key = "comic-end-card", contentType = "boundary") {
                            VerticalBoundaryCard(isStart = false)
                        }
                    }
                    }
                    }
                    BottomBar(
                        current = current,
                        count = pages.size,
                        rtl = false,
                        visible = bars,
                        mode = mode,
                        onSettings = { settingsOpen = true },
                        onScrub = { value ->
                            val clamped = value.coerceIn(0f, (pages.size - 1).toFloat())
                            val page = kotlin.math.floor(clamped).toInt().coerceIn(0, pages.lastIndex)
                            val frac = (clamped - page).coerceIn(0f, 1f)
                            current = Math.round(clamped).coerceIn(0, pages.lastIndex)
                            scrubJob?.cancel()
                            scrubJob = scope.launch {
                                val itemIndex = page + 1
                                val visible = listState.layoutInfo.visibleItemsInfo
                                val pageHeight = visible.firstOrNull { it.index == itemIndex }?.size
                                    ?: visible.filter { it.index in 1..pages.size }
                                        .takeIf { it.isNotEmpty() }
                                        ?.let { items -> items.sumOf { it.size } / items.size }
                                    ?: 0
                                val offsetPx = if (page < pages.lastIndex) (frac * pageHeight).toInt() else 0
                                listState.scrollToItem(itemIndex, offsetPx)
                            }
                        },
                        onJump = { target ->
                            scrubJob?.cancel()
                            current = target
                            scope.launch { listState.scrollToItem(target + 1, 0) }
                        },
                    )
                } else {
                    val rtl = mode == ReadingMode.RIGHT_TO_LEFT
                    val pager = rememberPagerState(initialPage = current) { pages.size }
                    var pagedZoomOutScale by remember(request.uri) { mutableFloatStateOf(1f) }
                    var scrubJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                    LaunchedEffect(pager) {
                        snapshotFlow { pager.currentPage }.collect { page ->
                            current = page
                            prefs.edit().remove(verticalIndexKey).remove(verticalOffsetKey).apply()
                        }
                    }
                    LaunchedEffect(file, pages, current, displayMaxPx) {
                        val loader = Coil.imageLoader(context)
                        for (idx in listOf(current - 1, current + 1, current + 2)) {
                            if (idx in pages.indices) {
                                loader.enqueue(
                                    buildComicPageRequest(
                                        context = context,
                                        page = ComicPage(file, pages[idx]),
                                        fitWidthPx = displayMaxPx,
                                        displayMaxPx = displayMaxPx,
                                        isVertical = false,
                                        loadFullRes = false,
                                    ),
                                )
                            }
                        }
                    }
                    // To the next (+1) or previous (-1) page in reading order, animated or not.
                    fun turn(step: Int) {
                        val target = (pager.currentPage + step).coerceIn(0, pages.lastIndex)
                        scope.launch { if (settings.animatePages) pager.animateScrollToPage(target) else pager.scrollToPage(target) }
                    }
                    volumeStep = { turn(it) }
                    HorizontalPager(
                        state = pager,
                        reverseLayout = rtl,
                        beyondViewportPageCount = 1,
                        modifier = Modifier.fillMaxSize(),
                    ) { i ->
                        ZoomablePage(
                            page = ComicPage(file, pages[i]),
                            contentScale = settings.scale.contentScale,
                            displayMaxPx = displayMaxPx,
                            sharedZoomOutScale = pagedZoomOutScale,
                            onZoomOutScaleChange = { pagedZoomOutScale = it.coerceIn(COMIC_MIN_ZOOM, 1f) },
                            onTap = { x, width ->
                            // Tap zones: a page's left or right third turns it (on screen, which way
                            // is "next" follows the reading direction, flipped with Invert taps).
                            val third = when {
                                !settings.tapZones -> 0
                                x < width / 3f -> -1
                                x > width * 2f / 3f -> 1
                                else -> 0
                            }
                            if (third == 0) bars = !bars else {
                                val forwardOnRight = !rtl != settings.invertTaps
                                turn(if ((third == 1) == forwardOnRight) 1 else -1)
                            }
                        })
                    }
                    BottomBar(
                        current = current,
                        count = pages.size,
                        rtl = rtl,
                        visible = bars,
                        mode = mode,
                        onSettings = { settingsOpen = true },
                        onScrub = { value ->
                            val clamped = value.coerceIn(0f, (pages.size - 1).toFloat())
                            val page = Math.round(clamped).coerceIn(0, pages.lastIndex)
                            val offsetFraction = (clamped - page).coerceIn(-0.5f, 0.5f)
                            current = page
                            scrubJob?.cancel()
                            scrubJob = scope.launch { pager.scrollToPage(page, offsetFraction) }
                        },
                        onJump = { target ->
                            scrubJob?.cancel()
                            current = target
                            scope.launch { pager.scrollToPage(target, 0f) }
                        },
                    )
                }
                // Title pill, top.
                AnimatedVisibility(bars, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
                    TopBar(request.title, onClose = onClose)
                }
                // Bars hidden: the page number, small, at the bottom (Show page number).
                AnimatedVisibility(!bars && settings.showPageNumber, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                    Text(
                        "${current + 1} / ${pages.size}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = HeaderFontFamily),
                        modifier = Modifier.navigationBarsPadding().padding(bottom = 8.dp)
                            .background(Color.Black.copy(alpha = 0.5f), com.comfort.app.theme.ContinuousCapsuleShape)
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }
        if (settingsOpen) ReaderSettingsSheet(settings, onChange = { update(it) }, onDismiss = { settingsOpen = false })
        if (comic == null || failed) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .windowInsetsPadding(
                        WindowInsets.displayCutout
                            .union(WindowInsets.statusBarsIgnoringVisibility)
                            .only(WindowInsetsSides.Top),
                    )
                    .padding(12.dp),
            ) {
                Icon(
                    ImageVector.vectorResource(R.drawable.ic_undo),
                    contentDescription = stringResource(R.string.action_back),
                    tint = Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
private fun TopBar(title: String, onClose: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pillColor by animateColorAsState(
        targetValue = if (pressed) Color(0xFF333333).copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.72f),
        animationSpec = tween(durationMillis = 90),
        label = "comicBackPillColor",
    )
    val borderColor by animateColorAsState(
        targetValue = if (pressed) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.14f),
        animationSpec = tween(durationMillis = 90),
        label = "comicBackPillBorder",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.displayCutout
                    .union(WindowInsets.statusBarsIgnoringVisibility)
                    .only(WindowInsetsSides.Top),
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Surface(
            onClick = onClose,
            interactionSource = interactionSource,
            shape = com.comfort.app.theme.ContinuousCapsuleShape,
            color = pillColor,
            contentColor = Color.White,
            border = BorderStroke(1.dp, borderColor),
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_undo),
                    contentDescription = stringResource(R.string.action_back),
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = HeaderFontFamily),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The reader's window while it's open: kept awake, turned as set, and full screen with the bars
 * hidden (each as Reader settings says), all put back on leaving. */
@Composable
private fun ReaderWindow(settings: ReaderSettings, bars: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(settings.orientation) {
        val was = activity?.requestedOrientation
        activity?.requestedOrientation = settings.orientation.android
        onDispose { if (was != null) activity.requestedOrientation = was }
    }
    val window = activity?.window
    val lightSystemBars = settings.background == ReaderBackground.WHITE
    DisposableEffect(window, view, lightSystemBars) {
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val wasLightStatus = controller?.isAppearanceLightStatusBars
        val wasLightNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = lightSystemBars
        controller?.isAppearanceLightNavigationBars = lightSystemBars
        onDispose {
            if (wasLightStatus != null) controller.isAppearanceLightStatusBars = wasLightStatus
            if (wasLightNav != null) controller.isAppearanceLightNavigationBars = wasLightNav
        }
    }
    DisposableEffect(settings.fullscreen, bars) {
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (settings.fullscreen && !bars) controller?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        else controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
}

/** The bottom bar, over the page with nothing behind it: the page slider, which runs the way the
 * pages do (right to left for manga), and the reading mode button at its right. */
@Composable
private fun BoxScope.BottomBar(
    current: Int,
    count: Int,
    rtl: Boolean,
    visible: Boolean,
    mode: ReadingMode,
    onSettings: () -> Unit,
    onScrub: (Float) -> Unit,
    onJump: (Int) -> Unit,
) {
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
        val haptics = LocalHapticFeedback.current
        var dragging by remember { mutableStateOf<Float?>(null) }
        var lastScrubbedPage by remember { mutableIntStateOf(current) }
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility.only(WindowInsetsSides.Bottom))
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (count >= 2) {
                    // Laid out right to left for manga, so the track fills from the right.
                    CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        Slider(
                            value = dragging ?: current.toFloat(),
                            onValueChange = {
                                val page = Math.round(it).coerceIn(0, count - 1)
                                if (dragging == null || page != lastScrubbedPage) {
                                    lastScrubbedPage = page
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                dragging = it
                                onScrub(it)
                            },
                            onValueChangeFinished = {
                                dragging?.let { onJump(Math.round(it).coerceIn(0, count - 1)) }
                                dragging = null
                            },
                            valueRange = 0f..(count - 1).toFloat(),
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            // Reader settings, with the nav bar's Settings icon.
            IconButton(onClick = onSettings) {
                Icon(
                    androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_nav_settings_heart),
                    contentDescription = stringResource(R.string.reader_settings),
                    tint = Color.White,
                )
            }
        }
    }
}

/** One page, fitted to the screen: pinch to zoom around the fingers, drag and flick with
 * momentum in both X and Y while zoomed (the pager swipes at normal size), double-tap to zoom in
 * where tapped and back out. */
@Composable
private fun ZoomablePage(
    page: ComicPage,
    contentScale: ContentScale,
    displayMaxPx: Int,
    sharedZoomOutScale: Float,
    onZoomOutScaleChange: (Float) -> Unit,
    onTap: (x: Float, width: Float) -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val view = androidx.compose.ui.platform.LocalView.current
    val zoomScope = rememberCoroutineScope()
    val decay = androidx.compose.animation.rememberSplineBasedDecay<Float>()
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnZoomOutScaleChange by rememberUpdatedState(onZoomOutScaleChange)
    var scale by remember { mutableFloatStateOf(sharedZoomOutScale) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(0) }
    var height by remember { mutableIntStateOf(0) }
    var flingJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(sharedZoomOutScale) {
        if (scale <= 1.001f && kotlin.math.abs(scale - sharedZoomOutScale) > 0.001f) {
            scale = sharedZoomOutScale
            offsetX = 0f
            offsetY = 0f
        }
    }
    fun clampX(x: Float) = comicMaxOffset(width, scale).let { max -> x.coerceIn(-max, max) }
    fun clampY(y: Float) = comicMaxOffset(height, scale).let { max -> y.coerceIn(-max, max) }
    var loadFullRes by remember(page, contentScale) {
        mutableStateOf(contentScale == ContentScale.None)
    }
    LaunchedEffect(page, contentScale) {
        if (contentScale == ContentScale.None) {
            loadFullRes = true
            return@LaunchedEffect
        }
        snapshotFlow { scale }.collectLatest { s ->
            if (!loadFullRes && s > COMIC_FULL_RES_ZOOM_THRESHOLD) {
                loadFullRes = true
            } else if (loadFullRes && s <= 1.05f) {
                kotlinx.coroutines.delay(600)
                loadFullRes = false
            }
        }
    }
    val pageRequest = remember(page, displayMaxPx, loadFullRes) {
        buildComicPageRequest(
            context = context,
            page = page,
            fitWidthPx = displayMaxPx,
            displayMaxPx = displayMaxPx,
            isVertical = false,
            loadFullRes = loadFullRes,
        )
    }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { width = it.width; height = it.height }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { at -> latestOnTap(at.x, size.width.toFloat()) },
                    onDoubleTap = { at ->
                        flingJob?.cancel()
                        // Eased in (or out) toward where it was tapped, not snapped there.
                        val s0 = scale; val x0 = offsetX; val y0 = offsetY
                        val s1 = comicDoubleTapTargetScale(scale)
                        if (s1 == 1f) {
                            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        }
                        latestOnZoomOutScaleChange(1f)
                        val maxX1 = comicMaxOffset(size.width, s1)
                        val maxY1 = comicMaxOffset(size.height, s1)
                        val x1 = if (s1 <= 1f) 0f else ((size.width / 2f - at.x) * (s1 - 1f)).coerceIn(-maxX1, maxX1)
                        val y1 = if (s1 <= 1f) 0f else ((size.height / 2f - at.y) * (s1 - 1f)).coerceIn(-maxY1, maxY1)
                        flingJob = zoomScope.launch {
                            androidx.compose.animation.core.animate(0f, 1f, animationSpec = androidx.compose.animation.core.tween(ZOOM_MS)) { t, _ ->
                                scale = s0 + (s1 - s0) * t
                                offsetX = x0 + (x1 - x0) * t
                                offsetY = y0 + (y1 - y0) * t
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    flingJob?.cancel()
                    val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    val slop = viewConfiguration.touchSlop
                    var dragDist = 0f
                    var dragged = false
                    val zoomDetent = ComicZoomDetent()
                    do {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            flingJob?.cancel()
                            val zoomStep = zoomDetent.step(scale, event.calculateZoom())
                            val newScale = zoomStep.scale
                            performComicZoomHaptic(view, haptics, zoomStep.haptic)
                            val z = newScale / scale
                            val c = event.calculateCentroid()
                            if (c != Offset.Unspecified) {
                                offsetX = c.x - width / 2f - (c.x - width / 2f - offsetX) * z
                                offsetY = c.y - height / 2f - (c.y - height / 2f - offsetY) * z
                            }
                            scale = newScale
                            latestOnZoomOutScaleChange(newScale.coerceAtMost(1f))
                            val pan = event.calculatePan()
                            offsetX = clampX(offsetX + pan.x)
                            offsetY = clampY(offsetY + pan.y)
                            if (scale <= 1f) { offsetX = 0f; offsetY = 0f }
                            event.changes.forEach { it.consume() }
                            dragged = false
                        } else if (scale > 1f && pressed == 1) {
                            val change = event.changes.first { it.pressed }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val d = change.positionChange()
                            if (d != Offset.Zero) {
                                dragDist += d.getDistance()
                                if (dragged || dragDist > slop) {
                                    dragged = true
                                    offsetX = clampX(offsetX + d.x)
                                    offsetY = clampY(offsetY + d.y)
                                    change.consume()
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (dragged && scale > 1f) {
                        val velocity = tracker.calculateVelocity()
                        val vx = velocity.x
                        val vy = velocity.y
                        flingJob = zoomScope.launch {
                            if (kotlin.math.abs(vx) > 20f) {
                                launch {
                                    androidx.compose.animation.core.AnimationState(offsetX, vx).animateDecay(decay) {
                                        val clamped = clampX(value)
                                        offsetX = clamped
                                        if (clamped != value) cancelAnimation()
                                    }
                                }
                            }
                            if (kotlin.math.abs(vy) > 20f) {
                                launch {
                                    androidx.compose.animation.core.AnimationState(offsetY, vy).animateDecay(decay) {
                                        val clamped = clampY(value)
                                        offsetY = clamped
                                        if (clamped != value) cancelAnimation()
                                    }
                                }
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        coil.compose.AsyncImage(
            model = pageRequest,
            contentDescription = null,
            contentScale = contentScale,
            filterQuality = FilterQuality.High,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale
                translationX = offsetX; translationY = offsetY
            },
        )
    }
}

/** Compact Starting / Ending boundary card for vertical (webtoon) reading mode only. Kept
 * short at the top so page 1 stays visible right underneath; lives inside the LazyColumn so users
 * can rest on it, tap it to toggle the HUD, and pinch-zoom it alongside the comic pages. */
@Composable
private fun VerticalBoundaryCard(isStart: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black)
            .windowInsetsPadding(
                if (isStart) {
                    WindowInsets.displayCutout
                        .union(WindowInsets.statusBarsIgnoringVisibility)
                        .only(WindowInsetsSides.Top)
                } else {
                    WindowInsets.navigationBarsIgnoringVisibility.only(WindowInsetsSides.Bottom)
                },
            )
            .height(220.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(if (isStart) R.string.comic_starting else R.string.comic_ending),
            style = MaterialTheme.typography.titleMedium.copy(fontFamily = HeaderFontFamily),
            fontWeight = FontWeight.SemiBold,
            color = Color.White.copy(alpha = 0.85f),
        )
    }
}

/** Zoom for the vertical (webtoon) strip: pinch or double-tap to zoom the whole strip, then drag
 * to move sideways and scroll; at normal size the list scrolls and flings as usual. Zoomed, one
 * finger's drag is taken here so the strip follows the finger (the list alone would move a zoomed
 * strip [scale] times faster), with a fling of its own on release. A pinch zooms in where the
 * fingers are, and the zoomed strip also moves up and down by itself ([offsetY]) where the list
 * can't scroll further: the first page's top and the last page's bottom (zoomed around the middle,
 * they were off the screen with no way to reach them). */
private fun Modifier.webtoonZoom(
    listState: androidx.compose.foundation.lazy.LazyListState,
    scaleState: MutableFloatState,
    extraTranslationY: () -> Float = { 0f },
    onTap: () -> Unit,
): Modifier = composed {
    var scale by scaleState
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(0) }
    var height by remember { mutableIntStateOf(0) }
    var flingJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val haptics = LocalHapticFeedback.current
    val view = androidx.compose.ui.platform.LocalView.current
    val scope = rememberCoroutineScope()
    val decay = androidx.compose.animation.rememberSplineBasedDecay<Float>()
    val latestOnTap by rememberUpdatedState(onTap)
    fun clampX(x: Float) = comicMaxOffset(width, scale).let { max -> x.coerceIn(-max, max) }
    fun clampY(y: Float) = comicMaxOffset(height, scale).let { max -> y.coerceIn(-max, max) }
    // A vertical move on the screen (down is positive): the strip's own offset back toward the
    // middle first, then the list, and what the list can't take (at its top or end) the offset.
    fun moveY(dy: Float) {
        var rest = dy
        if (rest > 0f && offsetY < 0f) { val m = minOf(rest, -offsetY); offsetY += m; rest -= m }
        if (rest < 0f && offsetY > 0f) { val m = maxOf(rest, -offsetY); offsetY += m; rest -= m }
        if (rest != 0f) rest += listState.dispatchRawDelta(-rest / scale) * scale
        if (rest != 0f) offsetY = clampY(offsetY + rest)
    }
    this
        .onSizeChanged { width = it.width; height = it.height }
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { latestOnTap() },
                onDoubleTap = { at ->
                    flingJob?.cancel()
                    // Eased in (or out) toward where it was tapped, not snapped there.
                    val s0 = scale; val x0 = offsetX; val y0 = offsetY
                    val s1 = comicDoubleTapTargetScale(scale)
                    if (s1 == 1f) {
                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                    }
                    val maxX1 = comicMaxOffset(width, s1)
                    val maxY1 = comicMaxOffset(height, s1)
                    val x1 = if (s1 <= 1f) 0f else ((width / 2f - at.x) * (s1 - 1f)).coerceIn(-maxX1, maxX1)
                    val y1 = if (s1 <= 1f) 0f else ((height / 2f - at.y) * (s1 - 1f)).coerceIn(-maxY1, maxY1)
                    flingJob = scope.launch {
                        androidx.compose.animation.core.animate(0f, 1f, animationSpec = androidx.compose.animation.core.tween(ZOOM_MS)) { t, _ ->
                            scale = s0 + (s1 - s0) * t
                            offsetX = x0 + (x1 - x0) * t
                            offsetY = y0 + (y1 - y0) * t
                        }
                    }
                },
            )
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                flingJob?.cancel()
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                val slop = viewConfiguration.touchSlop
                var dragDist = 0f
                var dragged = false
                val zoomDetent = ComicZoomDetent()
                do {
                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    val pressed = event.changes.count { it.pressed }
                    if (pressed >= 2) {
                        flingJob?.cancel()
                        // Zoomed around the fingers: the point between them stays under them.
                        val zoomStep = zoomDetent.step(scale, event.calculateZoom())
                        val newScale = zoomStep.scale
                        performComicZoomHaptic(view, haptics, zoomStep.haptic)
                        val z = newScale / scale
                        val c = event.calculateCentroid()
                        if (c != Offset.Unspecified) {
                            offsetX = c.x - width / 2f - (c.x - width / 2f - offsetX) * z
                            offsetY = c.y - height / 2f - (c.y - height / 2f - offsetY) * z
                        }
                        scale = newScale
                        val pan = event.calculatePan()
                        offsetX = clampX(offsetX + pan.x)
                        offsetY = clampY(offsetY)
                        moveY(pan.y)
                        if (scale <= 1f) { offsetX = 0f; offsetY = 0f }
                        event.changes.forEach { it.consume() }
                        dragged = false
                    } else if (scale > 1f && pressed == 1) {
                        val change = event.changes.first { it.pressed }
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val d = change.positionChange()
                        if (d != Offset.Zero) {
                            dragDist += d.getDistance()
                            if (dragged || dragDist > slop) {
                                dragged = true
                                offsetX = clampX(offsetX + d.x)
                                moveY(d.y)
                                change.consume()
                            }
                        }
                    }
                } while (event.changes.any { it.pressed })
                if (dragged && scale > 1f) {
                    val velocity = tracker.calculateVelocity()
                    val vx = velocity.x
                    val vy = velocity.y
                    flingJob = scope.launch {
                        if (kotlin.math.abs(vx) > 20f) {
                            launch {
                                androidx.compose.animation.core.AnimationState(offsetX, vx).animateDecay(decay) {
                                    val clamped = clampX(value)
                                    offsetX = clamped
                                    if (clamped != value) cancelAnimation()
                                }
                            }
                        }
                        if (kotlin.math.abs(vy) > 20f) {
                            launch {
                                val maxY = comicMaxOffset(height, scale)
                                var last = 0f
                                androidx.compose.animation.core.AnimationState(0f, vy).animateDecay(decay) {
                                    val dy = value - last
                                    last = value
                                    val prevOffY = offsetY
                                    val prevIdx = listState.firstVisibleItemIndex
                                    val prevOff = listState.firstVisibleItemScrollOffset
                                    moveY(dy)
                                    if (offsetY == prevOffY &&
                                        listState.firstVisibleItemIndex == prevIdx &&
                                        listState.firstVisibleItemScrollOffset == prevOff &&
                                        kotlin.math.abs(dy) > 0.5f &&
                                        kotlin.math.abs(offsetY) >= maxY - 1f
                                    ) {
                                        cancelAnimation()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        .graphicsLayer {
            val visualScale = scale.coerceAtLeast(1f)
            scaleX = visualScale
            scaleY = visualScale
            translationX = offsetX
            translationY = offsetY + extraTranslationY()
        }
}
