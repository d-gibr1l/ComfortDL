package com.comfort.app.ui.comic

import android.content.Context
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Dimension
import coil.size.Size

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

internal fun performComicZoomHaptic(
    view: android.view.View,
    haptics: HapticFeedback,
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

/** Maps a vertical-mode LazyColumn position (where index `0` is the Starting card, `1..totalPages`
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
 *   upgrades seamlessly to high-res using the 1x cache entry as a zero-flicker placeholder. */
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
