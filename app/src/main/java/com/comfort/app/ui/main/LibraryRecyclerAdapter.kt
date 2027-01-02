package com.comfort.app.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.IntOffset
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import kotlin.math.abs

internal class LibraryAdapterCallbacks {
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
internal class LibraryLeaveAnimator : androidx.recyclerview.widget.DefaultItemAnimator() {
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

internal class LibraryRecyclerAdapter(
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

    private val stableIds = HashMap<String, Long>()
    private var nextStableId = 1L

    override fun getItemId(position: Int): Long {
        if (position == 0) return 0L
        val id = models[position - 1].item.id
        return stableIds.getOrPut(id) { nextStableId++ }
    }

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

internal class LibrarySwipeCallback(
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
