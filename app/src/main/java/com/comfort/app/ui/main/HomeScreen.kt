@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.foundation.layout.statusBarsIgnoringVisibility

import androidx.compose.foundation.layout.windowInsetsPadding

// The Home tab: the link field, Browse the web, supported sources, recent downloads and tips.

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import com.comfort.app.viewmodel.LinkRouterViewModel
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.animation.core.tween
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.comfort.app.data.DownloadStatus
import compose.icons.FeatherIcons
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.automirrored.outlined.OpenInNew
import com.comfort.app.ui.icons.outlined.*
import kotlinx.coroutines.launch
import compose.icons.feathericons.*
import com.comfort.app.viewmodel.DownloadsViewModel

// Remembers the last clipboard link already offered/dismissed, across tab switches, so the
// suggestion banner doesn't keep nagging about the same copied link.
private object ClipboardSuggestionState {
    var lastHandled: String? = null
}

/** How long the Recently downloaded row stays where the user scrolled it before drifting on. */
private const val RECENT_HOLD_MS = 6_000L

private data class SupportedSource(
    val name: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val tint: androidx.compose.ui.graphics.Color,
    val url: String,
)

@Composable
fun HomeScreen(
    // Opens the preview/picker sheets (per-download quality, items, trim, ...) for the link.
    onConfigure: (String) -> Unit,
    viewModel: DownloadsViewModel,
    onOpenLibrary: () -> Unit = {},
    onOpenQueue: () -> Unit = {},
    // Bumped by the "Paste & download" shortcut.
    pasteDownloadSignal: Int = 0,
    // Whether Home is the page on screen. It stays composed under the other pages (they reveal it
    // on back), and its strip's auto-scroll laid it out every frame there too: a page switch ran
    // on top of that the whole time (choppy, measured: ~70 frames a second with nothing moving).
    active: () -> Boolean = { true },
) {
    androidx.activity.compose.ReportDrawn()
    var url by remember { mutableStateOf("") }
    // The in-app browser (WebBrowser), open at this address; null when closed.
    var browserUrl by remember { mutableStateOf<String?>(null) }
    // YouTube search (YouTubeSearchScreen), open for this query; null when closed.
    var youtubeSearch by remember { mutableStateOf<String?>(null) }
    // Links saved to download later (SavedLinks): a card under Browse once there are any.
    var savedLinksOpen by remember { mutableStateOf(false) }
    // Batch link import sheet (from .txt file or multi-line paste); non-null when open.
    var batchImportUrls by remember { mutableStateOf<List<String>?>(null) }
    val savedLinks by com.comfort.app.data.SavedLinks.links.collectAsStateWithLifecycle()
    val homeContext = androidx.compose.ui.platform.LocalContext.current
    val homeHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val router: LinkRouterViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    // Download: starts right away with the default settings — the same thing sharing a link into
    // the "Instant" Sharesheet entry does (ShareActivity's InstantShareHandler), duplicate handling
    // and message included. Configure is the other button.
    val addedSnackbars = LocalAppSnackbars.current
    fun downloadNow(link: String, again: Boolean = false) {
        router.download(link, forceDuplicate = again) { result -> addedSnackbars.showAdded(listOf(result), homeContext) }
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.comfort.app.data.SavedLinks.load(homeContext) }
    }
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current
    val homeScope = rememberCoroutineScope()
    suspend fun readClipboardText(): String? {
        val clip = clipboard.getClipEntry() ?: return null
        return if (clip.clipData.itemCount > 0) clip.clipData.getItemAt(0)?.text?.toString()?.trim() else null
    }
    var clipboardSuggestion by remember { mutableStateOf<String?>(null) }
    val historyItems by viewModel.historyFlow.collectAsStateWithLifecycle()
    // Pre-seeded from RecentDownloadsCache on Frame 1 to prevent content layout shift and pop-in.
    val cachedRecent = remember { com.comfort.app.data.RecentDownloadsCache.get(homeContext) }
    // A file deleted outside the app (the gallery, a file manager) leaves Recently downloaded as Home
    // shows (ON_RESUME and live foreground changes are handled by MediaStoreDeleteObserver in MainScreen).
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { active() }.collectLatest { onScreen ->
            if (!onScreen) return@collectLatest
            viewModel.scanForDeletedMedia()
        }
    }
    val recentDownloads = remember(historyItems, cachedRecent) {
        if (historyItems.isNotEmpty()) {
            // Never a private download (PrivateVault): not on Home, nor in the cache kept on disk.
            // Ordered by libraryDate (when each finished), matching the Library's newest-first order.
            val filtered = historyItems
                .filter { !it.isPrivate && !it.thumbnailPath.isNullOrBlank() }
                .sortedByDescending { it.libraryDate }
                .take(10)
            com.comfort.app.data.RecentDownloadsCache.save(homeContext, filtered)
            filtered
        } else {
            cachedRecent
        }
    }

    fun normalizeInputUrl(input: String): String {
        val trimmed = input.trim()
        return if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true) &&
            trimmed.contains('.') &&
            !trimmed.contains(' ')
        ) {
            "https://$trimmed"
        } else {
            trimmed
        }
    }

    // "Paste & download" shortcut: download the copied link straight away. Android only lets an
    // app read the clipboard while its window has focus, so this waits for that first.
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
    LaunchedEffect(pasteDownloadSignal) {
        if (pasteDownloadSignal == 0) return@LaunchedEffect
        snapshotFlow { windowInfo.isWindowFocused }.first { it }
        val clipText = readClipboardText()
        val multi = clipText?.let { com.comfort.app.data.BatchLinkParser.extractUrls(it) }
            .orEmpty()
            .filter { com.comfort.app.ShareActivity.isSafeExternalShareUrl(it) }
        if (multi.size > 1) {
            ClipboardSuggestionState.lastHandled = clipText
            clipboardSuggestion = null
            batchImportUrls = multi
        } else if (!clipText.isNullOrBlank() && android.util.Patterns.WEB_URL.matcher(clipText).matches()) {
            val target = normalizeInputUrl(clipText)
            if (com.comfort.app.ShareActivity.isSafeExternalShareUrl(target)) {
                ClipboardSuggestionState.lastHandled = target
                clipboardSuggestion = null
                downloadNow(target)
            } else {
                android.widget.Toast.makeText(homeContext, homeContext.getString(R.string.no_link_copied), android.widget.Toast.LENGTH_SHORT).show()
            }
        } else {
            android.widget.Toast.makeText(homeContext, homeContext.getString(R.string.no_link_copied), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { windowInfo.isWindowFocused && active() }
            .distinctUntilChanged()
            .collect { ready ->
                if (!ready) return@collect
                val clipText = readClipboardText()
                clipboardSuggestion = if (
                    !clipText.isNullOrBlank() &&
                    clipText != ClipboardSuggestionState.lastHandled &&
                    android.util.Patterns.WEB_URL.matcher(clipText).matches()
                ) clipText else null
            }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
    ) {
        // No background of its own: it scrolls with Home, nothing goes under it, and under it is
        // the activity's Surface in the same colour.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility)
                .padding(top = 12.dp, bottom = 24.dp, start = 24.dp, end = 24.dp)
        ) {
            // A big, chunky wordmark instead of a name + tagline pair — no separate app-name
            // caption above it (there's nothing to disambiguate it from anymore) and no subtitle
            // below, just the logo standing on its own the way a launcher icon does. Manually
            // shrinks to fit (this Compose Foundation version doesn't have the newer built-in
            // autoSize) rather than a guessed fixed fontSize — grows/shrinks to actually fill the
            // available width edge-to-edge like the reference image, on any screen width, instead
            // of only being right on one specific device.
            val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
            val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            // Pre-computed target size (availableWidth ~ screenWidth - 96dp across 7 glyphs) so COMFORT
            // renders at full opacity on Frame 1 without being hidden or looping font-size decrements.
            val initialFontSize = remember(screenWidth, fontScale) {
                ((screenWidth - 96.coerceAtMost(screenWidth - 100)) / 5.5f).coerceIn(24f, 68f).sp
            }
            var wordmarkFontSize by remember(screenWidth, fontScale) { mutableStateOf(initialFontSize) }
            BasicText(
                "COMFORT",
                style = TextStyle(
                    color = MaterialTheme.colorScheme.onBackground,
                    fontFamily = CrystalRadioKit,
                    textAlign = TextAlign.Center,
                    fontSize = wordmarkFontSize,
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 48.dp),
                onTextLayout = { result ->
                    if (result.didOverflowWidth && wordmarkFontSize > 12.sp) {
                        val next = wordmarkFontSize * 0.94f
                        wordmarkFontSize = if (next > 12.sp) next else 12.sp
                    }
                },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .offset(y = (-28).dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                shadowElevation = 8.dp,
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    // Text that isn't a link is a YouTube search: the buttons below become one
                    // "Search YouTube", and the keyboard's action searches.
                    val isSearch = url.isNotBlank() && !looksLikeLink(url)
                    // The field lets go of focus when a sheet opens over it: still focused under
                    // the sheet, it brought the keyboard back up as the sheet closed.
                    val fieldFocus = androidx.compose.ui.platform.LocalFocusManager.current
                    // A link downloaded before: the Download button turns red and asks "Redownload?",
                    // and its tap downloads it again (it was only "Already downloaded" before).
                    // Looked up a moment after typing stops; the database only, never online.
                    var alreadyDownloaded by remember { mutableStateOf(false) }
                    LaunchedEffect(url, isSearch) {
                        alreadyDownloaded = false
                        if (url.isBlank() || isSearch) return@LaunchedEffect
                        kotlinx.coroutines.delay(250)
                        alreadyDownloaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { com.comfort.app.data.DownloadDispatcher.isDownloaded(homeContext, normalizeInputUrl(url)) }.getOrDefault(false)
                        }
                    }
                    fun openSearch() {
                        if (!isSearch) return
                        youtubeSearch = url.trim()
                        url = ""
                    }
                    OutlinedTextField(
                        value = url,
                        onValueChange = { incoming ->
                            val multi = if (incoming.contains('\n') || incoming.contains('\r') || incoming.indexOf("http", 8, ignoreCase = true) >= 0) {
                                com.comfort.app.data.BatchLinkParser.extractUrls(incoming)
                            } else {
                                emptyList()
                            }
                            if (multi.size > 1) {
                                fieldFocus.clearFocus()
                                batchImportUrls = multi
                                url = ""
                            } else {
                                url = incoming
                            }
                        },
                        // A plain placeholder (no floating label) so the field reads as one
                        // resting pill with "Paste a link" sitting centered inside it, rather than
                        // a caption perched above the field's own border.
                        placeholder = { Text(androidx.compose.ui.res.stringResource(com.comfort.app.R.string.home_link_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.fillMaxWidth().clearFocusOnKeyboardDismiss(),
                        shape = MaterialTheme.shapes.extraLarge,
                        leadingIcon = {
                            androidx.compose.animation.Crossfade(targetState = isSearch, label = "fieldIcon") { search ->
                                Icon(if (search) Icons.Outlined.Search else Icons.Outlined.Link, contentDescription = null)
                            }
                        },
                        // One action whatever's typed. It used to switch from Done to Search as the
                        // first letter made the text a search, and changing it restarts the
                        // keyboard's connection to the field mid-word: Samsung's keyboard kept
                        // typing into the old one, so after "h" nothing more arrived (reproduced).
                        // Its key searches a search; for a link it just closes the keyboard.
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = {
                            if (isSearch) openSearch() else defaultKeyboardAction(androidx.compose.ui.text.input.ImeAction.Done)
                        }),
                        trailingIcon = {
                            if (url.isNotEmpty()) {
                                Row {
                                    // A link to come back to: onto the saved links, and the field clears.
                                    if (!isSearch) {
                                        IconButton(onClick = {
                                            homeHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                                            val added = com.comfort.app.data.SavedLinks.add(homeContext, normalizeInputUrl(url))
                                            android.widget.Toast.makeText(
                                                homeContext,
                                                homeContext.getString(if (added) R.string.saved_for_later else R.string.already_saved_for_later),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                            fieldFocus.clearFocus()
                                            url = ""
                                        }) {
                                            Icon(Icons.Outlined.SaveClock, contentDescription = stringResource(R.string.save_for_later))
                                        }
                                    }
                                    IconButton(onClick = { url = "" }) {
                                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.clear_link))
                                    }
                                }
                            } else {
                                IconButton(onClick = {
                                    fieldFocus.clearFocus()
                                    batchImportUrls = emptyList()
                                }) {
                                    Icon(Icons.Outlined.FileOpen, contentDescription = stringResource(R.string.batch_import_title))
                                }
                            }
                        },
                        singleLine = true,
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Turning into a search, Configure slides away while Download widens into
                    // "Search YouTube" (its icon and label crossfading), and back again.
                    val configureShare by androidx.compose.animation.core.animateFloatAsState(
                        targetValue = if (isSearch) 0f else 1f,
                        animationSpec = androidx.compose.animation.core.spring(
                            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                        ),
                        label = "configureShare",
                    )
                    Row(modifier = Modifier.fillMaxWidth()) {
                        if (configureShare > 0.001f) {
                            OutlinedButton(
                                onClick = {
                                    if (url.isNotBlank() && !isSearch) {
                                        val target = normalizeInputUrl(url)
                                        fieldFocus.clearFocus()
                                        onConfigure(target)
                                        url = ""
                                    }
                                },
                                modifier = Modifier
                                    .weight(configureShare)
                                    .height(52.dp)
                                    .graphicsLayer { alpha = configureShare },
                                shape = com.comfort.app.theme.ContinuousCapsuleShape,
                                // Not switched off for a search: it greyed out at once, then faded. Its
                                // tap does nothing then (onClick), and it's gone a moment later.
                                enabled = url.isNotBlank(),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) {
                                Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.configure), maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                            }
                            Spacer(Modifier.width(12.dp * configureShare))
                        }

                        Button(
                            onClick = {
                                homeHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                                if (isSearch) {
                                    openSearch()
                                } else if (url.isNotBlank()) {
                                    val target = normalizeInputUrl(url)
                                    fieldFocus.clearFocus()
                                    downloadNow(target, again = alreadyDownloaded)
                                    url = ""
                                }
                            },
                            modifier = Modifier.weight(1f).height(52.dp),
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                            enabled = url.isNotBlank(),
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = androidx.compose.animation.animateColorAsState(
                                    if (alreadyDownloaded && !isSearch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, label = "downloadColor",
                                ).value,
                                contentColor = androidx.compose.animation.animateColorAsState(
                                    if (alreadyDownloaded && !isSearch) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary, label = "downloadContent",
                                ).value,
                            ),
                        ) {
                            // 0 Download, 1 Search YouTube, 2 Redownload?
                            androidx.compose.animation.AnimatedContent(
                                targetState = if (isSearch) 1 else if (alreadyDownloaded) 2 else 0,
                                transitionSpec = {
                                    (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60)) +
                                        androidx.compose.animation.scaleIn(initialScale = 0.9f, animationSpec = androidx.compose.animation.core.tween(220, delayMillis = 60))) togetherWith
                                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)) using
                                        androidx.compose.animation.SizeTransform(clip = false)
                                },
                                label = "primaryAction",
                            ) { action ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        when (action) { 1 -> Icons.Outlined.Search; 2 -> Icons.Outlined.Refresh; else -> Icons.Outlined.ArrowDownward },
                                        contentDescription = null, modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        when (action) {
                                            1 -> androidx.compose.ui.res.stringResource(com.comfort.app.R.string.home_search_youtube)
                                            2 -> stringResource(R.string.redownload_question)
                                            else -> stringResource(R.string.search_download)
                                        },
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Browse: for sites the engines don't know — the browser finds the media a page loads
            // and downloads it from there. A link in the box above opens in it; otherwise search.
            val hasLinkForBrowser = url.isNotBlank() && looksLikeLink(url)
            val browserHost = remember(url, hasLinkForBrowser) {
                if (!hasLinkForBrowser) null
                else runCatching { java.net.URI(normalizeInputUrl(url)).host }
                    .getOrNull()?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotBlank() }
            }
            val browserReducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
            val cardBg by androidx.compose.animation.animateColorAsState(
                targetValue = if (hasLinkForBrowser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                label = "browse-card-bg",
            )
            val borderColor by androidx.compose.animation.animateColorAsState(
                targetValue = if (hasLinkForBrowser) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else androidx.compose.ui.graphics.Color.Transparent,
                label = "browse-card-border",
            )
            val iconBg by androidx.compose.animation.animateColorAsState(
                targetValue = if (hasLinkForBrowser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                label = "browse-icon-bg",
            )
            val iconTint by androidx.compose.animation.animateColorAsState(
                targetValue = if (hasLinkForBrowser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                label = "browse-icon-tint",
            )
            val titleColor by androidx.compose.animation.animateColorAsState(
                targetValue = if (hasLinkForBrowser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                label = "browse-title-color",
            )
            val subtitleColor by androidx.compose.animation.animateColorAsState(
                targetValue = if (hasLinkForBrowser) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f) else MaterialTheme.colorScheme.onSurfaceVariant,
                label = "browse-subtitle-color",
            )
            val cardScale = remember { androidx.compose.animation.core.Animatable(1f) }
            LaunchedEffect(hasLinkForBrowser, browserReducedMotion) {
                if (hasLinkForBrowser && !browserReducedMotion) {
                    cardScale.animateTo(1.018f, tween(120))
                    cardScale.animateTo(
                        1f,
                        androidx.compose.animation.core.spring(dampingRatio = 0.65f, stiffness = 500f),
                    )
                } else {
                    cardScale.snapTo(1f)
                }
            }
            Surface(
                onClick = {
                    val raw = url.trim()
                    browserUrl = if (raw.isBlank()) "" else normalizeInputUrl(raw)
                    url = ""
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = cardScale.value
                        scaleY = cardScale.value
                    },
                shape = MaterialTheme.shapes.large,
                color = cardBg,
                border = androidx.compose.foundation.BorderStroke(1.dp, borderColor),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(iconBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedContent(targetState = hasLinkForBrowser, label = "browse-icon") { isLink ->
                            Icon(
                                if (isLink) Icons.AutoMirrored.Outlined.OpenInNew else Icons.Outlined.TravelExplore,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        AnimatedContent(targetState = hasLinkForBrowser to browserHost, label = "browse-text") { (isLink, host) ->
                            Column {
                                Text(
                                    if (isLink) stringResource(R.string.open_this_link_in_the_browser) else stringResource(R.string.browse_the_web),
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontFamily = com.comfort.app.theme.HeaderFontFamily,
                                        fontWeight = if (isLink) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = titleColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    host ?: stringResource(R.string.find_videos_and_pictures_on_any),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = subtitleColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    AnimatedContent(targetState = hasLinkForBrowser, label = "browse-action") { isLink ->
                        if (isLink) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        stringResource(R.string.open),
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = com.comfort.app.theme.HeaderFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(2.dp))
                                    Icon(
                                        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        } else {
                            Icon(
                                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(visible = savedLinks.isNotEmpty()) {
                Surface(
                    onClick = { savedLinksOpen = true },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.SaveClock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.saved_links),
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                androidx.compose.ui.res.pluralStringResource(R.plurals.saved_links_count, savedLinks.size, savedLinks.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (savedLinksOpen) {
                SavedLinksSheet(
                    onConfigure = { link -> savedLinksOpen = false; onConfigure(link) },
                    onDownload = { link -> downloadNow(link) },
                    onDownloadAll = { links -> router.downloadAll(links) { results -> addedSnackbars.showAdded(results, homeContext) } },
                    onOpenInBrowser = { link -> savedLinksOpen = false; browserUrl = link },
                    onDismiss = { savedLinksOpen = false },
                )
            }
            batchImportUrls?.let { initial ->
                BatchImportSheet(
                    initialUrls = initial,
                    onDismiss = { batchImportUrls = null },
                )
            }
            browserUrl?.let { start ->
                WebBrowser(startUrl = start, onDismiss = { browserUrl = null })
            }
            youtubeSearch?.let { query ->
                YouTubeSearchScreen(
                    initialQuery = query,
                    onDismiss = { youtubeSearch = null },
                    onConfigure = onConfigure,
                    onDownload = { downloadNow(it) },
                )
            }

            Spacer(Modifier.height(24.dp))

            Text(
                stringResource(R.string.supported_sources),
                style = MaterialTheme.typography.titleSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))

            // All four in primary: alternating primary/secondary looked mismatched in themes whose
            // secondary is a near-grey (reported live: Pixiv and "+ hundreds more" went grey).
            val primaryTint = MaterialTheme.colorScheme.primary
            val redditIcon = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_reddit)
            val sources = listOf(
                SupportedSource("Twitter / X", FeatherIcons.Twitter, primaryTint, "https://x.com"),
                SupportedSource("Reddit", redditIcon, primaryTint, "https://www.reddit.com"),
                SupportedSource("Instagram", FeatherIcons.Instagram, primaryTint, "https://www.instagram.com"),
                SupportedSource(stringResource(R.string.hundreds_more), Icons.Outlined.Public, primaryTint, ""),
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                sources.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { source ->
                            Surface(
                                onClick = { browserUrl = source.url },
                                modifier = Modifier.weight(1f),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(source.tint.copy(alpha = 0.15f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(source.icon, contentDescription = null, tint = source.tint, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        source.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }

            HomeActiveDownloadSection(
                viewModel = viewModel,
                onOpenQueue = onOpenQueue,
            )

            if (recentDownloads.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                Text(
                    stringResource(R.string.recently_downloaded),
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                val recentListState = rememberLazyListState()
                // A genuinely continuous, slow drift (not the earlier per-item jump-and-pause)
                // once the user's left it alone for a while — an idle showcase, not something
                // fighting a real swipe. scrollBy() runs at MutatePriority.Default, the same
                // priority auto-scroll conventionally uses; a real drag gesture is handled by the
                // LazyRow's own built-in touch machinery at UserInput priority, which Compose's
                // scroll mutex always lets preempt a lower-priority caller, so a user grabbing the
                // list mid-drift interrupts this loop's current scrollBy call automatically — the
                // isDragged check below just avoids wastefully *starting* a new one while they're
                // still holding it, on top of that.
                val isRecentListDragged by recentListState.interactionSource.collectIsDraggedAsState()
                val reducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
                val leavingIds by com.comfort.app.data.DeletedFiles.leaving.collectAsState()
                val homeWindowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
                // One whole pixel per step at ~25 dp a second (the old 1.1 px every 16 ms on a
                // typical screen): a fraction of a pixel moved nothing on screen but still cost a
                // frame.
                val driftStepMs = with(androidx.compose.ui.platform.LocalDensity.current) { (1000f / 25.dp.toPx()).toLong().coerceAtLeast(8L) }
                // Where the user scrolled it, it stays a while (RECENT_HOLD_MS from letting go,
                // a fling included) before drifting or going back to the start: it drifted on
                // 0.2 s after a swipe, so a picture scrolled to slid away again (asked 2026-12-09).
                // Long.MAX_VALUE while their finger is on it.
                val userScrolledAt = remember { longArrayOf(0L) }
                LaunchedEffect(recentListState) {
                    androidx.compose.runtime.snapshotFlow { isRecentListDragged }.drop(1).collectLatest { dragged ->
                        if (dragged) {
                            userScrolledAt[0] = Long.MAX_VALUE
                        } else {
                            androidx.compose.runtime.snapshotFlow { recentListState.isScrollInProgress }.first { !it }
                            userScrolledAt[0] = android.os.SystemClock.uptimeMillis()
                        }
                    }
                }
                suspend fun holdForUser() {
                    while (true) {
                        val at = userScrolledAt[0]
                        if (at == Long.MAX_VALUE) { kotlinx.coroutines.delay(200); continue }
                        val left = at + RECENT_HOLD_MS - android.os.SystemClock.uptimeMillis()
                        if (left <= 0) return
                        kotlinx.coroutines.delay(left)
                    }
                }
                LaunchedEffect(recentDownloads.size, reducedMotion, homeWindowFocused) {
                    if (recentDownloads.size <= 1 || reducedMotion || !homeWindowFocused) return@LaunchedEffect
                    // Only while Home is on screen and the app is in front (see `active`).
                    androidx.compose.runtime.snapshotFlow { active() }.collectLatest { onScreen ->
                    if (!onScreen) return@collectLatest
                    kotlinx.coroutines.delay(3500)
                    // One pass to the end and back, then it stays still: every step is a frame, and
                    // drifting for as long as Home was open kept the phone from ever idling there
                    // (~100 redraws a second, traced). Coming back to Home, or a new download,
                    // starts it again.
                    while (true) {
                        holdForUser()
                        if (!recentListState.canScrollForward) break
                        // A swipe takes the list over from a step under way (a higher scroll
                        // priority), which cancels the step: the drift then waits as above
                        // rather than ending.
                        try {
                            recentListState.scrollBy(1f)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw e
                        }
                        kotlinx.coroutines.delay(driftStepMs)
                    }
                    kotlinx.coroutines.delay(1800)
                    holdForUser()
                    recentListState.animateScrollToItem(0)
                    }
                }
                // Comfort: a tap opens the item in the media viewer, paging through the strip.
                val openViewer = com.comfort.app.ui.viewer.LocalOpenMediaViewer.current
                // Where each thumbnail is, for the viewer to grow out of it and shrink back into it
                // (ViewerOrigin), as from the Library's cards. Its whole size even when the screen's
                // edge cuts it (boundsInRoot gave only the part showing, so the picture grew out of,
                // and went back into, a squeezed copy beside it); any one showing at all.
                val recentPlaces = remember { mutableMapOf<String, androidx.compose.ui.layout.LayoutCoordinates>() }
                // Which item each slot shows now: the row reuses a slot scrolled off for another
                // item, and the viewer went into that one (an item far off to the left, into a
                // thumbnail at the right end).
                val recentSlotItem = remember { mutableMapOf<androidx.compose.ui.layout.LayoutCoordinates, String>() }
                val recentImageLoader = coil.Coil.imageLoader(androidx.compose.ui.platform.LocalContext.current)
                val recentLook: (String) -> com.comfort.app.ui.viewer.ViewerOrigin.Look? = look@{ id ->
                    val c = recentPlaces[id]?.takeIf { it.isAttached && recentSlotItem[it] == id } ?: return@look null
                    val r = androidx.compose.ui.geometry.Rect(c.positionInRoot(), c.size.toSize())
                    val root = c.findRootCoordinates().size
                    if (r.width <= 0f || r.right <= 0f || r.left >= root.width || r.top < 0f || r.bottom > root.height) return@look null
                    val pill = com.comfort.app.ui.viewer.ViewerOrigin.navPill
                    if (pill != null && r.bottom > pill.top) return@look null
                    // The tile's picture and the part of it that shows (it fills the tile,
                    // cropped): the viewer fades in from a copy of it and back into it as it
                    // closes, as from the Library's cards. Without it the tile's picture swapped
                    // at once for the video's frame, and back (recorded).
                    val bmp = recentImageLoader.memoryCache?.get(coil.memory.MemoryCache.Key(com.comfort.app.util.thumbnailCacheKey(id)))?.bitmap
                        ?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
                    val src = bmp?.let {
                        val k = maxOf(r.width / it.width, r.height / it.height)
                        val sw = r.width / k
                        val sh = r.height / k
                        android.graphics.RectF((it.width - sw) / 2f, (it.height - sh) / 2f, (it.width + sw) / 2f, (it.height + sh) / 2f)
                    }
                    // The Arch's corners (THUMBNAIL_ARCH_SHAPE), as the Library's cards give them.
                    com.comfort.app.ui.viewer.ViewerOrigin.Look(r, topRadius = r.width / 2f, bottomRadius = r.width * 13.7f / 76f, picture = bmp?.takeIf { src != null }, pictureSrc = src)
                }
                androidx.compose.runtime.DisposableEffect(Unit) {
                    com.comfort.app.ui.viewer.ViewerOrigin.homeLocator = recentLook
                    onDispose {
                        if (com.comfort.app.ui.viewer.ViewerOrigin.homeLocator === recentLook) com.comfort.app.ui.viewer.ViewerOrigin.homeLocator = null
                    }
                }
                // Pass the full non-private download history (not just the 10-item Home strip) so
                // tapping a song or media item from Recently downloaded plays/pages through all
                // downloads in the library.
                val allViewable = remember(historyItems, recentDownloads) {
                    val source = if (historyItems.isNotEmpty()) historyItems else recentDownloads
                    source
                        .filter { !it.isPrivate && it.status != com.comfort.app.data.DownloadStatus.DELETED }
                        .sortedByDescending { it.libraryDate }
                }
                LazyRow(
                    state = recentListState,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    // The earlier Modifier.padding() here was the actual bug: applied after the
                    // bleed widening, it shrinks the LazyRow's own *viewport*, which just moves
                    // where the clipped edge sits — it can never let scrolling actually reach past
                    // it, no matter how much extra width the bleed measures into. contentPadding
                    // is the real mechanism for "inset at rest, reachable by scrolling": it pads
                    // the *scrollable content* within a full-width viewport, not the viewport
                    // itself, so the leading/trailing item can still scroll into that space. The
                    // bleed layout below still does need to stay, though — it's the only thing
                    // giving this row a full-width viewport to begin with, escaping the parent
                    // Column's own 24dp margin that would otherwise cap it regardless.
                    modifier = Modifier
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val bleed = 24.dp.roundToPx()
                            val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + bleed * 2))
                            layout(placeable.width - bleed * 2, placeable.height) {
                                placeable.placeRelative(-bleed, 0)
                            }
                        },
                    contentPadding = PaddingValues(horizontal = 24.dp),
                ) {
                    items(recentDownloads, key = { it.id }) { item ->
                        RecentDownloadThumbnail(
                            item = item,
                            onClick = {
                                if (allViewable.any { it.id == item.id }) {
                                    recentLook(item.id)?.let { com.comfort.app.ui.viewer.ViewerOrigin.set(item.id, it) }
                                    openViewer(com.comfort.app.ui.viewer.MediaViewerRequest(allViewable, item.id))
                                } else {
                                    onOpenLibrary()
                                }
                            },
                            // One whose file was deleted outside the app fades out and the rest
                            // close up (DeletedFiles.leaving); everything else is instant.
                            modifier = Modifier
                                .onGloballyPositioned { recentPlaces[item.id] = it; recentSlotItem[it] = item.id }
                                // Emptied while it's out in the viewer, as the Library's card is.
                                .graphicsLayer { alpha = if (com.comfort.app.ui.viewer.ViewerOrigin.hiddenCardId == item.id) 0f else 1f }
                                .animateItem(
                                fadeInSpec = null,
                                fadeOutSpec = if (!reducedMotion && item.id in leavingIds) androidx.compose.animation.core.tween(220) else null,
                                placementSpec = if (!reducedMotion && leavingIds.isNotEmpty()) {
                                    androidx.compose.animation.core.tween(320, delayMillis = 120, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                                } else null,
                            ),
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            HomeTipsCarousel(active = active)

            // Matches navBarClearance() below — content needs to be able to scroll clear
            // of the floating pill now that it overlays on top instead of reserving its own
            // Scaffold-managed space (see MainScreen's own comment on that change).
            Spacer(Modifier.height(navBarClearance()))
        }
    }

        // Always here now that the card's own Paste button became Configure: reads the clipboard
        // at tap time (so a link copied after Home opened works too), and says "Paste copied link"
        // when a fresh link was already spotted on open.
        ExtendedFloatingActionButton(
            onClick = {
                homeScope.launch {
                    val clipText = readClipboardText()
                    if (clipText.isNullOrBlank()) {
                        homeHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Reject)
                        clipboardSuggestion = null
                        android.widget.Toast.makeText(homeContext, homeContext.getString(R.string.nothing_to_paste), android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        homeHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                        val multi = com.comfort.app.data.BatchLinkParser.extractUrls(clipText)
                        if (multi.size > 1) {
                            batchImportUrls = multi
                        } else {
                            url = clipText
                        }
                        ClipboardSuggestionState.lastHandled = clipText
                        clipboardSuggestion = null
                    }
                }
            },
            icon = { Icon(Icons.Outlined.ContentPaste, contentDescription = null) },
            text = {
                Text(
                    if (clipboardSuggestion != null) stringResource(R.string.paste_copied_link) else stringResource(R.string.paste),
                    fontFamily = com.comfort.app.theme.HeaderFontFamily,
                )
            },
            shape = com.comfort.app.theme.ContinuousCapsuleShape,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(bottom = navBarClearance(), end = 24.dp)
                .reportsFabInset("home_paste", active),
        )
    }
}

/** Compact summary of the single most-recent RUNNING download, filling what used to be dead
 * space below "Supported sources" — tapping it opens the full Queue (onClick) for anything more
 * than the one item this shows. Deliberately much simpler than QueueScreen's own QueueItemCard
 * (no per-item action buttons, no network-stall messaging) — this is a glance/shortcut, not
 * another place to manage the download from. */
@Composable
private fun ActiveDownloadCard(item: com.comfort.app.data.DownloadEntity, onClick: () -> Unit) {
    val reducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
    val sizedWhole = item.expectedBytes > 0 &&
        item.id in com.comfort.app.data.DownloadNotes.sizedWhole.collectAsState().value
    val currentItemName = com.comfort.app.data.DownloadNotes.items.collectAsState().value[item.id]
    val heldNow = com.comfort.app.data.DownloadNotes.held.collectAsState().value[item.id] ?: 0L
    val progressState = computeRunningCardProgress(item, currentItemName, sizedWhole, heldNow)
    val clampMonotonic = !progressState.songProgress && (item.totalItems > 1 || sizedWhole)
    var peakProgress by remember(item.id) { mutableFloatStateOf(0f) }
    if (item.downloadedItems == 0 && item.totalBytes == 0L && item.liveBytes == 0L) {
        peakProgress = 0f
    }
    val progress = progressState.rawProgress?.let { value ->
        if (clampMonotonic) {
            if (value > peakProgress) peakProgress = value
            maxOf(value, peakProgress)
        } else value
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        // shapes.medium (12dp) — the spec's own card token; shapes.large (16dp) is for FABs/nav
        // drawers, same finding as the Queue screen's own running card had.
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            // 16dp, not 14dp — MD3's spacing system is built on an 8dp grid.
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    // shapes.small (8dp) — 10dp matched no real shape token.
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                if (!item.thumbnailPath.isNullOrBlank()) {
                    HomeCardThumbnail(item.thumbnailPath, item.url, item.title, Modifier.fillMaxSize())
                } else {
                    // onPrimaryContainer, not the bare (unpaired) primary — same tonal-pairing
                    // fix as the Queue screen's own thumbnail icon: this box's background is
                    // primaryContainer, and MD3 only guarantees contrast for a container against
                    // its own matching "on" color, not an arbitrary combination.
                    Icon(Icons.Outlined.CloudDownload, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
                }
            }
            // 16dp, not 12dp — same 8dp-grid reasoning as the padding above.
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.title.ifBlank { item.url },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                val glidingProgressState = if (progress != null) {
                    com.comfort.app.ui.music.rememberGlidingFraction(
                        target = progress,
                        key = item.id,
                        liveSmoothMs = 300,
                    )
                } else null
                if (glidingProgressState != null) {
                    // Same wavy bar as the Queue card (QueueItemCard: glide-smoothed level, explicit
                    // waveSpeed so it keeps moving while the level sits still, flat near 100%).
                    LinearWavyProgressIndicator(
                        progress = { glidingProgressState.value },
                        modifier = Modifier.fillMaxWidth().height(10.dp),
                        color = MaterialTheme.colorScheme.primary,
                        // surfaceContainerHighest, not the older surfaceVariant token — same
                        // finding as the Queue screen's own progress track.
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        amplitude = { p -> if (reducedMotion || p > 0.9f) 0f else 0.4f },
                        wavelength = 32.dp,
                        waveSpeed = 8.dp,
                    )
                } else {
                    Text(
                        stringResource(R.string.downloading_2),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (glidingProgressState != null) {
                        GlidingPercentText(
                            progress = { glidingProgressState.value },
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    // None for a locked private download (see QueueScreen).
                    val privateUnlocked = com.comfort.app.data.PrivateVault.unlocked.collectAsState().value
                    val note = com.comfort.app.data.DownloadNotes.notes.collectAsState().value[item.id]?.takeIf { privateUnlocked || !item.isPrivate }
                    if (note != null) {
                        Text(
                            note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    } else if (item.speedMbs > 0f) {
                        Text(
                            com.comfort.app.util.LocalFormat.speed(item.speedMbs, 2),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun RecentDownloadThumbnail(item: com.comfort.app.data.DownloadEntity, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(76.dp)
            // No ripple: unclipped (below), it would spread past the shape as a square.
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClickLabel = stringResource(R.string.open),
                onClick = onClick,
            ),
    ) {
        // The Library's Arch, drawn through the shape rather than clipped to it, as the Library
        // does (ShapedThumbnail): this strip drifts all the time, and a clip to a path rebuilds a
        // mask every frame.
        ShapedThumbnail(item, thumbnailShape(), MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxSize())
    }
}

// Shared by ActiveDownloadCard/RecentDownloadThumbnail — same spoofed-header pattern QueueScreen's
// own QueueThumbnail uses (many sites reject hotlinked image requests without a browser-like UA
// and a same-site Referer), kept local here rather than exported since it's a small, self-contained
// image request and Home has no other reason to depend on QueueScreen's internals.
//
// SubcomposeAsyncImage with explicit loading/error composables, not a plain AsyncImage — the
// latter renders nothing at all on a failed load, leaving just the parent Box's flat background
// color showing (reproduced live: a finished download's own real content:// thumbnail URI
// intermittently failed to load here and showed as a blank tile in "Recently downloaded", while
// the exact same item's thumbnail rendered fine in Library, which already uses this same
// loading/error-icon pattern QueueScreen's own QueueThumbnail does). Matches both of those instead
// of being the one thumbnail spot in the app with no fallback.
@Composable
private fun HomeActiveDownloadSection(
    viewModel: DownloadsViewModel,
    onOpenQueue: () -> Unit,
) {
    val homeContext = androidx.compose.ui.platform.LocalContext.current
    val queueItems by viewModel.queueShownFlow.collectAsStateWithLifecycle()
    // Most-recent RUNNING item — a summary screen only ever needs to surface one at a time; the
    // full Queue is one tap away (onOpenQueue) for anything more than that.
    val activeDownload = remember(queueItems) { queueItems.firstOrNull { it.status == DownloadStatus.RUNNING } }
    // Slides in as a download starts and out as the last one ends, opening and closing its
    // space, instead of the page jumping by the card's height. The card kept for the slide
    // out is the last one shown (activeDownload is null by then). Reduced motion: at once.
    val lastActive = remember { arrayOfNulls<com.comfort.app.data.DownloadEntity>(1) }
    if (activeDownload != null) lastActive[0] = activeDownload
    val activeCardReducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
    androidx.compose.animation.AnimatedVisibility(
        visible = activeDownload != null,
        enter = if (activeCardReducedMotion) androidx.compose.animation.EnterTransition.None else
            androidx.compose.animation.expandVertically(
                androidx.compose.animation.core.spring(
                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                    stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                ),
                expandFrom = Alignment.Top,
            ) + slideInVertically(
                androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow),
            ) { -it / 3 } + androidx.compose.animation.fadeIn(tween(220, delayMillis = 60)),
        exit = if (activeCardReducedMotion) androidx.compose.animation.ExitTransition.None else
            androidx.compose.animation.shrinkVertically(tween(260), shrinkTowards = Alignment.Top) +
                slideOutVertically(tween(260)) { -it / 3 } + androidx.compose.animation.fadeOut(tween(160)),
    ) {
        Column {
            Spacer(Modifier.height(24.dp))
            lastActive[0]?.let { ActiveDownloadCard(item = it, onClick = onOpenQueue) }
        }
    }

    // Downloads held for a connection: WorkManager won't start them without one, and with
    // nothing running Home otherwise looked idle while the Queue had work in it.
    val networkOk = com.comfort.app.util.rememberIsNetworkAvailable()
    val waitingCount = remember(queueItems) { queueItems.count { it.status == DownloadStatus.QUEUED } }
    if (activeDownload == null && waitingCount > 0 && !networkOk) {
        Spacer(Modifier.height(24.dp))
        Surface(
            onClick = onOpenQueue,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.errorContainer,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.WifiOff, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.waiting_for_a_network_connection),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        networkWaitSubtitle(homeContext, waitingCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeCardThumbnail(path: String?, refererUrl: String, title: String, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val model = remember(context, path, refererUrl) {
        coil.request.ImageRequest.Builder(context)
            .data(path)
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
            .addHeader("Referer", refererUrl)
            .build()
    }
    coil.compose.SubcomposeAsyncImage(
        model = model,
        contentDescription = title,
        contentScale = ContentScale.Crop,
        modifier = modifier,
        loading = {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        },
        error = {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(26.dp),
                )
            }
        },
    )
}

// Short, rotating tips highlighting features that are easy to miss otherwise — long-press
// multi-select and auto-updating engines especially, both added the same session this carousel
// was, with no other obvious discovery path on Home.
private val HOME_TIPS = listOf(
    R.string.long_press_a_card_in_queue to Icons.Outlined.CheckBox,
    R.string.yt_dlp_gallery_dl_and_instaloader to Icons.Outlined.Refresh,
    R.string.add_cookies_from_settings_to_unlock to Icons.Outlined.Lock,
    R.string.tap_a_queued_download_s_up to Icons.Outlined.Bolt,
    R.string.choose_mp4_or_mkv_output_and to Icons.Outlined.Settings,
)

@Composable
private fun HomeTipsCarousel(active: () -> Boolean) {
    var index by remember { mutableIntStateOf(0) }
    val reducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
    LaunchedEffect(reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        snapshotFlow { windowInfo.isWindowFocused && active() }
            .distinctUntilChanged()
            .collectLatest { visible ->
                if (!visible) return@collectLatest
                while (true) {
                    kotlinx.coroutines.delay(6000)
                    index = (index + 1) % HOME_TIPS.size
                }
            }
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(
                onClickLabel = stringResource(R.string.next_tip),
                role = androidx.compose.ui.semantics.Role.Button,
            ) {
                index = (index + 1) % HOME_TIPS.size
            },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                if (reducedMotion) {
                    androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                } else {
                    (slideInVertically { it / 3 } + androidx.compose.animation.fadeIn(tween(300))) togetherWith
                        (slideOutVertically { -it / 3 } + androidx.compose.animation.fadeOut(tween(300)))
                }
            },
            label = "homeTip",
        ) { i ->
            val (tipRes, icon) = HOME_TIPS[i]
            val tip = stringResource(tipRes)
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    tip,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Whether Home's field holds a link (opened as a download) rather than words to search YouTube
 * for: a web address, with or without its https://. */
private fun looksLikeLink(text: String): Boolean {
    val t = text.trim()
    if (t.contains("://")) return true
    if (t.contains(' ')) return false
    return android.util.Patterns.WEB_URL.matcher(t).matches() && t.contains('.')
}
