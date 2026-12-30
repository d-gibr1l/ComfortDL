package com.comfort.app.ui.main

import com.comfort.app.theme.AppBottomSheet
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.AudioFormat
import com.comfort.app.data.OutputFormat
import com.comfort.app.data.VideoQuality
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.outlined.Tune
import com.comfort.app.viewmodel.DownloadsViewModel.Change

/**
 * The Queue's bulk edit: quality, video format and audio format for every selected download at
 * once. Each starts at "Keep" (each download keeps its own); "Settings default" takes a
 * download's own choice off, so it follows Settings. Applied to the ones that haven't started,
 * which take it when they next start.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueBulkEditSheet(
    count: Int,
    onApply: (quality: Change?, outputFormat: Change?, audioFormat: Change?) -> Unit,
    onDismiss: () -> Unit,
) {
    var quality by remember { mutableStateOf<Change?>(null) }
    var outputFormat by remember { mutableStateOf<Change?>(null) }
    var audioFormat by remember { mutableStateOf<Change?>(null) }
    AppBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSturdySheetState(), contentWindowInsets = { WindowInsets(0) }) {
        val maxHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.85f).dp
        Column(
            Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)
                .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 16.dp),
        ) {
            SheetHeader(
                icon = Icons.Outlined.Tune,
                title = androidx.compose.ui.res.pluralStringResource(R.plurals.bulk_edit_title, count, count),
                subtitle = stringResource(R.string.bulk_edit_subtitle),
                modifier = Modifier.padding(bottom = 8.dp),
            )
            ChangeChoices(
                stringResource(R.string.video_quality),
                VideoQuality.entries.map { it.name to it.displayLabel },
                quality,
            ) { quality = it }
            ChangeChoices(
                stringResource(R.string.output_format),
                OutputFormat.VIDEO.map { it.name to it.label },
                outputFormat,
            ) { outputFormat = it }
            ChangeChoices(
                stringResource(R.string.audio_format),
                AudioFormat.entries.map { it.name to it.displayLabel },
                audioFormat,
            ) { audioFormat = it }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { onApply(quality, outputFormat, audioFormat) },
                enabled = quality != null || outputFormat != null || audioFormat != null,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = com.comfort.app.theme.ContinuousCapsuleShape,
            ) {
                Text(stringResource(R.string.bulk_edit_apply))
            }
        }
    }
}

/** One setting's chips: Keep, Settings default, then [options] (name to label). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChangeChoices(title: String, options: List<Pair<String, String>>, selected: Change?, onSelect: (Change?) -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall.copy(fontFamily = HeaderFontFamily),
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.bulk_edit_keep)) })
        FilterChip(selected = selected == Change(null), onClick = { onSelect(Change(null)) }, label = { Text(stringResource(R.string.bulk_edit_settings_default)) })
        options.forEach { (name, label) ->
            FilterChip(selected = selected == Change(name), onClick = { onSelect(Change(name)) }, label = { Text(label) })
        }
    }
}
