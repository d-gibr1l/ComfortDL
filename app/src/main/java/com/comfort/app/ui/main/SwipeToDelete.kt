package com.comfort.app.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import kotlinx.coroutines.flow.drop

/** Shared swipe-to-delete wrapper for both HistoryRow's own list and DuplicatesList below —
 * [modifier] and [shape] describe the card's own footprint (edge-to-edge for HistoryRow's plain
 * rows, a margined rounded pill for Duplicates' cards) and are applied to the reveal background
 * exactly once, from the same values the caller gives [content] itself, rather than each call site
 * hand-copying its card's own margin/shape into a second, separate background Box. That hand-copy
 * was exactly what caused Duplicates' cards to show a permanent colored halo at rest: its
 * background didn't match the rounded, margined Surface it sat behind. */
@Composable
internal fun SwipeToDeleteCard(
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    /** Off: the card doesn't swipe (the music queue's song playing). */
    enabled: Boolean = true,
    /** Red only in the strip the card has uncovered, not under all of it: for a see-through card
     * (the music queue's rows over the player's backdrop), whose red would show through. */
    revealOnly: Boolean = false,
    content: @Composable () -> Unit,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // The handler is kept by the swipe state from its first composition: read the latest onDelete
    // through this, or a card that moved (the music queue's rows are keyed by song, not place)
    // deleted by its old position.
    val latestOnDelete by androidx.compose.runtime.rememberUpdatedState(onDelete)
    // Once per dismiss: Material can confirm the same one more than once (a fling settling).
    var deleted by remember { mutableStateOf(false) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val threshold = androidx.compose.material3.SwipeToDismissBoxDefaults.positionalThreshold
    // Not the saveable state: a list keeps that with the item, so a row brought back by Undo
    // came back still swiped away for a frame (a flash of the red background) before a reset.
    // A card that's composed at all should start settled.
    // Material deletes on any flick past its speed floor however short it was: a light flick
    // deleted the card. A delete now needs the card slid this much of its width; a flick that
    // didn't get it that far springs back.
    var cardWidthPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val stateRef = remember { arrayOfNulls<androidx.compose.material3.SwipeToDismissBoxState>(1) }
    val dismissState = remember {
        // confirmValueChange is intentionally used here to veto short high-velocity flicks.
        @Suppress("DEPRECATION")
        androidx.compose.material3.SwipeToDismissBoxState(
            initialValue = SwipeToDismissBoxValue.Settled,
            density = density,
            confirmValueChange = { value ->
                if (value != SwipeToDismissBoxValue.Settled) {
                    val slid = stateRef[0]?.let { runCatching { kotlin.math.abs(it.requireOffset()) }.getOrNull() } ?: 0f
                    if (cardWidthPx > 0f && slid < cardWidthPx * MIN_DELETE_SWIPE_FRACTION) return@SwipeToDismissBoxState false
                }
                if (value != SwipeToDismissBoxValue.Settled && !deleted) {
                    deleted = true
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                    latestOnDelete()
                }
                true
            },
            positionalThreshold = threshold,
        )
    }
    stateRef[0] = dismissState
    // A tick the moment a drag crosses the delete threshold (and a lighter one if it's dragged
    // back under it), so the point of no return is felt, not just seen. Only observed while this
    // card is actually being dragged — launching a snapshotFlow per card during list flings added
    // a coroutine and snapshot observer for every card entering the viewport.
    if (enabled && dismissState.dismissDirection != SwipeToDismissBoxValue.Settled) {
        LaunchedEffect(dismissState) {
            snapshotFlow { dismissState.targetValue }
                .drop(1)
                .collect { target ->
                    haptics.performHapticFeedback(
                        if (target != SwipeToDismissBoxValue.Settled) {
                            androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate
                        } else {
                            androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick
                        }
                    )
                }
        }
    }
    // Under the main pages, the card's outer strips (thumbnail, ⋮) turn the page instead
    // (PageSwipe.kt); the Queue's cards have no pages to turn.
    val pageSwipe = LocalPageSwipe.current
    SwipeToDismissBox(
        state = dismissState,
        // A card that can't be swiped away (Swipe to remove off, or selecting) turns the page from
        // anywhere on it: its middle still took the swipe and did nothing (seen on the phone).
        modifier = (if (pageSwipe != null) modifier.pageSwipeEdges(pageSwipe, zone = if (enabled) 80.dp else 100_000.dp) else modifier)
            .onSizeChanged { cardWidthPx = it.width.toFloat() },
        enableDismissFromStartToEnd = enabled,
        enableDismissFromEndToStart = enabled,
        backgroundContent = {
            // Only while the card is slid: at rest it was drawn (and its icon built) under every
            // card for nothing, its red showing at the card's rounded corners.
            if (dismissState.dismissDirection != SwipeToDismissBoxValue.Settled) Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (!revealOnly) Modifier else Modifier.layout { measurable, constraints ->
                            // As wide as the card has slid, on the side it uncovered.
                            val slid = kotlin.math.abs(runCatching { dismissState.requireOffset() }.getOrDefault(0f)).toInt()
                                .coerceIn(0, constraints.maxWidth)
                            val placeable = measurable.measure(constraints.copy(minWidth = slid, maxWidth = slid))
                            layout(constraints.maxWidth, placeable.height) {
                                val x = if (dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart) constraints.maxWidth - slid else 0
                                placeable.place(x, 0)
                            }
                        }
                    )
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 24.dp),
                contentAlignment = if (dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.sponsorblock_remove), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
    ) {
        // The card's row takes the swipe as a TalkBack action (Modifier.swipeRemoveAction).
        // Remembered so staticCompositionLocalOf doesn't invalidate the entire card subtree on
        // every recomposition.
        val removeAction = remember(enabled) { if (enabled) ({ latestOnDelete() }) else null }
        androidx.compose.runtime.CompositionLocalProvider(LocalSwipeRemove provides removeAction) {
            content()
        }
    }
}

/** What swiping the enclosing SwipeToDeleteCard away does, for [swipeRemoveAction]; null outside
 * one, or where it doesn't swipe. */
internal val LocalSwipeRemove = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/** The enclosing SwipeToDeleteCard's swipe as a TalkBack "Remove" action, on the row a screen
 * reader focuses — a swipe it can't make. On the row itself, not the card around it: TalkBack
 * lands on the row (it's clickable), and an action on the card would never be offered. */
@Composable
internal fun Modifier.swipeRemoveAction(): Modifier {
    val remove = LocalSwipeRemove.current ?: return this
    val label = stringResource(R.string.sponsorblock_remove)
    return semantics {
        customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction(label) { remove(); true })
    }
}

/** How much of its width a card has to be slid for a swipe to delete it (a flick included). */
private const val MIN_DELETE_SWIPE_FRACTION = 0.4f
