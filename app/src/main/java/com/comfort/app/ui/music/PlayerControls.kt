package com.comfort.app.ui.music

// The music player's controls: the wavy seek bar and the playback buttons.

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import com.comfort.app.ui.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import com.comfort.app.ui.icons.rounded.Repeat
import com.comfort.app.ui.icons.rounded.RepeatOne
import com.comfort.app.ui.icons.rounded.Shuffle
import com.comfort.app.ui.icons.rounded.SkipNext
import com.comfort.app.ui.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.comfort.app.music.MusicPlayer
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.graphicsLayer

/** Progress bar fraction in `0..1`. Returns `0f` while [duration] is still unknown (`<= 0`) so
 * switching songs never divides the previous track's position by `1 ms` and slams the handle to
 * the far right end before resetting. */
internal fun seekBarFraction(position: Long, duration: Long): Float =
    if (duration <= 0L) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)

@Composable
internal fun WavySeekBar(position: () -> Long, duration: Long, playing: Boolean, onDrag: (Float) -> Unit, onDragEnd: () -> Unit, compact: Boolean = false) {
    // Landscape (compact): a shorter handle, for the shorter screen.
    val thumbHeight = if (compact) SEEK_THUMB_HEIGHT * 0.75f else SEEK_THUMB_HEIGHT
    val amplitude by animateFloatAsState(if (playing) 1f else 0f, label = "waveAmplitude")
    val currentPositionProvider by androidx.compose.runtime.rememberUpdatedState(position)
    val fractionProvider = remember(duration) { { seekBarFraction(currentPositionProvider(), duration) } }
    com.comfort.app.ui.MediaLtr {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().height(if (compact) 32.dp else 40.dp)) {
        // The wave drifts while it shows (playing, or flattening out after a pause) and stands still
        // once flat, so a paused player draws nothing. The indicator takes its speed once, as it's
        // first drawn (opened paused, the wave never drifted, and showed only as the position
        // ticked over), so it's built again each time that changes.
        val moving = playing || amplitude > 0.01f
        androidx.compose.runtime.key(moving) {
        androidx.compose.material3.LinearWavyProgressIndicator(
            progress = fractionProvider,
            amplitude = { amplitude },
            // Calmer than the default (a wavelength a second): longer waves, drifting slowly.
            wavelength = 40.dp,
            waveSpeed = if (moving) 10.dp else 0.dp,
            color = Ink,
            trackColor = Ink.copy(alpha = 0.25f),
            modifier = Modifier
                .fillMaxWidth()
                // The Slider's own track: inset half the handle's width at each end, so the wave
                // ends where the handle is (it ran on a little past it).
                .padding(horizontal = SEEK_THUMB_WIDTH / 2)
                .height(14.dp)
                // A gap either side of the handle: the wave stopped at it and the line beyond went
                // on from under it, seen through the handle as a "+". Cleared, not painted over —
                // the backdrop behind is the blurred cover.
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val gap = SEEK_THUMB_WIDTH.toPx() / 2 + 4.dp.toPx()
                    val x = fractionProvider() * size.width
                    drawRect(
                        Color.Black,
                        topLeft = androidx.compose.ui.geometry.Offset(x - gap, 0f),
                        size = androidx.compose.ui.geometry.Size(gap * 2, size.height),
                        blendMode = androidx.compose.ui.graphics.BlendMode.Clear,
                    )
                },
        )
        }
        WavySeekSlider(
            fractionProvider = fractionProvider,
            thumbHeight = thumbHeight,
            onDrag = onDrag,
            onDragEnd = onDragEnd,
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        ElapsedTimeText(position = position)
        Text(formatTime(duration), style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), color = Ink.copy(alpha = 0.7f))
    }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun WavySeekSlider(
    fractionProvider: () -> Float,
    thumbHeight: androidx.compose.ui.unit.Dp,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val thumbInteraction = remember { MutableInteractionSource() }
    val colors = SliderDefaults.colors(
        thumbColor = Ink,
        activeTrackColor = Color.Transparent,
        inactiveTrackColor = Color.Transparent,
    )
    val seekHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val seekGrabbed = remember { booleanArrayOf(false) }
    Slider(
        value = fractionProvider(),
        onValueChange = {
            if (!seekGrabbed[0]) {
                seekGrabbed[0] = true
                seekHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
            }
            onDrag(it)
        },
        onValueChangeFinished = {
            seekGrabbed[0] = false
            seekHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureEnd)
            onDragEnd()
        },
        colors = colors,
        interactionSource = thumbInteraction,
        // A thicker handle than the default 4 dp, an upright continuous pill (no square-ish
        // corners), a little narrower while it's held, as Material's.
        thumb = {
            val held by thumbInteraction.collectIsDraggedAsState()
            val pressed by thumbInteraction.collectIsPressedAsState()
            val width by androidx.compose.animation.core.animateDpAsState(if (held || pressed) SEEK_THUMB_WIDTH - 2.dp else SEEK_THUMB_WIDTH, label = "thumbWidth")
            Box(
                Modifier
                    .size(width, thumbHeight)
                    .background(Ink, com.comfort.app.theme.VerticalContinuousCapsuleShape),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ElapsedTimeText(position: () -> Long) {
    val currentProvider by androidx.compose.runtime.rememberUpdatedState(position)
    val seconds by remember {
        androidx.compose.runtime.derivedStateOf { (currentProvider() / 1000L).coerceAtLeast(0L) }
    }
    Text(
        formatTime(seconds * 1000L),
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
        color = Ink.copy(alpha = 0.7f),
    )
}

/** Auxio's row of controls: shuffle and repeat as outlined toggles at the ends (shuffle on the
 * left, repeat on the right, as YouTube Music and Spotify have them), tonal previous and next, and
 * a wide pill play/pause in the middle. A pressed button grows a little. */
@Composable
internal fun PlaybackButtons(state: com.comfort.app.music.MusicState, compact: Boolean = false) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // Landscape (compact): the whole row about a fifth smaller, narrower as well as shorter (only
    // shorter, the buttons stretched into long flat pills), centred.
    val k = if (compact) 0.78f else 1f
    com.comfort.app.ui.MediaLtr {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Row(
        modifier = Modifier.fillMaxWidth(if (compact) 0.8f else 1f).height(72.dp * k),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToggleButton(
            icon = Icons.Rounded.Shuffle,
            description = if (state.shuffle) stringResource(R.string.shuffle_on) else stringResource(R.string.shuffle_off),
            checked = state.shuffle,
            onClick = {
                haptics.performHapticFeedback(
                    if (state.shuffle) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff
                    else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn
                )
                MusicPlayer.toggleShuffle()
            },
            modifier = Modifier.weight(1f),
            scale = k,
        )
        ControlButton(Icons.Rounded.SkipPrevious, stringResource(R.string.widget_music_previous), { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); MusicPlayer.previous() }, Ink.copy(alpha = 0.16f), Ink, Modifier.weight(1.2f), iconSize = 28.dp * k)
        ControlButton(
            if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            if (state.isPlaying) stringResource(R.string.widget_music_pause) else stringResource(R.string.widget_music_play),
            {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                MusicPlayer.togglePlay()
            },
            Ink,
            Paper,
            Modifier.weight(2f),
            iconSize = 36.dp * k,
        )
        ControlButton(Icons.Rounded.SkipNext, stringResource(R.string.widget_music_next), { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); MusicPlayer.next() }, Ink.copy(alpha = 0.16f), Ink, Modifier.weight(1.2f), iconSize = 28.dp * k)
        ToggleButton(
            icon = if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            description = when (state.repeatMode) {
                Player.REPEAT_MODE_ONE -> stringResource(R.string.repeat_this_song)
                Player.REPEAT_MODE_ALL -> stringResource(R.string.repeat_all)
                else -> stringResource(R.string.repeat_off)
            },
            checked = state.repeatMode != Player.REPEAT_MODE_OFF,
            onClick = {
                haptics.performHapticFeedback(
                    if (state.repeatMode == Player.REPEAT_MODE_ONE) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff
                    else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn,
                )
                MusicPlayer.cycleRepeat()
            },
            modifier = Modifier.weight(1f),
            scale = k,
        )
    }
    }
    }
}

@Composable
private fun ControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
    container: Color,
    content: Color,
    modifier: Modifier,
    iconSize: androidx.compose.ui.unit.Dp = 28.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 1.08f else 1f, label = "pressScale")
    val corner by animateFloatAsState(if (pressed) 16f else 36f, label = "pressCorner")
    val shape = RoundedCornerShape(corner.dp)
    androidx.compose.material3.Surface(
        shape = shape,
        color = container,
        contentColor = content,
        modifier = modifier.fillMaxHeight().scale(scale).semantics { contentDescription = description }
            .clip(shape).tapOnly(interaction, onClick),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(iconSize)) }
    }
}

@Composable
private fun ToggleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    scale: Float = 1f,
) {
    val toggleState = stringResource(if (checked) R.string.on else R.string.sponsorblock_off)
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(36.dp),
        color = if (checked) Ink.copy(alpha = 0.9f) else Color.Transparent,
        contentColor = if (checked) Paper else Ink,
        border = if (checked) null else androidx.compose.foundation.BorderStroke(1.dp, Ink.copy(alpha = 0.4f)),
        modifier = modifier.height(56.dp * scale).semantics {
            contentDescription = description
            stateDescription = toggleState
        }.clip(RoundedCornerShape(36.dp)).tapOnly(remember { MutableInteractionSource() }, onClick, androidx.compose.ui.semantics.Role.Switch),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp * scale)) }
    }
}

/** A tap does [onClick]; a long press does nothing (held and let go, it was taken as a tap). With
 * the ripple; it buzzes the moment the hold becomes a long press, so it's felt that letting go
 * won't do anything now. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.tapOnly(
    interaction: MutableInteractionSource,
    onClick: () -> Unit,
    role: androidx.compose.ui.semantics.Role = androidx.compose.ui.semantics.Role.Button,
): Modifier = this.combinedClickable(
    interactionSource = interaction,
    indication = androidx.compose.material3.ripple(),
    role = role,
    // The long-press buzz, as the tap's window closes.
    hapticFeedbackEnabled = true,
    onLongClick = {},
    onClick = onClick,
)

/** An icon button that ignores a long press ([tapOnly]), in IconButton's size and shape. */
@Composable
internal fun TapIconButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.size(48.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .tapOnly(remember { MutableInteractionSource() }, onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * Lyrics timing, in place of the playback buttons while it's adjusted: later or earlier by a tenth
 * of a second and a second (up to a minute either way), the offset in the middle, and a reset
 * (Cancel and Done are in the song menu's place, TimingSplitButton). The song plays on meanwhile, so the lyrics can be matched to it by ear.
 */
@Composable
internal fun LyricsTimingControls(offsetMs: Long, onChange: (Long) -> Unit) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val step: (Long) -> Unit = { delta ->
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
        onChange((offsetMs + delta).coerceIn(-60_000L, 60_000L))
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(40.dp)) {
            Text(
                stringResource(R.string.subtitle_timing_hint),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.TextButton(onClick = { onChange(0L) }, enabled = offsetMs != 0L, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                Text(stringResource(R.string.subtitle_timing_reset), color = Ink.copy(alpha = if (offsetMs != 0L) 1f else 0.38f))
            }
        }
        com.comfort.app.ui.MediaLtr {
        Row(
            modifier = Modifier.fillMaxWidth().height(72.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton(com.comfort.app.ui.viewer.subtitleOffsetLabel(-1000), Modifier.weight(1f)) { step(-1000) }
            StepButton(com.comfort.app.ui.viewer.subtitleOffsetLabel(-100), Modifier.weight(1.2f)) { step(-100) }
            val shape = RoundedCornerShape(36.dp)
            androidx.compose.material3.Surface(
                shape = shape,
                color = Ink,
                contentColor = Paper,
                modifier = Modifier.weight(2f).fillMaxHeight(),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        com.comfort.app.ui.viewer.subtitleOffsetLabel(offsetMs),
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    )
                }
            }
            StepButton(com.comfort.app.ui.viewer.subtitleOffsetLabel(100), Modifier.weight(1.2f)) { step(100) }
            StepButton(com.comfort.app.ui.viewer.subtitleOffsetLabel(1000), Modifier.weight(1f)) { step(1000) }
        }
        }
    }
}

/** One of the timing steps: a tonal pill with its amount. */
@Composable
private fun StepButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(36.dp)
    androidx.compose.material3.Surface(
        shape = shape,
        color = Ink.copy(alpha = 0.16f),
        contentColor = Ink,
        modifier = modifier.fillMaxHeight().clip(shape).tapOnly(remember { MutableInteractionSource() }, onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
        }
    }
}

/** Cancel | Done as one split button (Material 3's: two halves, rounded on the outside, a small
 * gap between), in the song menu's place while the lyrics timing is adjusted. Cancel puts back the
 * timing from before; Done keeps it. */
@Composable
internal fun TimingSplitButton(onCancel: () -> Unit, onDone: () -> Unit) {
    val outer = 20.dp
    val inner = 4.dp
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        val left = RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner)
        val right = RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer)
        androidx.compose.material3.Surface(
            shape = left,
            color = Ink.copy(alpha = 0.16f),
            contentColor = Ink,
            modifier = Modifier.height(40.dp).clip(left).tapOnly(remember { MutableInteractionSource() }, onCancel),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.action_cancel), style = MaterialTheme.typography.labelLarge)
            }
        }
        androidx.compose.material3.Surface(
            shape = right,
            color = Ink,
            contentColor = Paper,
            modifier = Modifier.height(40.dp).clip(right).tapOnly(remember { MutableInteractionSource() }, onDone),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.done), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
