package com.comfort.app.ui.music

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import com.comfort.app.ui.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import com.comfort.app.ui.icons.rounded.SkipNext
import com.comfort.app.ui.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.music.MusicPlayer
import kotlinx.coroutines.delay
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.lifecycle.repeatOnLifecycle

/** Height of [MiniPlayer] plus the gap under it — what pages add to their bottom clearance while it shows. */
val MINI_PLAYER_HEIGHT = 72.dp

/**
 * The song playing, in a bar above the navigation while there's a queue: its cover, title and
 * artist, play/pause, next, and an X that stops the music. Tapping it opens Now Playing. A thin
 * line along its bottom shows how far into the song it is.
 */
@Composable
fun MiniPlayer(
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    morphProgress: () -> Float = { 0f },
    isMorphing: () -> Boolean = { false },
    canRecordBounds: Boolean = true,
    onDragStart: () -> Unit = {},
    onDragDelta: (Float) -> Unit = {},
    onDragEnd: (velocityY: Float) -> Unit = {},
    onDragCancel: () -> Unit = {},
) {
    val state by MusicPlayer.state.collectAsState()
    val song = state.song ?: return
    val shownState = rememberReturnMusicState(state)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val positionState = remember { mutableLongStateOf(MusicPlayer.position()) }
    // Glides there as the app comes back, as Now Playing's does. Kept as State<Long> and read
    // only inside LinearProgressIndicator's progress lambda so ticks never recompose MiniPlayer.
    val shownPositionState = rememberGlidingPosition { positionState.longValue }
    val openPlayerDescription = stringResource(R.string.now_playing_x_open_player, song.title)
    val latestIsMorphing by androidx.compose.runtime.rememberUpdatedState(isMorphing)
    val latestCanRecordBounds by androidx.compose.runtime.rememberUpdatedState(canRecordBounds)
    val latestOnDragStart by androidx.compose.runtime.rememberUpdatedState(onDragStart)
    val latestOnDragDelta by androidx.compose.runtime.rememberUpdatedState(onDragDelta)
    val latestOnDragEnd by androidx.compose.runtime.rememberUpdatedState(onDragEnd)
    val latestOnDragCancel by androidx.compose.runtime.rememberUpdatedState(onDragCancel)
    var barCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var coverCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    LaunchedEffect(canRecordBounds) {
        if (canRecordBounds && !latestIsMorphing()) {
            barCoords?.takeIf { it.isAttached }?.let { CoverFlight.miniBar = it.boundsInWindow() }
            coverCoords?.takeIf { it.isAttached }?.let { CoverFlight.miniCover = it.boundsInWindow() }
        }
    }
    LaunchedEffect(lifecycleOwner, state.isPlaying, song.id, state.seekId) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            positionState.longValue = MusicPlayer.position()
            while (state.isPlaying) {
                delay(500)
                positionState.longValue = MusicPlayer.position()
            }
        }
    }

    // Keep bounds recording and vertical drag handling on an un-translated outer Box so dragging
    // the visual pill upward never creates a pointer-coordinate feedback loop or shifts miniBar.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .onGloballyPositioned {
                barCoords = it
                if (latestCanRecordBounds && !latestIsMorphing()) CoverFlight.miniBar = it.boundsInWindow()
            }
            .pointerInput(Unit) {
                val tracker = VelocityTracker()
                var seeded = false
                var dragStartTimeMs = 0L
                var lastEventTimeMs = 0L
                var totalDragY = 0f
                detectVerticalDragGestures(
                    onDragStart = {
                        tracker.resetTracking()
                        seeded = false
                        dragStartTimeMs = 0L
                        lastEventTimeMs = 0L
                        totalDragY = 0f
                        latestOnDragStart()
                    },
                    onDragEnd = {
                        val tracked = tracker.calculateVelocity().y
                        val elapsedMs = (lastEventTimeMs - dragStartTimeMs).coerceAtLeast(1L)
                        val vy = if (tracked != 0f) tracked else if (seeded) totalDragY * 1000f / elapsedMs else 0f
                        latestOnDragEnd(vy)
                    },
                    onDragCancel = {
                        latestOnDragCancel()
                    },
                ) { change, amount ->
                    change.consume()
                    if (!seeded) {
                        seeded = true
                        dragStartTimeMs = change.previousUptimeMillis
                        tracker.addPosition(change.previousUptimeMillis, change.previousPosition)
                    }
                    tracker.addPointerInputChange(change)
                    totalDragY += amount
                    lastEventTimeMs = change.uptimeMillis
                    latestOnDragDelta(amount)
                }
            },
    ) {
    val morphing = isMorphing()
    val surfaceColor = if (morphing) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(20.dp),
        color = surfaceColor,
        shadowElevation = if (morphing) 0.dp else 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .graphicsLayer {
                translationY = if (isMorphing()) -morphProgress() * (CoverFlight.miniBar?.top ?: 0f) else 0f
            }
            .semantics { contentDescription = openPlayerDescription },
    ) {
        Column(
            modifier = Modifier.graphicsLayer {
                alpha = if (isMorphing()) sheetMiniAlpha(morphProgress()) else 1f
            },
        ) {
            // How far into the song, along the top edge (Auxio's mini player).
            com.comfort.app.ui.MediaLtr {
            LinearProgressIndicator(
                progress = { if (shownState.duration > 0) (shownPositionState.value.toFloat() / shownState.duration).coerceIn(0f, 1f) else 0f },
                strokeCap = StrokeCap.Butt,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
            }
            Row(
                modifier = Modifier.weight(1f).padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Cover and title: swipe them sideways to change song.
                val skip = rememberSwipeSkipState()
                SongTransition(modifier = Modifier.weight(1f).swipeToSkip(skip), skip = skip, state = shownState) { shown ->
                    if (shown != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(48.dp)
                                // Where Now Playing's cover lands as it closes (CoverFlight); hidden
                                // until it has.
                                .onGloballyPositioned {
                                    if (shown.id == shownState.song?.id) {
                                        coverCoords = it
                                        if (latestCanRecordBounds && !CoverFlight.morphing) CoverFlight.miniCover = it.boundsInWindow()
                                    }
                                }
                                .graphicsLayer { alpha = if (CoverFlight.coverOut) 0f else 1f }
                                .clip(RoundedCornerShape(12.dp)),
                        ) {
                            CoverImage(shown, blurred = false, modifier = Modifier.size(48.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(shown.title, style = MaterialTheme.typography.titleSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            shown.subtitle?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                // Previous, play, next in this order in any language (see MediaLtr).
                com.comfort.app.ui.MediaLtr { Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.count > 1) {
                    TapIconButton(onClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); MusicPlayer.previous() }) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(R.string.widget_music_previous))
                    }
                }
                TapIconButton(onClick = {
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                    MusicPlayer.togglePlay()
                }) {
                    Icon(
                        if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (state.isPlaying) stringResource(R.string.widget_music_pause) else stringResource(R.string.widget_music_play),
                    )
                }
                if (state.count > 1) {
                    TapIconButton(onClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); MusicPlayer.next() }) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.widget_music_next))
                    }
                }
                } }
                TapIconButton(onClick = {
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                    MusicPlayer.stop()
                }) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.stop_music))
                }
            }
        }
    }
    }
}

/** Plays a list of songs (the Library's Play all / Shuffle) and opens Now Playing; set in MainScreen. */
val LocalPlaySongs = androidx.compose.runtime.staticCompositionLocalOf<(List<com.comfort.app.data.DownloadEntity>, Boolean) -> Unit> { { _, _ -> } }
