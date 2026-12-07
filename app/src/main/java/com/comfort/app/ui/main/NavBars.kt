package com.comfort.app.ui.main

// The navigation between Home, Library and Settings: the floating bar, and the side rail in wide windows.

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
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
import com.comfort.app.R
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import compose.icons.feathericons.*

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
                            ) { Text(badgeCountText(activeDownloadsCount)) }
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
    // Under the finger, both ends follow it quickly. While the Queue tab is growing/shrinking in
    // place (same selected tab), target.left/right are already driven smoothly by queueAppear's
    // spring — snap directly to them so the active pill never lags behind or pokes outside the bar.
    val follow = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = 1500f)
    val queueResizing = queueAppear.isRunning || appear != (if (showQueueTab) 1f else 0f)
    val leftSpec = when {
        dragX != null -> follow
        queueResizing && selectedTab == previousTab.intValue -> androidx.compose.animation.core.snap()
        movingRight -> trail
        else -> lead
    }
    val rightSpec = when {
        dragX != null -> follow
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
            .navigationBarsPadding()
            // Wider with the Queue's tab (12dp from the sides, not 24), so its ends keep their room.
            .padding(horizontal = androidx.compose.ui.unit.lerp(24.dp, 12.dp, appear.coerceIn(0f, 1f)), vertical = 16.dp),
    ) {
        // Ends that flow into the sides (ContinuousCapsuleShape).
        Box(modifier = Modifier.fillMaxWidth().height(68.dp)) {
            // The bar's own shape, 28dp in from the tabs' space at each end: the tabs stay where
            // they were, the ends close in to about the highlight's gap above and below (11dp)
            // when the outer tab is open.
            Box(
                Modifier
                    .matchParentSize()
                    // 28dp inset fits 3 tabs (SpaceEvenly); widen smoothly to 8dp when the 4th
                    // (Queue) tab appears so the outer active pill never pokes past the bar's end.
                    .padding(horizontal = androidx.compose.ui.unit.lerp(28.dp, 8.dp, appear.coerceIn(0f, 1f)))
                    // CircleShape for the 12dp blur shadow (visually identical to ContinuousCapsuleShape
                    // at 12dp blur, without Skia allocating a StencilAttachment for a generic Path shadow).
                    .shadow(12.dp, androidx.compose.foundation.shape.CircleShape, clip = false)
                    .background(MaterialTheme.colorScheme.primary, com.comfort.app.theme.ContinuousCapsuleShape)
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp)
                    .pointerInput(Unit) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { pos ->
                                swallowClick = true
                                dragX = pos.x
                                dragTab = tabAt(pos.x)
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                dragX = change.position.x
                                val over = tabAt(change.position.x)
                                if (over != dragTab) {
                                    dragTab = over
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                }
                            },
                            onDragEnd = {
                                val over = dragTab
                                dragX = null
                                dragTab = null
                                swallowClick = false
                                if (over != null && over != currentTab) currentOnSelect(over)
                            },
                            onDragCancel = {
                                dragX = null
                                dragTab = null
                                swallowClick = false
                            },
                        )
                    }
                    // The one highlight pill, under the tabs, no layer: cached outline so we don't
                    // rebuild the 130-vertex ContinuousCapsuleShape Path on every redraw.
                    .drawWithCache {
                        var cachedW = -1f
                        var cachedH = -1f
                        var cachedOutline: androidx.compose.ui.graphics.Outline? = null
                        onDrawBehind {
                            val l = leftState?.value ?: return@onDrawBehind
                            val r = rightState?.value ?: return@onDrawBehind
                            val t = bounds[selectedTab] ?: return@onDrawBehind
                            val w = r - l
                            if (w <= 0f) return@onDrawBehind
                            val outline = if (cachedOutline != null && cachedW == w && cachedH == t.height) {
                                cachedOutline!!
                            } else {
                                com.comfort.app.theme.ContinuousCapsuleShape.createOutline(
                                    androidx.compose.ui.geometry.Size(w, t.height), layoutDirection, this,
                                ).also { cachedW = w; cachedH = t.height; cachedOutline = it }
                            }
                            translate(left = l, top = t.top) { drawOutline(outline, indicatorColor) }
                        }
                    },
                horizontalArrangement = if (queueShown) QueueTabArrangement(appear.coerceIn(0f, 1f), order.indexOf(QUEUE_TAB)) else Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                order.forEach { index ->
                    key(index) {
                    val tab = navTab(index)
                    val selected = selectedTab == index
                    // While dragging, the tab under the finger is lit (colour, filled icon, its name).
                    val lit = (dragTab ?: selectedTab) == index
                    // How lit the tab is (0 to 1): its colour fades with it, and its icon turns filled
                    // halfway. Filled at once, the icon was a solid white shape for the first frames
                    // of the fade, before its colour had turned dark.
                    val litFraction by animateFloatAsState(if (lit) 1f else 0f, tween(200), label = "navLit")
                    // Under the sliding highlight (it passes over the tabs between, and reaches the
                    // new tab before that's open, or leaves the old one after), an icon is dark as
                    // on the highlight: in the light colour it showed white on the pill.
                    val pillLeft = leftState?.value
                    val pillRight = rightState?.value
                    val centre = bounds[index]?.center?.x
                    val underPill = pillLeft != null && pillRight != null && centre != null && centre in pillLeft..pillRight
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
                                bounds[index] = androidx.compose.ui.geometry.Rect(pos.x, pos.y, pos.x + c.size.width, pos.y + c.size.height)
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
                            ) {
                                // After a hold let go without moving: the tab still opens, but the open
                                // tab's second action (the queue, resetting Settings) doesn't run.
                                if (!swallowClick) onSelect(index) else { swallowClick = false; if (index != selectedTab) onSelect(index) }
                            }
                            .padding(horizontal = if (lit) 20.dp else 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val icon = if (litFraction > 0.5f) tab.selectedIcon else tab.icon
                        val iconModifier = Modifier.size(22.dp)
                        if (index == downloadsTab && activeDownloadsCount > 0) {
                            BadgedBox(badge = {
                                Badge(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.semantics { contentDescription = activeDownloadsDescription },
                                ) { Text(badgeCountText(activeDownloadsCount)) }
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
                                Text(tab.label, color = tint, style = MaterialTheme.typography.labelLarge.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}

/** The tabs with the Queue's, [appear] grown (0 to 1), at [queueAt] in the row. Grown, the outer
 * tabs sit as far from the bar's ends as three tabs do (Arrangement.SpaceEvenly in a bar 24dp
 * narrower, without the Queue's tab) and the rest of the room is shared evenly between the tabs;
 * not yet grown, it's exactly that three-tab bar, the two gaps beside the Queue's tab making up the
 * one gap there was: so the tabs move apart as it grows, with no jump at either end. Too little
 * room: the ends give some up first. */
private class QueueTabArrangement(private val appear: Float, private val queueAt: Int) : Arrangement.Horizontal {
    override fun androidx.compose.ui.unit.Density.arrange(
        totalSize: Int,
        sizes: IntArray,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        outPositions: IntArray,
    ) {
        if (sizes.isEmpty()) return
        val n = sizes.size
        val sum = sizes.sum()
        // At appear=0 (Queue tab width 0): the two gaps beside it are 0.5 each (summing to 1),
        // matching 3-tab SpaceEvenly (4 equal gaps). At appear=1: all 5 gaps are equal (4-tab
        // SpaceEvenly), symmetric across every tab so expanding Queue's label never shifts the ends.
        val besideQueue = 0.5f + 0.5f * appear
        val weights = FloatArray(n - 1) { i -> if (i == queueAt - 1 || i == queueAt) besideQueue else 1f }
        val totalWeight = 2f + weights.sum()
        val unit = ((totalSize - sum).toFloat() / totalWeight).coerceAtLeast(0f)
        var x = unit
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

/** What the navigation bar last showed of the Queue's tab, for a bar drawn afresh to animate from. */
private object QueueTabMemory {
    var shown: Boolean? = null
}
