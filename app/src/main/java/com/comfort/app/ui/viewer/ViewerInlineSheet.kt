package com.comfort.app.ui.viewer

import com.comfort.app.theme.AppBottomSheet
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The viewer's info sheets: [modal] a ModalBottomSheet as before; otherwise a sheet in the page
 * itself with no dim (its dim caught every touch): drawn on every page of the pager, it moves
 * with its item as the viewer is swiped. Dragged down by its handle, or Back, closes it. Sits at
 * the bottom of the box it's drawn in. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ViewerSheet(
    modal: Boolean,
    onDismiss: () -> Unit,
    containerColor: Color,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    // Slides up as it opens; a neighbouring page's (built during a swipe) is simply there.
    animateIn: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (modal) {
        AppBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = com.comfort.app.ui.main.rememberSturdySheetState(),
            containerColor = containerColor,
            shape = shape,
            dragHandle = { BottomSheetDefaults.DragHandle() },
            content = content,
        )
        return
    }
    // Every page's sheet has one; whichever runs closes them all (one shared flag).
    BackHandler(onBack = onDismiss)
    val scope = rememberCoroutineScope()
    // Slides up as it opens. Dragged down from anywhere on it (its content first scrolls back to
    // its top, then the sheet follows), it closes as the app's other sheets do: let go past half
    // its height, or flung down.
    val offset = remember { Animatable(if (animateIn) 2000f else 0f) }
    LaunchedEffect(Unit) { if (animateIn) offset.animateTo(0f, tween(250)) }
    val flingClose = with(LocalDensity.current) { 125.dp.toPx() }
    var sheetHeight by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    fun settle(velocity: Float) {
        scope.launch {
            if (offset.value > 0f && (velocity > flingClose || offset.value > sheetHeight / 2f)) {
                offset.animateTo(sheetHeight.coerceAtLeast(2000f), tween(200))
                onDismiss()
            } else {
                offset.animateTo(0f, tween(200))
            }
        }
    }
    val pullDown = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                // Pushed back up while pulled down: the sheet goes up first.
                if (available.y >= 0f || offset.value <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                val used = maxOf(available.y, -offset.value)
                scope.launch { offset.snapTo(offset.value + used) }
                return androidx.compose.ui.geometry.Offset(0f, used)
            }

            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                // The content at its top and still pulled down: the sheet follows.
                if (available.y <= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                scope.launch { offset.snapTo(offset.value + available.y) }
                return androidx.compose.ui.geometry.Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (offset.value <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                settle(available.y)
                return available
            }
        }
    }
    // Leave room for the viewer's top bar (back + ⓘ buttons) so the sheet can grow tall enough to
    // show all of ExifDetailsSheet's cards without hiding its bottom rows behind a 60% cap, while
    // still keeping the top bar clear and tappable in both portrait and landscape.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(
                WindowInsets.displayCutout
                    .union(WindowInsets.statusBarsIgnoringVisibility)
                    .only(WindowInsetsSides.Top)
            )
            .padding(top = 64.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .onSizeChanged { sheetHeight = it.height.toFloat() }
                .offset { IntOffset(0, offset.value.roundToInt().coerceAtLeast(0)) }
                // Any part that doesn't scroll drags it; the scrolling content hands over through
                // pullDown. Vertical only: a sideways swipe still turns the viewer's page.
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceAtLeast(0f)) } },
                    onDragStopped = { velocity -> settle(velocity) },
                )
                .nestedScroll(pullDown),
            shape = shape,
            color = containerColor,
        ) {
            Column(Modifier.navigationBarsPadding()) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
                content()
            }
        }
    }
}
