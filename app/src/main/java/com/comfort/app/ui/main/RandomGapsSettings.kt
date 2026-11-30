package com.comfort.app.ui.main

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.RandomGaps

/** Settings › Downloads › Schedule: random gaps for scheduled downloads (shown while the window
 * is on), see [RandomGaps]. */
@Composable
internal fun ColumnScope.ScheduleRandomGaps() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(RandomGaps.isEnabled(context)) }
    var range by remember { mutableStateOf(RandomGaps.range(context)) }
    IconToggleRow(
        icon = Icons.Outlined.Shuffle,
        title = stringResource(R.string.random_gaps_between_downloads),
        subtitle = stringResource(R.string.random_gaps_between_downloads_summary),
        checked = enabled,
        onCheckedChange = {
            enabled = it
            RandomGaps.setEnabled(context, it)
        },
    )
    ToggleReveal(enabled) {
        Spacer(Modifier.height(12.dp))
        GapRangeFields(range) {
            range = it
            RandomGaps.setRange(context, it)
        }
    }
}

/** Settings › Downloads › Schedule: the sites whose downloads get random gaps any time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.SiteRandomGaps() {
    val context = LocalContext.current
    var sites by remember { mutableStateOf(RandomGaps.sites(context)) }
    // The sheet: null closed, "" adding a site, a site editing it.
    var editing by remember { mutableStateOf<String?>(null) }

    Text(stringResource(R.string.random_gaps_for_these_sites), style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    Text(
        stringResource(R.string.random_gaps_for_these_sites_summary),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    sites.forEach { (site, range) ->
        Row(
            modifier = Modifier.fillMaxWidth().clickable { editing = site }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Outlined.Language, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(site, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.x_to_y_minutes, range.minMinutes, range.maxMinutes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = {
                RandomGaps.removeSite(context, site)
                sites = RandomGaps.sites(context)
            }) {
                Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.remove_site_x, site))
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { editing = "" }, shape = MaterialTheme.shapes.medium) {
        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(stringResource(R.string.add_site))
    }

    editing?.let { site ->
        SiteGapSheet(
            site = site,
            start = sites[site] ?: RandomGaps.range(context),
            onSave = { typed, range ->
                if (site.isNotEmpty() && typed != site) RandomGaps.removeSite(context, site)
                val kept = RandomGaps.setSite(context, typed, range)
                if (kept != null) {
                    sites = RandomGaps.sites(context)
                    editing = null
                }
                kept != null
            },
            onDismiss = { editing = null },
        )
    }
}

/** Adds a site ([site] "") or changes one: the site, and its min and max gap. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SiteGapSheet(
    site: String,
    start: RandomGaps.Range,
    onSave: (site: String, range: RandomGaps.Range) -> Boolean,
    onDismiss: () -> Unit,
) {
    var typed by remember { mutableStateOf(site) }
    var range by remember { mutableStateOf(start) }
    var invalid by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            SheetHeader(
                icon = Icons.Outlined.Shuffle,
                title = stringResource(if (site.isEmpty()) R.string.add_site else R.string.random_gaps_for_x, site),
                subtitle = stringResource(R.string.random_gaps_site_sheet_summary),
                modifier = Modifier.padding(top = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it; invalid = false },
                modifier = Modifier.fillMaxWidth().clearFocusOnKeyboardDismiss(),
                label = { Text(stringResource(R.string.site)) },
                placeholder = { Text("instagram.com") },
                singleLine = true,
                isError = invalid,
                supportingText = if (invalid) ({ Text(stringResource(R.string.not_a_site)) }) else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                shape = MaterialTheme.shapes.medium,
            )
            Spacer(Modifier.height(12.dp))
            GapRangeFields(range) { range = it }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = MaterialTheme.shapes.medium,
                ) { Text(stringResource(R.string.action_cancel)) }
                Button(
                    onClick = { if (!onSave(typed, range)) invalid = true },
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = MaterialTheme.shapes.medium,
                ) { Text(stringResource(R.string.action_save)) }
            }
        }
    }
}

/** Min and max minutes side by side; a blank field counts as 0. */
@Composable
private fun GapRangeFields(range: RandomGaps.Range, onChange: (RandomGaps.Range) -> Unit) {
    var minText by remember { mutableStateOf(range.minMinutes.toString()) }
    var maxText by remember { mutableStateOf(range.maxMinutes.toString()) }
    fun minutes(text: String) = text.toIntOrNull()?.coerceIn(0, RandomGaps.MAX_MINUTES) ?: 0
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = minText,
            onValueChange = { input ->
                minText = input.filter { it.isDigit() }.take(4)
                onChange(RandomGaps.Range(minutes(minText), minutes(maxText)))
            },
            modifier = Modifier.weight(1f).clearFocusOnKeyboardDismiss(),
            label = { Text(stringResource(R.string.min_minutes)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            shape = MaterialTheme.shapes.medium,
        )
        OutlinedTextField(
            value = maxText,
            onValueChange = { input ->
                maxText = input.filter { it.isDigit() }.take(4)
                onChange(RandomGaps.Range(minutes(minText), minutes(maxText)))
            },
            modifier = Modifier.weight(1f).clearFocusOnKeyboardDismiss(),
            label = { Text(stringResource(R.string.max_minutes)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            shape = MaterialTheme.shapes.medium,
        )
    }
}

@Composable
internal fun ColumnScope.SettingsDivider() {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Spacer(Modifier.height(16.dp))
}
