package com.comfort.app.ui.main

import com.comfort.app.theme.AppBottomSheet
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.comfort.app.R
import com.comfort.app.data.Subscription
import com.comfort.app.data.SubscriptionChecks
import com.comfort.app.viewmodel.SubscriptionsViewModel
import com.comfort.app.viewmodel.rememberSheetViewModelStoreOwner
import kotlinx.coroutines.launch

// Settings > Subscriptions.

/** The watched channels and playlists: each one's last check, Check now, Pause/Resume, how often
 * it's checked, and Remove. Sources are added here from a link, or from a channel or playlist
 * link's download sheet (its Subscribe). */
@Composable
internal fun SubscriptionsSettingsScreen(onBack: () -> Unit, highlightKey: String? = null) {
    val owner = rememberSheetViewModelStoreOwner()
    val viewModel: SubscriptionsViewModel = androidx.lifecycle.viewmodel.compose.viewModel(viewModelStoreOwner = owner)
    val subscriptions by viewModel.subscriptions.collectAsState()
    val checking by viewModel.checking.collectAsState()
    var pendingRemove by remember { mutableStateOf<Subscription?>(null) }

    SettingsSubScaffold(
        title = stringResource(R.string.subscriptions_title),
        topicIcon = Icons.Outlined.Subscriptions,
        onBack = onBack,
        highlightKey = highlightKey,
    ) {
        item {
            AddSourceCard(viewModel)
            Spacer(Modifier.height(24.dp))
        }
        item {
            val list = subscriptions
            when {
                // Still reading the database: nothing rather than a flash of the empty state.
                list == null -> Unit
                list.isEmpty() -> SettingsSection(title = stringResource(R.string.subscriptions_how_section), icon = Icons.Outlined.Info) {
                    Text(
                        stringResource(R.string.subscriptions_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    SettingsSection(title = stringResource(R.string.subscriptions_sources_section), icon = Icons.Outlined.Subscriptions) {
                        Text(
                            stringResource(R.string.subscriptions_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    list.forEach { subscription ->
                        // Apart from the note above and from each other (they touched).
                        Spacer(Modifier.height(12.dp))
                        SubscriptionCard(
                            subscription = subscription,
                            checking = subscription.id in checking,
                            onCheckNow = { viewModel.checkNow(subscription.id) },
                            onTogglePaused = { viewModel.setPaused(subscription.id, !subscription.paused) },
                            onIntervalChange = { viewModel.setInterval(subscription.id, it) },
                            onDaysChange = { days, at -> viewModel.setDays(subscription.id, days, at) },
                            onRetryChange = { viewModel.setRetryFailed(subscription.id, it) },
                            onRemove = { pendingRemove = subscription },
                        )
                    }
                }
            }
        }
    }

    pendingRemove?.let { subscription ->
        ConfirmDeleteSheet(
            title = stringResource(R.string.remove_x, subscription.title),
            message = stringResource(R.string.subscriptions_remove_message),
            confirmLabel = stringResource(R.string.subscriptions_remove),
            onConfirm = {
                viewModel.remove(subscription.id)
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null },
        )
    }
}

/** A YouTube channel (youtube.com/@name, or just @name) or playlist link, typed or pasted, and
 * Subscribe: [SubscriptionsViewModel.add] looks it up and saves it. */
@Composable
private fun AddSourceCard(viewModel: SubscriptionsViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val adding by viewModel.adding.collectAsState()
    val error by viewModel.addError.collectAsState()
    var link by rememberSaveable { mutableStateOf("") }
    var backfill by rememberSaveable { mutableIntStateOf(0) }
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current
    val scope = rememberCoroutineScope()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val submit = {
        keyboard?.hide()
        viewModel.add(link, backfill) { message ->
            link = ""
            backfill = 0
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    SettingsSection(title = stringResource(R.string.subscriptions_add_section), icon = Icons.Outlined.AddLink) {
        OutlinedTextField(
            value = link,
            onValueChange = { link = it; viewModel.clearAddError() },
            placeholder = { Text(stringResource(R.string.subscriptions_add_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            enabled = !adding,
            isError = error != null,
            supportingText = error?.let { { Text(it) } },
            trailingIcon = {
                // Paste while empty, clear once there's something.
                if (link.isEmpty()) {
                    IconButton(onClick = {
                        scope.launch {
                            val clipData = clipboard.getClipEntry()?.clipData
                            if (clipData != null && clipData.itemCount > 0) {
                                clipData.getItemAt(0).coerceToText(context)?.toString()?.trim()?.let {
                                    link = it
                                    viewModel.clearAddError()
                                }
                            }
                        }
                    }, enabled = !adding) {
                        Icon(Icons.Outlined.ContentPaste, contentDescription = stringResource(R.string.paste))
                    }
                } else {
                    IconButton(onClick = { link = ""; viewModel.clearAddError() }, enabled = !adding) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.search_clear))
                    }
                }
            },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (link.isNotBlank()) submit() }),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        // "Also download the latest": the first check takes this many of the newest uploads.
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.subscriptions_backfill),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SubscriptionChecks.BACKFILL_CHOICES.forEach { n ->
                FilterChip(
                    selected = backfill == n,
                    onClick = { backfill = n },
                    enabled = !adding,
                    label = { Text(if (n == 0) stringResource(R.string.subscriptions_backfill_none) else n.toString()) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = submit,
            enabled = link.isNotBlank() && !adding,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = com.comfort.app.theme.ContinuousCapsuleShape,
        ) {
            if (adding) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp), color = LocalContentColor.current)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.subscriptions_checking))
            } else {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.subscribe))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubscriptionCard(
    subscription: Subscription,
    checking: Boolean,
    onCheckNow: () -> Unit,
    onTogglePaused: () -> Unit,
    onIntervalChange: (Int) -> Unit,
    onDaysChange: (weekdays: Int, checkAtMinute: Int?) -> Unit,
    onRetryChange: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    var pickingTime by remember { mutableStateOf(false) }
    if (pickingTime) {
        CheckTimeSheet(
            minutes = subscription.checkAtMinute ?: (8 * 60),
            onPicked = { onDaysChange(subscription.weekdays, it) },
            onDismiss = { pickingTime = false },
        )
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Subscriptions, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    if (subscription.thumbnail != null) {
                        AsyncImage(
                            model = subscription.thumbnail,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        subscription.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    SubscriptionStatus(subscription, checking)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.subscriptions_check_every),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            // Wrapping onto a second line rather than scrolling past the card's edge.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SubscriptionChecks.INTERVAL_CHOICES.forEach { hours ->
                    FilterChip(
                        selected = subscription.intervalHours == hours,
                        onClick = { onIntervalChange(hours) },
                        label = { Text(intervalLabel(hours), maxLines = 1) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            // On which days: none picked is every day.
            Text(
                stringResource(if (subscription.weekdays == 0) R.string.subscriptions_every_day else R.string.subscriptions_on_days),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            // The week in one row: seven even toggles that always fit the card.
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
                java.time.DayOfWeek.entries.forEach { day ->
                    val bit = SubscriptionChecks.dayBit(day)
                    val selected = subscription.weekdays and bit != 0
                    Surface(
                        selected = selected,
                        onClick = {
                            val next = subscription.weekdays xor bit
                            // Every day picked is the same as none: stored as 0.
                            onDaysChange(if (next == 0x7F) 0 else next, subscription.checkAtMinute)
                        },
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                day.getDisplayName(java.time.format.TextStyle.SHORT, locale),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
            // A time of day, for daily or longer.
            if (subscription.intervalHours >= 24) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.subscriptions_at_time),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val at = subscription.checkAtMinute
                    FilterChip(
                        selected = at != null,
                        onClick = { pickingTime = true },
                        leadingIcon = { Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        label = { Text(if (at == null) stringResource(R.string.subscriptions_any_time) else clockText(at)) },
                        trailingIcon = if (at == null) null else {
                            {
                                Icon(
                                    Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.subscriptions_any_time),
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                        .clickable { onDaysChange(subscription.weekdays, null) },
                                )
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.subscriptions_retry_failed), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.subscriptions_retry_failed_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val retryHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                Switch(
                    checked = subscription.retryFailed,
                    onCheckedChange = {
                        retryHaptics.performHapticFeedback(
                            if (it) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn
                            else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff,
                        )
                        onRetryChange(it)
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onCheckNow, enabled = !checking, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.subscriptions_check_now))
                }
                OutlinedButton(onClick = onTogglePaused, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                    Icon(
                        if (subscription.paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (subscription.paused) R.string.subscriptions_resume else R.string.subscriptions_pause))
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onRemove) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.remove_x_2, subscription.title),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/** "Checking…", the last check's error, or when it last worked — plus "Paused" when it is. */
@Composable
private fun SubscriptionStatus(subscription: Subscription, checking: Boolean) {
    val error = subscription.lastError
    val (text, isError) = when {
        checking -> stringResource(R.string.subscriptions_checking) to false
        error != null -> stringResource(R.string.subscriptions_last_error, error) to true
        subscription.lastCheckedAt != null -> stringResource(
            R.string.subscriptions_last_checked,
            DateUtils.getRelativeTimeSpanString(subscription.lastCheckedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
        ) to false
        else -> stringResource(R.string.subscriptions_not_checked) to false
    }
    val shown = if (subscription.paused && !checking) stringResource(R.string.subscriptions_paused_prefix, text) else text
    Text(
        shown,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

/** An interval's chip: "1 h" … "12 h", then Daily, Every 2 days, Weekly. */
@Composable
private fun intervalLabel(hours: Int): String = when (hours) {
    24 -> stringResource(R.string.subscriptions_daily)
    48 -> stringResource(R.string.subscriptions_every_2_days)
    168 -> stringResource(R.string.subscriptions_weekly)
    else -> stringResource(R.string.subscriptions_hours, hours)
}

/** [minutes] after midnight as the phone shows a time (24-hour or not). */
@Composable
private fun clockText(minutes: Int): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    val calendar = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, minutes / 60)
        set(java.util.Calendar.MINUTE, minutes % 60)
    }
    return android.text.format.DateFormat.getTimeFormat(context).format(calendar.time)
}

/** The source's check time, on the app's time wheels, as Settings' schedule window picks one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CheckTimeSheet(minutes: Int, onPicked: (Int) -> Unit, onDismiss: () -> Unit) {
    var pending by remember { mutableIntStateOf(minutes) }
    AppBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
            Text(
                stringResource(R.string.subscriptions_check_time),
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 4.dp),
            )
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TimeWheel(minutes = pending, onChange = { pending = it }, amPm = false)
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TimeWheelAmPm(minutes = pending, onChange = { pending = it })
                Spacer(Modifier.weight(1f))
                ConfirmCancelSplitButton(
                    label = stringResource(R.string.done),
                    icon = Icons.Outlined.Check,
                    onConfirm = { onPicked(pending); onDismiss() },
                    onCancel = onDismiss,
                    outlinedConfirm = false,
                )
            }
        }
    }
}
