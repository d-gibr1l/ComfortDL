package com.comfort.app.ui.main

import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.AutoBackupSettings
import com.comfort.app.data.BackupRestore
import com.comfort.app.worker.AutoBackupWorker
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Settings > Backup & restore.

/** Saves the settings, cookies and Library history to a file, and restores them from one. */
@Composable
internal fun BackupSettingsScreen(onBack: () -> Unit, highlightKey: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeSettings by remember { mutableStateOf(true) }
    var includeHistory by remember { mutableStateOf(true) }
    var includeSubscriptions by remember { mutableStateOf(true) }
    // Off by default: cookies are logins, and a backup file is easy to share by mistake.
    var includeCookies by remember { mutableStateOf(false) }
    // The last result, shown under the buttons.
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // A backup picked to restore, waiting for the user to choose what to take from it.
    var pending by remember { mutableStateOf<BackupRestore.Backup?>(null) }
    // Settings were restored: the app restarts to use them.
    var askRestart by remember { mutableStateOf(false) }

    // Scheduled automatic backups (#50)
    var autoConfig by remember { mutableStateOf(AutoBackupSettings.load(context)) }
    var autoRunning by remember { mutableStateOf(false) }
    var enableAfterFolderPick by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            enableAfterFolderPick = false
            return@rememberLauncherForActivityResult
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
        AutoBackupSettings.setFolderUri(context, uri.toString())
        if (enableAfterFolderPick) {
            AutoBackupSettings.setEnabled(context, true)
            enableAfterFolderPick = false
        }
        autoConfig = AutoBackupSettings.load(context)
        AutoBackupWorker.syncSchedule(context, replace = true)
    }

    val res = context.resources
    fun describe(c: BackupRestore.Contents): String = listOfNotNull(
        res.getQuantityString(R.plurals.backup_settings_count, c.settings, c.settings).takeIf { c.settings > 0 },
        res.getString(R.string.backup_cookies_included).takeIf { c.hasCookies },
        res.getQuantityString(R.plurals.backup_history_count, c.history, c.history).takeIf { c.history > 0 },
        res.getQuantityString(R.plurals.backup_subscriptions_count, c.subscriptions, c.subscriptions).takeIf { c.subscriptions > 0 },
    ).joinToString(", ").ifEmpty { res.getString(R.string.backup_nothing) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            message = runCatching {
                val saved = BackupRestore.export(context, uri, BackupRestore.Parts(includeSettings, includeCookies, includeHistory, includeSubscriptions))
                res.getString(R.string.backup_saved, describe(saved))
            }.getOrElse { res.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) }
            busy = false
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            runCatching { BackupRestore.read(context, uri) }
                .onSuccess { pending = it; message = null }
                .onFailure { message = res.getString(R.string.restore_not_backup) }
            busy = false
        }
    }

    SettingsSubScaffold(
        title = stringResource(R.string.backup_title),
        topicIcon = Icons.Outlined.SettingsBackupRestore,
        onBack = onBack,
        highlightKey = highlightKey,
    ) {
        item {
            SettingsSection(title = stringResource(R.string.backup_section), icon = Icons.Outlined.Backup) {
                IconToggleRow(
                    icon = Icons.Outlined.Tune,
                    title = stringResource(R.string.backup_part_settings),
                    subtitle = stringResource(R.string.backup_part_settings_subtitle),
                    checked = includeSettings,
                    onCheckedChange = { includeSettings = it },
                )
                Spacer(Modifier.height(16.dp))
                IconToggleRow(
                    icon = Icons.Outlined.PhotoLibrary,
                    title = stringResource(R.string.backup_part_history),
                    subtitle = stringResource(R.string.backup_part_history_subtitle),
                    checked = includeHistory,
                    onCheckedChange = { includeHistory = it },
                )
                Spacer(Modifier.height(16.dp))
                IconToggleRow(
                    icon = Icons.Outlined.Subscriptions,
                    title = stringResource(R.string.backup_part_subscriptions),
                    subtitle = stringResource(R.string.backup_part_subscriptions_subtitle),
                    checked = includeSubscriptions,
                    onCheckedChange = { includeSubscriptions = it },
                )
                Spacer(Modifier.height(16.dp))
                IconToggleRow(
                    icon = Icons.Outlined.Lock,
                    title = stringResource(R.string.backup_part_cookies),
                    subtitle = stringResource(R.string.backup_part_cookies_subtitle),
                    checked = includeCookies,
                    onCheckedChange = { includeCookies = it },
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        exportLauncher.launch("comfort-backup-$date.json")
                    },
                    enabled = !busy && (includeSettings || includeHistory || includeSubscriptions || includeCookies),
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Icon(Icons.Outlined.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.backup_action))
                }
            }
        }

        item {
            SettingsSection(title = stringResource(R.string.auto_backup_section), icon = Icons.Outlined.Schedule) {
                IconToggleRow(
                    icon = Icons.Outlined.Schedule,
                    title = stringResource(R.string.auto_backup_toggle_title),
                    subtitle = stringResource(R.string.auto_backup_subtitle),
                    checked = autoConfig.enabled,
                    onCheckedChange = { on ->
                        if (on && autoConfig.folderUri.isNullOrBlank()) {
                            enableAfterFolderPick = true
                            folderPicker.launch(null)
                        } else {
                            AutoBackupSettings.setEnabled(context, on)
                            autoConfig = AutoBackupSettings.load(context)
                            AutoBackupWorker.syncSchedule(context, replace = true)
                        }
                    },
                )

                ToggleReveal(autoConfig.enabled) {
                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(16.dp))

                    val folderName = remember(autoConfig.folderUri) {
                        AutoBackupSettings.friendlyFolderName(autoConfig.folderUri)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.auto_backup_folder),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                folderName ?: stringResource(R.string.auto_backup_no_folder),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (folderName == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = { folderPicker.launch(null) }, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                            Text(stringResource(if (folderName == null) R.string.auto_backup_choose_folder else R.string.auto_backup_change_folder))
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    ChoiceRow(
                        title = stringResource(R.string.auto_backup_frequency),
                        subtitle = stringResource(R.string.auto_backup_frequency_subtitle),
                        options = listOf(
                            1 to stringResource(R.string.auto_backup_daily),
                            7 to stringResource(R.string.auto_backup_weekly),
                            14 to stringResource(R.string.auto_backup_biweekly),
                            30 to stringResource(R.string.auto_backup_monthly),
                        ),
                        selected = autoConfig.intervalDays,
                        onSelect = { days ->
                            AutoBackupSettings.setIntervalDays(context, days)
                            autoConfig = AutoBackupSettings.load(context)
                            AutoBackupWorker.syncSchedule(context, replace = true)
                        },
                    )

                    Spacer(Modifier.height(16.dp))
                    ChoiceRow(
                        title = stringResource(R.string.auto_backup_keep_last),
                        subtitle = stringResource(R.string.auto_backup_keep_last_subtitle),
                        options = listOf(
                            3 to "3",
                            5 to "5",
                            10 to "10",
                            0 to stringResource(R.string.auto_backup_keep_all),
                        ),
                        selected = autoConfig.keepCount,
                        onSelect = { keep ->
                            AutoBackupSettings.setKeepCount(context, keep)
                            autoConfig = AutoBackupSettings.load(context)
                        },
                    )

                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.auto_backup_include),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    fun updateAutoParts(
                        settings: Boolean = autoConfig.includeSettings,
                        history: Boolean = autoConfig.includeHistory,
                        subscriptions: Boolean = autoConfig.includeSubscriptions,
                        cookies: Boolean = autoConfig.includeCookies,
                    ) {
                        AutoBackupSettings.setParts(context, settings, history, subscriptions, cookies)
                        autoConfig = AutoBackupSettings.load(context)
                        AutoBackupWorker.syncSchedule(context, replace = false)
                    }
                    RestoreChoice(stringResource(R.string.backup_part_settings), autoConfig.includeSettings) {
                        updateAutoParts(settings = it)
                    }
                    RestoreChoice(stringResource(R.string.backup_part_history), autoConfig.includeHistory) {
                        updateAutoParts(history = it)
                    }
                    RestoreChoice(stringResource(R.string.backup_part_subscriptions), autoConfig.includeSubscriptions) {
                        updateAutoParts(subscriptions = it)
                    }
                    RestoreChoice(stringResource(R.string.backup_part_cookies), autoConfig.includeCookies) {
                        updateAutoParts(cookies = it)
                    }

                    if (autoConfig.lastRunMs > 0L) {
                        Spacer(Modifier.height(10.dp))
                        val whenText = remember(autoConfig.lastRunMs) {
                            DateUtils.getRelativeDateTimeString(
                                context,
                                autoConfig.lastRunMs,
                                DateUtils.MINUTE_IN_MILLIS,
                                DateUtils.WEEK_IN_MILLIS,
                                0,
                            ).toString()
                        }
                        Text(
                            stringResource(R.string.auto_backup_last_run, whenText, autoConfig.lastStatus.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (autoConfig.lastOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    FilledTonalButton(
                        onClick = {
                            if (autoRunning) return@FilledTonalButton
                            autoRunning = true
                            scope.launch {
                                val outcome = AutoBackupWorker.runBackup(context)
                                autoConfig = AutoBackupSettings.load(context)
                                message = outcome.message
                                autoRunning = false
                            }
                        },
                        enabled = !autoRunning && !busy && !autoConfig.folderUri.isNullOrBlank() && autoConfig.hasAnyPart,
                        modifier = Modifier.fillMaxWidth(),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        if (autoRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.auto_backup_run_now))
                        }
                    }
                }
            }
        }

        item {
            SettingsSection(title = stringResource(R.string.restore_section), icon = Icons.Outlined.Restore) {
                Text(
                    stringResource(R.string.restore_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.restore_action))
                }
            }
        }

        item {
            message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
    }

    pending?.let { backup ->
        val contents = backup.contents
        var takeSettings by remember(backup) { mutableStateOf(contents.settings > 0) }
        var takeHistory by remember(backup) { mutableStateOf(contents.history > 0) }
        var takeSubscriptions by remember(backup) { mutableStateOf(contents.subscriptions > 0) }
        var takeCookies by remember(backup) { mutableStateOf(contents.hasCookies) }
        com.comfort.app.theme.SoftActionDialog(
            onDismissRequest = { pending = null },
            title = stringResource(R.string.restore_dialog_title),
            icon = Icons.Outlined.Restore,
            dismissLabel = stringResource(R.string.action_cancel),
            confirmLabel = stringResource(R.string.restore_confirm),
            confirmEnabled = takeSettings || takeHistory || takeSubscriptions || takeCookies,
            onConfirm = {
                pending = null
                busy = true
                scope.launch {
                    message = runCatching {
                        val restored = BackupRestore.restore(context, backup, BackupRestore.Parts(takeSettings, takeCookies, takeHistory, takeSubscriptions))
                        if (restored.settings > 0) askRestart = true
                        res.getString(R.string.restore_done, describe(restored))
                    }.getOrElse { res.getString(R.string.restore_failed, it.message ?: it.javaClass.simpleName) }
                    busy = false
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.restore_dialog_contains, describe(contents)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = com.comfort.app.theme.ContinuousRoundedRectShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
                        if (contents.settings > 0) RestoreChoice(stringResource(R.string.backup_part_settings), takeSettings) { takeSettings = it }
                        if (contents.history > 0) RestoreChoice(stringResource(R.string.backup_part_history), takeHistory) { takeHistory = it }
                        if (contents.subscriptions > 0) RestoreChoice(stringResource(R.string.backup_part_subscriptions), takeSubscriptions) { takeSubscriptions = it }
                        if (contents.hasCookies) RestoreChoice(stringResource(R.string.backup_part_cookies), takeCookies) { takeCookies = it }
                    }
                }
            }
        }
    }

    if (askRestart) {
        com.comfort.app.theme.SoftActionDialog(
            onDismissRequest = { askRestart = false },
            title = stringResource(R.string.restore_restart_title),
            icon = Icons.Outlined.Refresh,
            dismissLabel = stringResource(R.string.restore_restart_later),
            confirmLabel = stringResource(R.string.restore_restart_now),
            onConfirm = {
                // A fresh start, so every screen reads the restored settings.
                val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                if (launch?.component != null) {
                    context.startActivity(Intent.makeRestartActivityTask(launch.component))
                    Runtime.getRuntime().exit(0)
                }
            },
        ) {
            Text(
                stringResource(R.string.restore_restart_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RestoreChoice(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
