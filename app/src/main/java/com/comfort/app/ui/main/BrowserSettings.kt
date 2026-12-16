package com.comfort.app.ui.main

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.AdBlockList
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.GalleryDlPreferences.BrowserFabMode
import com.comfort.app.data.GalleryDlPreferences.BrowserSearchEngine
import com.comfort.app.data.GalleryDlPreferences.BrowserStartMode
import kotlinx.coroutines.launch

// Settings > Browser.

/** The in-app browser's settings: search & start page, media detection, ad shield & privacy, and
 * display preferences. Can be opened from Settings > Browser or directly from inside WebBrowser. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserSettingsScreen(onBack: () -> Unit, highlightKey: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var searchEngine by remember { mutableStateOf(GalleryDlPreferences.getBrowserSearchEngine(context)) }
    var startMode by remember { mutableStateOf(GalleryDlPreferences.getBrowserStartMode(context)) }
    var desktopDefault by remember { mutableStateOf(GalleryDlPreferences.isBrowserDesktopDefault(context)) }

    var fabMode by remember { mutableStateOf(GalleryDlPreferences.getBrowserFabMode(context)) }
    var mediaSniffer by remember { mutableStateOf(GalleryDlPreferences.isBrowserMediaSniffer(context)) }
    var routeInstagram by remember { mutableStateOf(GalleryDlPreferences.isBrowserRouteInstagram(context)) }
    var igConfig by remember { mutableStateOf(com.comfort.app.util.InstagramExtractorConfig.current(context)) }
    var igUpdating by remember { mutableStateOf(false) }

    var blockAds by remember { mutableStateOf(GalleryDlPreferences.isBrowserAdblock(context)) }
    var allowed by remember { mutableStateOf(GalleryDlPreferences.adblockAllowedSites(context).sorted()) }
    val listState by AdBlockList.state.collectAsState()
    var blockPopups by remember { mutableStateOf(GalleryDlPreferences.isBrowserBlockPopups(context)) }
    var blockThirdPartyCookies by remember { mutableStateOf(GalleryDlPreferences.isBrowserBlockThirdPartyCookies(context)) }
    var clearOnExit by remember { mutableStateOf(GalleryDlPreferences.isBrowserClearOnExit(context)) }
    var confirmClear by remember { mutableStateOf(false) }

    var forceDark by remember { mutableStateOf(GalleryDlPreferences.isBrowserForceDark(context)) }
    var textZoom by remember { mutableIntStateOf(GalleryDlPreferences.getBrowserTextZoom(context)) }
    var desktopSize by remember { mutableIntStateOf(GalleryDlPreferences.getBrowserDesktopSize(context)) }

    LaunchedEffect(Unit) { AdBlockList.refreshState(context) }

    SettingsSubScaffold(
        title = stringResource(R.string.browser),
        topicIcon = Icons.Outlined.Language,
        onBack = onBack,
        highlightKey = highlightKey,
    ) {
        // 1. Search & Start Page
        item {
            SettingsSection(title = stringResource(R.string.browser_section_search), icon = Icons.Outlined.Search) {
                // The whole setting flashes when opened from search, not just its heading.
                Column(modifier = highlightRowModifier(stringResource(R.string.browser_search_engine))) {
                    Text(
                        stringResource(R.string.browser_search_engine),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.browser_search_engine_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BrowserSearchEngine.entries.forEach { engine ->
                            FilterChip(
                                selected = searchEngine == engine,
                                onClick = {
                                    searchEngine = engine
                                    GalleryDlPreferences.setBrowserSearchEngine(context, engine)
                                },
                                label = { Text(engine.label) },
                            )
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                // The whole setting flashes when opened from search, not just its heading.
                Column(modifier = highlightRowModifier(stringResource(R.string.browser_start_mode))) {
                    Text(
                        stringResource(R.string.browser_start_mode),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.browser_start_mode_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            selected = startMode == BrowserStartMode.START_PAGE,
                            onClick = {
                                startMode = BrowserStartMode.START_PAGE
                                GalleryDlPreferences.setBrowserStartMode(context, BrowserStartMode.START_PAGE)
                            },
                            label = { Text(stringResource(R.string.browser_start_page)) },
                        )
                        FilterChip(
                            selected = startMode == BrowserStartMode.SEARCH_ENGINE,
                            onClick = {
                                startMode = BrowserStartMode.SEARCH_ENGINE
                                GalleryDlPreferences.setBrowserStartMode(context, BrowserStartMode.SEARCH_ENGINE)
                            },
                            label = { Text(stringResource(R.string.browser_start_search_engine)) },
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                IconToggleRow(
                    icon = Icons.Outlined.DesktopWindows,
                    title = stringResource(R.string.browser_desktop_default),
                    subtitle = stringResource(R.string.browser_desktop_default_subtitle),
                    checked = desktopDefault,
                    onCheckedChange = {
                        desktopDefault = it
                        GalleryDlPreferences.setBrowserDesktopDefault(context, it)
                    },
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        // 2. Media Detection
        item {
            SettingsSection(title = stringResource(R.string.browser_section_media), icon = Icons.Outlined.VideoLibrary) {
                // The whole setting flashes when opened from search, not just its heading.
                Column(modifier = highlightRowModifier(stringResource(R.string.browser_fab_mode))) {
                    Text(
                        stringResource(R.string.browser_fab_mode),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.browser_fab_mode_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val modes = listOf(
                            BrowserFabMode.ALWAYS to R.string.browser_fab_always,
                            BrowserFabMode.WHEN_FOUND to R.string.browser_fab_when_found,
                            BrowserFabMode.OFF to R.string.browser_fab_off,
                        )
                        modes.forEach { (mode, labelRes) ->
                            FilterChip(
                                selected = fabMode == mode,
                                onClick = {
                                    fabMode = mode
                                    GalleryDlPreferences.setBrowserFabMode(context, mode)
                                },
                                label = { Text(stringResource(labelRes)) },
                            )
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                IconToggleRow(
                    icon = Icons.Outlined.Download,
                    title = stringResource(R.string.browser_media_sniffer),
                    subtitle = stringResource(R.string.browser_media_sniffer_subtitle),
                    checked = mediaSniffer,
                    onCheckedChange = {
                        mediaSniffer = it
                        GalleryDlPreferences.setBrowserMediaSniffer(context, it)
                    },
                )

                if (GalleryDlPreferences.hasDevFeatures(context)) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )

                    IconToggleRow(
                        icon = Icons.Outlined.Language,
                        title = stringResource(R.string.browser_route_instagram),
                        subtitle = stringResource(R.string.browser_route_instagram_subtitle),
                        checked = routeInstagram,
                        onCheckedChange = {
                            routeInstagram = it
                            GalleryDlPreferences.setBrowserRouteInstagram(context, it)
                        },
                    )

                    if (routeInstagram) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 36.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (igConfig.isRemote) "Config: Remote v${igConfig.version}" else "Config: Built-in v${igConfig.version}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (igConfig.isRemote) {
                                TextButton(
                                    onClick = {
                                        com.comfort.app.util.InstagramExtractorConfig.resetToBuiltIn(context)
                                        igConfig = com.comfort.app.util.InstagramExtractorConfig.current(context)
                                        Toast.makeText(context, "Reset to built-in config", Toast.LENGTH_SHORT).show()
                                    },
                                    enabled = !igUpdating,
                                ) {
                                    Text("Reset")
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    igUpdating = true
                                    scope.launch {
                                        val res = com.comfort.app.util.InstagramExtractorConfig.ensureFresh(context, force = true)
                                        igConfig = com.comfort.app.util.InstagramExtractorConfig.current(context)
                                        igUpdating = false
                                        val msg = when (res) {
                                            is com.comfort.app.util.InstagramExtractorConfig.UpdateResult.Updated -> "Updated to v${res.version}"
                                            is com.comfort.app.util.InstagramExtractorConfig.UpdateResult.UpToDate -> "Already up to date (v${res.version})"
                                            is com.comfort.app.util.InstagramExtractorConfig.UpdateResult.Failed -> "Update failed: ${res.message}"
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                enabled = !igUpdating,
                            ) {
                                Text(if (igUpdating) "Updating…" else "Update")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        // 3. Ad Shield & Privacy
        item {
            SettingsSection(title = stringResource(R.string.browser_section_privacy), icon = Icons.Outlined.Shield) {
                IconToggleRow(
                    icon = Icons.Outlined.Block,
                    title = stringResource(R.string.block_ads),
                    subtitle = stringResource(R.string.block_ads_subtitle),
                    checked = blockAds,
                    onCheckedChange = {
                        blockAds = it
                        GalleryDlPreferences.setBrowserAdblock(context, it)
                        if (it) scope.launch { runCatching { AdBlockList.ensure(context) } }
                    },
                )
                if (blockAds) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            listStatus(listState),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (listState is AdBlockList.State.Downloading) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            TextButton(onClick = { scope.launch { runCatching { AdBlockList.update(context) } } }) {
                                Text(stringResource(R.string.update_now))
                            }
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                IconToggleRow(
                    icon = Icons.Outlined.WebAssetOff,
                    title = stringResource(R.string.browser_block_popups),
                    subtitle = stringResource(R.string.browser_block_popups_subtitle),
                    checked = blockPopups,
                    onCheckedChange = {
                        blockPopups = it
                        GalleryDlPreferences.setBrowserBlockPopups(context, it)
                    },
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                IconToggleRow(
                    icon = Icons.Outlined.Cookie,
                    title = stringResource(R.string.browser_block_3p_cookies),
                    subtitle = stringResource(R.string.browser_block_3p_cookies_subtitle),
                    checked = blockThirdPartyCookies,
                    onCheckedChange = {
                        blockThirdPartyCookies = it
                        GalleryDlPreferences.setBrowserBlockThirdPartyCookies(context, it)
                    },
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                IconToggleRow(
                    icon = Icons.Outlined.AutoDelete,
                    title = stringResource(R.string.browser_clear_on_exit),
                    subtitle = stringResource(R.string.browser_clear_on_exit_subtitle),
                    checked = clearOnExit,
                    onCheckedChange = {
                        clearOnExit = it
                        GalleryDlPreferences.setBrowserClearOnExit(context, it)
                    },
                )

                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.clear_browsing_data))
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        if (blockAds) {
            item {
                SettingsSection(title = stringResource(R.string.ads_allowed_on), icon = Icons.Outlined.Public) {
                    if (allowed.isEmpty()) {
                        Text(
                            stringResource(R.string.ads_allowed_on_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    allowed.forEach { site ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(site, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                GalleryDlPreferences.setAdblockAllowed(context, site, allowed = false)
                                allowed = GalleryDlPreferences.adblockAllowedSites(context).sorted()
                            }) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.remove_x_2, site))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        // 4. Display
        item {
            SettingsSection(title = stringResource(R.string.browser_section_display), icon = Icons.Outlined.TextFields) {
                IconToggleRow(
                    icon = Icons.Outlined.DarkMode,
                    title = stringResource(R.string.browser_force_dark),
                    subtitle = stringResource(R.string.browser_force_dark_subtitle),
                    checked = forceDark,
                    onCheckedChange = {
                        forceDark = it
                        GalleryDlPreferences.setBrowserForceDark(context, it)
                    },
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                // The whole setting flashes when opened from search, not just its heading.
                Column(modifier = highlightRowModifier(stringResource(R.string.browser_text_zoom))) {
                    Text(
                        stringResource(R.string.browser_text_zoom),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.browser_text_zoom_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    SettingsSlider(
                        value = textZoom / 5,
                        valueRange = 15..30,
                        label = { "${it * 5}%" },
                        onValueChange = { step ->
                            textZoom = step * 5
                            GalleryDlPreferences.setBrowserTextZoom(context, textZoom)
                        },
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                // How big pages show in Desktop site mode (the browser's menu), by the width they're laid out at.
                Column(modifier = highlightRowModifier(stringResource(R.string.browser_desktop_size))) {
                    Text(
                        stringResource(R.string.browser_desktop_size),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.browser_desktop_size_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    SettingsSlider(
                        value = desktopSize / 10,
                        valueRange = 7..15,
                        label = { "${it * 10}%" },
                        onValueChange = { step ->
                            desktopSize = step * 10
                            GalleryDlPreferences.setBrowserDesktopSize(context, desktopSize)
                        },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDeleteSheet(
            title = stringResource(R.string.clear_browsing_data_title),
            message = stringResource(R.string.clear_browsing_data_message),
            confirmLabel = stringResource(R.string.clear_browsing_data_confirm),
            onConfirm = {
                confirmClear = false
                clearBrowsingData(context, null)
                Toast.makeText(context, context.getString(R.string.browsing_data_cleared), Toast.LENGTH_SHORT).show()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

@Composable
private fun listStatus(state: AdBlockList.State): String = when (state) {
    AdBlockList.State.NotDownloaded -> stringResource(R.string.adblock_list_not_downloaded)
    AdBlockList.State.Downloading -> stringResource(R.string.adblock_list_downloading)
    is AdBlockList.State.Ready -> stringResource(
        R.string.adblock_list_ready,
        java.text.NumberFormat.getIntegerInstance().format(state.domains),
        DateUtils.getRelativeTimeSpanString(state.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
    )
    is AdBlockList.State.Failed -> stringResource(R.string.adblock_list_failed)
}
