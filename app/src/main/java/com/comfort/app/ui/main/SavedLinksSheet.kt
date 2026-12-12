package com.comfort.app.ui.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.BrowserStore
import com.comfort.app.data.SavedLinks
import com.comfort.app.ui.icons.outlined.*

/**
 * The links saved to download later, newest first. Tap one, or its Configure button, for the
 * Configure sheet; the arrow downloads it with the defaults; ⋮ opens it in the browser, copies or removes it. A link leaves
 * the list once it's queued (SavedLinks.downloaded).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedLinksSheet(
    onConfigure: (String) -> Unit,
    onDownload: (String) -> Unit,
    onDownloadAll: (List<String>) -> Unit,
    onOpenInBrowser: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val links by SavedLinks.links.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    // Multi-select: a long press starts it, taps then add or drop rows. Links that leave the list
    // (downloaded elsewhere, removed) leave the selection too.
    var selected by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(links) { selected = selected intersect links.map { it.url }.toSet() }
    val selecting = selected.isNotEmpty()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // The default (surfaceContainerLow) is the page's own near-black, and the cards' colour
        // (surfaceContainerHigh) is #141414 in pure black: either way the sheet didn't stand out
        // from Home behind it. Highest is a clear step above both.
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        // Inside the sheet: it's its own window, so a BackHandler outside never sees Back.
        androidx.activity.compose.BackHandler(enabled = selecting) { selected = emptySet() }
        Column(modifier = Modifier.fillMaxWidth().heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.85f).dp)) {
            if (selecting) {
                SavedLinksSelectionBar(
                    count = selected.size,
                    allSelected = selected.size == links.size,
                    onToggleAll = { selected = if (selected.size == links.size) emptySet() else links.map { it.url }.toSet() },
                    onDownload = {
                        // Oldest first, like Download all, so the queue keeps the order they were saved in.
                        onDownloadAll(links.filter { it.url in selected }.map { it.url }.reversed())
                        selected = emptySet()
                    },
                    onRemove = { SavedLinks.remove(context, selected); selected = emptySet() },
                    onClose = { selected = emptySet() },
                )
            } else SheetHeader(
                icon = Icons.Outlined.SaveClock,
                title = stringResource(R.string.saved_links),
                subtitle = stringResource(R.string.saved_links_subtitle),
                modifier = Modifier.padding(horizontal = 16.dp),
                trailing = {
                    if (links.isNotEmpty()) {
                        TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.clear_all)) }
                    }
                },
            )
            if (links.isEmpty()) {
                Text(
                    stringResource(R.string.saved_links_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
                )
            } else {
                if (links.size > 1 && !selecting) {
                    FilledTonalButton(
                        onClick = { onDownloadAll(links.map { it.url }.reversed()) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(48.dp),
                        shape = MaterialTheme.shapes.extraLarge,
                    ) {
                        Icon(Icons.Outlined.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(pluralStringResource(R.plurals.saved_links_download_all, links.size, links.size))
                    }
                }
                LazyColumn(modifier = Modifier.weight(1f, fill = false).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(links, key = { it.url }) { link ->
                        val isSelected = link.url in selected
                        SavedLinkRow(
                            link = link,
                            selecting = selecting,
                            selected = isSelected,
                            onToggleSelected = { selected = if (isSelected) selected - link.url else selected + link.url },
                            onConfigure = { onConfigure(link.url) },
                            onDownload = { onDownload(link.url) },
                            onOpenInBrowser = { onOpenInBrowser(link.url) },
                            onCopy = { copySavedLink(context, link.url) },
                            onRemove = { SavedLinks.remove(context, listOf(link.url)) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }
    if (confirmClear) {
        ConfirmDeleteSheet(
            title = stringResource(R.string.saved_links_clear_title),
            message = stringResource(R.string.saved_links_clear_message),
            confirmLabel = stringResource(R.string.clear_all),
            onConfirm = { confirmClear = false; SavedLinks.clear(context) },
            onDismiss = { confirmClear = false },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SavedLinkRow(
    link: SavedLinks.Link,
    selecting: Boolean,
    selected: Boolean,
    onToggleSelected: () -> Unit,
    onConfigure: () -> Unit,
    onDownload: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onCopy: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val host = remember(link.url) { BrowserStore.hostOf(link.url) }
    val shortUrl = remember(link.url) { link.url.substringAfter("://").removePrefix("www.") }
    val added = remember(link.addedAt) {
        android.text.format.DateUtils.getRelativeTimeSpanString(link.addedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .combinedClickable(
                onClick = if (selecting) onToggleSelected else onConfigure,
                onLongClick = onToggleSelected,
            )
            .padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (selecting) {
            Checkbox(checked = selected, onCheckedChange = { onToggleSelected() }, modifier = Modifier.size(28.dp))
        } else {
            SiteIcon(url = link.url, title = link.title.ifBlank { host }, size = 28.dp)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(link.title.ifBlank { shortUrl }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$host · $added", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selecting) return@Row
        IconButton(onClick = onConfigure) {
            Icon(Icons.Outlined.Tune, contentDescription = stringResource(R.string.configure))
        }
        IconButton(onClick = onDownload) {
            Icon(Icons.Outlined.ArrowDownward, contentDescription = stringResource(R.string.download_action), tint = MaterialTheme.colorScheme.primary)
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more_options))
            }
            // A step lighter than the sheet (Material's hover-layer amount), so it doesn't sink into it.
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                    .compositeOver(MaterialTheme.colorScheme.surfaceContainerHighest),
                shape = MaterialTheme.shapes.large,
                shadowElevation = 8.dp,
            ) {
                DropdownMenuItem(text = { Text(stringResource(R.string.open_this_link_in_the_browser)) }, leadingIcon = { Icon(Icons.Outlined.TravelExplore, null) }, onClick = { menuOpen = false; onOpenInBrowser() })
                DropdownMenuItem(text = { Text(stringResource(R.string.copy_link)) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = { menuOpen = false; onCopy() })
                DropdownMenuItem(text = { Text(stringResource(R.string.saved_links_remove)) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = { menuOpen = false; onRemove() })
            }
        }
    }
}

/** Takes the header's place while links are selected. */
@Composable
private fun SavedLinksSelectionBar(
    count: Int,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    onDownload: () -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, bottom = 8.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cancel_selection))
        }
        Text(
            stringResource(R.string.x_selected, count.toString()),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onToggleAll) {
            Icon(
                if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                contentDescription = stringResource(if (allSelected) R.string.deselect_all else R.string.select_all),
            )
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.remove_selected))
        }
        FilledTonalIconButton(onClick = onDownload) {
            Icon(Icons.Outlined.ArrowDownward, contentDescription = stringResource(R.string.download_action))
        }
    }
}

private fun copySavedLink(context: Context, url: String) {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
        ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.link), url))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, context.getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
    }
}
