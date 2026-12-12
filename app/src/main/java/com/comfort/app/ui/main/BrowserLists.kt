package com.comfort.app.ui.main

import com.comfort.app.theme.AppBottomSheet
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.comfort.app.R
import com.comfort.app.data.BrowserStore
import com.comfort.app.ui.icons.outlined.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A site's icon: the one its page gave (BrowserStore keeps them), else, for the sites Comfort
 * starts with, the favicon service the start page always used; else the site's first letter.
 */
@Composable
internal fun SiteIcon(url: String, title: String, size: Dp) {
    val context = LocalContext.current
    val host = remember(url) { BrowserStore.hostOf(url) }
    val quick = remember(host) { BROWSER_QUICK_SITES.firstOrNull { host == it.faviconDomain || host.endsWith("." + it.faviconDomain) } }
    val file = remember(url) { BrowserStore.iconFile(context, url) }
    var saved by remember(file) { mutableStateOf<java.io.File?>(null) }
    LaunchedEffect(file) { saved = withContext(Dispatchers.IO) { file?.takeIf { it.isFile } } }
    val letter: @Composable () -> Unit = {
        val accent = quick?.let { Color(it.accentHex) } ?: letterColor(host)
        Box(modifier = Modifier.size(size).clip(CircleShape).background(accent), contentAlignment = Alignment.Center) {
            Text(
                text = quick?.badgeText ?: (title.ifBlank { host }.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"),
                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.42f).sp,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
    val model: Any? = saved ?: quick?.let { "https://www.google.com/s2/favicons?domain=${it.faviconDomain}&sz=128" }
    if (model == null) {
        letter()
    } else {
        SubcomposeAsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(size).clip(RoundedCornerShape(size / 4)),
            loading = { letter() },
            error = { letter() },
        )
    }
}

private val LETTER_COLORS = listOf(0xFF5C6BC0, 0xFF26A69A, 0xFFEF6C00, 0xFF8E24AA, 0xFF43A047, 0xFFD81B60, 0xFF1E88E5, 0xFF6D4C41)

private fun letterColor(host: String): Color = Color(LETTER_COLORS[Math.floorMod(host.hashCode(), LETTER_COLORS.size)])

/** A start page tile: the site's icon in a circle and its name. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShortcutTile(
    url: String,
    title: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(50.dp)) {
            Box(contentAlignment = Alignment.Center) { SiteIcon(url = url, title = title, size = 28.dp) }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun AddShortcutTile(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = Color.Transparent,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(50.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            }
        }
        Text(
            text = stringResource(R.string.browser_add_shortcut),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun StartPagePill(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.height(40.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(17.dp))
            Text(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

/** What a private tab's start page says first. */
@Composable
internal fun PrivateTabNote(modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(20.dp), modifier = modifier) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(Icons.Outlined.Incognito, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.browser_private_tab), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                Text(stringResource(R.string.browser_private_tab_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
    }
}

/** Bookmarks and pages from history that match [query], under the address being typed. Nothing
 * when none match. */
@Composable
internal fun BrowserSuggestions(query: String, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val bookmarks by BrowserStore.bookmarks.collectAsState()
    val history by BrowserStore.history.collectAsState()
    val found = remember(query, bookmarks, history) { BrowserStore.suggestions(query) }
    if (found.isEmpty()) return
    Surface(
        modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 6.dp,
        tonalElevation = 2.dp,
    ) {
        Column(modifier = Modifier.padding(vertical = 6.dp)) {
            found.forEach { s ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onPick(s.url) }.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SiteIcon(url = s.url, title = s.title, size = 22.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            s.title.ifBlank { BrowserStore.hostOf(s.url) },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            s.url.removePrefix("https://").removePrefix("http://").removePrefix("www."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        if (s.bookmarked) Icons.Outlined.Bookmark else Icons.Outlined.History,
                        contentDescription = stringResource(if (s.bookmarked) R.string.browser_bookmarks else R.string.browser_history),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/** A held start page tile's (or most visited page's) choices. [onEdit] null: it can't be edited. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShortcutActionsSheet(
    title: String,
    url: String,
    onOpenInNewTab: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    removeLabel: String = stringResource(R.string.browser_remove_shortcut),
) {
    AppBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            PageRowHeader(title = title, url = url)
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            if (onOpenInNewTab != null) SheetActionRow(Icons.Outlined.Tab, stringResource(R.string.browser_open_in_new_tab), onOpenInNewTab)
            if (onEdit != null) SheetActionRow(Icons.Outlined.Edit, stringResource(R.string.edit), onEdit)
            SheetActionRow(Icons.Outlined.Delete, removeLabel, onRemove)
        }
    }
}

@Composable
private fun PageRowHeader(title: String, url: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SiteIcon(url = url, title = title, size = 36.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SheetActionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** A start page shortcut's name and address (adding or editing), or with [showUrl] false a
 * bookmark's name alone. An address without a scheme gets https://. */
@Composable
internal fun ShortcutEditDialog(
    initialTitle: String,
    initialUrl: String,
    adding: Boolean,
    onSave: (title: String, url: String) -> Unit,
    onDismiss: () -> Unit,
    showUrl: Boolean = true,
) {
    var title by remember { mutableStateOf(initialTitle) }
    var url by remember { mutableStateOf(initialUrl) }
    val cleanUrl = url.trim().let { if (it.isEmpty() || it.contains("://")) it else "https://$it" }
    val valid = !showUrl || BrowserStore.recordable(cleanUrl) && cleanUrl.length > "https://".length
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    when {
                        !showUrl -> R.string.rename
                        adding -> R.string.browser_add_shortcut
                        else -> R.string.browser_edit_shortcut
                    },
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.browser_shortcut_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (showUrl) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text(stringResource(R.string.browser_shortcut_address)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(title.trim(), if (showUrl) cleanUrl else initialUrl) }, enabled = valid) {
                Text(stringResource(R.string.done))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private fun copyLink(context: Context, url: String) {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
        ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.link), url))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, context.getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
    }
}

/** A search field over a long list. */
@Composable
private fun ListSearchField(value: String, onChange: (String) -> Unit, placeholder: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.clear_address)) }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** One page in the bookmarks or history list: tap opens it; ⋮ has the rest. */
@Composable
private fun PageRow(
    title: String,
    url: String,
    detail: String,
    onOpen: () -> Unit,
    menu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SiteIcon(url = url, title = title, size = 28.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(title.ifBlank { BrowserStore.hostOf(url) }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more_options))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                menu { menuOpen = false }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarksSheet(
    onOpen: (String) -> Unit,
    onOpenInNewTab: ((String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val bookmarks by BrowserStore.bookmarks.collectAsState()
    var query by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<BrowserStore.Bookmark?>(null) }
    val shown = remember(bookmarks, query) {
        val q = query.trim()
        if (q.isEmpty()) bookmarks else bookmarks.filter { it.title.contains(q, true) || it.url.contains(q, true) }
    }
    AppBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            SheetHeader(
                icon = Icons.Outlined.Bookmarks,
                title = stringResource(R.string.browser_bookmarks),
                subtitle = null,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (bookmarks.isEmpty()) {
                EmptyListNote(stringResource(R.string.browser_no_bookmarks), stringResource(R.string.browser_no_bookmarks_hint))
            } else {
                if (bookmarks.size > 6) ListSearchField(query, { query = it }, stringResource(R.string.browser_search_bookmarks))
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(shown, key = { it.url }) { b ->
                        PageRow(
                            title = b.title,
                            url = b.url,
                            detail = BrowserStore.hostOf(b.url),
                            onOpen = { onOpen(b.url) },
                        ) { close ->
                            if (onOpenInNewTab != null) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.browser_open_in_new_tab)) }, leadingIcon = { Icon(Icons.Outlined.Tab, null) }, onClick = { close(); onOpenInNewTab(b.url) })
                            }
                            DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { close(); renaming = b })
                            DropdownMenuItem(text = { Text(stringResource(R.string.copy_link)) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = { close(); copyLink(context, b.url) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.browser_remove_bookmark)) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = { close(); BrowserStore.removeBookmark(context, b.url) })
                        }
                    }
                }
            }
        }
    }
    renaming?.let { b ->
        ShortcutEditDialog(
            initialTitle = b.title,
            initialUrl = b.url,
            adding = false,
            showUrl = false,
            onSave = { title, _ -> BrowserStore.renameBookmark(context, b.url, title); renaming = null },
            onDismiss = { renaming = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistorySheet(
    onOpen: (String) -> Unit,
    onOpenInNewTab: ((String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val history by BrowserStore.history.collectAsState()
    var query by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val shown = remember(history, query) {
        val q = query.trim()
        if (q.isEmpty()) history else history.filter { it.title.contains(q, true) || it.url.contains(q, true) }
    }
    // Grouped by the day of the last visit.
    val todayStart = remember { dayStart(System.currentTimeMillis()) }
    val today = stringResource(R.string.browser_today)
    val yesterday = stringResource(R.string.browser_yesterday)
    val timeFormat = remember { android.text.format.DateFormat.getTimeFormat(context) }
    val dateFormat = remember { java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL) }
    fun dayLabel(start: Long) = when (start) {
        todayStart -> today
        dayStart(todayStart - 1) -> yesterday
        else -> dateFormat.format(java.util.Date(start))
    }
    AppBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            SheetHeader(
                icon = Icons.Outlined.History,
                title = stringResource(R.string.browser_history),
                subtitle = null,
                modifier = Modifier.padding(horizontal = 16.dp),
                trailing = {
                    if (history.isNotEmpty()) {
                        TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.browser_clear_history)) }
                    }
                },
            )
            if (history.isEmpty()) {
                EmptyListNote(stringResource(R.string.browser_no_history), stringResource(R.string.browser_no_history_hint))
            } else {
                ListSearchField(query, { query = it }, stringResource(R.string.browser_search_history))
                val groups = remember(shown) { shown.groupBy { dayStart(it.lastVisit) } }
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    groups.forEach { (start, visits) ->
                        item(key = "day-$start") {
                            Text(
                                dayLabel(start),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp),
                            )
                        }
                        items(visits, key = { it.url }) { v ->
                            PageRow(
                                title = v.title,
                                url = v.url,
                                detail = BrowserStore.hostOf(v.url) + " · " + timeFormat.format(java.util.Date(v.lastVisit)),
                                onOpen = { onOpen(v.url) },
                            ) { close ->
                                if (onOpenInNewTab != null) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.browser_open_in_new_tab)) }, leadingIcon = { Icon(Icons.Outlined.Tab, null) }, onClick = { close(); onOpenInNewTab(v.url) })
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.copy_link)) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = { close(); copyLink(context, v.url) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.browser_remove_from_history)) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = { close(); BrowserStore.removeVisit(context, v.url) })
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmClear) {
        ConfirmDeleteSheet(
            title = stringResource(R.string.browser_clear_history_title),
            message = stringResource(R.string.browser_clear_history_message),
            confirmLabel = stringResource(R.string.browser_clear_history),
            onConfirm = { confirmClear = false; BrowserStore.clearHistory(context) },
            onDismiss = { confirmClear = false },
        )
    }
}

private fun dayStart(time: Long): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = time
    set(java.util.Calendar.HOUR_OF_DAY, 0)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

@Composable
private fun EmptyListNote(title: String, hint: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
