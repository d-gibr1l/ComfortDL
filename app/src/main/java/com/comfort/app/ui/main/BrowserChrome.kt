package com.comfort.app.ui.main

// Browser chrome and pulsing media FAB layout adapted from KesTrel
// (https://github.com/littlefisheats/KesTrel, MIT License) to Comfort's Material 3 theme.

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.R
import com.comfort.app.ui.icons.automirrored.outlined.OpenInNew
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.ui.icons.rounded.*
import kotlinx.coroutines.launch

/** Shown while a recording runs: how much has been caught, and Stop and save / Cancel. Once the
 * page's player says its stream is complete, the bar says so. */
@Composable
internal fun RecordingBar(bytes: Long, ended: Boolean, saving: Boolean, onStop: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.FiberManualRecord,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                when {
                    saving -> stringResource(R.string.saving_the_recording)
                    ended -> stringResource(R.string.recorded_to_the_end_x, com.comfort.app.ui.main.formatFileSize(bytes))
                    bytes > 0 -> stringResource(R.string.recording_x, com.comfort.app.ui.main.formatFileSize(bytes))
                    else -> stringResource(R.string.recording_play_the_video)
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            if (!saving) {
                TextButton(onClick = onCancel, shape = com.comfort.app.theme.ContinuousCapsuleShape) { Text(stringResource(R.string.action_cancel)) }
                Button(onClick = onStop, enabled = bytes > 0, shape = com.comfort.app.theme.ContinuousCapsuleShape) { Text(stringResource(R.string.stop_and_save)) }
            }
        }
    }
}

@Composable
internal fun BrowserProgressBar(isLoading: Boolean, progressState: MutableFloatState) {
    Box(modifier = Modifier.fillMaxWidth().height(2.dp)) {
        if (isLoading) {
            val progress = progressState.floatValue
            if (progress < 1f) {
                if (progress > 0f) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Transparent,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Transparent,
                    )
                }
            }
        }
    }
}

@Composable
private fun AdShieldBadge(
    blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    modifier: Modifier = Modifier,
) {
    val blockedCount by blockedCountFlow.collectAsState()
    if (blockedCount > 0) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            shape = CircleShape,
            modifier = modifier.padding(start = 12.dp),
        ) {
            Text(
                text = blockedCount.coerceAtMost(99).toString(),
                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 8.sp,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.padding(horizontal = 3.dp),
            )
        }
    }
}

@Composable
private fun AdBlockMenuBlockedText(blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>) {
    val blockedCount by blockedCountFlow.collectAsState()
    Text(
        stringResource(R.string.blocked_on_this_page, blockedCount),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun AddressBar(
    currentUrl: String,
    addressField: TextFieldValue,
    editing: Boolean,
    isLoading: Boolean,
    showHome: Boolean,
    adGateOn: Boolean,
    adBlockingHere: Boolean,
    blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    menuOpen: Boolean,
    onAddressChange: (TextFieldValue) -> Unit,
    onEditingChange: (Boolean) -> Unit,
    onGo: () -> Unit,
    onReloadOrStop: () -> Unit,
    onHome: () -> Unit,
    onClose: () -> Unit,
    onToggleAdShield: () -> Unit,
    onOpenMenu: () -> Unit,
    menuContent: @Composable () -> Unit,
    private: Boolean = false,
    tabCount: Int? = null,
    onOpenTabs: () -> Unit = {},
) {
    val secure = currentUrl.startsWith("https://")
    val host = remember(currentUrl) {
        runCatching { java.net.URI(currentUrl).host }.getOrNull()?.removePrefix("www.") ?: currentUrl
    }
    // The tap that focuses the field also sends a cursor update for the text it tapped — the site
    // name shown at rest — which overwrote the full URL just put there, all selected. That one
    // update is dropped.
    var justFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showHome) {
            IconButton(onClick = onHome) {
                Icon(Icons.Rounded.Home, contentDescription = stringResource(R.string.nav_home), modifier = Modifier.size(22.dp))
            }
        } else {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close_browser), modifier = Modifier.size(22.dp))
            }
        }
        Surface(
            modifier = Modifier.weight(1f).height(40.dp),
            shape = RoundedCornerShape(22.dp),
            color = if (private) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    when {
                        editing -> Icons.Rounded.Search
                        private -> Icons.Outlined.Incognito
                        secure -> Icons.Rounded.Lock
                        else -> Icons.Rounded.Public
                    },
                    contentDescription = when {
                        editing -> null
                        private -> stringResource(R.string.browser_private_tab)
                        secure -> stringResource(R.string.secure_connection)
                        else -> null
                    },
                    tint = if (!editing && secure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(
                        // At rest just the site; once focused the full URL, all selected.
                        value = if (editing) addressField else TextFieldValue(host),
                        onValueChange = { value ->
                            val staleTap = justFocused && value.text == host && value.text != addressField.text
                            justFocused = false
                            if (editing && !staleTap) onAddressChange(value)
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onGo() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged {
                                if (it.isFocused && !editing) justFocused = true
                                onEditingChange(it.isFocused)
                            }
                            .clearFocusOnKeyboardDismiss(),
                    )
                    if (editing && addressField.text.isEmpty()) {
                        Text(
                            stringResource(R.string.search_or_type_a_link),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (editing) {
                    if (addressField.text.isNotEmpty()) {
                        IconButton(onClick = { onAddressChange(TextFieldValue("")) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear_address), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                } else {
                    IconButton(onClick = onReloadOrStop, modifier = Modifier.size(34.dp)) {
                        Icon(
                            if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                            contentDescription = if (isLoading) stringResource(R.string.stop_loading) else stringResource(R.string.reload),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (adGateOn) {
            IconButton(onClick = onToggleAdShield) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = stringResource(R.string.block_ads_on_this_site),
                        tint = if (adBlockingHere) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    if (adBlockingHere) {
                        AdShieldBadge(blockedCountFlow = blockedCountFlow, modifier = Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        }
        if (tabCount != null) TabCountButton(count = tabCount, private = private, onClick = onOpenTabs)
        Box {
            IconButton(onClick = onOpenMenu, colors = menuButtonColors(menuOpen)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more_options))
            }
            menuContent()
        }
    }
}

@Composable
internal fun BrowserOverflowMenu(
    expanded: Boolean,
    isHome: Boolean,
    canGoBack: Boolean,
    canGoForward: Boolean,
    desktopMode: Boolean,
    adGateOn: Boolean,
    adBlockingHere: Boolean,
    blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    showMediaMenuItem: Boolean,
    showExtractCookies: Boolean,
    detectedMediaCount: Int,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onShare: () -> Unit,
    onFind: () -> Unit,
    onOpenMediaSheet: () -> Unit,
    onExtractCookies: () -> Unit,
    onToggleDesktop: () -> Unit,
    onToggleAdblock: () -> Unit,
    onCopyLink: () -> Unit,
    onOpenExternal: () -> Unit,
    onOpenSettings: () -> Unit,
    onClearData: () -> Unit,
    onCloseBrowser: () -> Unit,
    // Browsing only (not a sign-in): null hides each.
    bookmarked: Boolean? = null,
    onToggleBookmark: () -> Unit = {},
    onAddToStartPage: (() -> Unit)? = null,
    onNewTab: (() -> Unit)? = null,
    onNewPrivateTab: (() -> Unit)? = null,
    onBookmarks: (() -> Unit)? = null,
    onHistory: (() -> Unit)? = null,
    onSaveForLater: (() -> Unit)? = null,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onNewTab != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_new_tab)) },
                leadingIcon = { Icon(Icons.Outlined.Tab, contentDescription = null) },
                onClick = { onDismiss(); onNewTab() },
            )
        }
        if (onNewPrivateTab != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_new_private_tab)) },
                leadingIcon = { Icon(Icons.Outlined.Incognito, contentDescription = null) },
                onClick = { onDismiss(); onNewPrivateTab() },
            )
        }
        if (onBookmarks != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_bookmarks)) },
                leadingIcon = { Icon(Icons.Outlined.Bookmarks, contentDescription = null) },
                onClick = { onDismiss(); onBookmarks() },
            )
        }
        if (onHistory != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_history)) },
                leadingIcon = { Icon(Icons.Outlined.History, contentDescription = null) },
                onClick = { onDismiss(); onHistory() },
            )
        }
        if (onNewTab != null || onBookmarks != null) HorizontalDivider()
        if (!isHome) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                IconButton(onClick = { onDismiss(); onBack() }, enabled = canGoBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
                IconButton(onClick = { onDismiss(); onForward() }, enabled = canGoForward) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = stringResource(R.string.forward))
                }
                IconButton(onClick = { onDismiss(); onShare() }) {
                    Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share_page))
                }
                IconButton(onClick = { onDismiss(); onFind() }) {
                    Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.find_in_page))
                }
                if (bookmarked != null) {
                    IconButton(onClick = { onDismiss(); onToggleBookmark() }) {
                        Icon(
                            if (bookmarked) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = stringResource(if (bookmarked) R.string.browser_remove_bookmark else R.string.browser_add_bookmark),
                            tint = if (bookmarked) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                        )
                    }
                }
            }
            HorizontalDivider()
            if (showMediaMenuItem) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (detectedMediaCount > 0) {
                                pluralStringResource(R.plurals.media_on_page_found, detectedMediaCount, detectedMediaCount)
                            } else {
                                stringResource(R.string.media_on_this_page)
                            },
                        )
                    },
                    leadingIcon = { Icon(Icons.Outlined.VideoLibrary, contentDescription = null) },
                    onClick = { onDismiss(); onOpenMediaSheet() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.desktop_site)) },
                leadingIcon = { Icon(Icons.Outlined.DesktopWindows, contentDescription = null) },
                trailingIcon = { Checkbox(checked = desktopMode, onCheckedChange = null) },
                modifier = Modifier.semantics {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(desktopMode)
                },
                onClick = { onDismiss(); onToggleDesktop() },
            )
            if (adGateOn) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(stringResource(R.string.block_ads_on_this_site))
                            if (adBlockingHere) {
                                AdBlockMenuBlockedText(blockedCountFlow = blockedCountFlow)
                            }
                        }
                    },
                    leadingIcon = { Icon(Icons.Rounded.Shield, contentDescription = null, tint = if (adBlockingHere) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingIcon = { Checkbox(checked = adBlockingHere, onCheckedChange = null) },
                    modifier = Modifier.semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(adBlockingHere)
                    },
                    onClick = { onDismiss(); onToggleAdblock() },
                )
            }
            if (showExtractCookies) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.extract_cookies)) },
                    leadingIcon = { Icon(Icons.Outlined.Cookie, contentDescription = null) },
                    onClick = { onDismiss(); onExtractCookies() },
                )
            }
            if (onSaveForLater != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.save_for_later)) },
                    leadingIcon = { Icon(Icons.Outlined.SaveClock, contentDescription = null) },
                    onClick = { onDismiss(); onSaveForLater() },
                )
            }
            if (onAddToStartPage != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browser_add_to_start_page)) },
                    leadingIcon = { Icon(Icons.Outlined.AddLink, contentDescription = null) },
                    onClick = { onDismiss(); onAddToStartPage() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.copy_link)) },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                onClick = { onDismiss(); onCopyLink() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.open_in_another_browser)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
                onClick = { onDismiss(); onOpenExternal() },
            )
            HorizontalDivider()
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.browser_settings)) },
            leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
            onClick = { onDismiss(); onOpenSettings() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.clear_browsing_data)) },
            leadingIcon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
            onClick = { onDismiss(); onClearData() },
        )
        if (!isHome) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.close_browser)) },
                leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) },
                onClick = { onDismiss(); onCloseBrowser() },
            )
        }
    }
}

/** The Download button, draggable anywhere over the page so it can be moved off what it covers:
 * let go and it slides to the nearer side, at that height; the place is kept for next time. A
 * tap (no drag) opens the media sheet. Handling tap + drag in one pointerInput avoids gesture
 * competition with a clickable child Surface. */
@Composable
internal fun androidx.compose.foundation.layout.BoxScope.MovableFab(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val currentOnClick by rememberUpdatedState(onClick)
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.matchParentSize().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        val defaultSize = with(androidx.compose.ui.platform.LocalDensity.current) { 68.dp.toPx() }
        var fabWidth by remember { mutableFloatStateOf(defaultSize) }
        var fabHeight by remember { mutableFloatStateOf(defaultSize) }
        val maxX = (constraints.maxWidth - fabWidth).coerceAtLeast(0f)
        val maxY = (constraints.maxHeight - fabHeight).coerceAtLeast(0f)
        var onLeft by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isBrowserFabOnLeft(context)) }
        var yFraction by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.getBrowserFabY(context)) }
        var x by remember { mutableStateOf(if (onLeft) 0f else maxX) }
        var y by remember { mutableStateOf(yFraction * maxY) }
        var dragging by remember { mutableStateOf(false) }
        val dragScale by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (dragging) 1.08f else 1f,
            animationSpec = tween(120),
            label = "fab_drag_scale",
        )
        val scope = rememberCoroutineScope()
        val fabHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
        var slide by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
        // A new size (rotation, the keyboard, or pill measurement): the same side and the same share of the height.
        LaunchedEffect(maxX, maxY) {
            if (!dragging) {
                slide?.cancel()
                x = if (onLeft) 0f else maxX
                y = yFraction * maxY
            }
        }
        Box(
            Modifier
                .offset { androidx.compose.ui.unit.IntOffset(x.toInt(), y.toInt()) }
                .onSizeChanged { size ->
                    if (size.width > 0) fabWidth = size.width.toFloat()
                    if (size.height > 0) fabHeight = size.height.toFloat()
                }
                .scale(dragScale)
                .pointerInput(maxX, maxY, fabWidth) {
                    fun settle() {
                        dragging = false
                        onLeft = x + fabWidth / 2f < (maxX + fabWidth) / 2f
                        yFraction = if (maxY > 0f) y / maxY else 1f
                        com.comfort.app.data.GalleryDlPreferences.setBrowserFabPlace(context, onLeft, yFraction)
                        val from = x
                        slide = scope.launch {
                            androidx.compose.animation.core.animate(
                                from, if (onLeft) 0f else maxX,
                                animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 500f),
                            ) { value, _ -> x = value }
                            fabHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureEnd)
                        }
                    }
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: continue
                            val pointerId = down.id
                            var moved = false
                            var totalDx = 0f
                            var totalDy = 0f
                            val slop = viewConfiguration.touchSlop
                            down.consume()
                            var completed = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    completed = true
                                    if (moved) {
                                        settle()
                                    } else {
                                        currentOnClick()
                                    }
                                    break
                                }
                                val dx = change.position.x - change.previousPosition.x
                                val dy = change.position.y - change.previousPosition.y
                                totalDx += dx
                                totalDy += dy
                                if (!moved && kotlin.math.hypot(totalDx.toDouble(), totalDy.toDouble()) > slop) {
                                    moved = true
                                    slide?.cancel()
                                    dragging = true
                                    fabHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                }
                                if (moved) {
                                    change.consume()
                                    x = (x + dx).coerceIn(0f, maxX)
                                    y = (y + dy).coerceIn(0f, maxY)
                                }
                            }
                            if (!completed && moved) settle()
                        }
                    }
                },
        ) { content() }
    }
}

@Composable
private fun SnifferPulseRing(color: Color) {
    val pulseTransition = rememberInfiniteTransition(label = "sniffer_pulse")
    val pulseScale = pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.26f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_scale",
    )
    val pulseAlpha = pulseTransition.animateFloat(
        initialValue = 0.38f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_alpha",
    )
    Box(
        modifier = Modifier
            .size(56.dp)
            .graphicsLayer {
                val s = pulseScale.value
                scaleX = s
                scaleY = s
                alpha = pulseAlpha.value
            }
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
internal fun SnifferFloatingActionButton(
    detectedCount: Int,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val hasStreams = detectedCount > 0
    val contentDesc = if (hasStreams) {
        pluralStringResource(R.plurals.media_on_page_found, detectedCount, detectedCount)
    } else {
        stringResource(R.string.media_on_this_page)
    }

    Box(
        modifier = modifier.size(68.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (hasStreams && active) {
            SnifferPulseRing(color = MaterialTheme.colorScheme.primary)
        }

        Surface(
            shape = CircleShape,
            color = if (hasStreams) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = if (hasStreams) 8.dp else 4.dp,
            border = if (hasStreams) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = contentDesc,
                    tint = if (hasStreams) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        if (hasStreams) {
            Surface(
                color = MaterialTheme.colorScheme.onSurface,
                shape = CircleShape,
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.surface),
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp),
            ) {
                Text(
                    text = detectedCount.coerceAtMost(99).toString(),
                    fontFamily = com.comfort.app.theme.HeaderFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
internal fun FindInPageBar(
    query: String,
    active: Int,
    total: Int,
    onQueryChange: (String) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onClose: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.close_find))
        }
        Surface(
            modifier = Modifier.weight(1f).height(48.dp),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(start = 16.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onNext() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                    if (query.isEmpty()) {
                        Text(stringResource(R.string.find_in_page), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (query.isNotEmpty()) {
                    val matchesDescription = if (total == 0) stringResource(R.string.no_matches_found) else stringResource(R.string.x_of_x_matches, active, total)
                    Text(
                        "$active/$total",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            contentDescription = matchesDescription
                        },
                    )
                }
            }
        }
        IconButton(onClick = onPrevious, enabled = total > 0) {
            Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = stringResource(R.string.previous_match))
        }
        IconButton(onClick = onNext, enabled = total > 0) {
            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = stringResource(R.string.next_match))
        }
    }
}
