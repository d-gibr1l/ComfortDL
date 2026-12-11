package com.comfort.app.ui.main

import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.AdBlockList
import com.comfort.app.data.GalleryDlPreferences
import kotlinx.coroutines.launch

// Settings > Browser.

/** The in-app browser's own settings: Block ads, the block list's state with Update now, and the
 * sites the blocker is off for (turned off from the browser's ⋮ menu). */
@Composable
internal fun BrowserSettingsScreen(onBack: () -> Unit, highlightKey: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var blockAds by remember { mutableStateOf(GalleryDlPreferences.isBrowserAdblock(context)) }
    var allowed by remember { mutableStateOf(GalleryDlPreferences.adblockAllowedSites(context).sorted()) }
    val listState by AdBlockList.state.collectAsState()
    LaunchedEffect(Unit) { AdBlockList.refreshState(context) }

    SettingsSubScaffold(
        title = stringResource(R.string.browser),
        topicIcon = Icons.Outlined.Language,
        onBack = onBack,
        highlightKey = highlightKey,
    ) {
        item {
            SettingsSection(title = stringResource(R.string.block_ads), icon = Icons.Outlined.Block) {
                IconToggleRow(
                    icon = Icons.Outlined.Block,
                    title = stringResource(R.string.block_ads),
                    subtitle = stringResource(R.string.block_ads_subtitle),
                    checked = blockAds,
                    onCheckedChange = {
                        blockAds = it
                        GalleryDlPreferences.setBrowserAdblock(context, it)
                        // The list is fetched as soon as it's wanted, not on the first page.
                        if (it) scope.launch { runCatching { AdBlockList.ensure(context) } }
                    },
                )
                if (blockAds) {
                    Spacer(Modifier.height(12.dp))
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
            }
        }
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
