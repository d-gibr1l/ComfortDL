package com.comfort.app.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
    internal var recyclerView: RecyclerView? = null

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
    val deletedCount: Int,
    val selected: Boolean,
    val selectionMode: Boolean,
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
    swipeToRemove: Boolean,
    twoColumns: Boolean,
    reducedMotion: Boolean,
    bottomPadding: Dp,
    state: LibraryRecyclerState,
    headerContent: @Composable () -> Unit,
    onScrollDelta: (dy: Int) -> Unit,
    onTap: (DownloadEntity) -> Unit,
    onLongPress: (DownloadEntity) -> Unit,
    onOpen: (DownloadEntity) -> Unit,
    onOpenBatch: (DownloadEntity) -> Unit,
    onOpenMenu: (item: DownloadEntity, anchorOffset: IntOffset) -> Unit,
    onSwipeDelete: (DownloadEntity) -> Unit,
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
            error = scheme.error.toArgb(),
            errorContainer = scheme.errorContainer.toArgb(),
            onErrorContainer = scheme.onErrorContainer.toArgb(),
            ripple = scheme.onSurface.copy(alpha = 0.12f).toArgb(),
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val bottomPaddingPx = with(LocalDensity.current) { bottomPadding.roundToPx() }
    val unknownSite = remember(context) { context.getString(R.string.unknown_site) }
    // Pre-format strings once per item change so onBindViewHolder does zero URI parsing,
    // regex matching, or SimpleDateFormat formatting during flings.
    val rowModels = remember(items, shapes, deletedCounts, selectedIds, selectionMode) {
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
                deletedCount = deletedCounts[item.id] ?: 0,
                selected = item.id in selectedIds,
                selectionMode = selectionMode,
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
    callbacks.onScrollDelta = onScrollDelta
    callbacks.headerContent = headerContent

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val rv = RecyclerView(context).apply {
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                itemAnimator = null
                setItemViewCacheSize(10)
            }
            val lm = GridLayoutManager(context, if (twoColumns) 2 else 1)
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int = if (position == 0) lm.spanCount else 1
            }
            rv.layoutManager = lm

            val adapter = LibraryRecyclerAdapter(context, colors, twoColumns, reducedMotion, callbacks)
            rv.adapter = adapter

            val swipeHelper = ItemTouchHelper(LibrarySwipeCallback(context, adapter, callbacks))
            swipeHelper.attachToRecyclerView(rv)
            rv.tag = swipeHelper

            rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val firstPos = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
                    // Only write Compose scroll-offset state while item 0 (header) is visible;
                    // deep in the list, avoid mutating Compose state on every scroll pixel.
                    if (state.firstVisibleItemIndex != firstPos) {
                        state.firstVisibleItemIndex = firstPos
                    }
                    val newOffset = if (firstPos == 0) {
                        val firstView = lm.findViewByPosition(0)
                        if (firstView != null) (-firstView.top).coerceAtLeast(0) else 0
                    } else 0
                    if (state.firstVisibleItemScrollOffset != newOffset) {
                        state.firstVisibleItemScrollOffset = newOffset
                    }
                    if (dy != 0) {
                        callbacks.onScrollDelta(dy)
                    }
                    adapter.scrollingDown = dy > 0
                }

                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    adapter.isScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                        adapter.scrollingDown = false
                    }
                }
            })

            state.recyclerView = rv
            rv
        },
        update = { rv ->
            val lm = rv.layoutManager as GridLayoutManager
            val targetSpan = if (twoColumns) 2 else 1
            if (lm.spanCount != targetSpan) {
                lm.spanCount = targetSpan
            }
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
            adapter.submitModels(rowModels)
            state.recyclerView = rv
        },
    )
}

private class LibraryAdapterCallbacks {
    var onTap: (DownloadEntity) -> Unit = {}
    var onLongPress: (DownloadEntity) -> Unit = {}
    var onOpen: (DownloadEntity) -> Unit = {}
    var onOpenBatch: (DownloadEntity) -> Unit = {}
    var onOpenMenu: (DownloadEntity, IntOffset) -> Unit = { _, _ -> }
    var onSwipeDelete: (DownloadEntity) -> Unit = {}
    var onScrollDelta: (Int) -> Unit = {}
    var headerContent: @Composable () -> Unit = {}
}

private class LibraryRecyclerAdapter(
    context: Context,
    private var colors: LibraryCardColors,
    private var twoColumns: Boolean,
    private var reducedMotion: Boolean,
    private val callbacks: LibraryAdapterCallbacks,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_CARD = 1
        private val RISE_INTERPOLATOR = DecelerateInterpolator(2f)
    }

    var swipeEnabled: Boolean = true
        private set
    var isScrolling: Boolean = false
    var scrollingDown: Boolean = false

    private val density = context.resources.displayMetrics.density
    private val thumbPx = (76f * density).toInt().coerceAtLeast(1)
    private val risePx = 20f * density

    private var models: List<LibraryRowModel> = emptyList()
    private var headerComposeView: ComposeView? = null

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
        headerComposeView?.setContent { callbacks.headerContent() }
        if (colorsChanged || colsChanged) {
            if (models.isNotEmpty()) notifyItemRangeChanged(1, models.size)
        }
    }

    fun submitModels(newModels: List<LibraryRowModel>) {
        val oldModels = models
        if (oldModels === newModels) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldModels.size
            override fun getNewListSize(): Int = newModels.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldModels[oldItemPosition].item.id == newModels[newItemPosition].item.id

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldModels[oldItemPosition] == newModels[newItemPosition]
        }, false)
        models = newModels
        diff.dispatchUpdatesTo(object : androidx.recyclerview.widget.ListUpdateCallback {
            override fun onInserted(position: Int, count: Int) = notifyItemRangeInserted(position + 1, count)
            override fun onRemoved(position: Int, count: Int) = notifyItemRangeRemoved(position + 1, count)
            override fun onMoved(fromPosition: Int, toPosition: Int) = notifyItemMoved(fromPosition + 1, toPosition + 1)
            override fun onChanged(position: Int, count: Int, payload: Any?) = notifyItemRangeChanged(position + 1, count, payload)
        })
    }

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
                setContent { callbacks.headerContent() }
            }
            headerComposeView = cv
            return object : RecyclerView.ViewHolder(cv) {}
        }
        return CardViewHolder(parent.context, density, colors)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (position == 0) return
        val cardHolder = holder as CardViewHolder
        val model = models[position - 1]
        cardHolder.bind(
            model = model,
            colors = colors,
            twoColumns = twoColumns,
            thumbPx = thumbPx,
            callbacks = callbacks,
        )
        // Smooth hardware-accelerated rise-in on cards entering from the bottom during scroll.
        val v = cardHolder.itemView
        v.animate().cancel()
        if (!reducedMotion && isScrolling && scrollingDown) {
            v.scaleX = 0.94f
            v.scaleY = 0.94f
            v.translationY = risePx
            v.pivotY = v.height.takeIf { it > 0 }?.toFloat() ?: (92f * density)
            v.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(260L)
                .setInterpolator(RISE_INTERPOLATOR)
                .start()
        } else {
            v.scaleX = 1f
            v.scaleY = 1f
            v.translationY = 0f
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        holder.itemView.animate().cancel()
        holder.itemView.scaleX = 1f
        holder.itemView.scaleY = 1f
        holder.itemView.translationY = 0f
        holder.itemView.translationX = 0f
    }

    fun getColors(): LibraryCardColors = colors
}

private class CardViewHolder(
    private val context: Context,
    private val density: Float,
    initialColors: LibraryCardColors,
) : RecyclerView.ViewHolder(FrameLayout(context)) {

    private fun dp(value: Float): Int = (value * density).toInt()
    private fun dpf(value: Float): Float = value * density

    private val outer: FrameLayout = itemView as FrameLayout
    private val cardRow: LinearLayout
    private val cardBgDrawable: GradientDrawable
    private val thumbBgDrawable: GradientDrawable
    private val thumbImage: ImageView
    private val thumbPlaceholderIcon: ImageView
    private val durationBadge: LinearLayout
    private val durationIcon: ImageView
    private val durationText: TextView
    private val countBadge: LinearLayout
    private val countIcon: ImageView
    private val countText: TextView
    private val favBadge: FrameLayout
    private val favIcon: ImageView
    private val selectedBadge: FrameLayout
    private val selectedIcon: ImageView
    private val titleView: TextView
    private val subtitleView: TextView
    private val dateIcon: ImageView
    private val dateText: TextView
    private val sizeIcon: ImageView
    private val sizeText: TextView
    private val warnRow: LinearLayout
    private val warnIcon: ImageView
    private val warnText: TextView
    private val batchButton: ImageButton
    private val menuButton: ImageButton

    private var currentModel: LibraryRowModel? = null
    private var lastAppliedCardBg: Int = 0
    private var lastAppliedTwoColumns: Boolean? = null

    init {
        outer.layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        outer.setPadding(dp(16f), dp(4f), dp(16f), dp(4f))

        cardBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(20f)
            setColor(initialColors.cardBg)
        }
        val rippleBg = RippleDrawable(ColorStateList.valueOf(initialColors.ripple), cardBgDrawable, null)

        cardRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rippleBg
            isClickable = true
            isFocusable = true
            setPadding(dp(12f), dp(8f), dp(8f), dp(8f))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        outer.addView(cardRow)

        // 76dp Arch thumbnail box
        val thumbSize = dp(76f)
        val thumbContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(thumbSize, thumbSize)
            clipChildren = false
            clipToPadding = false
        }
        thumbBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(18f)
            setColor(initialColors.thumbBg)
        }
        val thumbCornerPx = dpf(18f)
        val thumbFrame = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(thumbSize, thumbSize)
            background = thumbBgDrawable
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, thumbCornerPx)
                }
            }
            clipToOutline = true
        }
        thumbImage = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        thumbPlaceholderIcon = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(26f), dp(26f), Gravity.CENTER)
            visibility = View.GONE
        }
        thumbFrame.addView(thumbImage)
        thumbFrame.addView(thumbPlaceholderIcon)
        thumbContainer.addView(thumbFrame)

        // Bottom-left duration badge
        durationBadge = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(6f)
                setColor(AndroidColor.argb(115, 0, 0, 0))
            }
            setPadding(dp(3f), dp(1f), dp(5f), dp(1f))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply { setMargins(dp(6f), 0, 0, dp(6f)) }
            visibility = View.GONE
        }
        durationIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f))
            imageTintList = ColorStateList.valueOf(AndroidColor.WHITE)
        }
        durationText = TextView(context).apply {
            setTextColor(AndroidColor.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(2f), 0, 0, 0)
        }
        durationBadge.addView(durationIcon)
        durationBadge.addView(durationText)
        thumbContainer.addView(durationBadge)

        // Top-right multi-item / incomplete count badge
        countBadge = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(12f)
                setColor(AndroidColor.argb(140, 0, 0, 0))
            }
            setPadding(dp(6f), dp(2f), dp(7f), dp(2f))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply { setMargins(0, dp(4f), 0, 0) }
            translationX = dpf(4f)
            visibility = View.GONE
        }
        countIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f))
        }
        countText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(2f), 0, 0, 0)
        }
        countBadge.addView(countIcon)
        countBadge.addView(countText)
        thumbContainer.addView(countBadge)

        // Top-left favorite badge
        favBadge = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(5f), dp(5f), 0, 0)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(initialColors.thumbBg)
                alpha = 235
            }
            visibility = View.GONE
        }
        favIcon = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(11f), dp(11f), Gravity.CENTER)
            setImageResource(R.drawable.ic_ms_favorite)
        }
        favBadge.addView(favIcon)
        thumbContainer.addView(favBadge)

        // Top-left selected check badge
        selectedBadge = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(4f), dp(4f), 0, 0)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(initialColors.primary)
            }
            visibility = View.GONE
        }
        selectedIcon = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(13f), dp(13f), Gravity.CENTER)
            setImageResource(R.drawable.ic_notif_success)
        }
        selectedBadge.addView(selectedIcon)
        thumbContainer.addView(selectedBadge)

        cardRow.addView(thumbContainer)

        // Text column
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
        textCol.addView(titleView)
        textCol.addView(subtitleView)

        val dateRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6f) }
        }
        dateIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(13f), dp(13f))
            setImageResource(R.drawable.ic_ms_calendar_month)
        }
        dateText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5f), 0, 0, 0)
        }
        dateRow.addView(dateIcon)
        dateRow.addView(dateText)
        textCol.addView(dateRow)

        val sizeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2f) }
        }
        sizeIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(13f), dp(13f))
            setImageResource(R.drawable.ic_ms_folder)
        }
        sizeText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5f), 0, 0, 0)
        }
        sizeRow.addView(sizeIcon)
        sizeRow.addView(sizeText)
        textCol.addView(sizeRow)

        warnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2f) }
            visibility = View.GONE
        }
        warnIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(13f), dp(13f))
            setImageResource(R.drawable.ic_notif_error)
        }
        warnText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5f), 0, 0, 0)
        }
        warnRow.addView(warnIcon)
        warnRow.addView(warnText)
        textCol.addView(warnRow)

        cardRow.addView(textCol)

        // Trailing action buttons
        val btnSize = dp(40f)
        val rippleAttr = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, rippleAttr, true)

        batchButton = ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            setBackgroundResource(rippleAttr.resourceId)
            setImageResource(R.drawable.ic_nav_photo_library)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            contentDescription = context.getString(R.string.view_items)
            visibility = View.GONE
        }
        menuButton = ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            setBackgroundResource(rippleAttr.resourceId)
            setImageResource(R.drawable.ic_ms_more_vert)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            contentDescription = context.getString(R.string.more_options)
        }
        cardRow.addView(batchButton)
        cardRow.addView(menuButton)
    }

    fun bind(
        model: LibraryRowModel,
        colors: LibraryCardColors,
        twoColumns: Boolean,
        thumbPx: Int,
        callbacks: LibraryAdapterCallbacks,
    ) {
        currentModel = model
        val item = model.item
        val hasThumbnail = !item.thumbnailPath.isNullOrBlank() && item.status != DownloadStatus.DELETED

        if (lastAppliedTwoColumns != twoColumns) {
            lastAppliedTwoColumns = twoColumns
            val side = if (twoColumns) dp(8f) else dp(16f)
            outer.setPadding(side, dp(4f), side, dp(4f))
        }

        val bg = if (model.selected) colors.cardSelectedBg else colors.cardBg
        if (lastAppliedCardBg != bg) {
            lastAppliedCardBg = bg
            cardBgDrawable.setColor(bg)
        }

        thumbBgDrawable.setColor(colors.thumbBg)
        titleView.setTextColor(colors.onSurface)
        subtitleView.setTextColor(colors.onSurfaceVariant)
        val variantTint = ColorStateList.valueOf(colors.onSurfaceVariant)
        dateIcon.imageTintList = variantTint
        dateText.setTextColor(colors.onSurfaceVariant)
        sizeIcon.imageTintList = variantTint
        sizeText.setTextColor(colors.onSurfaceVariant)
        warnIcon.imageTintList = ColorStateList.valueOf(colors.error)
        warnText.setTextColor(colors.error)
        val iconTint = ColorStateList.valueOf(colors.onSurface)
        batchButton.imageTintList = iconTint
        menuButton.imageTintList = iconTint

        // Thumbnail (hardware-backed bitmap, clipped by ViewOutlineProvider's hardware RoundRect)
        if (hasThumbnail) {
            thumbImage.visibility = View.VISIBLE
            thumbPlaceholderIcon.visibility = View.GONE
            thumbImage.load(item.thumbnailModel()) {
                crossfade(false)
                size(thumbPx, thumbPx)
                scale(Scale.FILL)
                memoryCacheKey(thumbnailCacheKey(item.id))
                listener(
                    onError = { _, _ ->
                        thumbPlaceholderIcon.setImageResource(if (item.isAudio) R.drawable.ic_widget_music else R.drawable.ic_ms_image)
                        thumbPlaceholderIcon.imageTintList = variantTint
                        thumbPlaceholderIcon.visibility = View.VISIBLE
                    },
                )
            }
        } else {
            thumbImage.visibility = View.GONE
            thumbPlaceholderIcon.visibility = View.VISIBLE
            thumbPlaceholderIcon.setImageResource(
                when (item.status) {
                    DownloadStatus.ERRORED -> R.drawable.ic_notif_error
                    DownloadStatus.DELETED -> R.drawable.ic_ms_delete
                    else -> R.drawable.ic_ms_image
                }
            )
            thumbPlaceholderIcon.imageTintList = variantTint
        }

        // Duration badge
        if (model.durationText != null || item.isAudio) {
            durationBadge.visibility = View.VISIBLE
            durationIcon.setImageResource(if (item.isAudio) R.drawable.ic_widget_music else R.drawable.ic_widget_play_dark)
            if (model.durationText != null) {
                durationText.visibility = View.VISIBLE
                durationText.text = model.durationText
            } else {
                durationText.visibility = View.GONE
            }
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
            val tint = if (incomplete) 0xFFFFB74D.toInt() else AndroidColor.WHITE
            countIcon.setImageResource(if (incomplete) R.drawable.ic_notif_error else R.drawable.ic_nav_photo_library)
            countIcon.imageTintList = ColorStateList.valueOf(tint)
            countText.setTextColor(tint)
            val left = (item.downloadedItems - model.deletedCount).coerceAtLeast(0)
            countText.text = if (incomplete) "$left/${maxOf(item.totalItems, item.downloadedItems)}" else "${item.downloadedItems}"
        } else {
            countBadge.visibility = View.GONE
        }

        // Favorite & selection badges
        if (item.isFavorite && !model.selected) {
            favBadge.visibility = View.VISIBLE
            (favBadge.background as GradientDrawable).setColor(colors.thumbBg)
            favIcon.imageTintList = ColorStateList.valueOf(colors.primary)
        } else {
            favBadge.visibility = View.GONE
        }
        if (model.selected) {
            selectedBadge.visibility = View.VISIBLE
            (selectedBadge.background as GradientDrawable).setColor(colors.primary)
            selectedIcon.imageTintList = ColorStateList.valueOf(colors.onPrimary)
        } else {
            selectedBadge.visibility = View.GONE
        }

        // Text fields (pre-formatted in LibraryRowModel)
        titleView.text = model.displayTitle
        subtitleView.text = model.subtitle
        dateText.text = model.dateText
        sizeText.text = model.sizeText

        if (missingItems > 0) {
            warnRow.visibility = View.VISIBLE
            warnText.text = item.errorMessage.orEmpty()
        } else if (model.deletedCount > 0) {
            warnRow.visibility = View.VISIBLE
            warnText.text = context.resources.getQuantityString(
                R.plurals.x_of_y_deleted_from_phone,
                model.deletedCount,
                model.deletedCount,
                item.downloadedItems,
            )
        } else {
            warnRow.visibility = View.GONE
        }

        // Trailing buttons
        batchButton.visibility = if (!model.selectionMode && item.downloadedItems > 1 && item.status != DownloadStatus.DELETED) {
            View.VISIBLE
        } else View.GONE
        menuButton.visibility = if (!model.selectionMode) View.VISIBLE else View.GONE

        cardRow.setOnClickListener {
            val m = currentModel ?: return@setOnClickListener
            if (m.selectionMode) {
                callbacks.onTap(m.item)
            } else if (!m.item.thumbnailPath.isNullOrBlank() && m.item.status != DownloadStatus.DELETED) {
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
}

private class LibrarySwipeCallback(
    context: Context,
    private val adapter: LibraryRecyclerAdapter,
    private val callbacks: LibraryAdapterCallbacks,
) : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START or ItemTouchHelper.END) {

    private val density = context.resources.displayMetrics.density
    private val bgDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 20f * density
    }
    private val deleteIcon = ContextCompat.getDrawable(context, R.drawable.ic_ms_delete)?.mutate()

    override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        if (!adapter.swipeEnabled || viewHolder.bindingAdapterPosition == 0) return 0
        return super.getSwipeDirs(recyclerView, viewHolder)
    }

    override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = 0.4f

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ): Boolean = false

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val pos = viewHolder.bindingAdapterPosition
        val model = adapter.modelAtAdapterPosition(pos) ?: return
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
        if (dX != 0f) {
            val colors = adapter.getColors()
            bgDrawable.setColor(colors.errorContainer)
            val padX = v.paddingLeft
            val padY = v.paddingTop
            bgDrawable.setBounds(v.left + padX, v.top + padY, v.right - padX, v.bottom - padY)
            bgDrawable.draw(c)

            deleteIcon?.let { icon ->
                icon.setTint(colors.onErrorContainer)
                val size = (24f * density).toInt()
                val margin = (24f * density).toInt()
                val top = v.top + (v.height - size) / 2
                val left = if (dX > 0f) v.left + padX + margin else v.right - padX - margin - size
                icon.setBounds(left, top, left + size, top + size)
                icon.draw(c)
            }
        }
        super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
    }
}
