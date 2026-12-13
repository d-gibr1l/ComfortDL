package com.comfort.app.ui.main

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.PrivateVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings › Library › Private: how many private downloads there are and the space they take, when
 * they lock again after leaving the app, screenshots while they're open, the Library's Private chip,
 * and new downloads being private by default. Nothing here shows a private download itself, so the
 * page doesn't ask for the phone's lock.
 */
@Composable
internal fun PrivateSettingsScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val viewModel: com.comfort.app.viewmodel.DownloadsViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val count by viewModel.privateCount.collectAsState()
    val lockAfter by PrivateVault.lockAfterSeconds.collectAsState()
    val blockScreenshots by PrivateVault.blockScreenshots.collectAsState()
    val chipAlways by PrivateVault.chipAlways.collectAsState()
    val byDefault by PrivateVault.byDefault.collectAsState()
    // The files in the app's private folder, added up off the main thread.
    val bytes by produceState(0L, count) {
        value = withContext(Dispatchers.IO) {
            PrivateVault.dir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }
    var warning by remember { mutableStateOf(false) }
    if (warning) {
        PrivateWarningDialog(
            onConfirm = {
                warning = false
                PrivateVault.setWarned(context)
                PrivateVault.setByDefault(context, true)
            },
            onDismiss = { warning = false },
        )
    }

    SettingsSubScaffold(title = stringResource(R.string.private_settings), topicIcon = Icons.Outlined.Lock, onBack = onBack) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (count == 0) stringResource(R.string.private_none_yet)
                            else pluralStringResource(R.plurals.private_downloads_count, count, count) +
                                " · " + android.text.format.Formatter.formatShortFileSize(context, bytes),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(R.string.private_warning_message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item {
            SettingsSection(title = stringResource(R.string.private_locking), icon = Icons.Outlined.LockClock) {
                ChoiceRow(
                    title = stringResource(R.string.private_lock_after),
                    subtitle = stringResource(R.string.private_lock_after_subtitle),
                    options = PrivateVault.LOCK_AFTER_CHOICES.map { seconds ->
                        seconds to stringResource(
                            when (seconds) {
                                0 -> R.string.lock_right_away
                                60 -> R.string.lock_after_1_min
                                else -> R.string.lock_after_5_min
                            },
                        )
                    },
                    selected = lockAfter,
                    onSelect = { PrivateVault.setLockAfterSeconds(context, it) },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.Screenshot,
                    title = stringResource(R.string.private_block_screenshots),
                    subtitle = stringResource(R.string.private_block_screenshots_subtitle),
                    checked = blockScreenshots,
                    onCheckedChange = { PrivateVault.setBlockScreenshots(context, it) },
                )
            }
        }
        item {
            SettingsSection(title = stringResource(R.string.private_in_the_app), icon = Icons.Outlined.VideoLibrary) {
                IconToggleRow(
                    icon = Icons.Outlined.Lock,
                    title = stringResource(R.string.private_chip_always),
                    subtitle = stringResource(R.string.private_chip_always_subtitle),
                    checked = chipAlways,
                    onCheckedChange = { PrivateVault.setChipAlways(context, it) },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.Download,
                    title = stringResource(R.string.private_by_default),
                    subtitle = stringResource(R.string.private_by_default_subtitle),
                    checked = byDefault,
                    onCheckedChange = { on ->
                        when {
                            !on -> PrivateVault.setByDefault(context, false)
                            // Nothing to keep them behind without a screen lock.
                            !PrivateVault.canLock(context) ->
                                Toast.makeText(context, context.getString(R.string.private_needs_screen_lock), Toast.LENGTH_LONG).show()
                            // The one-time note first, as for Configure's Private chip.
                            !PrivateVault.warned(context) -> warning = true
                            else -> PrivateVault.setByDefault(context, true)
                        }
                    },
                )
            }
        }
    }
}
