package com.comfort.app.ui.main

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.DownloadArchives
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.outlined.DeleteSweep
import com.comfort.app.ui.icons.outlined.FileOpen
import com.comfort.app.ui.icons.outlined.FolderZip
import com.comfort.app.ui.icons.outlined.History
import com.comfort.app.ui.icons.outlined.Save
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_SHOWN_PER_SITE = 100

/** Settings › Downloads › Download archive management. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadArchiveSection() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<DownloadArchives.ArchiveSnapshot?>(null) }

    LaunchedEffect(revision) {
        snapshot = withContext(Dispatchers.IO) { DownloadArchives.loadSnapshot(context) }
    }

    val summary = snapshot
    SettingsSection(
        title = stringResource(R.string.download_archive_title),
        icon = Icons.Outlined.FolderZip,
        onClick = { open = true },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.download_archive_title),
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (summary == null || summary.totalEntries == 0) {
                        stringResource(R.string.download_archive_subtitle)
                    } else {
                        pluralStringResource(
                            R.plurals.download_archive_entry_count,
                            summary.totalEntries,
                            summary.totalEntries,
                            summary.sites.size,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (!open) return

    DownloadArchiveSheet(
        snapshot = summary,
        onChanged = { revision++ },
        onDismiss = { open = false },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadArchiveSheet(
    snapshot: DownloadArchives.ArchiveSnapshot?,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var expandedSite by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmClearSite by remember { mutableStateOf<String?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        DownloadArchives.importArchive(context, stream)
                    }
                }.getOrNull()
            }
            busy = false
            if (result == null) {
                Toast.makeText(context, context.getString(R.string.download_archive_import_failed), Toast.LENGTH_SHORT).show()
            } else if (result.totalAdded == 0) {
                Toast.makeText(context, context.getString(R.string.download_archive_import_none), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    context,
                    context.resources.getQuantityString(R.plurals.download_archive_imported_count, result.totalAdded, result.totalAdded),
                    Toast.LENGTH_SHORT,
                ).show()
                onChanged()
            }
        }
    }

    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val count = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        DownloadArchives.exportYtDlpArchive(context, out)
                    }
                }.getOrNull()
            }
            busy = false
            if (count != null) {
                Toast.makeText(
                    context,
                    context.resources.getQuantityString(R.plurals.download_archive_exported_count, count, count),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val allEntries = snapshot?.entries.orEmpty()
    val needle = query.trim().lowercase()
    val filteredEntriesBySite = remember(allEntries, needle) {
        val matching = if (needle.isEmpty()) {
            allEntries
        } else {
            allEntries.filter {
                it.site.contains(needle, ignoreCase = true) ||
                    it.itemId.contains(needle, ignoreCase = true) ||
                    it.rawLine.contains(needle, ignoreCase = true)
            }
        }
        matching.groupBy { it.site }
    }
    val visibleSites = remember(snapshot, filteredEntriesBySite, needle) {
        val base = snapshot?.sites.orEmpty()
        if (needle.isEmpty()) base else base.filter { it.site in filteredEntriesBySite }
    }

    AppBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.windowInsetsPadding(
            WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top),
        ),
        sheetState = rememberSturdySheetState(resetKey = visibleSites.size to expandedSite),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            SheetHeader(
                icon = Icons.Outlined.FolderZip,
                title = stringResource(R.string.download_archive_title),
                subtitle = stringResource(R.string.download_archive_sheet_subtitle),
                modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 12.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = { importPicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.download_archive_import), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = { exportPicker.launch("comfort-archive.txt") },
                    enabled = !busy && allEntries.any { it.engine == DownloadArchives.EngineKind.YT_DLP },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Icon(Icons.Outlined.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.download_archive_export), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (busy) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
            }

            if (allEntries.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.download_archive_search_hint)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.clear_search))
                            }
                        }
                    } else null,
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
            }

            Spacer(Modifier.height(12.dp))

            if (allEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.download_archive_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (visibleSites.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.download_archive_no_matches),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visibleSites, key = { it.site }) { siteSummary ->
                        val siteEntries = filteredEntriesBySite[siteSummary.site].orEmpty()
                        val isExpanded = expandedSite == siteSummary.site || (needle.isNotEmpty() && visibleSites.size <= 3)
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            expandedSite = if (expandedSite == siteSummary.site) null else siteSummary.site
                                        }
                                        .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            formatArchiveSiteName(siteSummary.site),
                                            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        val enginesLabel = siteSummary.engines.joinToString(" · ") { engineDisplayName(it) }
                                        val countLabel = pluralStringResource(
                                            R.plurals.download_archive_site_items,
                                            siteEntries.size,
                                            siteEntries.size,
                                        )
                                        Text(
                                            "$countLabel · $enginesLabel",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = { confirmClearSite = siteSummary.site },
                                        enabled = !busy,
                                    ) {
                                        Icon(
                                            Icons.Outlined.Delete,
                                            contentDescription = stringResource(R.string.download_archive_clear_site),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                if (isExpanded && siteEntries.isNotEmpty()) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                    )
                                    val shown = siteEntries.take(MAX_SHOWN_PER_SITE)
                                    shown.forEachIndexed { idx, entry ->
                                        if (idx > 0) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                                            )
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    entry.itemId,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    engineDisplayName(entry.engine),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    busy = true
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            DownloadArchives.removeEntry(context, entry)
                                                        }
                                                        busy = false
                                                        onChanged()
                                                    }
                                                },
                                                enabled = !busy,
                                                modifier = Modifier.size(36.dp),
                                            ) {
                                                Icon(
                                                    Icons.Outlined.Close,
                                                    contentDescription = stringResource(R.string.delete),
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                    val remaining = siteEntries.size - shown.size
                                    if (remaining > 0) {
                                        Text(
                                            stringResource(R.string.download_archive_more_entries, remaining),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (allEntries.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .navigationBarsPadding(),
                ) {
                    OutlinedButton(
                        onClick = { confirmClearAll = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.download_archive_clear_all), fontFamily = HeaderFontFamily)
                    }
                }
            } else {
                Spacer(Modifier.navigationBarsPadding().height(12.dp))
            }
        }
    }

    confirmClearSite?.let { site ->
        val label = formatArchiveSiteName(site)
        ConfirmDeleteSheet(
            title = stringResource(R.string.download_archive_clear_site_title, label),
            message = stringResource(R.string.download_archive_clear_site_message, label),
            confirmLabel = stringResource(R.string.clear_all),
            onConfirm = {
                confirmClearSite = null
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { DownloadArchives.clearSite(context, site) }
                    if (expandedSite == site) expandedSite = null
                    busy = false
                    onChanged()
                }
            },
            onDismiss = { confirmClearSite = null },
        )
    }

    if (confirmClearAll) {
        ConfirmDeleteSheet(
            title = stringResource(R.string.download_archive_clear_all_title),
            message = stringResource(R.string.download_archive_clear_all_message),
            confirmLabel = stringResource(R.string.clear_all),
            onConfirm = {
                confirmClearAll = false
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { DownloadArchives.clearAll(context) }
                    expandedSite = null
                    busy = false
                    onChanged()
                }
            },
            onDismiss = { confirmClearAll = false },
        )
    }
}

private fun engineDisplayName(kind: DownloadArchives.EngineKind): String = when (kind) {
    DownloadArchives.EngineKind.YT_DLP -> "yt-dlp"
    DownloadArchives.EngineKind.GALLERY_DL -> "gallery-dl"
    DownloadArchives.EngineKind.INSTALOADER -> "Instaloader"
}

private fun formatArchiveSiteName(site: String): String = when (site.lowercase()) {
    "youtube" -> "YouTube"
    "instagram" -> "Instagram"
    "twitter" -> "Twitter / X"
    "reddit" -> "Reddit"
    "tiktok" -> "TikTok"
    "soundcloud" -> "SoundCloud"
    "twitch" -> "Twitch"
    "pixiv" -> "Pixiv"
    else -> site.replaceFirstChar { it.uppercase() }
}
