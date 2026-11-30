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
 * the window (see [RandomGaps]), for every site with the switch on, else for the sites listed
 * under it. [onChange] and [onSitesChange] go through the settings' view model, which gives the
 * waiting downloads their new times (or takes them away). */
@Composable
internal fun ColumnScope.ScheduleRandomStarts(onChange: (Boolean) -> Unit, onSitesChange: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(RandomGaps.isEnabled(context)) }
    var sites by remember { mutableStateOf(RandomGaps.sites(context)) }
    var picking by remember { mutableStateOf(false) }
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
    // Off: only these sites get them.
    ToggleReveal(!enabled) {
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.random_start_times_for_these_sites), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.random_start_times_for_these_sites_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        sites.forEach { site ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SiteInitial(site, highlighted = true)
                Spacer(Modifier.width(14.dp))
                Text(site, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = {
                    RandomGaps.removeSite(context, site)
                    sites = RandomGaps.sites(context)
                    onSitesChange()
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
    }
    if (picking) {
        SitePickerSheet(
            current = sites.toSet(),
            onDone = { chosen ->
                picking = false
                if (chosen != sites.toSet()) {
                    RandomGaps.setSites(context, chosen)
                    sites = RandomGaps.sites(context)
                    onSitesChange()
                }
            },
            onDismiss = { picking = false },
        )
    }
}

/** The supported sites, as in Settings › Updates and engines › Sites, searchable; a site that
 * isn't on the list can be typed in. Several at once: tapping a site ticks or unticks it (the
 * ones already chosen start ticked), and Done keeps the ticked ones. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SitePickerSheet(current: Set<String>, onDone: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    var selected by remember { mutableStateOf(current) }
    val toggle: (String) -> Unit = { site -> selected = if (site in selected) selected - site else selected + site }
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
                subtitle = if (selected.isEmpty()) stringResource(R.string.choose_a_site_for_random_start_times)
                else stringResource(R.string.x_selected, "%,d".format(selected.size)),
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
                // Two sites a row: more of the long list on screen while ticking.
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    typed?.let { site ->
                        item(key = "typed", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                            SitePickRow(site, stringResource(R.string.use_x, site), site in selected) { toggle(site) }
                        }
                    }
                    // Ticked sites the list doesn't have (typed in before): first, so they can be unticked.
                    val extra = (selected - list.toSet()).filter { it != typed && (query.isBlank() || it.contains(query.trim(), ignoreCase = true)) }.sorted()
                    items(extra.size, key = { "extra:" + (extra.getOrNull(it) ?: it) }) { i ->
                        val site = extra.getOrNull(i) ?: return@items
                        SitePickRow(site, site, true) { toggle(site) }
                    }
                    items(shown.size, key = { shown.getOrNull(it) ?: it }) { i ->
                        val site = shown.getOrNull(i) ?: return@items
                        SitePickRow(site, site, site in selected) { toggle(site) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onDone(selected) },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = MaterialTheme.shapes.medium,
            ) { Text(stringResource(R.string.done)) }
            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}

/** A site in the picker (half a row of the grid); [selected] ticked, as a selected row in the
 * Sites lists. A long name is cut short with "…". */
@Composable
private fun SitePickRow(site: String, label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick).padding(vertical = 6.dp).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SiteInitial(site, highlighted = selected, ticked = selected)
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** A site's first letter in a circle, as in the Sites lists; [highlighted] in the primary colour,
 * [ticked] a check mark in place of the letter. */
@Composable
private fun SiteInitial(site: String, highlighted: Boolean, ticked: Boolean = false) {
    Box(
        modifier = Modifier.size(36.dp).clip(CircleShape)
            .background(if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (ticked) {
            Icon(Icons.Outlined.Check, contentDescription = stringResource(R.string.selected), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
            return@Box
        }
        Text(
            site.firstOrNull()?.uppercase() ?: "",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
internal fun ColumnScope.SettingsDivider() {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Spacer(Modifier.height(16.dp))
}
