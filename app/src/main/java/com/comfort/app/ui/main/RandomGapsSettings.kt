package com.comfort.app.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.RandomGaps

/** Settings › Downloads › Schedule, shown while the window is on: random start times anywhere in
 * the window (see [RandomGaps]). [onChange] goes through the settings' view model, which gives the
 * waiting downloads their new times (or takes them away). */
@Composable
internal fun ColumnScope.ScheduleRandomStarts(onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(RandomGaps.isEnabled(context)) }
    IconToggleRow(
        icon = Icons.Outlined.Shuffle,
        title = stringResource(R.string.random_start_times),
        subtitle = stringResource(R.string.random_start_times_summary),
        checked = enabled,
        onCheckedChange = {
            enabled = it
            onChange(it)
        },
    )
}

/** Settings › Downloads › Schedule: the sites whose downloads get random gaps any time. */
@Composable
internal fun ColumnScope.SiteRandomGaps() {
    val context = LocalContext.current
    var sites by remember { mutableStateOf(RandomGaps.sites(context)) }
    var picking by remember { mutableStateOf(false) }
    // The gap sheet: the site being added or changed.
    var editing by remember { mutableStateOf<String?>(null) }

    Text(stringResource(R.string.random_gaps_for_these_sites), style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    Text(
        stringResource(R.string.random_gaps_for_these_sites_summary),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
    sites.forEach { (site, range) ->
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { editing = site }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SiteInitial(site, highlighted = true)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(site, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.x_to_y_minutes, range.minMinutes, range.maxMinutes),
                    style = MaterialTheme.typography.labelSmall,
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
    OutlinedButton(onClick = { picking = true }, shape = MaterialTheme.shapes.medium) {
        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(stringResource(R.string.add_site))
    }

    if (picking) {
        SitePickerSheet(
            added = sites.keys,
            onPick = { site ->
                picking = false
                editing = site
            },
            onDismiss = { picking = false },
        )
    }
    editing?.let { site ->
        SiteGapSheet(
            site = site,
            start = sites[site] ?: RandomGaps.DEFAULT_RANGE,
            onSave = { range ->
                RandomGaps.setSite(context, site, range)
                sites = RandomGaps.sites(context)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

/** The supported sites, as in Settings › Updates and engines › Sites, searchable; a site that
 * isn't on the list can be typed in. Sites already added are marked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SitePickerSheet(added: Set<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var all by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(Unit) {
        val engineSites = com.comfort.app.util.EngineSitesRepository.load(context)
        all = engineSites?.let {
            com.comfort.app.data.VideoSiteRouter.siteLists(it.galleryDlOnly, it.ytDlpOnly, it.both).values.flatten().distinct().sorted()
        }.orEmpty()
    }
    var query by remember { mutableStateOf("") }
    val list = all.orEmpty()
    val shown = remember(query, all) { if (query.isBlank()) list else list.filter { it.contains(query.trim(), ignoreCase = true) } }
    // What was typed, as a site, when it isn't one of the list's.
    val typed = remember(query, all) { RandomGaps.siteOf(query)?.takeIf { it !in list } }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(Modifier.fillMaxHeight(0.92f).padding(horizontal = 20.dp).imePadding()) {
            SheetHeader(
                icon = Icons.Outlined.Shuffle,
                title = stringResource(R.string.add_site),
                subtitle = stringResource(R.string.choose_a_site_for_random_gaps),
                modifier = Modifier.padding(top = 8.dp),
            )
            Spacer(Modifier.height(12.dp))
            val focusManager = LocalFocusManager.current
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.search_sites)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.clear_search))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(50),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().clearFocusOnKeyboardDismiss(),
            )
            Spacer(Modifier.height(8.dp))
            if (all == null) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    typed?.let { site ->
                        item(key = "typed") {
                            SitePickRow(site, stringResource(R.string.use_x, site), site in added) { onPick(site) }
                        }
                    }
                    items(shown.size, key = { shown.getOrNull(it) ?: it }) { i ->
                        val site = shown.getOrNull(i) ?: return@items
                        SitePickRow(site, site, site in added) { onPick(site) }
                    }
                    item { Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)) }
                }
            }
        }
    }
}

@Composable
private fun SitePickRow(site: String, label: String, added: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SiteInitial(site, highlighted = added)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (added) Text(stringResource(R.string.added_tap_to_change), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        if (added) Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

/** A site's first letter in a circle, as in the Sites lists; [highlighted] in the primary colour. */
@Composable
private fun SiteInitial(site: String, highlighted: Boolean) {
    Box(
        modifier = Modifier.size(36.dp).clip(CircleShape)
            .background(if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            site.firstOrNull()?.uppercase() ?: "",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/** A site's min and max gap. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SiteGapSheet(
    site: String,
    start: RandomGaps.Range,
    onSave: (range: RandomGaps.Range) -> Unit,
    onDismiss: () -> Unit,
) {
    var range by remember { mutableStateOf(start) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            SheetHeader(
                icon = Icons.Outlined.Shuffle,
                title = stringResource(R.string.random_gaps_for_x, site),
                subtitle = stringResource(R.string.random_gaps_site_sheet_summary),
                modifier = Modifier.padding(top = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            GapRangeFields(range) { range = it }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = MaterialTheme.shapes.medium,
                ) { Text(stringResource(R.string.action_cancel)) }
                Button(
                    onClick = { onSave(range) },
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
