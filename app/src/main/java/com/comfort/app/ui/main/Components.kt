@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.comfort.app.ui.main

import androidx.compose.foundation.layout.statusBarsIgnoringVisibility

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.res.stringResource
import android.icu.util.MeasureUnit
import com.comfort.app.util.LocalFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.material3.Icon
import androidx.compose.material3.toShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [StatusBarScrim]'s opacity at its very top edge. Deliberately well below 1: content scrolling
 * under the status bar should still show through, just dimmed enough to keep the icons legible. */
private const val STATUS_BAR_SCRIM_PEAK_ALPHA = 0.6f

/** Status bar scrim for screens whose header scrolls away: a translucent tint behind the status bar,
 * fading into the content below. [alpha] is read in the draw phase (0 = hidden, 1 = fully shown) so callers can
 * tie it to their own header state without recomposing every frame.
 *
 * The fade is a cosine ease, not a linear ramp or a handful of hand-picked stops: its slope is zero
 * where it reaches full transparency, so there's no visible line where the scrim ends. It is also
 * drawn through a native Paint with dithering on, since a fade over a dark background is exactly
 * where 8-bit color steps show up as bands. */
@Composable
fun StatusBarScrim(alpha: () -> Float, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsTopHeight(WindowInsets.statusBarsIgnoringVisibility.add(WindowInsets(top = 24.dp)))
            .graphicsLayer { this.alpha = alpha() }
            .drawWithCache {
                val steps = 32
                val rgb = color.toArgb() and 0x00FFFFFF
                val colors = IntArray(steps + 1)
                val positions = FloatArray(steps + 1)
                for (i in 0..steps) {
                    val t = i / steps.toFloat()
                    val a = STATUS_BAR_SCRIM_PEAK_ALPHA * 0.5f * (1f + cos(PI.toFloat() * t))
                    colors[i] = rgb or ((a * 255f).roundToInt() shl 24)
                    positions[i] = t
                }
                val paint = android.graphics.Paint().apply {
                    isDither = true
                    shader = android.graphics.LinearGradient(
                        0f, 0f, 0f, size.height, colors, positions, android.graphics.Shader.TileMode.CLAMP,
                    )
                }
                val h = size.height.roundToInt().coerceAtLeast(1)
                val strip = android.graphics.Bitmap.createBitmap(1, h, android.graphics.Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(strip).drawRect(0f, 0f, 1f, h.toFloat(), paint)
                val hwStrip = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    runCatching { strip.copy(android.graphics.Bitmap.Config.HARDWARE, false).also { strip.recycle() } }.getOrDefault(strip)
                } else strip
                val dstRect = android.graphics.Rect(0, 0, size.width.roundToInt().coerceAtLeast(1), h)
                val blitPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                onDrawBehind {
                    drawContext.canvas.nativeCanvas.drawBitmap(hwStrip, null, dstRect, blitPaint)
                }
            },
    )
}

/** A finished/failed-download toast's own [SnackbarVisuals] — [isSuccess] is read back out in
 * [DownloadEventSnackbarHost] to pick the icon and color, since plain SnackbarHostState.showSnackbar
 * only carries a bare message string otherwise. */
data class DownloadEventVisuals(
    val isSuccess: Boolean,
    override val message: String,
    /** Something still going on (an engine updating): a small spinner, shown for a few seconds
     * (kept up until it ended, it sat on screen through a long update); the result follows. */
    val inProgress: Boolean = false,
) : SnackbarVisuals {
    override val actionLabel: String? = null
    override val withDismissAction: Boolean = true
    override val duration: SnackbarDuration = when {
        inProgress -> SnackbarDuration.Short
        isSuccess -> SnackbarDuration.Short
        else -> SnackbarDuration.Long
    }
}

/** Every snackbar in the app (Library, the Download Queue, the media viewer): Material 3's
 * standard one — a dark inverse-surface bar (light in dark mode) with small corners, the message,
 * the action in inversePrimary and a ✕ — drawn here rather than with Snackbar() so it can also be
 * swiped away. */
@Composable
fun DownloadEventSnackbarHost(snackbars: AppSnackbars, modifier: Modifier = Modifier) {
    // How long a snackbar stays is counted by AppSnackbars while a host is up, not by this one.
    androidx.compose.runtime.DisposableEffect(snackbars) {
        snackbars.hostShown(+1)
        onDispose { snackbars.hostShown(-1) }
    }
    SnackbarHost(hostState = snackbars.host, modifier = modifier) { data ->
        val visuals = (data.visuals as? TimedVisuals)?.shown ?: data.visuals
        // A finished download and a failed one look different: a green check on the usual bar, and
        // an error-coloured bar with a warning sign. Any other snackbar (a delete's Undo) is plain.
        val kind = (visuals as? DownloadEventVisuals)?.isSuccess
        val container = if (kind == false) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.inverseSurface
        val content = if (kind == false) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.inverseOnSurface
        // Green readable on the bar: light on the dark bar (light theme), dark on the light one.
        val successGreen = if (MaterialTheme.colorScheme.inverseSurface.luminance() < 0.5f) Color(0xFF81C995) else Color(0xFF1E8E3E)
        // A sideways swipe either way slides it off and dismisses it, the same as its ✕: past a
        // third of its width, or a quick flick; a short drag springs back.
        // Plain state set straight from each drag delta. (An Animatable snapped from a coroutine per
        // delta let a late snap cancel the slide-off animation after release — and the dismiss
        // that came after it — leaving the snackbar stuck part-way.)
        var swipeOffset by remember(data) { androidx.compose.runtime.mutableFloatStateOf(0f) }
        var swipeWidth by remember(data) { mutableStateOf(1f) }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                // 12dp under it so it floats clear of whatever is below — on a Queue tab without
                // Retry All it otherwise sat flush on the navigation bar, reading as a white bar.
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
                .onSizeChanged { swipeWidth = it.width.toFloat().coerceAtLeast(1f) }
                // Slides only, no fade: a half-faded snackbar let what's under it show through.
                .graphicsLayer { translationX = swipeOffset }
                .draggable(
                    orientation = androidx.compose.foundation.gestures.Orientation.Horizontal,
                    state = androidx.compose.foundation.gestures.rememberDraggableState { delta -> swipeOffset += delta },
                    onDragStopped = { velocity ->
                        val offset = swipeOffset
                        val flung = kotlin.math.abs(velocity) > 1500f && kotlin.math.sign(velocity) == kotlin.math.sign(offset)
                        if (kotlin.math.abs(offset) > swipeWidth / 3f || flung) {
                            val target = if (offset < 0f) -swipeWidth * 1.2f else swipeWidth * 1.2f
                            try {
                                androidx.compose.animation.core.animate(offset, target, animationSpec = androidx.compose.animation.core.tween(160)) { value, _ -> swipeOffset = value }
                            } finally {
                                data.dismiss()
                            }
                        } else {
                            androidx.compose.animation.core.animate(offset, 0f, animationSpec = androidx.compose.animation.core.spring()) { value, _ -> swipeOffset = value }
                        }
                    },
                ),
            shape = MaterialTheme.shapes.extraSmall,
            color = container,
            contentColor = content,
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .padding(start = if (kind != null) 12.dp else 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if ((visuals as? DownloadEventVisuals)?.inProgress == true) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = content,
                    )
                    Spacer(Modifier.width(12.dp))
                } else if (kind != null) {
                    Icon(
                        if (kind) Icons.Outlined.CheckCircle else Icons.Outlined.Warning,
                        contentDescription = null,
                        tint = if (kind) successGreen else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                }
                // Capped however long the message is: error text is sanitized at the source
                // (GalleryDlListing.sanitizeErrorMessage), and this keeps it from ever filling the
                // screen anyway.
                Text(
                    visuals.message,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                // Drawn here, not by Snackbar(): an actionLabel would otherwise have no button
                // (the Queue's delete-undo "Undo" once wasn't clickable because of exactly that).
                visuals.actionLabel?.let { actionLabel ->
                    TextButton(
                        onClick = { data.performAction() },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary),
                    ) {
                        Text(actionLabel, style = MaterialTheme.typography.labelLarge)
                    }
                }
                IconButton(onClick = { data.dismiss() }) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.dismiss),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** The app's one snackbar host and the rules for what it shows, owned by MainScreen so a delete's
 * Undo outlives whichever screen asked for it (a Library left for another tab, a closed Queue, the
 * viewer closing on its last item — each used to cancel the Undo and commit the delete at once).
 *
 * - A delete's Undo shows at once: it takes over from a message being shown, and ends a previous
 *   Undo (committing that delete, as letting it time out would).
 * - A message ([showEvent]) never cuts an Undo short: it waits, and shows once the Undo is done.
 * - A newer message of the same [kind] replaces an older one (shown or waiting) — a burst of
 *   download events doesn't replay old ones one by one; different kinds wait their turn.
 * SnackbarHostState alone queues every call, so after a burst each dismissed snackbar made an older
 * one appear. Main thread only. */
class AppSnackbars(
    val host: SnackbarHostState,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val context: android.content.Context,
) {
    // Hosts showing the snackbar now (one at most: MainScreen's or the Queue's).
    private var hostsShowing by androidx.compose.runtime.mutableIntStateOf(0)

    internal fun hostShown(delta: Int) {
        hostsShowing += delta
    }

    /** Shows [visuals] for its duration, timed here: Material's host timed it itself and started
     * again each time a host appeared, so going back and forth between the Queue and the Library
     * (each draws its own) kept a 4-second snackbar up until one page was left open 4 seconds
     * (reported 2026-12-09). Counted only while a host is up, so it waits behind the media viewer
     * as before, and picks up where it was rather than starting over. */
    suspend fun show(visuals: SnackbarVisuals): androidx.compose.material3.SnackbarResult =
        host.showSnackbar(TimedVisuals(visuals))

    suspend fun show(message: String, actionLabel: String? = null, duration: SnackbarDuration = SnackbarDuration.Short) =
        show(PlainVisuals(message, actionLabel, duration))

    init {
        scope.launch {
            androidx.compose.runtime.snapshotFlow { host.currentSnackbarData }.collectLatest { data ->
                val visuals = (data?.visuals as? TimedVisuals)?.shown ?: return@collectLatest
                var left = timeoutMillis(visuals) ?: return@collectLatest
                while (left > 0) {
                    androidx.compose.runtime.snapshotFlow { hostsShowing > 0 }.first { it }
                    val start = android.os.SystemClock.uptimeMillis()
                    kotlinx.coroutines.withTimeoutOrNull(left) {
                        androidx.compose.runtime.snapshotFlow { hostsShowing > 0 }.first { !it }
                    }
                    left -= android.os.SystemClock.uptimeMillis() - start
                }
                data.dismiss()
            }
        }
    }

    /** Material's times (4 s, 10 s), lengthened as Android's accessibility "Time to take action"
     * asks, as Material's own host does. Null: until dismissed. */
    private fun timeoutMillis(visuals: SnackbarVisuals): Long? {
        val base = when (visuals.duration) {
            SnackbarDuration.Short -> 4_000L
            SnackbarDuration.Long -> 10_000L
            SnackbarDuration.Indefinite -> return null
        }
        if (android.os.Build.VERSION.SDK_INT < 29) return base
        val manager = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java) ?: return base
        var flags = android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_ICONS
        if (visuals.actionLabel != null) flags = flags or android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS
        return manager.getRecommendedTimeoutMillis(base.toInt(), flags).toLong()
    }

    private var undoJob: kotlinx.coroutines.Job? = null
    private var eventJob: kotlinx.coroutines.Job? = null
    private var eventKind: String? = null
    private val waiting = LinkedHashMap<String, suspend () -> Unit>()

    /** A delete's Undo snackbar; [show]'s finally commits or reverts the delete. */
    fun showUndo(show: suspend () -> Unit) {
        eventJob?.cancel()
        undoJob?.cancel()
        lateinit var job: kotlinx.coroutines.Job
        job = scope.launch { show() }
        undoJob = job
        job.invokeOnCompletion { if (undoJob === job) { undoJob = null; showNextWaiting() } }
    }

    /** A message ("Download finished", "yt-dlp updated"): replaces one of the same [kind]. */
    fun showEvent(kind: String, show: suspend () -> Unit) {
        if (eventKind == kind) eventJob?.cancel()
        waiting.remove(kind)
        waiting[kind] = show
        if (undoJob == null && eventJob?.isActive != true) showNextWaiting()
    }

    private fun showNextWaiting() {
        val next = waiting.entries.firstOrNull() ?: return
        waiting.remove(next.key)
        lateinit var job: kotlinx.coroutines.Job
        job = scope.launch { next.value() }
        eventJob = job
        eventKind = next.key
        job.invokeOnCompletion {
            if (eventJob === job) {
                eventJob = null
                eventKind = null
                if (undoJob == null) showNextWaiting()
            }
        }
    }
}

/** What the hosts are handed: [shown] with no time limit for Material's host to count, since
 * AppSnackbars times it. */
private class TimedVisuals(val shown: SnackbarVisuals) : SnackbarVisuals {
    override val message: String get() = shown.message
    override val actionLabel: String? get() = shown.actionLabel
    override val withDismissAction: Boolean get() = shown.withDismissAction
    override val duration: SnackbarDuration get() = SnackbarDuration.Indefinite
}

private class PlainVisuals(
    override val message: String,
    override val actionLabel: String?,
    override val duration: SnackbarDuration,
) : SnackbarVisuals {
    override val withDismissAction: Boolean = false
}

/** The message after a download was added in the app (Home, the preview sheet, the item picker):
 * "Download started", "Already downloaded — …", what it waits for. Failing to add one reads as an
 * error; a newer add replaces it. */
fun AppSnackbars.showAdded(results: List<com.comfort.app.data.EnqueueResult>, context: android.content.Context) {
    val message = com.comfort.app.viewmodel.addedMessage(context, results)
    val problem = com.comfort.app.viewmodel.addedNothing(results)
    showEvent("added") {
        if (problem) show(DownloadEventVisuals(isSuccess = false, message = message)) else show(message)
    }
}

/** Provided by MainScreen (see [AppSnackbars]). */
val LocalAppSnackbars = androidx.compose.runtime.staticCompositionLocalOf<AppSnackbars> {
    error("AppSnackbars not provided")
}

/** Fires a [DownloadEventVisuals] snackbar for any download that finishes or fails while the
 * caller is composed — never for ones that were already finished/errored *before* this call's first
 * composition (each backing "seen" set starts at null so the first emission from each flow only
 * seeds a baseline to diff against). Called by the Download Queue only, so these show while the
 * Queue is open. */
@Composable
fun DownloadEventSnackbars(
    historyItems: List<DownloadEntity>,
    queueItems: List<DownloadEntity>,
    // While true (the media viewer open), they wait, and show once it's false.
    holdWhile: () -> Boolean = { false },
) {
    val held by androidx.compose.runtime.rememberUpdatedState(holdWhile)
    suspend fun waitTillShown() {
        androidx.compose.runtime.snapshotFlow { held() }.first { !it }
    }
    val eventsContext = androidx.compose.ui.platform.LocalContext.current
    val snackbars = LocalAppSnackbars.current

    // Every download seen in the queue while this screen is open: only those can "finish" here. An
    // entry reaching the history any other way (the deleted-files scan finding a file again, a
    // restore) was announced as "Download finished" for something done weeks ago. Kept, not
    // replaced on each queue change: the two lists update separately, so a download can already
    // have left the queue when the history shows it.
    var everQueuedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(queueItems) { everQueuedIds = everQueuedIds + queueItems.map { it.id } }
    var seenFinishedIds by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(historyItems) {
        val currentIds = historyItems.map { it.id }.toSet()
        val previous = seenFinishedIds
        if (previous != null) {
            val finished = (currentIds - previous).filter { it in everQueuedIds }
                .mapNotNull { id -> historyItems.firstOrNull { it.id == id } }
            // Several at once read as one snackbar ("3 downloads finished"), not a row of them.
            val message = when (finished.size) {
                0 -> null
                1 -> eventsContext.getString(R.string.download_finished_named, eventTitle(eventsContext, finished[0]))
                else -> eventsContext.resources.getQuantityString(R.plurals.downloads_finished, finished.size, finished.size)
            }
            if (message != null) snackbars.showEvent("downloads") {
                waitTillShown()
                snackbars.show(DownloadEventVisuals(isSuccess = true, message = message))
            }
        }
        seenFinishedIds = currentIds
    }

    var seenErroredIds by remember { mutableStateOf<Set<String>?>(null) }
    // Every download in the queue at the last look: one that wasn't there (an errored download
    // brought back by the removal's Undo) didn't just fail — it said "X failed" again on Undo.
    var seenQueueIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(queueItems) {
        val erroredNow = queueItems.filter { it.status == DownloadStatus.ERRORED }.map { it.id }.toSet()
        val previous = seenErroredIds
        if (previous != null) {
            val failed = (erroredNow - previous).filter { it in seenQueueIds }
                .mapNotNull { id -> queueItems.firstOrNull { it.id == id } }
            val message = when (failed.size) {
                0 -> null
                1 -> eventTitle(eventsContext, failed[0]).let { title ->
                    failed[0].errorMessage?.takeIf { it.isNotBlank() }
                        ?.let { eventsContext.getString(R.string.download_failed_named_reason, title, it) }
                        ?: eventsContext.getString(R.string.download_failed_named, title)
                }
                else -> eventsContext.resources.getQuantityString(R.plurals.downloads_failed, failed.size, failed.size)
            }
            if (message != null) snackbars.showEvent("downloads") {
                waitTillShown()
                snackbars.show(DownloadEventVisuals(isSuccess = false, message = message))
            }
        }
        seenErroredIds = erroredNow
        seenQueueIds = queueItems.map { it.id }.toSet()
    }
}

/** A download's name in a snackbar: its title, or "Download" while that's still the placeholder
 * ("Downloading from YouTube", until the real one is known): "Downloading from YouTube failed". */
private fun eventTitle(context: android.content.Context, item: DownloadEntity): String {
    val placeholder = context.getString(
        R.string.downloading_from_x,
        com.comfort.app.data.VideoSiteRouter.siteName(item.url, context.getString(R.string.this_link)),
    )
    return item.title.takeIf { it.isNotBlank() && it != placeholder } ?: context.getString(R.string.download_untitled)
}

fun formatFileSize(bytes: Long): String {
    val units = arrayOf(MeasureUnit.BYTE, MeasureUnit.KILOBYTE, MeasureUnit.MEGABYTE, MeasureUnit.GIGABYTE)
    var value = bytes.coerceAtLeast(0).toDouble()
    var unitIndex = 0
    while (value >= 1024 && unitIndex < units.lastIndex) {
        value /= 1024
        unitIndex++
    }
    return LocalFormat.measure(value, units[unitIndex], decimals = if (unitIndex == 0) 0 else 1)
}

/** A rough ETA from remaining bytes ÷ current speed — same "estimate, not a promise" spirit as
 * yt-dlp/gallery-dl's own terminal ETA, which also jumps around as speed fluctuates rather than
 * settling into a smooth countdown. Caller is expected to only call this with a positive value. */
fun formatEta(seconds: Int): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return when {
        h > 0 -> "${h}h ${m}m left"
        m > 0 -> "${m}m ${s}s left"
        else -> "${s}s left"
    }
}

/** A small tinted pill for a queue card's site badge/format tags — a plain icon+text label read
 * as an afterthought floating in mostly-empty card space, not a deliberate piece of the layout. */
@Composable
fun InfoPill(shape: Shape = MaterialTheme.shapes.small, content: @Composable () -> Unit) {
    Surface(
        shape = shape,
        // A wash of onSurface over whatever card this sits on, not a fixed surfaceVariant: the
        // wallpaper (dynamic) schemes can make surfaceVariant nearly identical to the cards'
        // surfaceContainer, and the pills vanished (reported live on the Queue card). A tint of
        // the text color always shows against its own background, light or dark.
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            content = { content() },
        )
    }
}

/** The M3 Expressive "connected group" shape treatment for a row of adjacent chips/pills sitting
 * with a small gap between them: fully rounded on the group's own outer ends, a tighter corner on
 * the sides facing a neighbor — so the row reads as one grouped control rather than N separate
 * pills. `height` should match the real rendered height of the item (its outer radius is half of
 * it, i.e. a true pill cap); a lone item (count == 1) is just fully rounded on every corner. */
fun groupedChipShape(index: Int, count: Int, height: Dp = 32.dp): RoundedCornerShape {
    val outer = height / 2
    val inner = 8.dp
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

/** [groupedChipShape], but with M3 Expressive's own signature move on a real ButtonGroup —
 * corners spring-animate on press/selection — built by hand with plain animateDpAsState rather
 * than the real ButtonGroup composable: that alpha API's actual Kotlin parameter names/order
 * aren't recoverable from this app's bundled material3 1.5.0-alpha18 without a cached sources jar
 * (see QueueScreen.kt's own comment on the same finding), so this reproduces just the shape-morph
 * *effect* with stable, ordinary Compose animation APIs instead of guessing blind at an unstable
 * one. Selected corners round out further (a "puffed" resting shape); pressed corners pull in
 * tighter (a "squish" the same bouncy spring un-squishes on release). */
@Composable
fun rememberMorphingChipShape(
    index: Int,
    count: Int,
    selected: Boolean,
    interactionSource: androidx.compose.foundation.interaction.InteractionSource,
    height: Dp = 32.dp,
): RoundedCornerShape {
    val pressed by interactionSource.collectIsPressedAsState()
    val restOuter = height / 2
    val targetOuter = if (pressed) restOuter * 0.55f else restOuter
    val targetInner = when {
        pressed -> 4.dp
        selected -> 14.dp
        else -> 8.dp
    }
    val animSpec = androidx.compose.animation.core.spring<Dp>(
        dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
    )
    val outer by androidx.compose.animation.core.animateDpAsState(targetOuter, animSpec, label = "chipOuterCorner")
    val inner by androidx.compose.animation.core.animateDpAsState(targetInner, animSpec, label = "chipInnerCorner")
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Clear of the screen's sides (a long subtitle ran nearly edge to edge), and kept to a
        // readable width on a wide screen.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp).widthIn(max = 420.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A count badge's text: "99+" past two digits (Material's badge guidance), so the pill stays
 * compact next to the icon it's on — "123" was wide enough to be cut off at the Library header's
 * edge and to run over the nav bar's "Library" label. */
fun badgeCountText(count: Int): String = if (count > 99) "99+" else count.toString()

// Cached RoundedCornerShape arch (top semicircle + softly rounded bottom corners): matches the
// Arch silhouette while staying Outline.Rounded so Skia uses its hardware RoundRect fast path
// instead of allocating GPU StencilAttachments and scratch RenderTargets for a generic Bezier Path.
private val THUMBNAIL_ARCH_SHAPE: Shape = RoundedCornerShape(
    topStartPercent = 50,
    topEndPercent = 50,
    bottomStartPercent = 18,
    bottomEndPercent = 18,
)

/** The download thumbnail shape — an Arch silhouette (cached Outline.Rounded for Skia's hardware
 * RoundRect fast path), for the Library list and Queue thumbnails. */
@Composable
fun thumbnailShape(): Shape = THUMBNAIL_ARCH_SHAPE

/** Delete with an Undo window, shared by the Queue and the Library. hideForDeletion() only hides
 * the ids (reversible); the real, irreversible confirmDelete() runs once the Snackbar's Undo window
 * passes untouched — a delete straight from a tap, with no confirmation or undo, was flagged HIGH
 * in review. */
@Composable
fun rememberUndoableDelete(
    viewModel: com.comfort.app.viewmodel.DownloadsViewModel,
    // "Delete from phone": the files go too, once the Undo window has passed.
    fromPhone: Boolean = false,
    // The app-wide host and scope (MainScreen's), not this screen's: the Undo has to outlive the
    // screen it was asked from, or leaving that screen commits the delete on the spot.
    snackbars: AppSnackbars = LocalAppSnackbars.current,
): (Set<String>) -> Unit {
    val removeContext = androidx.compose.ui.platform.LocalContext.current
    // From the phone, files Android deletes only with the user's OK (not this app's own) are asked
    // about first, in its own dialog: the cards leave once it's allowed (the files are gone then,
    // so there's no Undo), and stay if it isn't. They used to leave at once, the dialog coming
    // after the Undo window, and a refusal brought them back only on the next scan.
    val consentScope = rememberCoroutineScope()
    var awaitingOk by remember { mutableStateOf<Set<String>?>(null) }
    val consent = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val ids = awaitingOk ?: return@rememberLauncherForActivityResult
        awaitingOk = null
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            viewModel.hideForDeletion(ids)
            viewModel.confirmDeleteFromPhone(ids)
        } else {
            com.comfort.app.data.DeletedFiles.kept.tryEmit(ids)
        }
    }
    fun withUndo(ids: Set<String>) {
            viewModel.hideForDeletion(ids)
            snackbars.showUndo {
                var undone = false
                try {
                    val result = snackbars.show(
                        message = removeContext.resources.getQuantityString(
                            if (fromPhone) R.plurals.downloads_deleted_from_phone else R.plurals.downloads_removed, ids.size, ids.size,
                        ),
                        actionLabel = removeContext.getString(R.string.undo),
                        duration = SnackbarDuration.Short,
                    )
                    undone = (result == androidx.compose.material3.SnackbarResult.ActionPerformed)
                } finally {
                    withContext(NonCancellable) {
                        when {
                            undone -> viewModel.cancelDeletion(ids)
                            fromPhone -> viewModel.confirmDeleteFromPhone(ids)
                            else -> viewModel.confirmDelete(ids)
                        }
                    }
                }
            }
    }
    return { ids ->
        when {
            ids.isEmpty() -> Unit
            !fromPhone || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R -> withUndo(ids)
            else -> consentScope.launch {
                val needOk = viewModel.filesNeedingDeleteOk(ids)
                val request = needOk.takeIf { it.isNotEmpty() }?.let {
                    runCatching { android.provider.MediaStore.createDeleteRequest(removeContext.contentResolver, it) }.getOrNull()
                }
                if (request == null) {
                    withUndo(ids)
                } else {
                    awaitingOk = ids
                    runCatching { consent.launch(androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build()) }
                        .onFailure { awaitingOk = null; withUndo(ids) }
                }
            }
        }
    }
}

/** [rememberUndoableDelete] for a delete from the phone, asking first (DeleteFromPhoneDialog) while
 * Settings › Library's "Ask before deleting from phone" is on. Its "Don't delete from phone" takes
 * this delete out of the Library only; "Don't ask again" stops the asking, and with both ticked
 * Settings › Library's "When you delete" moves to Library only, so the choice sticks. */
@Composable
fun rememberDeleteFromPhone(
    viewModel: com.comfort.app.viewmodel.DownloadsViewModel,
    snackbars: AppSnackbars = LocalAppSnackbars.current,
): (Set<String>) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val fromPhone = rememberUndoableDelete(viewModel, fromPhone = true, snackbars = snackbars)
    val libraryOnly = rememberUndoableDelete(viewModel, snackbars = snackbars)
    var pending by remember { mutableStateOf<Set<String>?>(null) }
    pending?.let { ids ->
        DeleteFromPhoneDialog(
            onDismiss = {
                pending = null
                com.comfort.app.data.DeletedFiles.kept.tryEmit(ids)
            },
            onConfirm = { keepFiles, dontAsk ->
                pending = null
                if (dontAsk) {
                    if (keepFiles) com.comfort.app.data.LibrarySettings.setDeleteFromPhone(context, false)
                    else com.comfort.app.data.LibrarySettings.setAskBeforeDeletingFromPhone(context, false)
                }
                if (keepFiles) libraryOnly(ids) else fromPhone(ids)
            },
        )
    }
    return { ids ->
        when {
            ids.isEmpty() -> Unit
            com.comfort.app.data.LibrarySettings.askBeforeDeletingFromPhone.value -> pending = ids
            else -> fromPhone(ids)
        }
    }
}

/** "Delete from your phone?": what's about to happen to the files, with "Don't delete from phone"
 * (the Library only, this time) and "Don't ask again". The button says what it'll do.
 * Its own window dim and motion: the dim fades in while the dialog rises and grows into place on a
 * spring, the bin icon popping in after it; any way out (a button, back, a tap outside) plays it
 * back the other way, a quick shrink and fade, before the choice is acted on. */
@Composable
internal fun DeleteFromPhoneDialog(onDismiss: () -> Unit, onConfirm: (keepFiles: Boolean, dontAsk: Boolean) -> Unit) {
    var keepFiles by remember { mutableStateOf(false) }
    var dontAsk by remember { mutableStateOf(false) }
    val reducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
    val scope = rememberCoroutineScope()
    val shown = remember { androidx.compose.animation.core.Animatable(0f) }
    val icon = remember { androidx.compose.animation.core.Animatable(if (reducedMotion) 1f else 0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (reducedMotion) {
            shown.animateTo(1f, androidx.compose.animation.core.tween(120))
            return@LaunchedEffect
        }
        launch { shown.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.78f, stiffness = 420f)) }
        kotlinx.coroutines.delay(110)
        icon.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 500f))
    }
    // Plays the way out, then acts: the dialog leaves before the delete (and its snackbar) begins.
    fun close(then: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch {
            shown.animateTo(0f, androidx.compose.animation.core.tween(if (reducedMotion) 90 else 170, easing = androidx.compose.animation.core.FastOutLinearInEasing))
            then()
        }
    }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { close(onDismiss) },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // The platform's own dim and window animation off: this dialog draws and moves both itself.
        val dialogWindow = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            dialogWindow?.setDimAmount(0f)
            dialogWindow?.setWindowAnimations(0)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(interactionSource = null, indication = null) { close(onDismiss) },
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .padding(horizontal = 40.dp)
                    .widthIn(max = 400.dp)
                    .graphicsLayer {
                        val t = shown.value
                        val motion = if (reducedMotion) 1f else t
                        scaleX = 0.86f + 0.14f * motion
                        scaleY = 0.86f + 0.14f * motion
                        translationY = (1f - motion) * 28.dp.toPx()
                        alpha = t.coerceIn(0f, 1f)
                    }
                    // Taps on the dialog itself don't fall through to the dim behind it.
                    .clickable(interactionSource = null, indication = null) {},
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(24.dp)
                            .graphicsLayer {
                                scaleX = icon.value
                                scaleY = icon.value
                                rotationZ = (1f - icon.value) * -18f
                            },
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.delete_from_phone_q),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.delete_from_phone_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    DialogCheckRow(
                        checked = keepFiles,
                        onCheckedChange = { keepFiles = it },
                        title = stringResource(R.string.dont_delete_from_phone),
                        subtitle = stringResource(R.string.dont_delete_from_phone_subtitle),
                    )
                    DialogCheckRow(
                        checked = dontAsk,
                        onCheckedChange = { dontAsk = it },
                        title = stringResource(R.string.dont_ask_again),
                    )
                    Spacer(Modifier.height(24.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { close(onDismiss) }) { Text(stringResource(R.string.action_cancel)) }
                        val buttonColor by androidx.compose.animation.animateColorAsState(
                            if (keepFiles) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, label = "deleteButton",
                        )
                        val buttonContent by androidx.compose.animation.animateColorAsState(
                            if (keepFiles) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onError, label = "deleteButtonText",
                        )
                        Button(
                            onClick = { val keep = keepFiles; val never = dontAsk; close { onConfirm(keep, never) } },
                            colors = ButtonDefaults.buttonColors(containerColor = buttonColor, contentColor = buttonContent),
                        ) {
                            androidx.compose.animation.AnimatedContent(targetState = keepFiles, label = "deleteButtonLabel") { keep ->
                                Text(stringResource(if (keep) R.string.sponsorblock_remove else R.string.delete))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A checkbox with its label, the whole row tappable. */
@Composable
private fun DialogCheckRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, title: String, subtitle: String? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp))
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Ends editing when the keyboard is dismissed (back gesture, the keyboard's own hide key) while
 * this field has focus: focus is cleared, so the cursor and the focused outline go away instead of
 * the field staying "active" with no keyboard. Per field rather than once per screen because a
 * sheet or dialog is its own window, with its own insets and focus. Only acts after the keyboard
 * was actually seen for this focus, so focusing a field doesn't immediately unfocus it. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun Modifier.clearFocusOnKeyboardDismiss(): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }
    var keyboardShownSinceFocus by remember { mutableStateOf(false) }
    // Hidden at some point since it was focused: only a keyboard coming up after that is its own.
    // A keyboard still going down as it was focused (a search closed and opened again quickly)
    // read as its own, dismissed, and the focus was taken away again: no keyboard (recorded).
    var sawHiddenSinceFocus by remember { mutableStateOf(false) }
    if (isFocused) {
        val imeVisible = androidx.compose.foundation.layout.WindowInsets.isImeVisible
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        LaunchedEffect(imeVisible) {
            if (imeVisible) {
                if (sawHiddenSinceFocus) keyboardShownSinceFocus = true
            } else if (keyboardShownSinceFocus) {
                focusManager.clearFocus()
            } else {
                sawHiddenSinceFocus = true
            }
        }
    }
    onFocusEvent { state ->
        if (isFocused != state.isFocused) {
            isFocused = state.isFocused
            if (isFocused) {
                keyboardShownSinceFocus = false
                sawHiddenSinceFocus = false
            }
        }
    }
}

/** A ⋮ button's colours: filled in [highlight] while its menu is [open], so it's clear which
 * button the menu came from (plain otherwise). Pass a [highlight] that stands out from the
 * button's background — on a secondaryContainer bar, the primary colour. */
@Composable
fun menuButtonColors(
    open: Boolean,
    highlight: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.secondaryContainer,
): androidx.compose.material3.IconButtonColors {
    val content = androidx.compose.material3.LocalContentColor.current
    // Don't allocate two animateColorAsState coroutines/Animatables for every scrolled list card
    // whose menu has never been opened.
    var everOpened by remember { mutableStateOf(open) }
    if (open && !everOpened) everOpened = true
    if (!everOpened) {
        return androidx.compose.material3.IconButtonDefaults.iconButtonColors(
            containerColor = highlight.copy(alpha = 0f),
            contentColor = content,
        )
    }
    val container by androidx.compose.animation.animateColorAsState(
        if (open) highlight else highlight.copy(alpha = 0f), label = "menuButtonContainer",
    )
    // The colour that goes on [highlight] (the current content colour for one not in the scheme).
    val onHighlight = androidx.compose.material3.contentColorFor(highlight)
    val tint by androidx.compose.animation.animateColorAsState(if (open) onHighlight else content, label = "menuButtonContent")
    return androidx.compose.material3.IconButtonDefaults.iconButtonColors(containerColor = container, contentColor = tint)
}

/** Called inside a ModalBottomSheet's content: white status-bar icons on the sheet's own window.
 * The sheet never goes under the status bar, so only the dark scrim is behind them; Material
 * picks dark icons in the light theme, which went black on the scrim. */
@Composable
fun LightStatusIconsOnSheet() {
    val view = androidx.compose.ui.platform.LocalView.current
    val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return
    androidx.compose.runtime.SideEffect {
        androidx.core.view.WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
    }
}

/** A ModalBottomSheet state that's hard to close by accident, like the Configure sheet's
 * (DownloadPreviewSheet, which explains the why): a drag must pull the sheet [minDismissDrag]
 * below where it sits open to close it — a shorter one, or a quick flick (Material's fling closes
 * at ~125 dp/s however short the drag), springs back. Back and the scrim still close it. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun rememberSturdySheetState(minDismissDrag: androidx.compose.ui.unit.Dp = 160.dp): androidx.compose.material3.SheetState {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val minDismissDragPx = with(density) { minDismissDrag.toPx() }
    val stateRef = remember { arrayOfNulls<androidx.compose.material3.SheetState>(1) }
    val expandedOffset = remember { androidx.compose.runtime.mutableFloatStateOf(Float.NaN) }
    val state = remember {
        androidx.compose.material3.SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = { with(density) { 200.dp.toPx() } },
            velocityThreshold = { with(density) { 800.dp.toPx() } },
            initialValue = androidx.compose.material3.SheetValue.Hidden,
            confirmValueChange = { target ->
                if (target != androidx.compose.material3.SheetValue.Hidden) true
                else {
                    // Back and the scrim ask with the sheet where it sits (not dragged): those close.
                    val offset = stateRef[0]?.let { runCatching { it.requireOffset() }.getOrNull() }
                    val open = expandedOffset.floatValue
                    val dragged = if (offset == null || open.isNaN()) null else offset - open
                    dragged == null || dragged < 1f || dragged >= minDismissDragPx
                }
            },
            skipHiddenState = false,
        )
    }
    stateRef[0] = state
    // Where the sheet sits open, read whenever it comes to rest there.
    androidx.compose.runtime.LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.currentValue to state.isAnimationRunning }.collect { (value, animating) ->
            if (value == androidx.compose.material3.SheetValue.Expanded && !animating) {
                runCatching { state.requireOffset() }.getOrNull()?.let { expandedOffset.floatValue = it }
            }
        }
    }
    return state
}

/**
 * A vertical scroll modifier that isolates scrolling from Compose's nested scroll tree:
 * it handles dragging and flinging directly on [state] without passing scroll deltas
 * up to parent containers (e.g. preventing child scrolls from moving collapsing headers
 * or pulling down parent bottom sheets).
 */
@Composable
fun Modifier.isolatedVerticalScroll(state: ScrollState): Modifier {
    val flingBehavior = ScrollableDefaults.flingBehavior()
    return this
        .verticalScroll(state, enabled = false)
        .draggable(
            orientation = Orientation.Vertical,
            state = rememberDraggableState { delta ->
                state.dispatchRawDelta(-delta)
            },
            onDragStopped = { velocity ->
                state.scroll {
                    with(flingBehavior) {
                        performFling(-velocity)
                    }
                }
            },
        )
}

/** The floating buttons showing at the bottom of the page (Home's Paste, the Library's scroll to
 * top), by name, each with the room it takes above the navigation pill: the app's snackbars rise
 * above them instead of covering them ([fabClearance], used by MainScreen's snackbar host). */
object FabInset {
    private val heights = androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.unit.Dp>()
    val current: androidx.compose.ui.unit.Dp get() = heights.values.maxOrNull() ?: 0.dp
    fun set(name: String, height: androidx.compose.ui.unit.Dp) { heights[name] = height }
    fun clear(name: String) { heights.remove(name) }
}

/** Reports this floating button's height (plus a gap) to [FabInset] while it's composed and
 * [active]: a page kept composed under another (Home's Paste under the Library) mustn't lift the
 * snackbars on the page in front, where no button is. */
fun Modifier.reportsFabInset(name: String, active: () -> Boolean = { true }): Modifier = composed {
    val density = androidx.compose.ui.platform.LocalDensity.current
    var height by remember { mutableStateOf<androidx.compose.ui.unit.Dp?>(null) }
    val on = active()
    androidx.compose.runtime.SideEffect {
        val h = height
        if (on && h != null) FabInset.set(name, h) else FabInset.clear(name)
    }
    androidx.compose.runtime.DisposableEffect(name) { onDispose { FabInset.clear(name) } }
    onSizeChanged { height = with(density) { it.height.toDp() } + 8.dp }
}
