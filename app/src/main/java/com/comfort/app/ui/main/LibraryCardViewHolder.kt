package com.comfort.app.ui.main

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
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.unit.IntOffset
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.size.Scale
import com.comfort.app.R
import com.comfort.app.data.DownloadStatus
import com.comfort.app.util.thumbnailCacheKey
import com.comfort.app.util.thumbnailModel

/**
 * Pre-rasterized bitmap drawables for all tiny card icons, built once per theme and shared across
 * every [CardViewHolder] so Skia blits tiny textures from its atlas instead of drawing dozens of
 * VectorDrawable paths on every scroll frame.
 */
internal class CardIconBitmaps(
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

internal class CardViewHolder(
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
            pictureSrc = src?.takeIf { it.width() > 0f && it.height() > 0f },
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
