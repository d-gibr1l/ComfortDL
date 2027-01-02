/*
 * Ported from Photon Gallery (https://github.com/Bn5prS/Photon_Gallery), GPL-3.0, like Comfort.
 * Adapted for Comfort: package, imports and the pieces Photon's app provides that Comfort doesn't
 * (see the notes where they were changed).
 */
package com.comfort.app.ui.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.ui.icons.outlined.MusicNote
import com.comfort.app.ui.icons.outlined.Subtitles

data class ExifData(
    val model: String?,
    val aperture: String?,
    val iso: String?,
    val shutterSpeed: String?,
    val focalLength: String?,
    val resolution: String?
)

/** A video's subtitle tracks ("Off" first) or audio tracks, as a radio list; picking one switches
 * the playing video to it. */
@Composable
internal fun TrackPickerDialog(tracks: VideoTracks, subtitles: Boolean, onDismiss: () -> Unit) {
    val options: List<VideoTrack?> = if (subtitles) listOf<VideoTrack?>(null) + tracks.subtitles else tracks.audio
    com.comfort.app.theme.SoftActionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (subtitles) R.string.subtitles else R.string.audio_track),
        icon = if (subtitles) Icons.Outlined.Subtitles else Icons.Outlined.MusicNote,
        dismissLabel = stringResource(R.string.action_cancel),
    ) { close ->
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
        ) {
            options.forEach { option ->
                val selected = if (option == null) tracks.subtitlesOff else option.selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable {
                            close {
                                if (subtitles) tracks.selectSubtitles(option) else option?.let(tracks::selectAudio)
                                onDismiss()
                            }
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.RadioButton(selected = selected, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(option?.label ?: stringResource(R.string.subtitles_off_short), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/** Comfort: [offsetMs] as the ⋮ menus and the timing controls show it ("+0.5 s", "−1.2 s"). */
internal fun subtitleOffsetLabel(offsetMs: Long): String =
    (if (offsetMs > 0) "+" else if (offsetMs < 0) "−" else "") +
        String.format(java.util.Locale.getDefault(), "%.1f s", kotlin.math.abs(offsetMs) / 1000f)
