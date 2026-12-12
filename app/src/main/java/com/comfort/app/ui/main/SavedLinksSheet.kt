package com.comfort.app.ui.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
 * The links saved to download later, newest first. Tap one for its Configure sheet; the arrow
 * downloads it with the defaults; ⋮ opens it in the browser, copies or removes it. A link leaves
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
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(modifier = Modifier.fillMaxWidth().heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.85f).dp)) {
            SheetHeader(
                icon = Icons.Outlined.WatchLater,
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
                if (links.size > 1) {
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
                        SavedLinkRow(
                            link = link,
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

@Composable
private fun SavedLinkRow(
    link: SavedLinks.Link,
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
        modifier = modifier.fillMaxWidth().clickable(onClick = onConfigure).padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SiteIcon(url = link.url, title = link.title.ifBlank { host }, size = 28.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(link.title.ifBlank { shortUrl }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$host · $added", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onDownload) {
            Icon(Icons.Outlined.ArrowDownward, contentDescription = stringResource(R.string.download_action), tint = MaterialTheme.colorScheme.primary)
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more_options))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.configure)) }, leadingIcon = { Icon(Icons.Outlined.Tune, null) }, onClick = { menuOpen = false; onConfigure() })
                DropdownMenuItem(text = { Text(stringResource(R.string.open_this_link_in_the_browser)) }, leadingIcon = { Icon(Icons.Outlined.TravelExplore, null) }, onClick = { menuOpen = false; onOpenInBrowser() })
                DropdownMenuItem(text = { Text(stringResource(R.string.copy_link)) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = { menuOpen = false; onCopy() })
                DropdownMenuItem(text = { Text(stringResource(R.string.saved_links_remove)) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = { menuOpen = false; onRemove() })
            }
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
