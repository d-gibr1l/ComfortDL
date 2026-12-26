@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import coil.dispose
import coil.load
import coil.size.Scale
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.util.MediaShape
import com.comfort.app.util.thumbnailCacheKey
import com.comfort.app.util.thumbnailModel
import java.net.URI
import java.util.Date
import kotlin.math.abs

/**
 * Scroll-state bridge between the native [RecyclerView] and [DownloadsHistoryScreen]'s Compose
 * overlays (compact header bar, status bar scrim, scroll-to-top FAB).
 */
@Stable
internal class LibraryRecyclerState {
    var firstVisibleItemIndex by mutableIntStateOf(0)
        internal set
    var firstVisibleItemScrollOffset by mutableIntStateOf(0)
        internal set
    var scrollFraction by mutableFloatStateOf(0f)
        internal set
    var isScrollableEnough by mutableStateOf(false)
        internal set
    var isScrollInProgress by mutableStateOf(false)
        internal set
    var scrollActivityTick by mutableIntStateOf(0)
        internal set
    internal var recyclerView: RecyclerView? = null

    internal fun attachRecyclerView(rv: RecyclerView) {
        recyclerView = rv
        firstVisibleItemIndex = 0
        firstVisibleItemScrollOffset = 0
        scrollFraction = 0f
        isScrollableEnough = false
        isScrollInProgress = false
    }

    internal fun detachRecyclerView(rv: RecyclerView) {
        if (recyclerView === rv) {
            recyclerView = null
            isScrollInProgress = false
        }
    }

    internal fun syncPosition(rv: RecyclerView) {
        val lm = rv.layoutManager as? GridLayoutManager ?: return
        val firstPos = lm.findFirstVisibleItemPosition()
        if (firstPos == RecyclerView.NO_POSITION) return
        val clampedPos = firstPos.coerceAtLeast(0)
        val newOffset = if (clampedPos == 0) {
            val firstView = lm.findViewByPosition(0)
            if (firstView != null) (-firstView.top).coerceAtLeast(0) else 0
        } else 0
        if (firstVisibleItemIndex != clampedPos) firstVisibleItemIndex = clampedPos
        if (firstVisibleItemScrollOffset != newOffset) firstVisibleItemScrollOffset = newOffset
        syncScrollMetrics(rv)
    }

    internal fun syncScrollMetrics(rv: RecyclerView) {
        val extent = rv.computeVerticalScrollExtent()
        val range = rv.computeVerticalScrollRange()
        val offset = rv.computeVerticalScrollOffset()
        isScrollableEnough = extent > 0 && range > extent * 2
        scrollFraction = if (range > extent) {
            (offset.toFloat() / (range - extent).toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    }

    /** Scrubs the RecyclerView to [fraction] (0..1) for the right-edge [FastScroller]. */
    fun scrubToFraction(fraction: Float, dataItemCount: Int) {
        val rv = recyclerView ?: return
        val lm = rv.layoutManager as? GridLayoutManager ?: return
        if (dataItemCount <= 0) return
        rv.stopScroll()
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped <= 0.002f) {
            lm.scrollToPositionWithOffset(0, 0)
            firstVisibleItemIndex = 0
            firstVisibleItemScrollOffset = 0
            scrollFraction = 0f
            return
        }
        val spanCount = lm.spanCount.coerceAtLeast(1)
        val dataRows = (dataItemCount + spanCount - 1) / spanCount
        var cardHeightSum = 0
        var cardCount = 0
        var headerH = 0f
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i)
            val pos = rv.getChildAdapterPosition(child)
            if (pos == 0) {
                headerH = child.height.toFloat()
            } else if (pos > 0 && child.height > 0) {
                cardHeightSum += child.height
                cardCount++
            }
        }
        val avgRowH = if (cardCount > 0) {
            (cardHeightSum.toFloat() / cardCount).coerceAtLeast(1f)
        } else {
            (rv.computeVerticalScrollRange().toFloat() / (dataRows + 1).coerceAtLeast(1)).coerceAtLeast(1f)
        }
        if (clamped >= 0.998f) {
            lm.scrollToPositionWithOffset(dataItemCount, -(avgRowH.toInt() * 2))
            firstVisibleItemIndex = dataItemCount
            firstVisibleItemScrollOffset = 0
            scrollFraction = 1f
            return
        }
        val effectiveHeaderH = if (headerH > 0f) headerH else avgRowH * 2f
        val viewportPx = (rv.height - rv.paddingTop - rv.paddingBottom).coerceAtLeast(1).toFloat()
        val totalHeightPx = effectiveHeaderH + dataRows * avgRowH + rv.paddingBottom
        val maxScrollPx = (totalHeightPx - viewportPx).coerceAtLeast(1f)
        val targetY = clamped * maxScrollPx
        if (targetY < effectiveHeaderH) {
            val offset = targetY.toInt().coerceAtLeast(0)
            lm.scrollToPositionWithOffset(0, -offset)
            firstVisibleItemIndex = 0
            firstVisibleItemScrollOffset = offset
        } else {
            val inDataY = targetY - effectiveHeaderH
            val rowIdx = (inDataY / avgRowH).toInt().coerceIn(0, (dataRows - 1).coerceAtLeast(0))
            val offsetInRow = (inDataY - rowIdx * avgRowH).toInt().coerceAtLeast(0)
            val adapterPos = (1 + rowIdx * spanCount).coerceIn(1, dataItemCount)
            lm.scrollToPositionWithOffset(adapterPos, -offsetInRow)
            firstVisibleItemIndex = adapterPos
            firstVisibleItemScrollOffset = 0
        }
        scrollFraction = clamped
    }

    /** Reads the live pixel scroll offset of item 0 directly from the RecyclerView during Compose's
     * layout/draw traversal (while still reading [firstVisibleItemScrollOffset] for invalidation),
     * keeping [LibraryCompactBar] pixel-locked to the RecyclerView header with 0-frame lag. */
    fun liveHeaderScrollOffsetPx(): Float {
        // Subscribe Compose's layout/draw scope to scroll changes.
        val idx = firstVisibleItemIndex
        val fallback = firstVisibleItemScrollOffset
        val rv = recyclerView ?: return if (idx > 0) Float.POSITIVE_INFINITY else fallback.toFloat()
        val lm = rv.layoutManager as? GridLayoutManager ?: return if (idx > 0) Float.POSITIVE_INFINITY else fallback.toFloat()
        val header = lm.findViewByPosition(0) ?: return Float.POSITIVE_INFINITY
        return (-header.top).coerceAtLeast(0).toFloat()
    }

    fun idAt(point: Offset): String? {
        val rv = recyclerView ?: return null
        val child = rv.findChildViewUnder(point.x, point.y) ?: return null
        val pos = rv.getChildAdapterPosition(child)
        val adapter = rv.adapter as? LibraryRecyclerAdapter ?: return null
        return adapter.modelAtAdapterPosition(pos)?.item?.id
    }

    fun scrollBy(deltaY: Float) {
        val rv = recyclerView ?: return
        val dy = deltaY.toInt()
        if (dy == 0) return
        // Programmatic auto-scroll during DragSelect must bypass the user-scroll lock.
        val lm = rv.layoutManager as? LibraryGridLayoutManager
        val prev = lm?.scrollEnabled ?: true
        if (lm != null) lm.scrollEnabled = true
        rv.scrollBy(0, dy)
        if (lm != null) lm.scrollEnabled = prev
    }

    fun scrollItemToBottomIfOffscreen(
        listIndex: Int,
        visibleClearancePx: Int,
        landingClearancePx: Int = visibleClearancePx,
        skipIfAnyVisible: Boolean = false,
    ) {
        val rv = recyclerView ?: return
        val lm = rv.layoutManager as? GridLayoutManager ?: return
        val existing = lm.findViewByPosition(listIndex)
        if (skipIfAnyVisible && existing != null) return
        val visibleBottom = (rv.height - visibleClearancePx).coerceAtLeast(0)
        if (existing != null && existing.top >= 0 && existing.bottom <= visibleBottom) return
        val landingBottom = (rv.height - landingClearancePx).coerceAtLeast(0)
        val estimatedHeight = existing?.height
            ?: (lm.getChildAt(lm.childCount - 1)?.takeIf { lm.getPosition(it) > 0 }?.height)
            ?: (84 * rv.resources.displayMetrics.density).toInt()
        val targetTop = (landingBottom - estimatedHeight).coerceAtLeast(0)
        lm.scrollToPositionWithOffset(listIndex, targetTop)
        syncPosition(rv)
        rv.post { syncPosition(rv) }
    }

    fun scrollToTop(smooth: Boolean = false) {
        val rv = recyclerView ?: return
        if (!smooth) {
            (rv.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(0, 0)
                ?: rv.scrollToPosition(0)
            firstVisibleItemIndex = 0
            firstVisibleItemScrollOffset = 0
        } else {
            if (firstVisibleItemIndex > 40) {
                rv.scrollToPosition(20)
            }
            rv.smoothScrollToPosition(0)
        }
    }

    /** Smooth-scrolls back to the top and suspends until the scroll settles (or the view detaches),
     * so callers such as the scroll-to-top FAB can keep programmatic scroll guards active for the
     * full animation instead of releasing them on the first frame. */
    suspend fun smoothScrollToTop() {
        val rv = recyclerView ?: return
        if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return
        // Cancel any active downward fling first so startSmoothScroll doesn't fight existing
        // momentum, and do it before attaching the listener so the resulting IDLE state doesn't
        // immediately complete this coroutine.
        rv.stopScroll()
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
            var scrollListener: RecyclerView.OnScrollListener? = null
            var attachListener: View.OnAttachStateChangeListener? = null
            fun cleanup() {
                scrollListener?.let { rv.removeOnScrollListener(it) }
                attachListener?.let { rv.removeOnAttachStateChangeListener(it) }
                scrollListener = null
                attachListener = null
            }
            scrollListener = object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    // End as soon as the smooth scroll finishes OR the user grabs the list to
                    // scroll manually — otherwise isScrollingToTop stays stuck true for the entire
                    // manual drag/fling, keeping the fast scroller hidden and the FAB unresponsive.
                    if (newState == RecyclerView.SCROLL_STATE_IDLE || newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        cleanup()
                        if (cont.isActive) cont.resumeWith(Result.success(Unit))
                    }
                }
            }.also { rv.addOnScrollListener(it) }
            attachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) {
                    cleanup()
                    if (cont.isActive) cont.resumeWith(Result.success(Unit))
                }
            }.also { rv.addOnAttachStateChangeListener(it) }
            cont.invokeOnCancellation { cleanup() }
            // Smooth-scroll to top with the exact same fast speed as stock LinearSmoothScroller,
            // only softening the final deceleration into item 0 (DecelerateInterpolator) so it
            // glides to a stop instead of braking abruptly.
            val scroller = object : androidx.recyclerview.widget.LinearSmoothScroller(rv.context) {
                private val decel = android.view.animation.DecelerateInterpolator(2.6f)
                override fun getVerticalSnapPreference(): Int = SNAP_TO_START
                override fun calculateTimeForDeceleration(dx: Int): Int =
                    (super.calculateTimeForDeceleration(dx) * 1.55f).toInt().coerceAtLeast(220)
                override fun onTargetFound(
                    targetView: View,
                    state: RecyclerView.State,
                    action: RecyclerView.SmoothScroller.Action,
                ) {
                    val dy = calculateDyToMakeVisible(targetView, verticalSnapPreference)
                    val time = calculateTimeForDeceleration(kotlin.math.abs(dy))
                    if (time > 0) {
                        action.update(0, -dy, time, decel)
                    }
                }
            }.apply { targetPosition = 0 }
            if (firstVisibleItemIndex > 40) {
                rv.scrollToPosition(20)
            }
            val lm = rv.layoutManager
            if (lm == null) {
                cleanup()
                if (cont.isActive) cont.resumeWith(Result.success(Unit))
                return@suspendCancellableCoroutine
            }
            lm.startSmoothScroll(scroller)
            if (!lm.isSmoothScrolling) {
                cleanup()
                if (cont.isActive) cont.resumeWith(Result.success(Unit))
            }
        }
    }
}

@Composable
internal fun rememberLibraryRecyclerState(): LibraryRecyclerState = remember { LibraryRecyclerState() }

internal data class LibraryCardColors(
    val cardBg: Int,
    val cardSelectedBg: Int,
    val thumbBg: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val primary: Int,
    val onPrimary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val error: Int,
    val errorContainer: Int,
    val onErrorContainer: Int,
    val ripple: Int,
)

internal data class LibraryRowModel(
    val item: DownloadEntity,
    val displayTitle: String,
    val subtitle: String,
    val dateText: String,
    val sizeText: String,
    val durationText: String?,
    /** A video's quality ("1080p"), from its file's short side as on the grid's tiles. */
    val qualityText: String? = null,
    val isCbz: Boolean = false,
    val deletedCount: Int,
)

/**
 * Native Android [RecyclerView] implementation of the Library list view, hosted inside Compose via
 * [AndroidView]. Item 0 is a [ComposeView] hosting [headerContent] (`LibraryHeader` + audio bar),
 * and every download card is a recycled native Android [View] `ViewHolder` with Coil hardware
 * thumbnails and [ItemTouchHelper] swipe-to-delete — avoiding Compose per-card composition and
 * measurement during flings on budget/midrange CPUs.
 */
@Composable
internal fun LibraryRecyclerList(
    items: List<DownloadEntity>,
    shapes: Map<String, MediaShape>,
    deletedCounts: Map<String, Int>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    activeMenuItemId: String?,
    swipeToRemove: Boolean,
    twoColumns: Boolean,
    reducedMotion: Boolean,
    userScrollEnabled: Boolean,
    bottomPadding: Dp,
    state: LibraryRecyclerState,
    headerContent: @Composable () -> Unit,
    onScrollDelta: (dy: Int, scrollValuePx: Float) -> Unit,
    onTap: (DownloadEntity) -> Unit,
    onLongPress: (DownloadEntity) -> Unit,
    onOpen: (DownloadEntity) -> Unit,
    onOpenBatch: (DownloadEntity) -> Unit,
    onOpenMenu: (item: DownloadEntity, anchorOffset: IntOffset) -> Unit,
    onSwipeDelete: (DownloadEntity) -> Unit,
    onCardTouchDown: () -> Boolean = { false },
    onCardTouchEnd: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme) {
        LibraryCardColors(
            cardBg = scheme.surfaceContainerHigh.toArgb(),
            cardSelectedBg = lerp(scheme.surfaceContainerHigh, scheme.primaryContainer, 0.45f).toArgb(),
            thumbBg = scheme.surfaceContainerHighest.toArgb(),
            onSurface = scheme.onSurface.toArgb(),
            onSurfaceVariant = scheme.onSurfaceVariant.toArgb(),
            primary = scheme.primary.toArgb(),
            onPrimary = scheme.onPrimary.toArgb(),
            secondaryContainer = scheme.secondaryContainer.toArgb(),
            onSecondaryContainer = scheme.onSecondaryContainer.toArgb(),
            error = scheme.error.toArgb(),
            errorContainer = scheme.errorContainer.toArgb(),
            onErrorContainer = scheme.onErrorContainer.toArgb(),
            ripple = scheme.onSurface.copy(alpha = 0.12f).toArgb(),
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val outerDensity = LocalDensity.current
    val bottomPaddingPx = with(outerDensity) { bottomPadding.roundToPx() }
    // Pre-warm the first 30 Library thumbnails into Coil's memory cache shortly after startup
    // (while the user is still on Home) so the very first scroll after a cold start hits RAM
    // cache instead of competing with RenderThread for disk I/O and JPEG/WebP decoding.
    val preloadThumbPx = remember(context) {
        (76f * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    }
    androidx.compose.runtime.LaunchedEffect(items.firstOrNull()?.id, items.size) {
        if (items.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(250)
        val loader = coil.Coil.imageLoader(context)
        for (item in items.take(30)) {
            if (item.thumbnailPath.isNullOrBlank() || item.status == DownloadStatus.DELETED) continue
            val req = coil.request.ImageRequest.Builder(context)
                .data(item.thumbnailModel())
                .size(preloadThumbPx, preloadThumbPx)
                .scale(Scale.FILL)
                .memoryCacheKey(thumbnailCacheKey(item.id))
                .build()
            loader.enqueue(req)
        }
    }
    val unknownSite = remember(context) { context.getString(R.string.unknown_site) }
    // Pre-format immutable row metadata once per item/shape/deletedCount change so selection taps,
    // drag-select, and menu toggles never re-run URI/date/size formatting or DiffUtil over all N items.
    val rowModels = remember(items, shapes, deletedCounts) {
        val df = historyDateFormat()
        items.map { item ->
            val domain = runCatching { URI(item.url).host?.removePrefix("www.") }.getOrNull() ?: unknownSite
            val durMs = shapes[item.id]?.durationMs
            LibraryRowModel(
                item = item,
                displayTitle = songTitle(item.title, item.artist.takeIf { item.isAudio }).ifBlank { item.url },
                subtitle = if (item.isAudio) audioSubtitle(item.artist, item.album) ?: domain else domain,
                dateText = df.format(Date(item.libraryDate)),
                sizeText = context.getString(R.string.size_x, formatFileSize(item.totalBytes)),
                durationText = durMs?.let { formatGridDuration(it) },
                qualityText = shapes[item.id]?.takeIf { !item.isAudio && it.durationMs != null }?.shortSide?.let { qualityLabel(it) },
                isCbz = isCbzDownload(item),
                deletedCount = deletedCounts[item.id] ?: 0,
            )
        }
    }

    val callbacks = remember { LibraryAdapterCallbacks() }
    callbacks.onTap = onTap
    callbacks.onLongPress = onLongPress
    callbacks.onOpen = onOpen
    callbacks.onOpenBatch = onOpenBatch
    callbacks.onOpenMenu = onOpenMenu
    callbacks.onSwipeDelete = onSwipeDelete
    callbacks.onCardTouchDown = onCardTouchDown
    callbacks.onCardTouchEnd = onCardTouchEnd
    // A card swiped away for a delete that was then called off (Cancel on the question, or
    // Android's OK refused) slides back. It stayed swiped off, only the red delete backdrop
    // where it was.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.comfort.app.data.DeletedFiles.kept.collect { ids ->
            val rv = state.recyclerView ?: return@collect
            val adapter = rv.adapter as? LibraryRecyclerAdapter ?: return@collect
            (rv.tag as? LibrarySwipeCallback)?.putBack(rv, ids.map { adapter.positionOfId(it) }.filter { it > 0 })
        }
    }
    callbacks.onScrollDelta = onScrollDelta
    callbacks.headerContentState.value = headerContent
    callbacks.densityState.value = outerDensity
    callbacks.statusBarTopState.value = androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues().calculateTopPadding()

    // Where an item's card is, for the media viewer to shrink back into (ViewerOrigin): a card
    // on the screen, above the nav pill at least in part.
    androidx.compose.runtime.DisposableEffect(state) {
        val locate: (String) -> com.comfort.app.ui.viewer.ViewerOrigin.Look? = locate@{ id ->
            val rv = state.recyclerView?.takeIf { it.isShown } ?: return@locate null
            val at = IntArray(2)
            rv.getLocationInWindow(at)
            for (i in 0 until rv.childCount) {
                val holder = rv.getChildViewHolder(rv.getChildAt(i)) as? CardViewHolder ?: continue
                if (holder.itemId != id) continue
                val look = holder.thumbnailLook() ?: return@locate null
                // Any card showing above the nav pill, even in part (the viewer goes in behind the
                // pill then); one wholly behind it is off the screen.
                return@locate look.takeIf { it.rect.top >= at[1] && it.rect.top < it.visibleBottom - 8f }
            }
            null
        }
        com.comfort.app.ui.viewer.ViewerOrigin.locator = locate
        onDispose {
            if (com.comfort.app.ui.viewer.ViewerOrigin.locator === locate) com.comfort.app.ui.viewer.ViewerOrigin.locator = null
        }
    }

    LibraryHiddenCard(state)

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val rv = LibraryRecyclerView(context, callbacks).apply {
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                // Instant, but for cards leaving because their files were deleted outside the
                // app (see LibraryLeaveAnimator).
                itemAnimator = LibraryLeaveAnimator()
                setItemViewCacheSize(10)
                // Keep the single header ComposeView alive in the pool when scrolled far past
                // the 10-item cache so returning to the top reuses its live composition instead
                // of recreating a 0-height ComposeView mid-scroll.
                recycledViewPool.setMaxRecycledViews(LibraryRecyclerAdapter.VIEW_TYPE_HEADER, 1)
            }
            val lm = LibraryGridLayoutManager(context, if (twoColumns) 2 else 1)
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int = if (position == 0) lm.spanCount else 1
            }
            rv.layoutManager = lm

            val adapter = LibraryRecyclerAdapter(context, colors, twoColumns, reducedMotion, callbacks)
            rv.adapter = adapter
            // Just switched from the grid: the cards come in one after another (LibraryViewSwitch).
            if (!reducedMotion && LibraryViewSwitch.fresh()) LibraryViewSwitch.cascadeIn(rv)

            val swipeCallback = LibrarySwipeCallback(context, adapter, callbacks)
            val swipeHelper = ItemTouchHelper(swipeCallback)
            swipeHelper.attachToRecyclerView(rv)
            swipeCallback.helper = swipeHelper
            rv.tag = swipeCallback

            // Record touch-down X so ItemTouchHelper yields the outer 80dp strips to PageSwipe
            // (matching SwipeToDeleteCard's pageSwipeEdges behavior).
            rv.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                        swipeCallback.lastDownX = e.x
                    }
                    return false
                }
            })

            // The thumbnails' parallax follows the cards when they move without a scroll too:
            // the header growing or shrinking (selecting: it becomes the selection bar) lays the
            // cards out higher or lower, no scroll event, and the pictures stood still in their
            // frames, then all jumped ~24 px at the next scroll event at the end.
            var lastParallaxLayout = Long.MIN_VALUE
            fun computeParallaxLayoutKey(recyclerView: RecyclerView): Long {
                var key = recyclerView.childCount.toLong()
                for (i in 0 until recyclerView.childCount) {
                    val c = recyclerView.getChildAt(i)
                    key = key * 31 + c.top + recyclerView.getChildAdapterPosition(c) * 7919L
                }
                return key
            }
            val preDrawListener = android.view.ViewTreeObserver.OnPreDrawListener {
                // Every row's place (the first row is often the header, whose top stays at 0 as
                // it shrinks and the cards under it move).
                val key = computeParallaxLayoutKey(rv)
                if (key != lastParallaxLayout) {
                    lastParallaxLayout = key
                    adapter.applyParallaxOnly(rv)
                }
                true
            }
            var preDrawAttached = false
            fun attachPreDraw() {
                if (!preDrawAttached && rv.viewTreeObserver.isAlive) {
                    rv.viewTreeObserver.addOnPreDrawListener(preDrawListener)
                    preDrawAttached = true
                }
            }
            fun detachPreDraw() {
                if (preDrawAttached) {
                    if (rv.viewTreeObserver.isAlive) {
                        rv.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
                    }
                    preDrawAttached = false
                }
            }
            rv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { attachPreDraw() }
                override fun onViewDetachedFromWindow(v: View) { detachPreDraw() }
            })
            if (rv.isAttachedToWindow) attachPreDraw()
            rv.onReleasePreDraw = { detachPreDraw() }

            rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val firstPos = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
                    // Only write Compose scroll-offset state while item 0 (header) is visible;
                    // deep in the list, avoid mutating Compose state on every scroll pixel.
                    var stateChanged = false
                    if (state.firstVisibleItemIndex != firstPos) {
                        state.firstVisibleItemIndex = firstPos
                        stateChanged = true
                    }
                    val newOffset = if (firstPos == 0) {
                        val firstView = lm.findViewByPosition(0)
                        if (firstView != null) (-firstView.top).coerceAtLeast(0) else 0
                    } else 0
                    if (state.firstVisibleItemScrollOffset != newOffset) {
                        state.firstVisibleItemScrollOffset = newOffset
                        stateChanged = true
                    }
                    if (dy != 0) {
                        callbacks.onScrollDelta(dy, firstPos * 1_000_000f + newOffset)
                        state.scrollActivityTick++
                    }
                    state.syncScrollMetrics(recyclerView)
                    // Flush Compose snapshot notifications immediately while near the header so
                    // LibraryCompactBar tracks the RecyclerView header in the exact same frame.
                    if (stateChanged && firstPos == 0) {
                        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    }
                    adapter.scrollingDown = dy > 0
                    adapter.applyScrollEffects(recyclerView)
                    // Sync the parallax layout key so the immediately following onPreDraw doesn't
                    // re-run applyParallaxOnly + imageMatrix invalidation twice per scroll frame.
                    lastParallaxLayout = computeParallaxLayoutKey(recyclerView)
                }

                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    val scrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                    adapter.isScrolling = scrolling
                    state.isScrollInProgress = scrolling
                    state.syncScrollMetrics(recyclerView)
                    if (!scrolling) {
                        adapter.scrollingDown = false
                    }
                }
            })

            state.attachRecyclerView(rv)
            rv
        },
        update = { rv ->
            val lm = rv.layoutManager as LibraryGridLayoutManager
            val targetSpan = if (twoColumns) 2 else 1
            if (lm.spanCount != targetSpan) {
                lm.spanCount = targetSpan
            }
            // Disable RecyclerView's own vertical scroll while DragSelect owns the finger.
            lm.scrollEnabled = userScrollEnabled
            if (rv.paddingBottom != bottomPaddingPx) {
                rv.setPadding(0, 0, 0, bottomPaddingPx)
            }
            val adapter = rv.adapter as LibraryRecyclerAdapter
            adapter.updateConfig(
                newColors = colors,
                newTwoColumns = twoColumns,
                newReducedMotion = reducedMotion,
                newSwipeEnabled = !selectionMode && swipeToRemove,
            )
            val modelsChanged = adapter.submitModels(rowModels)
            adapter.updateUiState(selectedIds, selectionMode, activeMenuItemId)
            if (modelsChanged) {
                rv.post {
                    state.syncPosition(rv)
                    adapter.applyScrollEffects(rv)
                }
            }
            state.recyclerView = rv
        },
        onRelease = { rv ->
            rv.onReleasePreDraw?.invoke()
            rv.onReleasePreDraw = null
            state.detachRecyclerView(rv)
        },
    )
}

/**
 * The card whose item is out in the viewer, emptied (ViewerOrigin.hiddenCardId). Its own scope:
 * read in the list's, the change re-ran the AndroidView's update (the whole list resubmitted).
 * Applied before the frame is drawn, the same frame the viewer goes or starts to grow.
 */
@Composable
private fun LibraryHiddenCard(state: LibraryRecyclerState) {
    val id = com.comfort.app.ui.viewer.ViewerOrigin.hiddenCardId
    androidx.compose.runtime.SideEffect {
        val rv = state.recyclerView ?: return@SideEffect
        (rv.adapter as? LibraryRecyclerAdapter)?.setHiddenCard(rv, id)
    }
}

private class LibraryRecyclerView(
    context: Context,
    private val callbacks: LibraryAdapterCallbacks,
) : RecyclerView(context) {
    var onReleasePreDraw: (() -> Unit)? = null
    private var suppressCardPress = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val child = findChildViewUnder(ev.x, ev.y)
            val isCard = child != null && getChildViewHolder(child) is CardViewHolder
            suppressCardPress = isCard && callbacks.onCardTouchDown()
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (suppressCardPress) {
                suppressCardPress = false
                callbacks.onCardTouchEnd()
            }
        }
        return handled
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        val intercepted = super.onInterceptTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN && suppressCardPress) {
            // Keep child cards from receiving ACTION_DOWN so card/button press ripples never flash,
            // while RecyclerView.onTouchEvent still receives ACTION_DOWN and scrolls on first drag.
            return true
        }
        return intercepted
    }
}

private class LibraryGridLayoutManager(context: Context, spanCount: Int) : GridLayoutManager(context, spanCount) {
    var scrollEnabled = true
    override fun canScrollVertically(): Boolean = scrollEnabled && super.canScrollVertically()
}

private class LibraryAdapterCallbacks {
    var onTap: (DownloadEntity) -> Unit = {}
    var onLongPress: (DownloadEntity) -> Unit = {}
    var onOpen: (DownloadEntity) -> Unit = {}
    var onOpenBatch: (DownloadEntity) -> Unit = {}
    var onOpenMenu: (DownloadEntity, IntOffset) -> Unit = { _, _ -> }
    var onSwipeDelete: (DownloadEntity) -> Unit = {}
    var onCardTouchDown: () -> Boolean = { false }
    var onCardTouchEnd: () -> Unit = {}
    var onScrollDelta: (Int, Float) -> Unit = { _, _ -> }
    var headerContentState = androidx.compose.runtime.mutableStateOf<@Composable () -> Unit>({})
    var densityState = androidx.compose.runtime.mutableStateOf<androidx.compose.ui.unit.Density?>(null)
    // The status bar's height as the screen around the list knows it: the header's own new
    // ComposeView only learns it a frame after it's made, and drew one frame 95 px too high.
    var statusBarTopState = androidx.compose.runtime.mutableStateOf<androidx.compose.ui.unit.Dp?>(null)
}

/**
 * The Library list's item animator: everything instant (as with none), except a pass where cards
 * leave because their files were deleted outside the app ([active], set per update by the
 * adapter): they fade out, then the cards after them slide up into the gap.
 */
private class LibraryLeaveAnimator : androidx.recyclerview.widget.DefaultItemAnimator() {
    var active = false

    init {
        supportsChangeAnimations = false
        removeDuration = 220
        moveDuration = 320
    }

    override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
        if (active) return super.animateRemove(holder)
        dispatchRemoveFinished(holder)
        return false
    }

    override fun animateMove(holder: RecyclerView.ViewHolder, fromX: Int, fromY: Int, toX: Int, toY: Int): Boolean {
        if (active) return super.animateMove(holder, fromX, fromY, toX, toY)
        dispatchMoveFinished(holder)
        return false
    }

    override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
        dispatchAddFinished(holder)
        return false
    }

    override fun animateChange(
        oldHolder: RecyclerView.ViewHolder,
        newHolder: RecyclerView.ViewHolder,
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
    ): Boolean {
        if (oldHolder !== newHolder) dispatchChangeFinished(oldHolder, true)
        dispatchChangeFinished(newHolder, false)
        return false
    }
}

private class LibraryRecyclerAdapter(
    context: Context,
    private var colors: LibraryCardColors,
    private var twoColumns: Boolean,
    var reducedMotion: Boolean,
    private val callbacks: LibraryAdapterCallbacks,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        internal const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_CARD = 1
        private const val RISE_DURATION_NANOS = 320_000_000L
        private val PAYLOAD_UI_STATE = Any()
    }

    var swipeEnabled: Boolean = true
        private set
    var isScrolling: Boolean = false
    var scrollingDown: Boolean = false

    private val density = context.resources.displayMetrics.density
    private val thumbPx = (76f * density).toInt().coerceAtLeast(1)
    private val riseTravelPx = 16f * density
    private val riseDistancePx = 140f * density
    private val bottomTriggerPadPx = 24f * density
    private var iconBitmaps = CardIconBitmaps(context, density, colors)
    private var frameLoopScheduled = false

    private var models: List<LibraryRowModel> = emptyList()
    private var idToIndex: Map<String, Int> = emptyMap()
    private var selectedIds: Set<String> = emptySet()
    private var selectionMode: Boolean = false
    private var activeMenuItemId: String? = null
    private val appContext = context.applicationContext

    init {
        setHasStableIds(true)
    }

    fun updateConfig(
        newColors: LibraryCardColors,
        newTwoColumns: Boolean,
        newReducedMotion: Boolean,
        newSwipeEnabled: Boolean,
    ) {
        val colorsChanged = colors != newColors
        val colsChanged = twoColumns != newTwoColumns
        colors = newColors
        twoColumns = newTwoColumns
        reducedMotion = newReducedMotion
        swipeEnabled = newSwipeEnabled
        if (colorsChanged) {
            iconBitmaps = CardIconBitmaps(appContext, density, newColors)
        }
        if (colorsChanged || colsChanged) {
            if (models.isNotEmpty()) notifyItemRangeChanged(1, models.size)
        }
    }

    private var attachedRv: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        attachedRv = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        if (attachedRv === recyclerView) attachedRv = null
    }

    fun submitModels(newModels: List<LibraryRowModel>): Boolean {
        val oldModels = models
        if (oldModels === newModels) return false
        // At the top (the header showing), kept there: with many cards at the top gone at once (a
        // big selection moved to private) the list settled far down on one further on, the header
        // scrolled away without the compact bar coming (it's shown by scrolling), a blank band left
        // at the top (reported).
        // Only when cards left, not on every change: a selection is one, and drag-to-select scrolling
        // down from the top was pulled back up with each card it took.
        val wasAtTop = attachedRv?.canScrollVertically(-1) == false &&
            newModels.size < oldModels.size
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldModels.size
            override fun getNewListSize(): Int = newModels.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldModels[oldItemPosition].item.id == newModels[newItemPosition].item.id

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldModels[oldItemPosition] == newModels[newItemPosition]
        }, false)
        models = newModels
        idToIndex = HashMap<String, Int>(newModels.size * 2).apply {
            for (i in newModels.indices) put(newModels[i].item.id, i)
        }
        // Only cards leaving for files deleted outside the app animate: a fade, then the rest
        // close up. Filters, searches and the like stay instant.
        (attachedRv?.itemAnimator as? LibraryLeaveAnimator)?.let { animator ->
            val leaving = com.comfort.app.data.DeletedFiles.leaving.value
            if (reducedMotion || leaving.isEmpty() || newModels.size >= oldModels.size) {
                animator.active = false
            } else {
                val oldIds = oldModels.mapTo(HashSet(oldModels.size * 2)) { it.item.id }
                val newIds = newModels.mapTo(HashSet(newModels.size * 2)) { it.item.id }
                val removed = oldIds - newIds
                animator.active = removed.isNotEmpty() && newIds.all { it in oldIds } && leaving.containsAll(removed)
            }
        }
        diff.dispatchUpdatesTo(object : androidx.recyclerview.widget.ListUpdateCallback {
            override fun onInserted(position: Int, count: Int) = notifyItemRangeInserted(position + 1, count)
            override fun onRemoved(position: Int, count: Int) = notifyItemRangeRemoved(position + 1, count)
            override fun onMoved(fromPosition: Int, toPosition: Int) = notifyItemMoved(fromPosition + 1, toPosition + 1)
            override fun onChanged(position: Int, count: Int, payload: Any?) = notifyItemRangeChanged(position + 1, count, payload)
        })
        if (wasAtTop) attachedRv?.scrollToPosition(0)
        return true
    }

    fun updateUiState(
        newSelectedIds: Set<String>,
        newSelectionMode: Boolean,
        newActiveMenuItemId: String?,
    ) {
        val oldSelected = selectedIds
        val oldSelectionMode = selectionMode
        val oldMenuId = activeMenuItemId
        if (oldSelected == newSelectedIds && oldSelectionMode == newSelectionMode && oldMenuId == newActiveMenuItemId) {
            return
        }
        selectedIds = newSelectedIds
        selectionMode = newSelectionMode
        activeMenuItemId = newActiveMenuItemId
        if (models.isEmpty()) return
        if (oldSelectionMode != newSelectionMode) {
            notifyItemRangeChanged(1, models.size, PAYLOAD_UI_STATE)
            return
        }
        val changedIds = HashSet<String>()
        for (id in oldSelected) if (id !in newSelectedIds) changedIds.add(id)
        for (id in newSelectedIds) if (id !in oldSelected) changedIds.add(id)
        if (oldMenuId != newActiveMenuItemId) {
            if (oldMenuId != null) changedIds.add(oldMenuId)
            if (newActiveMenuItemId != null) changedIds.add(newActiveMenuItemId)
        }
        for (id in changedIds) {
            val idx = idToIndex[id] ?: continue
            notifyItemChanged(idx + 1, PAYLOAD_UI_STATE)
        }
    }

    /** Where the download [id]'s card is in the adapter, or -1. */
    fun positionOfId(id: String): Int = idToIndex[id]?.let { it + 1 } ?: -1

    fun modelAtAdapterPosition(pos: Int): LibraryRowModel? =
        if (pos in 1..models.size) models[pos - 1] else null

    override fun getItemCount(): Int = models.size + 1

    override fun getItemViewType(position: Int): Int =
        if (position == 0) VIEW_TYPE_HEADER else VIEW_TYPE_CARD

    override fun getItemId(position: Int): Long =
        if (position == 0) 0L else models[position - 1].item.id.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == VIEW_TYPE_HEADER) {
            val cv = ComposeView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    // ComposeView creates a new AndroidComposeView whose root ProvideAndroidCompositionLocals
                    // resets LocalDensity to the unscaled system density, overriding GalleryDlTheme's
                    // UI-scale Density. Re-provide the outer Density so LibraryHeader matches
                    // LibraryCompactBar pixel-for-pixel during the near-top merge.
                    val d = callbacks.densityState.value ?: LocalDensity.current
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalDensity provides d,
                        LocalStatusBarTop provides callbacks.statusBarTopState.value,
                    ) {
                        callbacks.headerContentState.value()
                    }
                }
            }
            // Keep this ViewHolder recyclable with DisposeOnViewTreeLifecycleDestroyed + pool size 1
            // so RecyclerView reuses this exact live ComposeView on return to top rather than
            // dropping it past the view cache and creating a fresh ComposeView (leaking the old one
            // and briefly measuring 0-height mid-scroll).
            return object : RecyclerView.ViewHolder(cv) {}
        }
        return CardViewHolder(parent.context, density, colors, callbacks)
    }

    /** The card whose item is out in the viewer: its thumbnail left empty. */
    private var hiddenCardId: String? = null

    fun setHiddenCard(rv: RecyclerView, id: String?) {
        if (id == hiddenCardId) return
        hiddenCardId = id
        for (i in 0 until rv.childCount) {
            val holder = rv.getChildViewHolder(rv.getChildAt(i)) as? CardViewHolder ?: continue
            holder.setThumbHidden(holder.itemId != null && holder.itemId == id)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (position > 0 && payloads.isNotEmpty() && holder is CardViewHolder) {
            val model = models[position - 1]
            holder.bindUiState(
                model = model,
                selected = model.item.id in selectedIds,
                selectionMode = selectionMode,
                menuOpen = model.item.id == activeMenuItemId,
                colors = colors,
                icons = iconBitmaps,
            )
            return
        }
        onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (position == 0) {
            holder.itemView.visibility = View.VISIBLE
            holder.itemView.alpha = 1f
            holder.itemView.scaleX = 1f
            holder.itemView.scaleY = 1f
            holder.itemView.translationX = 0f
            holder.itemView.translationY = 0f
            return
        }
        val cardHolder = holder as CardViewHolder
        val model = models[position - 1]
        cardHolder.bind(
            model = model,
            selected = model.item.id in selectedIds,
            selectionMode = selectionMode,
            menuOpen = model.item.id == activeMenuItemId,
            colors = colors,
            icons = iconBitmaps,
            twoColumns = twoColumns,
            thumbPx = thumbPx,
        )
        cardHolder.setThumbHidden(model.item.id == hiddenCardId)
        // Continuous smooth rise-in matching the original LibraryScrollMotion: mark newly bound
        // cards RISE_PENDING during scroll without pre-shrinking them before layout (so cards
        // entering from the top on a direction reversal or carried past the bottom rise zone in a
        // fast fling never dip inward on the sides).
        val v = cardHolder.itemView
        cardHolder.setParallaxEnabled(!reducedMotion)
        cardHolder.riseStartNanos = if (!reducedMotion && isScrolling) {
            CardViewHolder.RISE_PENDING
        } else {
            CardViewHolder.RISE_DONE
        }
        v.scaleX = 1f
        v.scaleY = 1f
        v.translationY = 0f
    }

    fun applyParallaxOnly(recyclerView: RecyclerView) {
        if (reducedMotion) return
        val rvHeight = recyclerView.height
        if (rvHeight <= 0) return
        val half = rvHeight / 2f
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child) as? CardViewHolder ?: continue
            val centerY = child.top + child.height / 2f
            holder.applyParallax(((centerY - half) / half).coerceIn(-1f, 1f))
        }
    }

    fun applyScrollEffects(recyclerView: RecyclerView) {
        if (reducedMotion) return
        val rvHeight = recyclerView.height
        if (rvHeight <= 0) return
        val half = rvHeight / 2f
        val edge = rvHeight - recyclerView.paddingBottom + bottomTriggerPadPx
        val now = System.nanoTime()
        var anyRising = false

        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child) as? CardViewHolder ?: continue
            // Thumbnail parallax: image slides gently against its clipped Arch frame.
            val centerY = child.top + child.height / 2f
            val viewportPos = ((centerY - half) / half).coerceIn(-1f, 1f)
            holder.applyParallax(viewportPos)

            // Smooth continuous rise-in matching original Comfort: only cards genuinely entering
            // through the bottom rise zone (0 < posP < 1) rise; cards already past it (entering
            // from the top or carried past in a single fast-fling frame) stay full width.
            if (holder.riseStartNanos == CardViewHolder.RISE_DONE) continue
            val posP = ((edge - child.top) / riseDistancePx).coerceIn(0f, 1f)
            if (holder.riseStartNanos == CardViewHolder.RISE_PENDING) {
                if (posP >= 1f) {
                    holder.riseStartNanos = CardViewHolder.RISE_DONE
                    child.scaleX = 1f
                    child.scaleY = 1f
                    child.translationY = 0f
                    continue
                } else if (posP > 0f) {
                    holder.riseStartNanos = now
                } else {
                    child.pivotX = child.width / 2f
                    child.pivotY = child.height.toFloat()
                    child.scaleX = 0.94f
                    child.scaleY = 0.94f
                    child.translationY = riseTravelPx
                    continue
                }
            }
            val elapsed = (now - holder.riseStartNanos).coerceAtLeast(0L)
            val rawTimed = (elapsed.toFloat() / RISE_DURATION_NANOS).coerceIn(0f, 1f)
            // Ease-out on the 320ms floor (matching original FastOutSlowInEasing) so rising cards
            // reach full width near the bottom instead of lingering narrower mid-screen on flings.
            val timedP = 1f - (1f - rawTimed) * (1f - rawTimed)
            val p = minOf(posP, timedP)
            if (p >= 1f) {
                holder.riseStartNanos = CardViewHolder.RISE_DONE
                child.scaleX = 1f
                child.scaleY = 1f
                child.translationY = 0f
            } else {
                val eased = 1f - (1f - p) * (1f - p)
                val scale = 0.94f + 0.06f * eased
                child.pivotX = child.width / 2f
                child.pivotY = child.height.toFloat()
                child.scaleX = scale
                child.scaleY = scale
                child.translationY = (1f - eased) * riseTravelPx
                if (rawTimed < 1f) anyRising = true
            }
        }
        if (anyRising && !frameLoopScheduled) {
            frameLoopScheduled = true
            recyclerView.postOnAnimation {
                frameLoopScheduled = false
                applyScrollEffects(recyclerView)
            }
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        val cardHolder = holder as? CardViewHolder ?: return
        // Re-arm riseIn on attach (not just onBindViewHolder) so views returning from
        // RecyclerView's offscreen cache (setItemViewCacheSize(10)) also rise smoothly when
        // re-entering from the bottom.
        if (!reducedMotion && isScrolling) {
            cardHolder.riseStartNanos = CardViewHolder.RISE_PENDING
        }
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        val cardHolder = holder as? CardViewHolder ?: return
        cardHolder.itemView.scaleX = 1f
        cardHolder.itemView.scaleY = 1f
        cardHolder.itemView.translationY = 0f
        cardHolder.riseStartNanos = CardViewHolder.RISE_DONE
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        holder.itemView.visibility = View.VISIBLE
        holder.itemView.alpha = 1f
        holder.itemView.scaleX = 1f
        holder.itemView.scaleY = 1f
        holder.itemView.translationY = 0f
        holder.itemView.translationX = 0f
        (holder as? CardViewHolder)?.let {
            it.riseStartNanos = CardViewHolder.RISE_DONE
            it.resetParallax()
        }
    }

    fun getColors(): LibraryCardColors = colors
}

/**
 * Pre-rasterized bitmap drawables for all tiny card icons, built once per theme and shared across
 * every [CardViewHolder] so Skia blits tiny textures from its atlas instead of drawing dozens of
 * VectorDrawable paths on every scroll frame.
 */
private class CardIconBitmaps(
    private val context: Context,
    private val density: Float,
    colors: LibraryCardColors,
) {
    private val res = context.resources

    private fun rasterize(resId: Int, sizeDp: Float, tint: Int): BitmapDrawable? {
        val d = ContextCompat.getDrawable(context, resId)?.mutate() ?: return null
        val px = (sizeDp * density).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px)
        d.setTint(tint)
        d.draw(Canvas(bmp))
        return BitmapDrawable(res, bmp).apply { setBounds(0, 0, px, px) }
    }

    val play = rasterize(R.drawable.ic_widget_play_dark, 12f, AndroidColor.WHITE)
    val music = rasterize(R.drawable.ic_widget_music, 12f, AndroidColor.WHITE)
    val comic = rasterize(R.drawable.ic_ms_menu_book, 12f, AndroidColor.WHITE)
    val layers = rasterize(R.drawable.ic_ms_layers, 12f, AndroidColor.WHITE)
    val warnSmall = rasterize(R.drawable.ic_ms_warning, 12f, 0xFFFFB74D.toInt())
    val date = rasterize(R.drawable.ic_ms_calendar_month, 13f, colors.onSurfaceVariant)
    val size = rasterize(R.drawable.ic_ms_sd_storage, 13f, colors.onSurfaceVariant)
    val warnRow = rasterize(R.drawable.ic_ms_warning, 13f, colors.error)
    val fav = rasterize(R.drawable.ic_ms_favorite, 11f, colors.primary)
    val check = rasterize(R.drawable.ic_notif_success, 13f, colors.onPrimary)
    val batch = rasterize(R.drawable.ic_ms_layers, 24f, colors.onSurface)
    val more = rasterize(R.drawable.ic_ms_more_vert, 22f, colors.onSurface)
    val moreOpen = rasterize(R.drawable.ic_ms_more_vert, 22f, colors.onSecondaryContainer)

    // Pre-rasterized Arch corner masks (card background outside the Arch silhouette, transparent
    // inside) drawn as a single textured quad over thumbImage — replaces canvas.clipPath() so
    // Skia's RenderThread never allocates StencilAttachments per thumbnail during scrolls.
    private fun rasterizeArchMask(bgColor: Int): Bitmap {
        val px = (76f * density).toInt().coerceAtLeast(1)
        val rTop = 38f * density
        val rBot = 13.7f * density
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bgColor)
        val path = Path().apply {
            addRoundRect(
                RectF(0f, 0f, px.toFloat(), px.toFloat()),
                floatArrayOf(rTop, rTop, rTop, rTop, rBot, rBot, rBot, rBot),
                Path.Direction.CW,
            )
        }
        val clearPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
        }
        c.drawPath(path, clearPaint)
        return bmp
    }

    val archMaskNormal: Bitmap = rasterizeArchMask(colors.cardBg)
    val archMaskSelected: Bitmap = rasterizeArchMask(colors.cardSelectedBg)
}

/**
 * Masks [maskedChild] into the Arch silhouette using a pre-rasterized 1-quad corner bitmap
 * instead of `canvas.clipPath()` (eliminating RenderThread StencilAttachment overhead on Mali
 * GPUs while keeping thumbnail parallax and smooth anti-aliased Arch curves).
 */
private class ArchClipFrameLayout(context: Context) : FrameLayout(context) {
    // Redrawn when it changes: a card selected got the selected mask, but the old one stayed on
    // the screen (the thumbnail's view wasn't drawn again), a dark square round the arch on the
    // lighter selected card.
    var maskBitmap: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            invalidate()
        }
    var maskedChild: View? = null

    init {
        clipChildren = true
        clipToPadding = true
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val res = super.drawChild(canvas, child, drawingTime)
        if (child === maskedChild) {
            maskBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        }
        return res
    }
}

private class CardViewHolder(
    private val context: Context,
    private val density: Float,
    initialColors: LibraryCardColors,
    private val callbacks: LibraryAdapterCallbacks,
) : RecyclerView.ViewHolder(LinearLayout(context)) {

    private fun dp(value: Float): Int = (value * density).toInt()
    private fun dpf(value: Float): Float = value * density

    private val cardRow: LinearLayout = itemView as LinearLayout
    private val cardBgDrawable: GradientDrawable
    private val thumbBgDrawable: GradientDrawable
    private val thumbClip: ArchClipFrameLayout
    /** The thumbnail and its badges. */
    private val thumbContainer: FrameLayout
    private val thumbImage: ImageView
    private val thumbPlaceholderIcon: ImageView
    private val durationBadge: TextView
    private val qualityText: TextView
    private val countBadge: TextView
    private val favBadge: ImageView
    private val selectedBadge: ImageView
    private val titleView: TextView
    private val subtitleView: TextView
    private val dateText: TextView
    private val sizeText: TextView
    private val warnText: TextView
    private val batchButton: ImageButton
    private val menuButton: ImageButton
    private val menuOpenBgDrawable: GradientDrawable
    private val menuIdleBgResId: Int

    companion object {
        const val RISE_PENDING = -1L
        const val RISE_DONE = -2L
        private var googleSansCache: Typeface? = null
        private fun googleSans(context: Context): Typeface? =
            googleSansCache ?: androidx.core.content.res.ResourcesCompat.getFont(
                context, R.font.googlesans_bold_subset,
            )?.also { googleSansCache = it }
    }

    var riseStartNanos: Long = RISE_DONE
    private val parallaxMatrix = android.graphics.Matrix()
    private var lastViewportPos: Float = 0f
    private var parallaxEnabled: Boolean = false

    private var currentModel: LibraryRowModel? = null
    private var currentSelectionMode: Boolean = false
    private var lastAppliedColors: LibraryCardColors? = null
    private var lastAppliedIcons: CardIconBitmaps? = null
    private var lastAppliedCardBg: Int = 0
    private var lastAppliedTwoColumns: Boolean? = null
    private var lastThumbKey: String? = null
    private var lastBadgeKind: Int = -1
    private var lastCountIncomplete: Boolean? = null
    private var lastMenuOpen: Boolean? = null

    init {
        cardBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(20f)
            setColor(initialColors.cardBg)
        }
        // The press over the whole card, the thumbnail included: under it (the card's background),
        // the thumbnail's painted arch corners kept the card's colour while the card around them
        // lit up, a box round the arch for as long as it was held.
        val rippleBg = RippleDrawable(
            ColorStateList.valueOf(initialColors.ripple), null,
            cardBgDrawable.constantState?.newDrawable()?.mutate(),
        )

        cardRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBgDrawable
            foreground = rippleBg
            isClickable = true
            isFocusable = true
            // Allow thumbContainer's countBadge (translationX = +6dp) to overhang into the 16dp gap.
            clipChildren = false
            setPadding(dp(12f), dp(8f), dp(8f), dp(8f))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(dp(16f), dp(4f), dp(16f), dp(4f))
            }
        }

        // Single 76dp Arch thumbnail container
        val thumbSize = dp(76f)
        val rTop = dpf(38f)
        val rBot = dpf(13.7f)
        thumbBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(rTop, rTop, rTop, rTop, rBot, rBot, rBot, rBot)
            setColor(initialColors.thumbBg)
        }
        thumbContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(thumbSize, thumbSize)
            clipChildren = false
            clipToPadding = false
        }
        thumbClip = ArchClipFrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(thumbSize, thumbSize)
            background = thumbBgDrawable
        }
        thumbImage = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // ScaleType.MATRIX matches original ShapedThumbnail: keeps the full uncropped portrait
            // bitmap height available for parallax slack instead of pre-cropping to 76dp.
            scaleType = ImageView.ScaleType.MATRIX
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateThumbMatrix() }
        }
        thumbClip.maskedChild = thumbImage
        thumbPlaceholderIcon = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(26f), dp(26f), Gravity.CENTER)
            visibility = View.GONE
        }
        thumbClip.addView(thumbImage)
        thumbClip.addView(thumbPlaceholderIcon)
        thumbContainer.addView(thumbClip)

        val headerTypeface = googleSans(context)
        // Bottom-left duration badge (single TextView with compound drawable)
        durationBadge = TextView(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(AndroidColor.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = headerTypeface ?: Typeface.DEFAULT_BOLD
            compoundDrawablePadding = dp(2f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(6f)
                setColor(AndroidColor.argb(115, 0, 0, 0))
            }
            setPadding(dp(4f), dp(1f), dp(5f), dp(1f))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply { setMargins(dp(6f), 0, 0, dp(6f)) }
            visibility = View.GONE
        }
        thumbContainer.addView(durationBadge)

        // Top-right multi-item / incomplete count badge (single TextView with compound drawable)
        countBadge = TextView(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = headerTypeface ?: Typeface.DEFAULT_BOLD
            compoundDrawablePadding = dp(2f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(12f)
                setColor(AndroidColor.argb(140, 0, 0, 0))
            }
            setPadding(dp(6f), dp(2f), dp(8f), dp(2f))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply { setMargins(0, dp(4f), 0, 0) }
            translationX = dpf(6f)
            visibility = View.GONE
        }
        thumbContainer.addView(countBadge)

        // Top-left favorite badge (single ImageView)
        favBadge = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(5f), dp(5f), 0, 0)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(initialColors.thumbBg)
                alpha = 235
            }
            setPadding(dp(3.5f), dp(3.5f), dp(3.5f), dp(3.5f))
            setImageResource(R.drawable.ic_ms_favorite)
            visibility = View.GONE
        }
        thumbContainer.addView(favBadge)

        // Top-left selected check badge (single ImageView)
        selectedBadge = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(4f), dp(4f), 0, 0)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(initialColors.primary)
            }
            setPadding(dp(4.5f), dp(4.5f), dp(4.5f), dp(4.5f))
            setImageResource(R.drawable.ic_notif_success)
            visibility = View.GONE
        }
        thumbContainer.addView(selectedBadge)

        cardRow.addView(thumbContainer)

        // Text column (5 TextViews, zero nested LinearLayouts!)
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(16f)
            }
        }
        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        subtitleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        dateText = TextView(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(5f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6f) }
        }
        sizeText = TextView(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(5f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2f) }
        }
        warnText = TextView(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(5f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2f) }
            visibility = View.GONE
        }
        textCol.addView(titleView)
        textCol.addView(subtitleView)
        // Date and size, with a video's quality just after them (asked for there), bold, in a light
        // continuous capsule (the app's pills' shape).
        qualityText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(headerTypeface ?: Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            // No font padding and a slim pad: taller than the date and size beside it, its bottom
            // went past the card's text and was cut flat (reported).
            includeFontPadding = false
            setPadding(dp(9f), dp(3f), dp(9f), dp(3f))
            background = ContinuousCapsuleDrawable(initialColors.secondaryContainer)
            setTextColor(initialColors.onSecondaryContainer)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(14f) }
            visibility = View.GONE
        }
        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // As wide as the date and size, so the quality sits right after them.
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(dateText)
            addView(sizeText)
        }
        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(metaCol)
            addView(qualityText)
        }
        textCol.addView(metaRow)
        textCol.addView(warnText)
        cardRow.addView(textCol)

        // Trailing action buttons
        val btnSize = dp(40f)
        val rippleAttr = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, rippleAttr, true)
        menuIdleBgResId = rippleAttr.resourceId
        menuOpenBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(initialColors.secondaryContainer)
        }

        batchButton = ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            setBackgroundResource(menuIdleBgResId)
            setImageResource(R.drawable.ic_nav_photo_library)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            contentDescription = context.getString(R.string.view_items)
            visibility = View.GONE
        }
        menuButton = ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            setBackgroundResource(menuIdleBgResId)
            setImageResource(R.drawable.ic_ms_more_vert)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            contentDescription = context.getString(R.string.more_options)
        }
        cardRow.addView(batchButton)
        cardRow.addView(menuButton)

        // Bind click listeners ONCE (zero lambda allocations during scroll)
        cardRow.setOnClickListener {
            val m = currentModel ?: return@setOnClickListener
            if (currentSelectionMode) {
                callbacks.onTap(m.item)
            } else if (!m.item.thumbnailPath.isNullOrBlank() && m.item.status != DownloadStatus.DELETED) {
                // The thumbnail's place: the viewer grows out of it (ViewerOrigin).
                thumbnailLook()?.let { com.comfort.app.ui.viewer.ViewerOrigin.set(m.item.id, it) }
                callbacks.onOpen(m.item)
            }
        }
        cardRow.setOnLongClickListener {
            val m = currentModel ?: return@setOnLongClickListener false
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            callbacks.onLongPress(m.item)
            true
        }
        batchButton.setOnClickListener {
            val m = currentModel ?: return@setOnClickListener
            callbacks.onOpenBatch(m.item)
        }
        menuButton.setOnClickListener { btn ->
            val m = currentModel ?: return@setOnClickListener
            val loc = IntArray(2)
            btn.getLocationInWindow(loc)
            callbacks.onOpenMenu(m.item, IntOffset(loc[0], loc[1] + btn.height))
        }
    }

    private fun applyThemeColors(colors: LibraryCardColors, icons: CardIconBitmaps) {
        lastAppliedColors = colors
        lastAppliedIcons = icons
        thumbBgDrawable.setColor(colors.thumbBg)
        titleView.setTextColor(colors.onSurface)
        subtitleView.setTextColor(colors.onSurfaceVariant)
        dateText.setTextColor(colors.onSurfaceVariant)
        sizeText.setTextColor(colors.onSurfaceVariant)
        qualityText.setTextColor(colors.onSecondaryContainer)
        (qualityText.background as? ContinuousCapsuleDrawable)?.color = colors.secondaryContainer
        warnText.setTextColor(colors.error)
        dateText.setCompoundDrawablesRelative(icons.date, null, null, null)
        sizeText.setCompoundDrawablesRelative(icons.size, null, null, null)
        warnText.setCompoundDrawablesRelative(icons.warnRow, null, null, null)
        batchButton.setImageDrawable(icons.batch)
        menuOpenBgDrawable.setColor(colors.secondaryContainer)
        lastMenuOpen = null
        thumbPlaceholderIcon.imageTintList = ColorStateList.valueOf(colors.onSurfaceVariant)
        (favBadge.background as GradientDrawable).setColor(colors.thumbBg)
        favBadge.setImageDrawable(icons.fav)
        (selectedBadge.background as GradientDrawable).setColor(colors.primary)
        selectedBadge.setImageDrawable(icons.check)
    }

    private fun updateThumbMatrix() {
        val d = thumbImage.drawable ?: return
        val bw = d.intrinsicWidth.toFloat()
        val bh = d.intrinsicHeight.toFloat()
        val vw = thumbImage.width.toFloat().takeIf { it > 0f } ?: dpf(76f)
        val vh = thumbImage.height.toFloat().takeIf { it > 0f } ?: dpf(76f)
        if (bw <= 0f || bh <= 0f) return
        // Exact original ShapedThumbnail parallax math: centre-crop to fill, 1.18x when parallax
        // is enabled, and slide across the full uncropped vertical slack (large on portrait videos).
        val scale = maxOf(vw / bw, vh / bh) * (if (parallaxEnabled) 1.18f else 1f)
        val slack = ((bh * scale - vh) / 2f).coerceAtLeast(0f)
        val shift = if (parallaxEnabled) -lastViewportPos * slack else 0f
        parallaxMatrix.setScale(scale, scale)
        parallaxMatrix.postTranslate((vw - bw * scale) / 2f, (vh - bh * scale) / 2f + shift)
        thumbImage.imageMatrix = parallaxMatrix
    }

    fun setParallaxEnabled(enabled: Boolean) {
        if (parallaxEnabled == enabled) return
        parallaxEnabled = enabled
        if (!enabled) lastViewportPos = 0f
        updateThumbMatrix()
    }

    val itemId: String? get() = currentModel?.item?.id

    /** Its item out in the viewer: an empty place (alpha, not hidden: thumbnailLook needs it shown). */
    fun setThumbHidden(hidden: Boolean) {
        thumbContainer.alpha = if (hidden) 0f else 1f
    }

    /**
     * The thumbnail as it is on the screen, for the viewer to grow out of and shrink back into:
     * its place, its arch (rasterizeArchMask: half the width on top, 13.7 of 76 below), and the
     * part of its picture it shows (its matrix: the crop and the parallax).
     */
    fun thumbnailLook(): com.comfort.app.ui.viewer.ViewerOrigin.Look? {
        if (thumbClip.width <= 0 || !thumbClip.isShown) return null
        val at = IntArray(2)
        thumbClip.getLocationInWindow(at)
        val tw = thumbClip.width.toFloat()
        val bmp = (thumbImage.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            ?.takeIf { thumbImage.visibility == View.VISIBLE && !it.isRecycled }
        val src = bmp?.let {
            val inv = android.graphics.Matrix()
            if (!thumbImage.imageMatrix.invert(inv)) return@let null
            android.graphics.RectF(0f, 0f, thumbImage.width.toFloat(), thumbImage.height.toFloat()).also { r ->
                inv.mapRect(r)
                r.intersect(0f, 0f, it.width.toFloat(), it.height.toFloat())
            }
        }
        // The nav pill's top (the list's bottom padding reaches 24 dp above it): a thumbnail
        // going under it is cut there as the viewer grows out of it or shrinks back.
        val pillTop = (itemView.parent as? RecyclerView)?.let { rv ->
            val rvAt = IntArray(2)
            rv.getLocationInWindow(rvAt)
            rvAt[1] + rv.height - rv.paddingBottom + 24f * rv.resources.displayMetrics.density
        }
        val bottom = (at[1] + thumbClip.height).toFloat()
        return com.comfort.app.ui.viewer.ViewerOrigin.Look(
            androidx.compose.ui.geometry.Rect(at[0].toFloat(), at[1].toFloat(), (at[0] + thumbClip.width).toFloat(), bottom),
            topRadius = tw / 2f,
            bottomRadius = tw * 13.7f / 76f,
            picture = bmp?.takeIf { src != null && src.width() > 0f && src.height() > 0f },
            pictureSrc = src?.takeIf { bmp != null && it.width() > 0f && it.height() > 0f },
            visibleBottom = pillTop?.takeIf { bottom > it } ?: Float.POSITIVE_INFINITY,
        )
    }

    fun applyParallax(viewportPos: Float) {
        lastViewportPos = viewportPos
        if (!parallaxEnabled) return
        updateThumbMatrix()
    }

    fun resetParallax() {
        lastViewportPos = 0f
        updateThumbMatrix()
    }

    fun bindUiState(
        model: LibraryRowModel,
        selected: Boolean,
        selectionMode: Boolean,
        menuOpen: Boolean,
        colors: LibraryCardColors,
        icons: CardIconBitmaps,
    ) {
        currentModel = model
        currentSelectionMode = selectionMode
        val item = model.item

        val bg = if (selected) colors.cardSelectedBg else colors.cardBg
        if (lastAppliedCardBg != bg) {
            lastAppliedCardBg = bg
            cardBgDrawable.setColor(bg)
        }
        val targetMask = if (selected) icons.archMaskSelected else icons.archMaskNormal
        if (thumbClip.maskBitmap !== targetMask) {
            thumbClip.maskBitmap = targetMask
        }

        // Favorite & selection badges
        favBadge.visibility = if (item.isFavorite && !selected) View.VISIBLE else View.GONE
        selectedBadge.visibility = if (selected) View.VISIBLE else View.GONE

        // Trailing buttons
        batchButton.visibility = if (!selectionMode && item.downloadedItems > 1 && item.status != DownloadStatus.DELETED) {
            View.VISIBLE
        } else View.GONE
        menuButton.visibility = if (!selectionMode) View.VISIBLE else View.GONE
        if (lastMenuOpen != menuOpen) {
            lastMenuOpen = menuOpen
            if (menuOpen) {
                menuButton.background = menuOpenBgDrawable
                menuButton.setImageDrawable(icons.moreOpen)
            } else {
                menuButton.setBackgroundResource(menuIdleBgResId)
                menuButton.setImageDrawable(icons.more)
            }
        }
    }

    fun bind(
        model: LibraryRowModel,
        selected: Boolean,
        selectionMode: Boolean,
        menuOpen: Boolean,
        colors: LibraryCardColors,
        icons: CardIconBitmaps,
        twoColumns: Boolean,
        thumbPx: Int,
    ) {
        currentModel = model
        currentSelectionMode = selectionMode
        val item = model.item
        val hasThumbnail = !item.thumbnailPath.isNullOrBlank() && item.status != DownloadStatus.DELETED

        if (lastAppliedColors != colors || lastAppliedIcons !== icons) {
            applyThemeColors(colors, icons)
            lastBadgeKind = -1
            lastCountIncomplete = null
        }

        if (lastAppliedTwoColumns != twoColumns) {
            lastAppliedTwoColumns = twoColumns
            val side = if (twoColumns) dp(8f) else dp(16f)
            (cardRow.layoutParams as RecyclerView.LayoutParams).setMargins(side, dp(4f), side, dp(4f))
        }

        bindUiState(model, selected, selectionMode, menuOpen, colors, icons)

        // Thumbnail (hardware-backed bitmap, clipped by ViewOutlineProvider's hardware RoundRect)
        if (hasThumbnail) {
            thumbImage.visibility = View.VISIBLE
            thumbPlaceholderIcon.visibility = View.GONE
            val key = "${item.id}|${item.thumbnailPath}|${item.mediaUri}"
            if (lastThumbKey != key) {
                lastThumbKey = key
                thumbClip.background = thumbBgDrawable
                thumbImage.load(item.thumbnailModel()) {
                    crossfade(false)
                    size(thumbPx, thumbPx)
                    scale(Scale.FILL)
                    memoryCacheKey(thumbnailCacheKey(item.id))
                    listener(
                        // Only for the item this row still shows: a row reused before its load
                        // finished (say, for a deleted item with no picture) lost its grey tile
                        // when the old load came in.
                        onSuccess = { _, _ ->
                            if (lastThumbKey == key) {
                                thumbClip.background = null
                                updateThumbMatrix()
                            }
                        },
                        onError = { _, _ ->
                            if (lastThumbKey != key) return@listener
                            thumbClip.background = thumbBgDrawable
                            thumbPlaceholderIcon.setImageResource(if (item.isAudio) R.drawable.ic_widget_music else R.drawable.ic_ms_image)
                            thumbPlaceholderIcon.visibility = View.VISIBLE
                        },
                    )
                }
            }
        } else {
            lastThumbKey = null
            thumbImage.dispose()
            thumbClip.background = thumbBgDrawable
            thumbImage.visibility = View.GONE
            thumbPlaceholderIcon.visibility = View.VISIBLE
            thumbPlaceholderIcon.setImageResource(
                when (item.status) {
                    DownloadStatus.ERRORED -> R.drawable.ic_ms_warning
                    DownloadStatus.DELETED -> R.drawable.ic_ms_delete
                    else -> R.drawable.ic_ms_image
                }
            )
        }

        // Duration / CBZ badge
        val showCbzBadge = model.isCbz && model.durationText == null && !item.isAudio && item.status != DownloadStatus.DELETED
        if (model.durationText != null || item.isAudio || showCbzBadge) {
            durationBadge.visibility = View.VISIBLE
            val badgeKind = when {
                item.isAudio -> 1
                model.durationText != null -> 0
                else -> 2
            }
            if (lastBadgeKind != badgeKind) {
                lastBadgeKind = badgeKind
                val icon = when (badgeKind) {
                    1 -> icons.music
                    0 -> icons.play
                    else -> icons.comic
                }
                durationBadge.setCompoundDrawablesRelative(icon, null, null, null)
            }
            val badgeText = if (badgeKind == 2) "CBZ" else (model.durationText ?: "")
            durationBadge.compoundDrawablePadding = if (badgeText.isNotEmpty()) dp(2f) else 0
            durationBadge.text = badgeText
        } else {
            durationBadge.visibility = View.GONE
        }

        // Multi-item / incomplete count badge
        val missingItems = if (item.status == DownloadStatus.FINISHED && !item.errorMessage.isNullOrBlank()) {
            (item.totalItems - item.downloadedItems).coerceAtLeast(0)
        } else 0
        val incomplete = missingItems > 0 || model.deletedCount > 0
        if (item.status != DownloadStatus.DELETED && (item.downloadedItems > 1 || incomplete)) {
            countBadge.visibility = View.VISIBLE
            if (lastCountIncomplete != incomplete) {
                lastCountIncomplete = incomplete
                countBadge.setCompoundDrawablesRelative(if (incomplete) icons.warnSmall else icons.layers, null, null, null)
                countBadge.setTextColor(if (incomplete) 0xFFFFB74D.toInt() else AndroidColor.WHITE)
            }
            val left = (item.downloadedItems - model.deletedCount).coerceAtLeast(0)
            countBadge.text = if (incomplete) "$left/${maxOf(item.totalItems, item.downloadedItems)}" else "${item.downloadedItems}"
        } else {
            countBadge.visibility = View.GONE
        }

        // Text fields (pre-formatted in LibraryRowModel)
        titleView.text = model.displayTitle
        subtitleView.text = model.subtitle
        dateText.text = model.dateText
        sizeText.text = model.sizeText
        if (model.qualityText != null) {
            qualityText.visibility = View.VISIBLE
            qualityText.text = model.qualityText
        } else {
            qualityText.visibility = View.GONE
        }

        if (missingItems > 0) {
            warnText.visibility = View.VISIBLE
            warnText.text = item.errorMessage.orEmpty()
        } else if (model.deletedCount > 0) {
            warnText.visibility = View.VISIBLE
            warnText.text = context.resources.getQuantityString(
                R.plurals.x_of_y_deleted_from_phone,
                model.deletedCount,
                model.deletedCount,
                item.downloadedItems,
            )
        } else {
            warnText.visibility = View.GONE
        }
    }
}

private class LibrarySwipeCallback(
    context: Context,
    private val adapter: LibraryRecyclerAdapter,
    private val callbacks: LibraryAdapterCallbacks,
) : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START or ItemTouchHelper.END) {

    private val density = context.resources.displayMetrics.density
    private val edgeZonePx = 80f * density
    private val bgDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 20f * density
    }
    private val deleteIcon = ContextCompat.getDrawable(context, R.drawable.ic_ms_delete)?.mutate()
    var lastDownX: Float = -1f
    private var crossedThreshold: Boolean = false
    var helper: ItemTouchHelper? = null

    /** The cards at [positions], swiped away for a delete that was called off, slide back in.
     * ItemTouchHelper keeps a swiped card off to the side (it redraws it there every frame) until
     * the card leaves the list, so a rebind alone left it there: detached and attached again, the
     * helper lets go of it (clearView puts it back at 0), and it slides in from where it was. */
    fun putBack(recyclerView: RecyclerView, positions: List<Int>) {
        val swiped = positions.mapNotNull { recyclerView.findViewHolderForAdapterPosition(it) }
            .map { it.itemView to it.itemView.translationX }
        helper?.let { it.attachToRecyclerView(null); it.attachToRecyclerView(recyclerView) }
        swiped.forEach { (view, x) ->
            view.translationX = x
            view.animate().translationX(0f).setDuration(if (adapter.reducedMotion) 0L else 220L)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        if (!adapter.swipeEnabled || viewHolder.bindingAdapterPosition == 0) return 0
        // Outer 80dp strips belong to PageSwipe (matching SwipeToDeleteCard's pageSwipeEdges).
        val w = recyclerView.width.toFloat()
        if (w > 0f && lastDownX >= 0f && (lastDownX < edgeZonePx || lastDownX > w - edgeZonePx)) {
            return 0
        }
        return super.getSwipeDirs(recyclerView, viewHolder)
    }

    override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = 0.4f

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        super.clearView(recyclerView, viewHolder)
        crossedThreshold = false
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ): Boolean = false

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val pos = viewHolder.bindingAdapterPosition
        val model = adapter.modelAtAdapterPosition(pos) ?: return
        crossedThreshold = false
        viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        callbacks.onSwipeDelete(model.item)
    }

    override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean,
    ) {
        val v = viewHolder.itemView
        if (isCurrentlyActive && v.width > 0) {
            val over = abs(dX) >= v.width * 0.4f
            if (over != crossedThreshold) {
                crossedThreshold = over
                val feedback = if (over) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.VIRTUAL_KEY
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
                v.performHapticFeedback(feedback)
            }
        }
        if (dX != 0f) {
            val colors = adapter.getColors()
            bgDrawable.setColor(colors.errorContainer)
            bgDrawable.setBounds(v.left, v.top, v.right, v.bottom)
            bgDrawable.draw(c)

            deleteIcon?.let { icon ->
                icon.setTint(colors.onErrorContainer)
                val size = (24f * density).toInt()
                val margin = (24f * density).toInt()
                val top = v.top + (v.height - size) / 2
                val left = if (dX > 0f) v.left + margin else v.right - margin - size
                icon.setBounds(left, top, left + size, top + size)
                icon.draw(c)
            }
        }
        super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
    }
}


/**
 * The Library switching between its list and its grid: the new one's cards come in from just
 * below, fading in, one after another from the top (the header stays as it is). [at] is when the
 * switch was made; what's built within [WINDOW_MS] of it comes in that way.
 */
internal object LibraryViewSwitch {
    private const val WINDOW_MS = 450L
    const val STEP_MS = 28L
    const val MAX_STEPS = 10
    const val DURATION_MS = 320
    const val RISE_DP = 18f

    @Volatile var at = 0L

    fun switched() { at = android.os.SystemClock.uptimeMillis() }

    fun fresh(): Boolean = android.os.SystemClock.uptimeMillis() - at < WINDOW_MS

    /** The list's cards, on the first frame they're laid out (the header, item 0, left alone). */
    fun cascadeIn(rv: RecyclerView) {
        val started = android.os.SystemClock.uptimeMillis()
        val rise = RISE_DP * rv.resources.displayMetrics.density
        val observer = rv.viewTreeObserver
        observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val cards = (0 until rv.childCount).map { rv.getChildAt(it) }
                    .filter { rv.getChildViewHolder(it) is CardViewHolder }
                    .sortedWith(compareBy({ it.top }, { it.left }))
                if (cards.isEmpty() && android.os.SystemClock.uptimeMillis() - started < 800L) return true
                if (rv.viewTreeObserver.isAlive) rv.viewTreeObserver.removeOnPreDrawListener(this)
                cards.forEachIndexed { i, card ->
                    card.alpha = 0f
                    card.translationY = rise
                    card.animate().alpha(1f).translationY(0f)
                        .setStartDelay(minOf(i, MAX_STEPS) * STEP_MS)
                        .setDuration(DURATION_MS.toLong())
                        .setInterpolator(android.view.animation.DecelerateInterpolator(2f))
                        .start()
                }
                return true
            }
        })
    }
}

/** The app's continuous capsule ([com.comfort.app.theme.ContinuousCapsuleShape]) as a View
 * background, filled with [color]. */
private class ContinuousCapsuleDrawable(color: Int) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private var path: android.graphics.Path? = null
    var color: Int
        get() = paint.color
        set(value) { if (paint.color != value) { paint.color = value; invalidateSelf() } }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val outline = com.comfort.app.theme.ContinuousCapsuleShape.createOutline(
            androidx.compose.ui.geometry.Size(bounds.width().toFloat(), bounds.height().toFloat()),
            androidx.compose.ui.unit.LayoutDirection.Ltr,
            androidx.compose.ui.unit.Density(1f),
        )
        path = when (outline) {
            is androidx.compose.ui.graphics.Outline.Generic -> android.graphics.Path(outline.path.asAndroidPath())
            is androidx.compose.ui.graphics.Outline.Rounded -> android.graphics.Path().apply {
                val rr = outline.roundRect
                addRoundRect(0f, 0f, rr.width, rr.height, rr.topLeftCornerRadius.x, rr.topLeftCornerRadius.y, android.graphics.Path.Direction.CW)
            }
            is androidx.compose.ui.graphics.Outline.Rectangle -> android.graphics.Path().apply {
                addRect(0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(), android.graphics.Path.Direction.CW)
            }
        }.apply { offset(bounds.left.toFloat(), bounds.top.toFloat()) }
    }

    override fun draw(canvas: android.graphics.Canvas) {
        path?.let { canvas.drawPath(it, paint) }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
