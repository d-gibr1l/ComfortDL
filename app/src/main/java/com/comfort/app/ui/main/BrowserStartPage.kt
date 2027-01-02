package com.comfort.app.ui.main

// Start Page layout adapted from KesTrel
// (https://github.com/littlefisheats/KesTrel, MIT License) to Comfort's Material 3 theme.

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.comfort.app.R
import com.comfort.app.data.BrowserStore
import com.comfort.app.ui.icons.automirrored.outlined.HelpOutline
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.ui.icons.rounded.*

internal data class BrowserQuickSite(
    val name: String,
    val url: String,
    val faviconDomain: String,
    val badgeText: String,
    val accentHex: Long,
)

internal val BROWSER_QUICK_SITES = listOf(
    BrowserQuickSite("Google", "https://www.google.com", "google.com", "G", 0xFF4285F4),
    BrowserQuickSite("YouTube", "https://m.youtube.com", "youtube.com", "YT", 0xFFFF0000),
    BrowserQuickSite("X", "https://x.com", "x.com", "X", 0xFF111317),
    BrowserQuickSite("Instagram", "https://www.instagram.com", "instagram.com", "IG", 0xFFE1306C),
    BrowserQuickSite("TikTok", "https://www.tiktok.com", "tiktok.com", "TT", 0xFF111317),
    BrowserQuickSite("Reddit", "https://www.reddit.com", "reddit.com", "R", 0xFFFF4500),
    BrowserQuickSite("Pixiv", "https://www.pixiv.net", "pixiv.net", "P", 0xFF0096FA),
    BrowserQuickSite("Vimeo", "https://vimeo.com", "vimeo.com", "V", 0xFF1AB7EA),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserStartPage(
    browsing: Boolean,
    private: Boolean,
    shortcuts: List<BrowserStore.Shortcut>,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenInNewTab: ((String) -> Unit)?,
    onSearchOrUrl: (String) -> Unit,
    onPasteAndGo: () -> Unit,
    onOpenHowTo: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var searchQuery by remember { mutableStateOf("") }
    val history by BrowserStore.history.collectAsState()
    val mostVisited = remember(history, shortcuts) { if (browsing && !private) BrowserStore.mostVisited(limit = 4) else emptyList() }
    // A tile held down: its sheet (open in a new tab, edit, remove). Most visited ones can only be removed.
    var heldShortcut by remember { mutableStateOf<BrowserStore.Shortcut?>(null) }
    var heldVisit by remember { mutableStateOf<BrowserStore.Visit?>(null) }
    var editing by remember { mutableStateOf<BrowserStore.Shortcut?>(null) }
    var adding by remember { mutableStateOf(false) }
    val appIconBitmap = remember(context) {
        runCatching {
            context.packageManager.getApplicationIcon(context.packageName).toBitmap(144, 144).asImageBitmap()
        }.getOrNull()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Spacer(Modifier.height(28.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (appIconBitmap != null) {
                    Image(
                        bitmap = appIconBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.TravelExplore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Text(
                    text = "Comfort",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        // Prominent pill Search / Type URL bar with inline Paste button
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(28.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                shadowElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .height(54.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(start = 18.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = stringResource(R.string.search_or_type_a_link),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    focusManager.clearFocus()
                                    onSearchOrUrl(searchQuery)
                                    searchQuery = ""
                                },
                            ),
                            modifier = Modifier.fillMaxWidth().clearFocusOnKeyboardDismiss(),
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.clear_address),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        IconButton(onClick = onPasteAndGo) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = stringResource(R.string.paste_copied_link),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            // Bookmarks and pages from history that match what's typed.
            if (browsing && searchQuery.isNotBlank()) {
                BrowserSuggestions(
                    query = searchQuery,
                    onPick = { url -> focusManager.clearFocus(); onSearchOrUrl(url); searchQuery = "" },
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(28.dp))
        }

        if (private) {
            item {
                PrivateTabNote(modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp))
                Spacer(Modifier.height(24.dp))
            }
        }

        // The shortcuts, 4 a row: tap to open, hold to edit or remove; the last tile adds one.
        item {
            val tiles: List<BrowserStore.Shortcut?> = remember(shortcuts, browsing) {
                if (!browsing) BROWSER_QUICK_SITES.map { BrowserStore.Shortcut(it.url, it.name) }
                else shortcuts + if (shortcuts.size < BrowserStore.SHORTCUTS_MAX) listOf(null) else emptyList()
            }
            Column(
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                tiles.chunked(4).forEach { rowTiles ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        rowTiles.forEach { shortcut ->
                            if (shortcut == null) {
                                AddShortcutTile(onClick = { adding = true }, modifier = Modifier.weight(1f))
                            } else {
                                ShortcutTile(
                                    url = shortcut.url,
                                    title = shortcut.title,
                                    onClick = { onSearchOrUrl(shortcut.url) },
                                    onLongClick = if (browsing) ({ heldShortcut = shortcut }) else null,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        repeat(4 - rowTiles.size) { Spacer(modifier = Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        if (mostVisited.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.browser_most_visited),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(start = 8.dp, bottom = 12.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    mostVisited.forEach { visit ->
                        ShortcutTile(
                            url = visit.url,
                            title = visit.title.ifBlank { BrowserStore.hostOf(visit.url) },
                            onClick = { onSearchOrUrl(visit.url) },
                            onLongClick = { heldVisit = visit },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(4 - mostVisited.size) { Spacer(modifier = Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        if (browsing) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                ) {
                    StartPagePill(icon = Icons.Outlined.Bookmarks, label = stringResource(R.string.browser_bookmarks), onClick = onOpenBookmarks)
                    StartPagePill(icon = Icons.Outlined.History, label = stringResource(R.string.browser_history), onClick = onOpenHistory)
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        // Subtle "How to download" pill
        item {
            Surface(
                onClick = onOpenHowTo,
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.height(40.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = "How to download",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
    heldShortcut?.let { held ->
        ShortcutActionsSheet(
            title = held.title,
            url = held.url,
            onOpenInNewTab = onOpenInNewTab?.let { open -> { heldShortcut = null; open(held.url) } },
            onEdit = { heldShortcut = null; editing = held },
            onRemove = { heldShortcut = null; BrowserStore.removeShortcut(context, held.url) },
            onDismiss = { heldShortcut = null },
        )
    }
    heldVisit?.let { held ->
        ShortcutActionsSheet(
            title = held.title.ifBlank { BrowserStore.hostOf(held.url) },
            url = held.url,
            onOpenInNewTab = onOpenInNewTab?.let { open -> { heldVisit = null; open(held.url) } },
            onEdit = null,
            onRemove = { heldVisit = null; BrowserStore.removeVisit(context, held.url) },
            removeLabel = stringResource(R.string.browser_remove_from_history),
            onDismiss = { heldVisit = null },
        )
    }
    if (adding || editing != null) {
        val old = editing
        ShortcutEditDialog(
            initialTitle = old?.title.orEmpty(),
            initialUrl = old?.url.orEmpty(),
            adding = old == null,
            onSave = { title, url ->
                if (old == null) BrowserStore.addShortcut(context, url, title)
                else BrowserStore.editShortcut(context, old.url, url, title)
                adding = false; editing = null
            },
            onDismiss = { adding = false; editing = null },
        )
    }
}
