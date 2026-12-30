package com.comfort.app.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.outlined.TravelExplore
import com.comfort.app.util.rememberIsReducedMotionEnabled

internal data class LibrarySiteSummary(
    val name: String,
    val count: Int,
)

/** Canonical display site name for a download's source URL (e.g. `youtu.be` -> `YouTube`,
 * `twitter.com` -> `X`, `instagram.com` -> `Instagram`), or `null` if it has no valid link. */
internal fun extractLibrarySiteName(item: DownloadEntity): String? =
    VideoSiteRouter.siteName(item.url, "").takeIf { it.isNotBlank() }

/** Distinct websites present in [items], sorted by most downloads first, then alphabetically. */
internal fun summarizeLibrarySites(items: List<DownloadEntity>): List<LibrarySiteSummary> {
    if (items.isEmpty()) return emptyList()
    val counts = LinkedHashMap<String, Int>()
    for (item in items) {
        val site = extractLibrarySiteName(item) ?: continue
        counts[site] = (counts[site] ?: 0) + 1
    }
    return counts.entries
        .map { LibrarySiteSummary(name = it.key, count = it.value) }
        .sortedWith(compareByDescending<LibrarySiteSummary> { it.count }.thenBy { it.name.lowercase() })
}

/** Toggles [site] in [current]: newly selected sites are appended in pick order so the first
 * site picked stays #1, the second is #2, etc.; unselecting removes it and shifts later numbers up. */
internal fun toggleLibrarySiteSelection(current: List<String>, site: String): List<String> =
    if (site in current) current.filterNot { it == site } else current + site

/** Places currently selected sites at the top of the sheet in their exact 1..N priority order,
 * followed by the remaining unselected sites. */
internal fun orderSitesForSheet(
    sites: List<LibrarySiteSummary>,
    selectedSites: List<String>,
): List<LibrarySiteSummary> {
    if (selectedSites.isEmpty()) return sites
    val byName = sites.associateBy { it.name }
    val picked = selectedSites.mapNotNull { byName[it] }
    val pickedNames = picked.mapTo(HashSet()) { it.name }
    return picked + sites.filter { it.name !in pickedNames }
}

/** Filters [items] to only those whose source website is in [selectedSites] and stably orders
 * them by [selectedSites] rank (#1 first, then #2, etc.) while preserving the existing sort
 * order within each site. */
internal fun filterAndOrderByLibrarySites(
    items: List<DownloadEntity>,
    selectedSites: List<String>,
): List<DownloadEntity> {
    if (selectedSites.isEmpty()) return items
    val rank = HashMap<String, Int>(selectedSites.size * 2)
    selectedSites.forEachIndexed { index, name -> rank[name] = index }
    return items
        .filter { extractLibrarySiteName(it) in rank }
        .sortedBy { rank[extractLibrarySiteName(it)] ?: Int.MAX_VALUE }
}

/**
 * Sheet opened from the Library header's Sites button: pick one or more websites (Instagram,
 * YouTube, TikTok, X, Reddit, etc.) to filter and prioritize downloads by their source link.
 * Sites stay in selection order (first picked is #1). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibrarySiteFilterSheet(
    sites: List<LibrarySiteSummary>,
    selectedSites: List<String>,
    onSelectedSitesChange: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var filterQuery by remember { mutableStateOf("") }
    val reducedMotion = rememberIsReducedMotionEnabled()
    val shownSites = remember(sites, selectedSites, filterQuery) {
        val ordered = orderSitesForSheet(sites, selectedSites)
        val q = filterQuery.trim()
        if (q.isEmpty()) ordered else ordered.filter { it.name.contains(q, ignoreCase = true) }
    }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.82f).dp

    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(resetKey = sites.size),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .imePadding()
                .padding(horizontal = 20.dp),
        ) {
            SheetHeader(
                icon = Icons.Outlined.TravelExplore,
                title = stringResource(R.string.site_filter_title),
                subtitle = stringResource(R.string.site_filter_subtitle),
                modifier = Modifier.padding(top = 8.dp),
            )

            if (sites.size > 6) {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = { Text(stringResource(R.string.search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    trailingIcon = {
                        if (filterQuery.isNotEmpty()) {
                            IconButton(onClick = { filterQuery = "" }) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.search_clear), modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().clearFocusOnKeyboardDismiss(),
                )
            }

            Spacer(Modifier.height(14.dp))

            if (sites.isEmpty()) {
                Text(
                    stringResource(R.string.site_filter_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp, horizontal = 4.dp),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                ) {
                    LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        if (filterQuery.isBlank()) {
                            item(key = "__all_sites__") {
                                val allSelected = selectedSites.isEmpty()
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onSelectedSitesChange(emptyList())
                                                onDismiss()
                                            }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Outlined.TravelExplore,
                                            contentDescription = null,
                                            tint = if (allSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Text(
                                            stringResource(R.string.site_filter_all),
                                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = HeaderFontFamily),
                                            fontWeight = if (allSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (allSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (allSelected) {
                                            Icon(
                                                Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                    if (shownSites.isNotEmpty()) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                    }
                                }
                            }
                        }

                        itemsIndexed(shownSites, key = { _, site -> site.name }) { index, site ->
                            val rankNumber = selectedSites.indexOf(site.name).takeIf { it >= 0 }?.plus(1)
                            val checked = rankNumber != null
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (reducedMotion) Modifier else Modifier.animateItem()),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onSelectedSitesChange(toggleLibrarySiteSelection(selectedSites, site.name))
                                        }
                                        .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = {
                                            onSelectedSitesChange(toggleLibrarySiteSelection(selectedSites, site.name))
                                        },
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            site.name,
                                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = HeaderFontFamily),
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            pluralStringResource(R.plurals.item_count, site.count, site.count),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (rankNumber != null) {
                                        Spacer(Modifier.width(10.dp))
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary),
                                        ) {
                                            Text(
                                                text = rankNumber.toString(),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = HeaderFontFamily,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                ),
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                        }
                                    }
                                }
                                if (index < shownSites.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (selectedSites.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = { onSelectedSitesChange(emptyList()) },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Text(stringResource(R.string.clear_all), fontFamily = HeaderFontFamily)
                    }
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Text(stringResource(R.string.done), fontFamily = HeaderFontFamily)
                }
            }
            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}
