package com.comfort.app.ui.main

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    val wasUnlockedOnEnter = remember { PrivateVault.unlocked.value }
    DisposableEffect(Unit) {
        onDispose {
            if (!wasUnlockedOnEnter) PrivateVault.lock()
        }
    }
    val unlocked by PrivateVault.unlocked.collectAsState()
    val unlock = rememberPrivateUnlock()
    val lockAfter by PrivateVault.lockAfterSeconds.collectAsState()
    val blockScreenshots by PrivateVault.blockScreenshots.collectAsState()
    val hideAudioNotifications by PrivateVault.hideAudioNotifications.collectAsState()
    val chipAlways by PrivateVault.chipAlways.collectAsState()
    val byDefault by PrivateVault.byDefault.collectAsState()
    val hasCustomPin by PrivateVault.hasCustomPin.collectAsState()
    // Pin flow state: null (closed), "set_new", "set_confirm", "change_verify", "remove_verify".
    var pinFlow by remember { mutableStateOf<String?>(null) }
    var pendingNewPin by remember { mutableStateOf<String?>(null) }
    // Only walk the private folder and expose count/bytes once unlocked.
    val bytes by produceState(0L, count, unlocked) {
        value = if (!unlocked) 0L else withContext(Dispatchers.IO) {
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
    when (pinFlow) {
        "change_verify", "remove_verify" -> {
            val removing = pinFlow == "remove_verify"
            PrivatePinSheet(
                title = stringResource(R.string.private_pin_current_title),
                subtitle = stringResource(if (removing) R.string.private_pin_remove_subtitle else R.string.private_pin_change_subtitle),
                onSubmit = { entered ->
                    val ok = withContext(Dispatchers.Default) { PrivateVault.verifyCustomPin(context, entered) }
                    if (!ok) return@PrivatePinSheet formatPinError(context)
                    if (removing) {
                        PrivateVault.clearCustomPin(context)
                        pinFlow = null
                        Toast.makeText(context, context.getString(R.string.private_pin_removed), Toast.LENGTH_SHORT).show()
                    } else {
                        pendingNewPin = null
                        pinFlow = "set_new"
                    }
                    null
                },
                onDismiss = { pinFlow = null },
            )
        }
        "set_new" -> {
            PrivatePinSheet(
                title = stringResource(R.string.private_pin_set_title),
                subtitle = stringResource(R.string.private_pin_length_hint),
                onSubmit = { entered ->
                    pendingNewPin = entered
                    pinFlow = "set_confirm"
                    null
                },
                onDismiss = { pinFlow = null; pendingNewPin = null },
            )
        }
        "set_confirm" -> {
            PrivatePinSheet(
                title = stringResource(R.string.private_pin_confirm_title),
                subtitle = stringResource(R.string.private_pin_confirm_subtitle),
                onSubmit = { entered ->
                    if (entered != pendingNewPin) {
                        return@PrivatePinSheet context.getString(R.string.private_pin_mismatch)
                    }
                    withContext(Dispatchers.Default) { PrivateVault.setCustomPin(context, entered) }
                    pinFlow = null
                    pendingNewPin = null
                    Toast.makeText(context, context.getString(R.string.private_pin_saved), Toast.LENGTH_SHORT).show()
                    null
                },
                onDismiss = { pinFlow = null; pendingNewPin = null },
            )
        }
    }

    SettingsSubScaffold(title = stringResource(R.string.private_settings), topicIcon = Icons.Outlined.Lock, onBack = onBack) {
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable(enabled = !unlocked && PrivateVault.canLock(context)) { unlock {} },
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                !unlocked && PrivateVault.canLock(context) -> stringResource(R.string.storage_private_locked_badge) + " · " + stringResource(R.string.storage_private_locked)
                                count == 0 -> stringResource(R.string.private_none_yet)
                                else -> pluralStringResource(R.plurals.private_downloads_count, count, count) +
                                    " · " + android.text.format.Formatter.formatShortFileSize(context, bytes)
                            },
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            pendingNewPin = null
                            when {
                                hasCustomPin -> pinFlow = "change_verify"
                                PrivateVault.canLock(context) -> unlock { pinFlow = "set_new" }
                                else -> pinFlow = "set_new"
                            }
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(if (hasCustomPin) R.string.private_pin_change else R.string.private_pin_set),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(if (hasCustomPin) R.string.private_pin_active_subtitle else R.string.private_pin_inactive_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (hasCustomPin) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { pinFlow = "remove_verify" }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.LockOpen, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.private_pin_remove),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                stringResource(R.string.private_pin_remove_row_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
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
                    onSelect = { chosen ->
                        if (PrivateVault.canLock(context)) unlock { PrivateVault.setLockAfterSeconds(context, chosen) }
                        else PrivateVault.setLockAfterSeconds(context, chosen)
                    },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.Screenshot,
                    title = stringResource(R.string.private_block_screenshots),
                    subtitle = stringResource(R.string.private_block_screenshots_subtitle),
                    checked = blockScreenshots,
                    onCheckedChange = { enabled ->
                        if (PrivateVault.canLock(context)) unlock { PrivateVault.setBlockScreenshots(context, enabled) }
                        else PrivateVault.setBlockScreenshots(context, enabled)
                    },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.VisibilityOff,
                    title = stringResource(R.string.private_hide_audio_notifications),
                    subtitle = stringResource(R.string.private_hide_audio_notifications_subtitle),
                    checked = hideAudioNotifications,
                    onCheckedChange = { enabled ->
                        if (PrivateVault.canLock(context)) unlock { PrivateVault.setHideAudioNotifications(context, enabled) }
                        else PrivateVault.setHideAudioNotifications(context, enabled)
                    },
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
