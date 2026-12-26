@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility

import androidx.compose.foundation.layout.windowInsetsPadding

// The navigation between Home, Library and Settings: the floating bar, and the side rail in wide windows.

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.R
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import compose.icons.feathericons.*

/** True when ([x], [y]) lies inside a horizontal stadium/capsule of size [width] × [height]. */
internal fun isInsideCapsule(x: Float, y: Float, width: Float, height: Float): Boolean {
    if (width <= 0f || height <= 0f) return false
    if (x < 0f || x > width || y < 0f || y > height) return false
    val r = minOf(width, height) / 2f
    val cx = when {
        x < r -> r
        x > width - r -> width - r
        else -> return true
    }
    val dx = x - cx
    val dy = y - height / 2f
    return dx * dx + dy * dy <= r * r
}

/** Side navigation for wide windows (tablets, phones in landscape) — same three destinations,
 * badges and tap behavior as [FloatingNavBar], which only suits a narrow portrait window. */
@Composable
internal fun SideNavRail(
    selectedTab: Int,
    showQueueTab: Boolean,
    activeDownloadsCount: Int,
    hasEngineUpdate: Boolean,
    onSelect: (Int) -> Unit,
) {
    val activeDownloadsDescription = pluralStringResource(R.plurals.active_downloads_count, activeDownloadsCount, activeDownloadsCount)
    val updatesAvailableDescription = stringResource(R.string.updates_available)
    NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Spacer(Modifier.weight(1f))
        // The active downloads' count goes on the Queue's own tab when it's shown.
        val downloadsTab = if (showQueueTab) QUEUE_TAB else 1
        navTabOrder(showQueueTab).forEach { index ->
            val tab = navTab(index)
            NavigationRailItem(
                selected = selectedTab == index,
                onClick = { onSelect(index) },
                icon = {
                    when {
                        index == downloadsTab && activeDownloadsCount > 0 -> BadgedBox(badge = {
                            Badge(
                                containerColor = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics {
                                    contentDescription = activeDownloadsDescription
                                },
                            ) { Text(badgeCountText(activeDownloadsCount), fontFamily = com.comfort.app.theme.HeaderFontFamily) }
                        }) { Icon(tab.icon, contentDescription = tab.label) }
                        index == 2 && hasEngineUpdate -> BadgedBox(badge = {
                            Badge(
                                containerColor = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics {
                                    contentDescription = updatesAvailableDescription
                                },
                            )
                        }) { Icon(tab.icon, contentDescription = tab.label) }
                        else -> Icon(tab.icon, contentDescription = tab.label)
                    }
                },
                label = { Text(tab.label, fontFamily = com.comfort.app.theme.HeaderFontFamily) },
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

/** The floating navigation bar: a pill in the theme's colour, the open tab's icon filled and
 * named in a lighter pill. That pill is one shape that slides from tab to tab, its front end first,
 * so it stretches as it goes and closes up on arrival (no overshoot, no wobble). */
@Composable
internal fun FloatingNavBar(
    selectedTab: Int,
    showQueueTab: Boolean,
    activeDownloadsCount: Int,
    hasEngineUpdate: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeDownloadsDescription = pluralStringResource(R.plurals.active_downloads_count, activeDownloadsCount, activeDownloadsCount)
    val updatesAvailableDescription = stringResource(R.string.updates_available)
    // The tabs left to right (the Queue's between Library and Settings when shown), and where each
    // sits in the row (px), as laid out: the open one widens as its label shows. Laid out afresh
    // when the Queue's tab comes or goes, or a gone tab's place would still be dragged to.
    // The Queue's tab coming or going (Look & feel's switch): it grows in from nothing between
    // Library and Settings as the bar widens and the tabs make room, or shrinks away. From what
    // the bar showed last, so a bar drawn afresh (it moves in the layout with the switch) still
    // animates the change.
    val queueAppear = remember { androidx.compose.animation.core.Animatable(if (QueueTabMemory.shown ?: showQueueTab) 1f else 0f) }
    LaunchedEffect(showQueueTab) {
        queueAppear.animateTo(
            if (showQueueTab) 1f else 0f,
            androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 380f),
        )
    }
    SideEffect { QueueTabMemory.shown = showQueueTab }
    val appear = queueAppear.value
    val queueShown = showQueueTab || appear > 0.001f
    val order = navTabOrder(queueShown)
    val downloadsTab = if (showQueueTab) QUEUE_TAB else 1
    // Where each tab sits in the row (px), as laid out. Kept across the Queue's tab coming and
    // going (only its own entry dropped once it's gone), so the highlight doesn't start over.
    val bounds = remember { androidx.compose.runtime.mutableStateMapOf<Int, androidx.compose.ui.geometry.Rect>() }
    if (!queueShown) SideEffect { bounds.remove(QUEUE_TAB) }
    // The pill's two ends, moved apart: the one in front gets there quickly, the one behind follows.
    // Both critically damped. As states, which follow a moving target (the widening tab) without
    // starting over.
    val previousTab = remember { androidx.compose.runtime.mutableIntStateOf(selectedTab) }
    val movingRight = remember(selectedTab) { order.indexOf(selectedTab) > order.indexOf(previousTab.intValue) }
    SideEffect { previousTab.intValue = selectedTab }
    val lead = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = 700f)
    val trail = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = 260f)
    // Hold and drag: while held, the pill follows the finger (x in the row, px) and the tab it's
    // let go over opens.
    var dragX by remember { mutableStateOf<Float?>(null) }
    // The tab under the finger while dragging.
    var dragTab by remember { mutableStateOf<Int?>(null) }
    // Last horizontal drag direction, for subtle trailing-edge elasticity while dragging.
    var dragMovingRight by remember { mutableStateOf(true) }
    // Low-CPU jelly physics channels (read exclusively inside onDrawBehind as GPU scale factors:
    // zero extra recompositions and zero per-frame Path tessellation).
    val jellyScope = rememberCoroutineScope()
    val dragLift = remember { androidx.compose.animation.core.Animatable(0f) }
    val dragStretch = remember { androidx.compose.animation.core.Animatable(0f) }
    val tabPulse = remember { androidx.compose.animation.core.Animatable(0f) }
    // A tab's own tap still lands when a hold is let go without moving: this drops it, the release
    // having opened the tab already.
    var swallowClick by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // The gesture below is set up once: it reads these at the release, not the values of its start.
    val currentTab by androidx.compose.runtime.rememberUpdatedState(selectedTab)
    val currentOnSelect by androidx.compose.runtime.rememberUpdatedState(onSelect)
    fun tabAt(x: Float): Int? = bounds.entries.minByOrNull { kotlin.math.abs(it.value.center.x - x) }?.key
    // Sized to the tab it's on: the one under the finger while dragging, which opens out to its name.
    val home = bounds[dragTab ?: selectedTab]
    val target = home?.let { t ->
        val x = dragX ?: return@let t
        val first = bounds[order.first()]?.left ?: t.left
        val last = bounds[order.last()]?.right ?: t.right
        val left = (x - t.width / 2f).coerceIn(first, (last - t.width).coerceAtLeast(first))
        androidx.compose.ui.geometry.Rect(left, t.top, left + t.width, t.bottom)
    }
    // Under the finger, the leading edge stays snappy while the trailing edge has subtle elastic
    // give. While the Queue tab is growing/shrinking in place (same selected tab), target.left/right
    // are already driven smoothly by queueAppear's spring — snap directly to them so the active
    // pill never lags behind or pokes outside the bar.
    val dragLead = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = 1700f)
    val dragTrail = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.88f, stiffness = 950f)
    val queueResizing = queueAppear.isRunning || appear != (if (showQueueTab) 1f else 0f)
    val leftSpec = when {
        dragX != null -> if (dragMovingRight) dragTrail else dragLead
        queueResizing && selectedTab == previousTab.intValue -> androidx.compose.animation.core.snap()
        movingRight -> trail
        else -> lead
    }
    val rightSpec = when {
        dragX != null -> if (dragMovingRight) dragLead else dragTrail
        queueResizing && selectedTab == previousTab.intValue -> androidx.compose.animation.core.snap()
        movingRight -> lead
        else -> trail
    }
    // Only once laid out, so they start where the tab is rather than sliding in from the edge.
    val leftState = if (target != null) androidx.compose.animation.core.animateFloatAsState(target.left, leftSpec, label = "navLeft") else null
    val rightState = if (target != null) androidx.compose.animation.core.animateFloatAsState(target.right, rightSpec, label = "navRight") else null
    val indicatorColor = MaterialTheme.colorScheme.primaryContainer
    Box(
        modifier = modifier
            .fillMaxWidth()
            // Cached in an offscreen hardware layer BEFORE navigationBarsPadding() and vertical
            // padding so the layer extends all the way to the screen bottom and the 12dp drop
            // shadow fades smoothly into the system gesture bar area without any hard cutoff.
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            // Real system nav bar inset first (so the pill sits clear of it on every device), then
            // this bar's own fixed margin — see NAV_BAR_RESERVED_HEIGHT.
            .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility)
            // Wider with the Queue's tab (12dp from the sides, not 24), so its ends keep their room.
            .padding(horizontal = androidx.compose.ui.unit.lerp(24.dp, 12.dp, appear.coerceIn(0f, 1f)), vertical = 16.dp),
    ) {
        // Ends that flow into the sides (ContinuousCapsuleShape).
        Box(modifier = Modifier.fillMaxWidth().height(68.dp)) {
            // 28dp inset keeps the 3-tab bar compact; expands smoothly to 8dp when the 4th
            // (Queue) tab appears. Both the dark pill and the tab Row share this exact inset so
            // left-of-Home and right-of-Settings end clearance stays identical in 3-tab and 4-tab.
            val barInset = androidx.compose.ui.unit.lerp(28.dp, 8.dp, appear.coerceIn(0f, 1f))
            Box(
                Modifier
                    .matchParentSize()
                    .padding(horizontal = barInset)
                    .onGloballyPositioned { com.comfort.app.ui.viewer.ViewerOrigin.navPill = it.boundsInWindow() }
                    // CircleShape for the 12dp blur shadow (visually identical to ContinuousCapsuleShape
                    // at 12dp blur, without Skia allocating a StencilAttachment for a generic Path shadow).
                    .shadow(12.dp, androidx.compose.foundation.shape.CircleShape, clip = false)
                    .background(MaterialTheme.colorScheme.primary, com.comfort.app.theme.ContinuousCapsuleShape)
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = barInset)
                    .pointerInput(Unit) {
                        var stretchJob: kotlinx.coroutines.Job? = null
                        var pulseJob: kotlinx.coroutines.Job? = null
                        val stretchNormPx = 18.dp.toPx().coerceAtLeast(1f)
                        fun releaseJelly() {
                            stretchJob?.cancel()
                            jellyScope.launch {
                                dragLift.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.72f, stiffness = 420f))
                            }
                            stretchJob = jellyScope.launch {
                                dragStretch.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.52f, stiffness = 380f))
                            }
                        }
                        detectDragGesturesAfterLongPress(
                            onDragStart = { pos ->
                                swallowClick = true
                                dragX = pos.x
                                dragTab = tabAt(pos.x)
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                jellyScope.launch {
                                    dragLift.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 480f))
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragX = change.position.x
                                if (kotlin.math.abs(dragAmount.x) > 0.5f) {
                                    dragMovingRight = dragAmount.x > 0f
                                }
                                val rawStretch = (kotlin.math.abs(dragAmount.x) / stretchNormPx).coerceIn(0f, 1f)
                                stretchJob?.cancel()
                                stretchJob = jellyScope.launch {
                                    val blended = (dragStretch.value * 0.65f + rawStretch * 0.35f).coerceAtLeast(rawStretch * 0.85f).coerceIn(0f, 1f)
                                    dragStretch.snapTo(blended)
                                    kotlinx.coroutines.delay(32L)
                                    dragStretch.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.52f, stiffness = 380f))
                                }
                                val over = tabAt(change.position.x)
                                if (over != dragTab) {
                                    dragTab = over
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                    pulseJob?.cancel()
                                    pulseJob = jellyScope.launch {
                                        tabPulse.snapTo(1f)
                                        tabPulse.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.48f, stiffness = 460f))
                                    }
                                }
                            },
                            onDragEnd = {
                                val over = dragTab
                                dragX = null
                                dragTab = null
                                swallowClick = false
                                releaseJelly()
                                if (over != null && over != currentTab) currentOnSelect(over)
                            },
                            onDragCancel = {
                                dragX = null
                                dragTab = null
                                swallowClick = false
                                releaseJelly()
                            },
                        )
                    }
                    // Route taps on empty space inside the pill capsule (the 11dp top/bottom strips,
                    // gaps between icons, and rounded end caps) to the nearest tab instead of
                    // dropping them or leaking through to cards behind the upper half of the bar.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!isInsideCapsule(down.position.x, down.position.y, size.width.toFloat(), size.height.toFloat())) {
                                return@awaitEachGesture
                            }
                            val up = waitForUpOrCancellation()
                            if (up != null && !up.isConsumed) {
                                up.consume()
                                val hit = tabAt(up.position.x)
                                if (hit != null) {
                                    if (!swallowClick) {
                                        currentOnSelect(hit)
                                    } else {
                                        swallowClick = false
                                        if (hit != currentTab) currentOnSelect(hit)
                                    }
                                }
                            }
                        }
                    }
                    // The one highlight pill, under the tabs, no layer: reuse a single pre-allocated
                    // Path so springing widths don't allocate a fresh Outline/Path every frame.
                    .drawWithCache {
                        val pillPath = androidx.compose.ui.graphics.Path()
                        var cachedW = -1f
                        var cachedH = -1f
                        onDrawBehind {
                            val l = leftState?.value ?: return@onDrawBehind
                            val r = rightState?.value ?: return@onDrawBehind
                            val t = bounds[selectedTab] ?: return@onDrawBehind
                            val w = r - l
                            if (w <= 0f) return@onDrawBehind
                            if (cachedW != w || cachedH != t.height) {
                                com.comfort.app.theme.ContinuousCapsuleShape.writeToPath(
                                    androidx.compose.ui.geometry.Rect(0f, 0f, w, t.height),
                                    pillPath,
                                )
                                cachedW = w
                                cachedH = t.height
                            }
                            val lift = dragLift.value
                            val stretch = dragStretch.value
                            val pulse = tabPulse.value
                            val sx = 1f + 0.04f * lift + 0.11f * stretch - 0.03f * pulse
                            val sy = 1f + 0.06f * lift - 0.07f * stretch + 0.04f * pulse
                            translate(left = l, top = t.top) {
                                if (sx != 1f || sy != 1f) {
                                    scale(scaleX = sx, scaleY = sy, pivot = Offset(w / 2f, t.height / 2f)) {
                                        drawPath(pillPath, indicatorColor)
                                    }
                                } else {
                                    drawPath(pillPath, indicatorColor)
                                }
                            }
                        }
                    },
                horizontalArrangement = NavTabArrangement(appear.coerceIn(0f, 1f), if (queueShown) order.indexOf(QUEUE_TAB) else -1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                order.forEach { index ->
                    key(index) {
                        NavTabItem(
                            index = index,
                            selected = selectedTab == index,
                            lit = (dragTab ?: selectedTab) == index,
                            downloadsTab = downloadsTab,
                            activeDownloadsCount = activeDownloadsCount,
                            activeDownloadsDescription = activeDownloadsDescription,
                            hasEngineUpdate = hasEngineUpdate,
                            updatesAvailableDescription = updatesAvailableDescription,
                            queueAppear = queueAppear,
                            leftState = leftState,
                            rightState = rightState,
                            bounds = bounds,
                            onBoundsChanged = { rect -> bounds[index] = rect },
                            onClick = {
                                // After a hold let go without moving: the tab still opens, but the open
                                // tab's second action (the queue, resetting Settings) doesn't run.
                                if (!swallowClick) onSelect(index) else { swallowClick = false; if (index != selectedTab) onSelect(index) }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NavTabItem(
    index: Int,
    selected: Boolean,
    lit: Boolean,
    downloadsTab: Int,
    activeDownloadsCount: Int,
    activeDownloadsDescription: String,
    hasEngineUpdate: Boolean,
    updatesAvailableDescription: String,
    queueAppear: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    leftState: State<Float>?,
    rightState: State<Float>?,
    bounds: Map<Int, androidx.compose.ui.geometry.Rect>,
    onBoundsChanged: (androidx.compose.ui.geometry.Rect) -> Unit,
    onClick: () -> Unit,
) {
    val tab = navTab(index)
    // How lit the tab is (0 to 1): its colour fades with it, and its icon turns filled
    // halfway. Filled at once, the icon was a solid white shape for the first frames
    // of the fade, before its colour had turned dark.
    val litFraction by animateFloatAsState(if (lit) 1f else 0f, tween(200), label = "navLit")
    // Under the sliding highlight (it passes over the tabs between, and reaches the
    // new tab before that's open, or leaves the old one after), an icon is dark as
    // on the highlight: in the light colour it showed white on the pill.
    // Derived so this tab only recomposes when the pill crosses its centre, not every spring frame.
    val underPill by remember(leftState, rightState, index) {
        derivedStateOf {
            val pillLeft = leftState?.value ?: return@derivedStateOf false
            val pillRight = rightState?.value ?: return@derivedStateOf false
            val centre = bounds[index]?.center?.x ?: return@derivedStateOf false
            centre in pillLeft..pillRight
        }
    }
    val tint = if (underPill) MaterialTheme.colorScheme.onPrimaryContainer else androidx.compose.ui.graphics.lerp(
        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.65f),
        MaterialTheme.colorScheme.onPrimaryContainer,
        litFraction,
    )
    Row(
        modifier = Modifier
            // The Queue's tab coming or going: as wide as it's grown, fading and
            // growing in its middle.
            .then(
                if (index != QUEUE_TAB) Modifier else Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val f = queueAppear.value.coerceIn(0f, 1f)
                        val w = (placeable.width * f).toInt()
                        layout(w, placeable.height) { placeable.place((w - placeable.width) / 2, 0) }
                    }
                    .graphicsLayer {
                        val f = queueAppear.value.coerceIn(0f, 1f)
                        alpha = f
                        scaleX = 0.5f + 0.5f * queueAppear.value
                        scaleY = scaleX
                    }
            )
            .onGloballyPositioned { c ->
                val pos = c.positionInParent()
                onBoundsChanged(androidx.compose.ui.geometry.Rect(pos.x, pos.y, pos.x + c.size.width, pos.y + c.size.height))
            }
            .semantics {
                role = Role.Tab
                this.selected = selected
            }
            // No ripple: the sliding pill answers the tap.
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Tab,
                onClickLabel = if (selected) {
                    if (index == 1) stringResource(R.string.open_queue) else if (index == 2) stringResource(R.string.reset_settings) else null
                } else stringResource(R.string.switch_to_x, tab.label),
                onClick = onClick,
            )
            // 46 dp tall whatever the icon's size: the highlight keeps its 11 dp
            // gap to the bar's top and bottom.
            .padding(horizontal = if (lit) 20.dp else 16.dp, vertical = (46.dp - NAV_ICON_SIZE) / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = if (litFraction > 0.5f) tab.selectedIcon else tab.icon
        val iconModifier = Modifier.size(NAV_ICON_SIZE)
        if (index == downloadsTab && activeDownloadsCount > 0) {
            BadgedBox(badge = {
                Badge(
                    containerColor = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { contentDescription = activeDownloadsDescription },
                ) { Text(badgeCountText(activeDownloadsCount), fontFamily = com.comfort.app.theme.HeaderFontFamily) }
            }) { Icon(icon, contentDescription = tab.label, tint = tint, modifier = iconModifier) }
        } else if (index == 2 && hasEngineUpdate) {
            BadgedBox(badge = {
                Badge(
                    containerColor = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { contentDescription = updatesAvailableDescription },
                )
            }) { Icon(icon, contentDescription = tab.label, tint = tint, modifier = iconModifier) }
        } else {
            Icon(icon, contentDescription = tab.label, tint = tint, modifier = iconModifier)
        }
        // From its start, next to the icon (the default grew it from its end). Not
        // clipped: the name fades in as its room opens; clipped, it seemed to come out
        // from under an edge on the right.
        AnimatedVisibility(
            visible = lit,
            enter = androidx.compose.animation.expandHorizontally(expandFrom = Alignment.Start, clip = false) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60)),
            exit = androidx.compose.animation.shrinkHorizontally(shrinkTowards = Alignment.Start, clip = false) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
        ) {
            Row {
                Spacer(Modifier.width(8.dp))
                Text(tab.label, color = tint, style = MaterialTheme.typography.labelLarge.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily, fontSize = 15.sp), fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

/** Places the tabs inside the bar with a consistent 11dp end gap (matching the 11dp top/bottom gap
 * of the 68dp bar around the 46dp active pill) in both 3-tab and 4-tab modes, yielding evenly only
 * if a narrow/scaled screen has less slack. When [queueAt] >= 0, the two gaps flanking the Queue
 * tab scale from 0.5 to 1.0 with [appear] so the other tabs glide smoothly apart as it grows in. */
private class NavTabArrangement(private val appear: Float, private val queueAt: Int) : Arrangement.Horizontal {
    override fun androidx.compose.ui.unit.Density.arrange(
        totalSize: Int,
        sizes: IntArray,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        outPositions: IntArray,
    ) {
        if (sizes.isEmpty()) return
        val n = sizes.size
        val sum = sizes.sum()
        val slack = (totalSize - sum).toFloat().coerceAtLeast(0f)
        val endGap = minOf(11.dp.toPx(), slack / n)
        val innerSlack = (slack - 2f * endGap).coerceAtLeast(0f)
        val besideQueue = 0.5f + 0.5f * appear
        val weights = FloatArray(n - 1) { i ->
            if (queueAt >= 0 && (i == queueAt - 1 || i == queueAt)) besideQueue else 1f
        }
        val totalWeight = weights.sum().coerceAtLeast(1f)
        val unit = innerSlack / totalWeight
        var x = endGap
        val positions = IntArray(n)
        sizes.forEachIndexed { i, w ->
            positions[i] = kotlin.math.round(x).toInt()
            x += w + if (i < n - 1) unit * weights[i] else 0f
        }
        if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) {
            sizes.forEachIndexed { i, w -> outPositions[i] = totalSize - positions[i] - w }
        } else positions.copyInto(outPositions)
    }
}

/** The tabs' icons (22 dp before; a little bigger, reported). */
private val NAV_ICON_SIZE = 25.dp

/** What the navigation bar last showed of the Queue's tab, for a bar drawn afresh to animate from. */
private object QueueTabMemory {
    var shown: Boolean? = null
}
