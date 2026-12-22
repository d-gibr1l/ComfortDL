package com.comfort.app.ui.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import com.comfort.app.ui.icons.rounded.FastForward
import com.comfort.app.ui.icons.rounded.FastRewind
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.comfort.app.R

/** The video player's side gestures (the viewer's zoom detects them: [Modifier.viewerZoom]):
 * double-tap the left or right third to skip back or forward (VideoSettings.skipSeconds), hold
 * it to play faster while held (VideoSettings.holdSpeed). The player on the page fills in
 * [seekBy] and [hold]; the page draws [SideFeedback] from [skipped] and [holding]. */
@Stable
class VideoSideControls {
    var seekBy: (Long) -> Unit = {}
    var hold: (Boolean) -> Unit = {}

    /** The last skip: which side (-1 back, 1 forward), its seconds, and a counter that changes
     * with each so the bubble restarts its fade. Each tap shows its own skip ("10s" every time),
     * not a running total of the taps in a row. */
    var skipped by mutableStateOf<Triple<Int, Int, Int>?>(null)
    var holding by mutableStateOf(false)
    var speedLocked by mutableStateOf(false)

    fun skip(side: Int, seconds: Int) {
        skipped = Triple(side, seconds, (skipped?.third ?: 0) + 1)
        seekBy(side * seconds * 1000L)
    }

    fun unlockSpeed() {
        if (speedLocked || holding) {
            speedLocked = false
            holding = false
            hold(false)
        }
    }
}

/** The skip bubble on the side that was tapped, and the "2×" pill while a side is held or locked. */
@Composable
internal fun BoxScope.SideFeedback(controls: VideoSideControls, holdSpeed: Float) {
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(controls.speedLocked) {
        if (controls.speedLocked) {
            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        }
    }
    LaunchedEffect(controls.holding) {
        if (controls.holding) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    val skipped = controls.skipped
    LaunchedEffect(skipped?.third) {
        if (skipped != null) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            kotlinx.coroutines.delay(700)
            controls.skipped = null
        }
    }
    for (side in listOf(-1, 1)) {
        AnimatedVisibility(
            visible = skipped?.first == side,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (side < 0) Alignment.CenterStart else Alignment.CenterEnd)
                .fillMaxWidth(0.33f)
                .fillMaxHeight(),
        ) {
            // No wash over the side: just the icon and the seconds.
            Box(Modifier.fillMaxWidth().fillMaxHeight(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        if (side < 0) Icons.Rounded.FastRewind else Icons.Rounded.FastForward,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                    // What was last shown stays while it fades out.
                    val seconds = skipped?.takeIf { it.first == side }?.second ?: 0
                    Text(
                        stringResource(R.string.x_seconds_short, seconds),
                        color = Color.White,
                        fontFamily = com.comfort.app.theme.HeaderFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
    AnimatedVisibility(
        visible = controls.holding || controls.speedLocked,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp),
    ) {
        Row(
            Modifier
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = if (controls.speedLocked) 0.72f else 0.55f), CircleShape)
                .then(
                    if (controls.speedLocked) {
                        Modifier.clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
                            controls.unlockSpeed()
                        }
                    } else Modifier,
                )
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("${formatHoldSpeed(holdSpeed)}×", color = Color.White, fontFamily = com.comfort.app.theme.HeaderFontFamily, fontWeight = FontWeight.SemiBold)
            Icon(
                if (controls.speedLocked) Icons.Outlined.Lock else Icons.Rounded.FastForward,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

internal fun formatHoldSpeed(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else "%.2f".format(v).trimEnd('0').trimEnd('.')
