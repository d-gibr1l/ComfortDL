package com.comfort.app.theme

import android.view.WindowManager
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Shared sturdy state for every bottom sheet in the app (default for [AppBottomSheet]):
 * uses the unified [shouldDismissSheet] distance and flick thresholds shared across all popups.
 * Back presses and tapping outside still dismiss immediately.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberAppBottomSheetState(
    minDismissDrag: Dp = SheetDismissDragThreshold,
    resetKey: Any? = Unit,
): SheetState {
    val density = LocalDensity.current
    val stateRef = remember { arrayOfNulls<SheetState>(1) }
    val expandedOffset = remember { mutableFloatStateOf(Float.NaN) }
    val state = remember {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = {
                val h = stateRef[0]?.let { SheetVelocityTracker.lastHeight(it) } ?: 0f
                sheetDismissDistancePx(h, density.density, minDismissDrag.value)
            },
            velocityThreshold = { with(density) { SheetDismissFlingVelocity.toPx() } },
            initialValue = SheetValue.Hidden,
            confirmValueChange = { target ->
                if (target != SheetValue.Hidden) true
                else {
                    // Back and the scrim ask with the sheet where it sits (not dragged): those close.
                    val s = stateRef[0]
                    if (s == null || !SheetVelocityTracker.isDragActiveOrRecent(s)) true
                    else {
                        val offset = runCatching { s.requireOffset() }.getOrNull()
                        val open = expandedOffset.floatValue
                        val dragged = if (offset == null || open.isNaN()) null else offset - open
                        if (dragged == null || dragged < 1f) true
                        else shouldDismissSheet(
                            offsetPx = dragged,
                            velocityPxPerSec = SheetVelocityTracker.lastVelocity(s),
                            sheetHeightPx = SheetVelocityTracker.lastHeight(s),
                            density = density.density,
                            maxDragDp = minDismissDrag.value,
                        )
                    }
                }
            },
            skipHiddenState = false,
        )
    }
    stateRef[0] = state
    SheetVelocityTracker.recordMinDismissDrag(state, minDismissDrag.value)
    // Where the sheet sits open, read whenever it comes to rest there — and updated if the
    // sheet grows or shrinks while open without an active drag.
    LaunchedEffect(state) {
        snapshotFlow {
            Triple(
                state.currentValue,
                state.isAnimationRunning,
                runCatching { state.requireOffset() }.getOrNull(),
            )
        }.collect { (value, animating, offset) ->
            if (value == SheetValue.Expanded && !animating && offset != null) {
                val prev = expandedOffset.floatValue
                if (prev.isNaN() || offset < prev || !SheetVelocityTracker.isDragActiveOrRecent(state)) {
                    expandedOffset.floatValue = offset
                }
            } else if (value == SheetValue.Hidden) {
                expandedOffset.floatValue = Float.NaN
            }
        }
    }
    // Re-sample the resting offset after sheet content changes size or the keyboard finishes
    // opening/closing (waiting for the IME animation to settle so we never overwrite expandedOffset
    // mid-drag while the keyboard is closing alongside a pull-down).
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    LaunchedEffect(state, resetKey, imeVisible) {
        delay(350)
        withFrameNanos { }
        if (state.currentValue == SheetValue.Expanded && !state.isAnimationRunning) {
            runCatching { state.requireOffset() }.getOrNull()?.let { expandedOffset.floatValue = it }
        }
    }
    return state
}

/** Configures the ModalBottomSheet dialog window for edge-to-edge animated IME insets so sheets
 * using `imePadding()` glide frame-by-frame in sync with the keyboard, and hides the keyboard
 * immediately if the sheet is dismissed via scrim tap or Back. Interactive 1:1 finger-tracked
 * drag is handled by [InteractiveImeDragController]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SyncImeDialogWindow(sheetState: SheetState) {
    val view = LocalView.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val imeOpen = WindowInsets.ime.getBottom(density) > 0

    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    LaunchedEffect(sheetState, imeOpen) {
        if (!imeOpen) return@LaunchedEffect
        snapshotFlow { sheetState.targetValue }.collect { target ->
            if (target == SheetValue.Hidden) {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
            }
        }
    }
}

/** True once an [AppBottomSheet] has opened and begun dismissing to [SheetValue.Hidden]. */
internal val LocalSheetDismissing = compositionLocalOf { false }

/**
 * Tracks the keyboard bottom inset live while the sheet is open (including 1:1 interactive IME
 * dragging), then freezes at the last open height the instant dismissal begins so dismissing the
 * sheet and hiding the keyboard together never relayouts the sheet mid-exit.
 */
fun Modifier.sheetImePadding(): Modifier = composed {
    val density = LocalDensity.current
    val dismissing = LocalSheetDismissing.current
    val liveBottomPx = WindowInsets.ime.getBottom(density)
    var frozenBottomPx by remember { mutableIntStateOf(0) }
    if (!dismissing) frozenBottomPx = liveBottomPx
    val effectivePx = if (dismissing) frozenBottomPx else liveBottomPx
    Modifier.padding(bottom = with(density) { effectivePx.toDp() })
}

@OptIn(ExperimentalMaterial3Api::class)
internal fun isOpeningBounceActive(
    currentValue: SheetValue,
    targetValue: SheetValue,
): Boolean = currentValue == SheetValue.Hidden && targetValue == SheetValue.Expanded

@OptIn(ExperimentalMaterial3Api::class)
internal fun isBounceDragActive(
    currentValue: SheetValue,
    targetValue: SheetValue,
    bounceDismissing: Boolean,
    bounceOffsetPx: Float,
    bounceAnimating: Boolean,
): Boolean = !bounceDismissing && (
    isOpeningBounceActive(currentValue, targetValue) ||
        bounceOffsetPx > 0f ||
        bounceAnimating
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetInteractiveImeHost(
    sheetState: SheetState,
    bounceDrag: SheetDragController,
    bounceDragActive: Boolean,
    bounceDismissing: Boolean,
    bouncePullDown: NestedScrollConnection,
    onReleaseBounceDrag: (Float) -> Unit,
    dragHandle: (@Composable () -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    SyncImeDialogWindow(sheetState)
    var everOpened by remember(sheetState) { mutableStateOf(false) }
    LaunchedEffect(sheetState) {
        snapshotFlow {
            sheetState.currentValue == SheetValue.Expanded || sheetState.targetValue == SheetValue.Expanded
        }.collect { opened ->
            if (opened) everOpened = true
        }
    }
    val sheetDismissing = bounceDismissing || (everOpened && sheetState.targetValue == SheetValue.Hidden)
    val currentBounceDismissing by rememberUpdatedState(bounceDismissing)
    val bounceDragState = rememberDraggableState { delta -> bounceDrag.dragBy(delta) }
    val imeDrag = rememberInteractiveImeDragController()
    CompositionLocalProvider(LocalSheetDismissing provides sheetDismissing) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .trackSheetDismissMetrics(sheetState)
                .pointerInput(sheetState) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (currentBounceDismissing) event.changes.forEach { it.consume() }
                        }
                    }
                }
                .nestedScroll(bouncePullDown)
                .draggable(
                    orientation = Orientation.Vertical,
                    enabled = bounceDragActive,
                    state = bounceDragState,
                    onDragStarted = { bounceDrag.cancelAnimation() },
                    onDragStopped = { velocity -> onReleaseBounceDrag(velocity) },
                )
                .nestedScroll(imeDrag.nestedScrollConnection)
                .interactiveImeDrag(imeDrag),
        ) {
            if (dragHandle != null) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    dragHandle()
                }
            }
            content()
        }
    }
}

/** The app's colours outside any sheet: a sheet opened from inside another isn't lifted twice. */
private val LocalSheetBaseScheme = compositionLocalOf<ColorScheme?> { null }

/**
 * Every bottom sheet in the app. In dark mode a sheet's default colour (surfaceContainerLow) is
 * the page's own near-black (#0A0A0A on pure black), so it hardly stood out from the screen behind
 * it. Here it's drawn a clear step up (surfaceContainerHighest), and the greys inside move up with
 * it: cards, chips and menus keep their contrast on the lighter sheet. Light mode is unchanged and
 * keeps [containerColor].
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberAppBottomSheetState(),
    shape: Shape = SheetTopShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets },
    /** The page's own black in dark mode, not the step up: the download sheets (a link's preview,
     * its picker and their panels), as the share screen's picker always was. */
    black: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val base = LocalSheetBaseScheme.current ?: MaterialTheme.colorScheme
    val dark = base.background.luminance() < 0.5f
    val baseMotion = MaterialTheme.motionScheme
    val softSheetMotion = remember(baseMotion) { softHideMotionScheme(baseMotion) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnDismissRequest by rememberUpdatedState(onDismissRequest)
    val bounceDrag = remember(sheetState) { SheetDragController() }
    var bounceDismissing by remember(sheetState) { mutableStateOf(false) }
    val bounceDragActive = isBounceDragActive(
        currentValue = sheetState.currentValue,
        targetValue = sheetState.targetValue,
        bounceDismissing = bounceDismissing,
        bounceOffsetPx = bounceDrag.offset,
        bounceAnimating = bounceDrag.isAnimating,
    )
    fun releaseBounceDrag(velocityPx: Float) {
        if (bounceDismissing) return
        val heightPx = SheetVelocityTracker.lastHeight(sheetState).takeIf { it > 0f }
            ?: with(density) { 400.dp.toPx() }
        val maxDragDp = SheetVelocityTracker.minDismissDragDp(sheetState)
        if (shouldDismissSheet(
                offsetPx = bounceDrag.offset,
                velocityPxPerSec = velocityPx,
                sheetHeightPx = heightPx,
                density = density.density,
                maxDragDp = maxDragDp,
            )
        ) {
            bounceDismissing = true
            if (velocityPx >= SheetDismissFlingVelocity.value * density.density) {
                bounceDrag.animateDismiss(
                    scope = scope,
                    targetHeightPx = heightPx,
                    initialVelocity = velocityPx,
                    extraPx = with(density) { 64.dp.toPx() },
                    onFinished = {},
                )
            } else {
                bounceDrag.cancelAnimation()
            }
            scope.launch {
                try {
                    sheetState.hide()
                } finally {
                    if (!sheetState.isVisible && sheetState.targetValue == SheetValue.Hidden) {
                        currentOnDismissRequest()
                    } else {
                        bounceDismissing = false
                        bounceDrag.animateToOpen(scope, initialVelocity = 0f)
                    }
                }
            }
        } else {
            bounceDrag.animateToOpen(scope, initialVelocity = velocityPx)
        }
    }
    val currentBounceDragActive by rememberUpdatedState(bounceDragActive)
    val currentReleaseBounceDrag by rememberUpdatedState(::releaseBounceDrag)
    val bouncePullDown = remember(sheetState, density) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0f || bounceDrag.offset <= 0f || bounceDismissing) return Offset.Zero
                val used = maxOf(available.y, -bounceDrag.offset)
                bounceDrag.dragBy(used)
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0f || source != NestedScrollSource.UserInput || !currentBounceDragActive) {
                    return Offset.Zero
                }
                bounceDrag.dragBy(available.y)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (bounceDrag.offset <= 0f || bounceDismissing) return Velocity.Zero
                currentReleaseBounceDrag(available.y)
                return available
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (bounceDrag.offset > 0f && !bounceDrag.isAnimating && !bounceDismissing) {
                    currentReleaseBounceDrag(0f)
                }
                return Velocity.Zero
            }
        }
    }
    val sheetModifier = modifier.offset { IntOffset(0, bounceDrag.offset.roundToInt()) }
    if (!dark) {
        MaterialTheme(motionScheme = softSheetMotion) {
            ModalBottomSheet(
                onDismissRequest = onDismissRequest,
                modifier = sheetModifier,
                sheetState = sheetState,
                shape = shape,
                containerColor = containerColor,
                dragHandle = null,
                contentWindowInsets = contentWindowInsets,
            ) {
                MaterialTheme(motionScheme = baseMotion) {
                    SheetInteractiveImeHost(
                        sheetState = sheetState,
                        bounceDrag = bounceDrag,
                        bounceDragActive = bounceDragActive,
                        bounceDismissing = bounceDismissing,
                        bouncePullDown = bouncePullDown,
                        onReleaseBounceDrag = { releaseBounceDrag(it) },
                        dragHandle = dragHandle,
                        content = content,
                    )
                }
            }
        }
        return
    }
    if (black) {
        MaterialTheme(motionScheme = softSheetMotion) {
            ModalBottomSheet(
                onDismissRequest = onDismissRequest,
                modifier = sheetModifier,
                sheetState = sheetState,
                shape = shape,
                containerColor = base.surface,
                contentColor = base.onSurface,
                dragHandle = null,
                contentWindowInsets = contentWindowInsets,
            ) {
                CompositionLocalProvider(LocalSheetBaseScheme provides base) {
                    MaterialTheme(colorScheme = base, motionScheme = baseMotion) {
                        SheetInteractiveImeHost(
                            sheetState = sheetState,
                            bounceDrag = bounceDrag,
                            bounceDragActive = bounceDragActive,
                            bounceDismissing = bounceDismissing,
                            bouncePullDown = bouncePullDown,
                            onReleaseBounceDrag = { releaseBounceDrag(it) },
                            dragHandle = dragHandle,
                            content = content,
                        )
                    }
                }
            }
        }
        return
    }
    val raised = remember(base) { raisedForSheet(base) }
    MaterialTheme(motionScheme = softSheetMotion) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = sheetModifier,
            sheetState = sheetState,
            shape = shape,
            containerColor = raised.surfaceContainerLow,
            contentColor = raised.onSurface,
            dragHandle = null,
            contentWindowInsets = contentWindowInsets,
        ) {
            CompositionLocalProvider(LocalSheetBaseScheme provides base) {
                MaterialTheme(colorScheme = raised, motionScheme = baseMotion) {
                    SheetInteractiveImeHost(
                        sheetState = sheetState,
                        bounceDrag = bounceDrag,
                        bounceDragActive = bounceDragActive,
                        bounceDismissing = bounceDismissing,
                        bouncePullDown = bouncePullDown,
                        onReleaseBounceDrag = { releaseBounceDrag(it) },
                        dragHandle = dragHandle,
                        content = content,
                    )
                }
            }
        }
    }
}

/** [base] for a sheet's inside: matches the viewer info sheet's near-black surfaceContainerLow
 * (#0A0A0A on Deep Black), while stepping inner containers subtly above it so cards, chips, and
 * menus keep clean contrast. */
internal fun raisedForSheet(base: ColorScheme): ColorScheme {
    val sheet = base.surfaceContainerLow
    fun up(alpha: Float) = base.onSurface.copy(alpha = alpha).compositeOver(sheet)
    return base.copy(
        surface = sheet,
        surfaceContainerLowest = sheet,
        surfaceContainerLow = sheet,
        surfaceContainer = up(0.06f),
        surfaceContainerHigh = up(0.08f),
        surfaceContainerHighest = up(0.13f),
        surfaceVariant = up(0.13f),
        surfaceBright = up(0.17f),
    )
}
