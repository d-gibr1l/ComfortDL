@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.ui.icons.filled.DownloadForOffline
import com.comfort.app.ui.icons.outlined.DownloadForOffline

internal data class NavTab(
    @param:androidx.annotation.StringRes val labelRes: Int,
    @param:androidx.annotation.DrawableRes val iconRes: Int = 0,
    @param:androidx.annotation.DrawableRes val selectedIconRes: Int = 0,
    // Instead of the drawables: a Material icon (the Queue's, as on the Library's header).
    val vector: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val selectedVector: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    val label: String @Composable get() = stringResource(labelRes)
    val icon: androidx.compose.ui.graphics.vector.ImageVector @Composable get() = vector ?: androidx.compose.ui.graphics.vector.ImageVector.vectorResource(id = iconRes)
    val selectedIcon: androidx.compose.ui.graphics.vector.ImageVector @Composable get() = selectedVector ?: androidx.compose.ui.graphics.vector.ImageVector.vectorResource(id = selectedIconRes)
}

// Material Symbols (res/drawable/ic_nav_*): Home, Photo Library and Settings Heart, outlined, and
// filled for the open tab.
internal val tabs = listOf(
    NavTab(R.string.nav_home, R.drawable.ic_nav_home, R.drawable.ic_nav_home_filled),
    NavTab(R.string.nav_library, R.drawable.ic_nav_photo_library, R.drawable.ic_nav_photo_library_filled),
    NavTab(R.string.nav_settings, R.drawable.ic_nav_settings_heart, R.drawable.ic_nav_settings_heart_filled),
)

/** The Queue's tab, shown when Look & feel › Navigation bar puts it there. It opens the Queue over
 * the tab that's open, the way the other tabs open (a fade, not the Queue's usual slide). */
internal const val QUEUE_TAB = 3
internal val queueTab = NavTab(
    R.string.queue,
    vector = androidx.compose.material.icons.Icons.Outlined.DownloadForOffline,
    selectedVector = androidx.compose.material.icons.Icons.Filled.DownloadForOffline,
)

/** The tabs in the order the bar shows them: the Queue, when shown, between Library and Settings. */
internal fun navTabOrder(showQueueTab: Boolean): List<Int> = if (showQueueTab) listOf(0, 1, QUEUE_TAB, 2) else listOf(0, 1, 2)

internal fun navTab(index: Int): NavTab = if (index == QUEUE_TAB) queueTab else tabs[index]

// FloatingNavBar's own footprint: 16dp padding + 68dp pill + 16dp padding. Screens that now
// overlay it (instead of Scaffold reserving space for it) use this so their own scrollable
// content and floating buttons can still clear the pill instead of sitting behind it.
//
// This is only the pill's own visual size, deliberately not the real system navigation bar's
// height on top of it — enableEdgeToEdge() (MainActivity.onCreate) makes the system bars
// transparent and lets this app's content draw underneath them, which is only *half* of a real
// edge-to-edge setup. The other half is making sure nothing interactive (this pill itself, or the
// last item in a list using this constant) ends up sitting *behind* the real system nav bar
// instead of just behind its own transparent space — reproduced live: hardcoding a flat 100dp
// everywhere happened to clear this device's own nav bar by luck, but nothing here was actually
// reading its real height (WindowInsets.navigationBars), so a taller one (3-button nav, or a
// gesture nav with a taller inset on a different OEM skin) had no guarantee of being cleared at
// all. [navBarClearance] is the fix — this raw constant is kept only for the one place that isn't
// a screen-content clearance value (FloatingNavBar's own internal pill height math, further down).
val NAV_BAR_RESERVED_HEIGHT = 100.dp

/** [NAV_BAR_RESERVED_HEIGHT] plus the real system navigation bar inset — use this (not the bare
 * constant) for any scrollable content's bottom clearance or a floating button's own bottom
 * padding, so the reserved space actually adapts to the device's real nav bar height (3-button vs
 * gesture, and however tall a given OEM skin makes either) instead of assuming a fixed guess
 * happens to already cover it. See [NAV_BAR_RESERVED_HEIGHT]'s own doc comment for the full story. */
@Composable
fun navBarClearance(): Dp = navBarOnlyClearance() + LocalMiniPlayerInset.current

/** [navBarClearance] without the mini player: where the mini player itself sits. */
@Composable
internal fun navBarOnlyClearance(): Dp {
    // The bar's height whether it shows or not. Outside the media viewer the system bars always
    // show, so this is what shows; the viewer hides and shows them with its controls, and read
    // as shown, every screen kept under it (Home, the Library, the Queue, the bar) was rebuilt
    // and re-laid out on each step of the bars' animation, ~0.5 s of 80-250 ms frames on an A03
    // Core that stuttered the video and its controls (traced 2026-12-09). The same in
    // HomeScreen, LibraryHeader, LibraryRecyclerList, NavBars, QueueScreen and StatusBarScrim.
    val inset = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()
    // No floating pill on wide windows (a side rail replaces it), so only a small margin is needed.
    return if (LocalUseNavRail.current) 16.dp + inset else NAV_BAR_RESERVED_HEIGHT + inset
}

/** The mini player's height while it shows (else 0), so every page's bottom clearance
 * ([navBarClearance]) keeps its last row and buttons above it too. */
val LocalMiniPlayerInset = androidx.compose.runtime.compositionLocalOf { 0.dp }

/** True when the window is wide enough (tablet, or a phone in landscape) that navigation is a side
 * rail instead of the floating bottom pill. Set once in [MainScreen]. */
val LocalUseNavRail = androidx.compose.runtime.compositionLocalOf { false }

/** Window width (dp) from which navigation becomes a side rail — Material's "medium" breakpoint. */
internal const val NAV_RAIL_MIN_WIDTH_DP = 600

// A soft floor behind the floating nav pill on every page it floats over (Home, Library,
// Settings): content fades into the page colour instead of meeting the pill at a hard edge.
// It also takes every touch in that strip, so what's faded out under the pill (a grid
// tile, a settings row) can't be tapped or dragged by a touch that missed the pill.
// With the Queue in the bar, the bar stays over the Queue too: drawn after it, below, and
// always there (not only while the Queue is open), or moving between the two places made
// it a new bar each time, its highlight snapping to the tab instead of sliding.
@Composable
internal fun BoxScope.MainFloatingNavBarChrome(
    selectedTab: Int,
    showQueueTab: Boolean,
    activeDownloadsCount: Int,
    hasEngineUpdate: Boolean,
    rootHeightPx: () -> Float,
    sheetNavExitProgress: () -> Float = { 0f },
    onSelect: (Int) -> Unit,
) {
    val navScrimBg = MaterialTheme.colorScheme.background
    val scrimClipPath = remember { androidx.compose.ui.graphics.Path() }
    val navExitModifier = Modifier.graphicsLayer {
        val exit = sheetNavExitProgress().coerceIn(0f, 1f)
        translationY = exit * size.height
        alpha = 1f - exit
    }
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(navBarClearance())
            .then(navExitModifier)
            // Keep the bottom fade visible during predictive back without changing colour
            // over the bright swiping page or leaving a light band over the dimmed backdrop:
            // draw un-dimmed inside the swiping page's rounded rect and dimmed outside it.
            .drawBehind {
                val state = BackBackdrop.activeState
                val dim = state?.behindDim?.value ?: 0f
                val rootHeight = rootHeightPx()
                val normalBrush = Brush.verticalGradient(listOf(Color.Transparent, navScrimBg))
                if (state == null || dim <= 0f || rootHeight <= 0f) {
                    drawRect(normalBrush)
                } else {
                    val scale = state.frontScale.value
                    val fw = size.width * scale
                    val fh = rootHeight * scale
                    val fLeft = (size.width - fw) / 2f + state.frontX.value * size.width * state.dir
                    val fTop = (rootHeight - fh) / 2f - (rootHeight - size.height)
                    val fr = state.cornerPx * state.corner.value
                    scrimClipPath.reset()
                    scrimClipPath.addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            fLeft, fTop, fLeft + fw, fTop + fh,
                            androidx.compose.ui.geometry.CornerRadius(fr),
                        )
                    )
                    val dimmedBg = androidx.compose.ui.graphics.Color.Black.copy(alpha = dim)
                        .let { c ->
                            // compositeOver(navScrimBg): exact match for dimmed backdrop
                            val a = c.alpha
                            androidx.compose.ui.graphics.Color(
                                red = c.red * a + navScrimBg.red * (1f - a),
                                green = c.green * a + navScrimBg.green * (1f - a),
                                blue = c.blue * a + navScrimBg.blue * (1f - a),
                                alpha = 1f,
                            )
                        }
                    val dimmedBrush = Brush.verticalGradient(listOf(Color.Transparent, dimmedBg))
                    clipPath(
                        scrimClipPath,
                        clipOp = androidx.compose.ui.graphics.ClipOp.Intersect,
                    ) {
                        drawRect(normalBrush)
                    }
                    clipPath(
                        scrimClipPath,
                        clipOp = androidx.compose.ui.graphics.ClipOp.Difference,
                    ) {
                        drawRect(dimmedBrush)
                    }
                }
            }
    )
    // Block touches only from the vertical midpoint of the nav pill down to the screen
    // bottom (systemNavBar + 16dp bottom margin + 34dp lower half of the 68dp pill =
    // navBarOnlyClearance() - 50dp). Everything above the pill's midline (beside its
    // upper half, the 16dp gap above it, and beside the mini player) passes straight
    // through to the cards and list underneath.
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height((navBarOnlyClearance() - 50.dp).coerceAtLeast(0.dp))
            .then(navExitModifier)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
    )
    FloatingNavBar(
        // A tap's tab at once (navTab), and a swipe's as it's let go (swipeLandingTab).
        selectedTab = selectedTab,
        showQueueTab = showQueueTab,
        activeDownloadsCount = activeDownloadsCount,
        hasEngineUpdate = hasEngineUpdate,
        onSelect = onSelect,
        modifier = Modifier.align(Alignment.BottomCenter).then(navExitModifier),
    )
}

/**
 * Growing out of (or shrinking into) a card partly behind the nav pill: drawn without the pill's
 * shape, only where the pill is (the card still shows beside its ends), the cut-out sliding down
 * off the screen as the viewer's background comes in.
 */
internal inline fun androidx.compose.ui.graphics.drawscope.DrawScope.withoutNavPill(
    look: com.comfort.app.ui.viewer.ViewerOrigin.Look?,
    p: Float,
    growing: Boolean,
    floor: NavFloor,
    hole: androidx.compose.ui.graphics.Path,
    layerBounds: androidx.compose.ui.geometry.Rect? = null,
    draw: () -> Unit,
) {
    val pill = com.comfort.app.ui.viewer.ViewerOrigin.navPill
    if (pill == null || look == null || look.visibleBottom.isInfinite() || !growing || p >= 1f || pill.top >= size.height) {
        draw()
        return
    }
    // Held on the pill until the viewer's background comes in over it (the last third), then
    // sliding away with it: moving from the start, it slid off the pill early and the picture
    // cut across the pill's top, the Home button gone under it (recorded).
    val dy = (size.height - pill.top) * (1f - viewerChromeHidden(p))
    // Match the pill's exact ContinuousCapsuleShape contour (inset 1px into its solid interior
    // so ClipOp.Difference never leaves a dark crescent or anti-aliasing seam along the curve).
    com.comfort.app.theme.ContinuousCapsuleShape.writeToPath(
        pill.translate(0f, dy),
        hole,
        insetPx = NAV_PILL_CUTOUT_INSET_PX,
    )
    // Under the pill the page fades into its colour (the soft floor behind the pill): the picture
    // too, as the card it goes into is, or the part below the pill showed bright until the card
    // took over, then went dark at once (recorded). Gone as the viewer's background comes in.
    val floorTop = size.height - floor.height
    val fade = viewerChromeHidden(p)
    if (floor.height <= 0f || fade <= 0f || (layerBounds != null && layerBounds.bottom <= floorTop)) {
        clipPath(hole, androidx.compose.ui.graphics.ClipOp.Difference) { draw() }
        return
    }
    val saveRect = if (layerBounds != null) {
        androidx.compose.ui.geometry.Rect(
            (layerBounds.left - 4f).coerceIn(0f, size.width),
            (layerBounds.top - 4f).coerceIn(0f, size.height),
            (layerBounds.right + 4f).coerceIn(0f, size.width),
            (layerBounds.bottom + 4f).coerceIn(0f, size.height),
        )
    } else {
        androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height)
    }
    if (saveRect.width <= 0f || saveRect.height <= 0f) {
        clipPath(hole, androidx.compose.ui.graphics.ClipOp.Difference) { draw() }
        return
    }
    drawContext.canvas.saveLayer(saveRect, androidx.compose.ui.graphics.Paint())
    clipPath(hole, androidx.compose.ui.graphics.ClipOp.Difference) { draw() }
    drawRect(
        androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color.Transparent, floor.color.copy(alpha = floor.color.alpha * fade)),
            startY = floorTop, endY = size.height,
        ),
        topLeft = androidx.compose.ui.geometry.Offset(saveRect.left, floorTop),
        size = androidx.compose.ui.geometry.Size(saveRect.width, floor.height),
        blendMode = androidx.compose.ui.graphics.BlendMode.SrcAtop,
    )
    drawContext.canvas.restore()
}

/** The soft floor behind the nav pill: its height on the screen and the colour it fades into. */
internal class NavFloor(val height: Float, val color: Color)

/** Tiny inward inset on the nav-pill cutout so anti-aliased edges blend onto solid pill pixels. */
internal const val NAV_PILL_CUTOUT_INSET_PX = 1f
