package com.comfort.app.ui.viewer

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
@OptIn(ExperimentalMaterial3Api::class)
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
        ModalBottomSheet(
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
    // Slides up as it opens; dragged down by its handle, and closed past 120 dp.
    val offset = remember { Animatable(if (animateIn) 2000f else 0f) }
    LaunchedEffect(Unit) { if (animateIn) offset.animateTo(0f, tween(250)) }
    val closeAfter = with(LocalDensity.current) { 120.dp.toPx() }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight * 0.6f)
                .offset { IntOffset(0, offset.value.roundToInt().coerceAtLeast(0)) },
            shape = shape,
            color = containerColor,
        ) {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceAtLeast(0f)) } },
                            onDragStopped = {
                                if (offset.value > closeAfter) {
                                    offset.animateTo(2000f, tween(200))
                                    onDismiss()
                                } else {
                                    offset.animateTo(0f, tween(200))
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) { BottomSheetDefaults.DragHandle() }
                content()
            }
        }
    }
}
