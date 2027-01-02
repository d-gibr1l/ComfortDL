package com.comfort.app.ui.main

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import compose.icons.FeatherIcons
import compose.icons.feathericons.Instagram
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.data.EngineUpdateChannel
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.util.AppUpdater
import com.comfort.app.util.EngineUpdater
import com.comfort.app.theme.PillShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import kotlinx.coroutines.launch

// Settings > Updates and About: app and engine updates, version and credits.

/** The app's own update check plus the download engines' (yt-dlp, gallery-dl, Instaloader) —
 * moved out of About into their own page so updating isn't buried under version info and credits. */
@Composable
internal fun UpdatesSettingsScreen(onBack: () -> Unit, highlightKey: String? = null) {
    // An engine's own page (EngineScreen), over this one: opened from its row, back the same way
    // as a Settings page. By name, so it survives a configuration change.
    var openEngine by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val engineBack = rememberBackRevealState(enabled = openEngine != null) { openEngine = null }
    val open: (com.comfort.app.data.DownloadEngine) -> Unit = { engine -> engineBack.animateEnter { openEngine = engine.name } }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().predictiveBackBehind(engineBack, active = openEngine != null)) {
            SettingsSubScaffold(title = stringResource(R.string.updates_and_engines), topicIcon = Icons.Outlined.Update, onBack = onBack, highlightKey = highlightKey) {
                item {
                    EngineChoiceSection(onOpen = open)
                }
                item {
                    SitesSection()
                }
                item {
                    AppUpdateSection()
                }
                item {
                    EnginesSection(onOpen = open)
                }
            }
        }
        openEngine?.let { name -> com.comfort.app.data.DownloadEngine.entries.firstOrNull { it.name == name } }?.let { engine ->
            Box(Modifier.fillMaxSize().predictiveBackReveal(engineBack)) {
                EngineScreen(engine, onBack = { engineBack.animateBack() })
            }
        }
    }
}

/** One engine's own page: what it downloads, its version and updates, and its update channel. */
@Composable
private fun EngineScreen(engine: com.comfort.app.data.DownloadEngine, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val info = when (engine) {
        com.comfort.app.data.DownloadEngine.YT_DLP -> EngineUpdater.YT_DLP
        com.comfort.app.data.DownloadEngine.INSTALOADER -> EngineUpdater.INSTALOADER
        else -> EngineUpdater.GALLERY_DL
    }
    val updates = updatesViewModel()
    val statuses by updates.engineStatuses.collectAsState()
    val updatingEngines by updates.updatingEngines.collectAsState()
    val checking by updates.checkingEngines.collectAsState()
    val errorText by updates.engineError.collectAsState()
    var channel by remember {
        mutableStateOf(
            when (info) {
                EngineUpdater.YT_DLP -> GalleryDlPreferences.getYtDlpUpdateChannel(context)
                EngineUpdater.INSTALOADER -> GalleryDlPreferences.getInstaloaderUpdateChannel(context)
                else -> GalleryDlPreferences.getGalleryDlUpdateChannel(context)
            },
        )
    }
    fun setChannel(newChannel: EngineUpdateChannel) {
        channel = newChannel
        when (info) {
            EngineUpdater.YT_DLP -> GalleryDlPreferences.setYtDlpUpdateChannel(context, newChannel)
            EngineUpdater.INSTALOADER -> GalleryDlPreferences.setInstaloaderUpdateChannel(context, newChannel)
            else -> GalleryDlPreferences.setGalleryDlUpdateChannel(context, newChannel)
        }
        // The check reads the channel itself: Stable to Nightly needs one against it.
        updates.checkEngines()
    }
    // Custom: its fields show at once; the channel only changes once a fork is confirmed.
    var showFork by remember { mutableStateOf(channel == EngineUpdateChannel.CUSTOM) }
    var fork by remember { mutableStateOf(EngineUpdater.forkOf(context, info)) }
    SettingsSubScaffold(title = engineLabel(engine), topicIcon = engineIcon(engine), onBack = onBack) {
        item {
            Text(
                engineRole(engine),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
        item {
            SettingsSection(title = stringResource(R.string.engine_version_updates), icon = Icons.Outlined.SystemUpdateAlt) {
                val status = statuses?.firstOrNull { it.engine == info }
                if (status == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.checking_for_updates), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    EngineCard(
                        status = status,
                        channel = if (showFork) EngineUpdateChannel.CUSTOM else channel,
                        onChannelChange = { newChannel ->
                            if (newChannel == EngineUpdateChannel.CUSTOM) {
                                showFork = true
                            } else {
                                showFork = false
                                setChannel(newChannel)
                            }
                        },
                        updating = info.packageDirName in updatingEngines,
                        onUpdate = { updates.updateEngine(status) },
                        // A fork's build is named after it on any channel (still installed after
                        // switching back, until Stable's version replaces it).
                        fork = fork,
                    )
                }
                if (showFork) {
                    Spacer(Modifier.height(12.dp))
                    ForkFields(
                        info = info,
                        onUse = { chosen ->
                            fork = chosen
                            setChannel(EngineUpdateChannel.CUSTOM)
                        },
                        onStable = {
                            showFork = false
                            setChannel(EngineUpdateChannel.STABLE)
                        },
                    )
                }
                if (errorText != null) {
                    Spacer(Modifier.height(10.dp))
                    SettingsErrorBanner(errorText.orEmpty())
                }
                Spacer(Modifier.height(14.dp))
                OutlinedButton(onClick = { updates.checkEngines() }, enabled = !checking, modifier = Modifier.fillMaxWidth(), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                    if (checking) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.check_for_updates))
                    }
                }
            }
        }
        item {
            SettingsSection(title = stringResource(R.string.ig_user_agent), icon = Icons.Outlined.Badge) {
                EngineUserAgentSetting(engine)
            }
        }
        // Moved here from Settings › Advanced: each engine's own, on its page. Instaloader takes
        // none (it runs as a library), so its page has no such section.
        if (engine != com.comfort.app.data.DownloadEngine.INSTALOADER) {
            item {
                SettingsSection(title = stringResource(R.string.extra_arguments), icon = Icons.Outlined.Terminal) {
                    EngineExtraArgs(engine)
                }
            }
        }
    }
}

/** Which engines may run, and the order they try a link more than one of them can download
 * (EngineChoice; read by DownloadWorker's plan and the preview listing). Turning off gallery-dl or
 * yt-dlp asks first, since it stops whole kinds of links; at least one engine always stays on. */
@Composable
private fun EngineChoiceSection(onOpen: (com.comfort.app.data.DownloadEngine) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var choice by remember { mutableStateOf(com.comfort.app.worker.EngineChoice.load(context)) }
    var confirmOff by remember { mutableStateOf<com.comfort.app.data.DownloadEngine?>(null) }
    // Same toggle feel as every other Settings switch (IconToggleRow); a tick on each reorder.
    val haptics = LocalHapticFeedback.current

    fun setOn(engine: com.comfort.app.data.DownloadEngine, on: Boolean) {
        GalleryDlPreferences.setEngineEnabled(context, engine, on)
        com.comfort.app.util.PythonRuntime.onEngineEnabledChanged(context, engine, on)
        choice = com.comfort.app.worker.EngineChoice.load(context)
    }

    fun move(index: Int, by: Int) {
        val order = choice.order.filter { it in com.comfort.app.worker.EngineChoice.REORDERABLE }.toMutableList()
        val target = index + by
        if (index !in order.indices || target !in order.indices) return
        order[index] = order[target].also { order[target] = order[index] }
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        GalleryDlPreferences.setEngineOrder(context, order.map { it.name })
        choice = com.comfort.app.worker.EngineChoice.load(context)
    }

    SettingsSection(title = stringResource(R.string.which_engines_run), icon = Icons.Outlined.Tune) {
        Text(
            stringResource(R.string.turn_engines_on_or_off_and),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        val reorderable = choice.order.filter { it in com.comfort.app.worker.EngineChoice.REORDERABLE }
        reorderable.forEachIndexed { index, engine ->
            val on = choice.isOn(engine)
            EngineChoiceCard(
                engine = engine,
                number = index + 1,
                on = on,
                subtitle = if (on) engineRole(engine) else stringResource(R.string.off_never_runs_or_updates),
                onOpen = { onOpen(engine) },
                onToggle = { turnOn ->
                    haptics.performHapticFeedback(if (turnOn) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                    when {
                        turnOn -> setOn(engine, true)
                        choice.enabled.size <= 1 -> {
                            haptics.performHapticFeedback(HapticFeedbackType.Reject)
                            android.widget.Toast.makeText(context, context.getString(R.string.keep_at_least_one_engine_on), android.widget.Toast.LENGTH_SHORT).show()
                        }
                        else -> confirmOff = engine
                    }
                },
                onUp = { move(index, -1) }.takeIf { index > 0 },
                onDown = { move(index, +1) }.takeIf { index < reorderable.lastIndex },
                movable = true,
            )
            Spacer(Modifier.height(8.dp))
        }

        // Instaloader isn't in the order: it only takes Instagram links, and always goes first there.
        val instaloader = com.comfort.app.data.DownloadEngine.INSTALOADER
        val instaloaderOn = choice.isOn(instaloader)
        EngineChoiceCard(
            engine = instaloader,
            number = null,
            on = instaloaderOn,
            subtitle = if (instaloaderOn) stringResource(R.string.instagram_posts_reels_and_carousels_always) else stringResource(R.string.off_instagram_goes_to_gallery_dl),
            onOpen = { onOpen(instaloader) },
            onToggle = { turnOn ->
                haptics.performHapticFeedback(if (turnOn) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                if (!turnOn && choice.enabled.size <= 1) {
                    haptics.performHapticFeedback(HapticFeedbackType.Reject)
                    android.widget.Toast.makeText(context, context.getString(R.string.keep_at_least_one_engine_on), android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    setOn(instaloader, turnOn)
                }
            },
            onUp = null,
            onDown = null,
            movable = false,
        )

        Spacer(Modifier.height(8.dp))
        InstagramBrowserEngineCard()
    }

    confirmOff?.let { engine ->
        ConfirmDeleteSheet(
            title = stringResource(R.string.turn_off_x, engineLabel(engine)),
            message = if (engine == com.comfort.app.data.DownloadEngine.YT_DLP) {
                stringResource(R.string.youtube_spotify_and_every_video_download)
            } else {
                stringResource(R.string.image_galleries_pixiv_twitter_x_pictures)
            },
            confirmLabel = stringResource(R.string.turn_off),
            onConfirm = {
                setOn(engine, false)
                confirmOff = null
            },
            onDismiss = { confirmOff = null },
        )
    }
}

/** The user agent [engine] sends: its own, the phone's browser's or the user's. Instagram's
 * defaults to the phone's browser (the one the in-app sign-in used, so the cookies and the requests
 * come from one device); yt-dlp's and gallery-dl's to their own (yt-dlp's impersonation keeps it
 * matched to its connection). */
@Composable
private fun EngineUserAgentSetting(engine: com.comfort.app.data.DownloadEngine) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val instagram = engine == com.comfort.app.data.DownloadEngine.INSTALOADER
    var mode by remember { mutableStateOf(GalleryDlPreferences.getUserAgentMode(context, engine)) }
    var saved by remember { mutableStateOf(GalleryDlPreferences.getUserAgentCustom(context, engine)) }
    var custom by remember { mutableStateOf(saved) }
    val haptics = LocalHapticFeedback.current
    Text(
        if (instagram) stringResource(R.string.ig_user_agent_about) else stringResource(R.string.ua_about_engine, engineLabel(engine)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // A --user-agent in the extra arguments comes later on the command line, so it wins: say so,
    // or this choice looks like it does nothing (an old Chrome/120 one sat in "Both" unnoticed).
    if (!instagram) {
        val own = GalleryDlPreferences.getExtraArgsFor(context, engine)
        val inArgs = Regex("""(^|\s)--user-agent(\s|=)""")
        if (inArgs.containsMatchIn(own)) {
            Spacer(Modifier.height(8.dp))
            SettingsErrorBanner(stringResource(R.string.ua_overridden))
        }
    }
    Spacer(Modifier.height(10.dp))
    val own = "DEFAULT" to if (instagram) stringResource(R.string.ig_user_agent_instaloader) else stringResource(R.string.ua_default)
    val match = "MATCH" to stringResource(R.string.ig_user_agent_match)
    // One segmented control on a track of its own, so every choice shows (on the card's colour the
    // unselected ones vanished). The highlight is a single pill behind them that glides to the one
    // picked.
    val options = (if (instagram) listOf(match, own) else listOf(own, match)).plus("CUSTOM" to stringResource(R.string.custom))
    val selectedIndex = options.indexOfFirst { it.first == mode }.coerceAtLeast(0)
    Surface(shape = PillShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(modifier = Modifier.padding(4.dp)) {
            val gap = 4.dp
            val segment = (maxWidth - gap * (options.size - 1)) / options.size
            val slide by androidx.compose.animation.core.animateDpAsState(
                targetValue = (segment + gap) * selectedIndex,
                animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 500f),
                label = "userAgentHighlight",
            )
            // As tall as the row, one segment wide, slid to the picked one.
            Box(
                Modifier
                    .matchParentSize()
                    .wrapContentWidth(Alignment.Start)
                    .offset(x = slide)
                    .width(segment)
                    .clip(PillShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                options.forEachIndexed { index, (value, label) ->
                    val selected = index == selectedIndex
                    val textColor by androidx.compose.animation.animateColorAsState(
                        if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        label = "userAgentLabel",
                    )
                    Box(
                        // Clipped first: the press highlight follows the pill, not a rectangle.
                        modifier = Modifier.weight(1f).clip(PillShape).selectable(selected = selected, role = Role.RadioButton, onClick = {
                            if (!selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            mode = value
                            GalleryDlPreferences.setUserAgent(context, engine, value, saved)
                        }).padding(horizontal = 6.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                            fontWeight = FontWeight.SemiBold,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = textColor,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    if (mode == "CUSTOM") {
        OutlinedTextField(
            value = custom,
            onValueChange = { custom = it.replace("\n", " ") },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.ig_user_agent)) },
            placeholder = { Text("Mozilla/5.0 (Linux; Android 16; …)") },
            shape = MaterialTheme.shapes.medium,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                saved = custom.trim(); custom = saved
                GalleryDlPreferences.setUserAgent(context, engine, "CUSTOM", saved)
            },
            enabled = custom.trim() != saved && custom.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
            shape = com.comfort.app.theme.ContinuousCapsuleShape,
        ) { Text(stringResource(R.string.action_save)) }
    } else {
        // What's sent now, so it can be checked (or copied into Custom).
        val sent = remember(mode) { GalleryDlPreferences.userAgent(context, engine) }
        val shown = sent.ifEmpty {
            if (instagram) "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/… Safari/537.36"
            // Comfort's browser's goes only with a site's saved cookies (GalleryDlPreferences.userAgent).
            else if (mode == "MATCH") stringResource(R.string.ua_match_shown, engineLabel(engine))
            else stringResource(R.string.ua_default_shown, engineLabel(engine))
        }
        // What's sent, in a box of its own, with a copy button (into Custom, or to compare).
        val clipboard = androidx.compose.ui.platform.LocalClipboard.current
        val scope = rememberCoroutineScope()
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ua_sent_as), style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        shown,
                        style = if (sent.isEmpty() && !instagram) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (sent.isNotEmpty()) {
                    IconButton(onClick = {
                        scope.launch {
                            clipboard.setClipEntry(
                                androidx.compose.ui.platform.ClipEntry(
                                    android.content.ClipData.newPlainText(context.getString(R.string.ua_sent_as), sent),
                                ),
                            )
                        }
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy), modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/** An engine's Custom channel: a GitHub or Codeberg repository and a branch. Using one asks first:
 * its code runs inside Comfort, with the cookies and logins, and nothing checks it. */
@Composable
private fun ForkFields(info: EngineUpdater.EngineInfo, onUse: (EngineUpdater.Fork) -> Unit, onStable: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var repo by remember { mutableStateOf(GalleryDlPreferences.getEngineFork(context, info.packageDirName)) }
    var branch by remember { mutableStateOf(GalleryDlPreferences.getEngineForkBranch(context, info.packageDirName)) }
    var confirm by remember { mutableStateOf<EngineUpdater.Fork?>(null) }
    val parsed = EngineUpdater.parseFork(repo)
    val invalid = repo.isNotBlank() && parsed == null
    OutlinedTextField(
        value = repo,
        onValueChange = { repo = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.fork_repository)) },
        placeholder = { Text("github.com/owner/repo") },
        singleLine = true,
        isError = invalid,
        supportingText = { if (invalid) Text(stringResource(R.string.fork_repository_invalid)) },
        shape = MaterialTheme.shapes.medium,
    )
    OutlinedTextField(
        value = branch,
        onValueChange = { branch = it.trim() },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.fork_branch)) },
        placeholder = { Text(stringResource(R.string.fork_branch_default)) },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = onStable, modifier = Modifier.weight(1f), shape = com.comfort.app.theme.ContinuousCapsuleShape) { Text(stringResource(R.string.fork_back_to_stable)) }
        Button(onClick = { confirm = parsed }, enabled = parsed != null, modifier = Modifier.weight(1f), shape = com.comfort.app.theme.ContinuousCapsuleShape) { Text(stringResource(R.string.fork_use)) }
    }
    confirm?.let { chosen ->
        ConfirmDeleteSheet(
            title = stringResource(R.string.fork_warning_title, chosen.label),
            message = stringResource(R.string.fork_warning_message),
            confirmLabel = stringResource(R.string.fork_use),
            onConfirm = {
                GalleryDlPreferences.setEngineFork(context, info.packageDirName, chosen.address, branch)
                confirm = null
                onUse(chosen)
            },
            onDismiss = { confirm = null },
        )
    }
}

/** One engine in "Which engines run": a card of its own, tapped for its page (version, updates,
 * extra arguments). On top its place in the order, icon, name, what it does and its switch; below,
 * its move buttons (yt-dlp and gallery-dl) and a button naming what the page holds, so it reads as
 * something that opens. [onUp]/[onDown] null: it can't move that way. */
@Composable
private fun EngineChoiceCard(
    engine: com.comfort.app.data.DownloadEngine,
    number: Int?,
    on: Boolean,
    subtitle: String,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onUp: (() -> Unit)?,
    onDown: (() -> Unit)?,
    movable: Boolean,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(engineIcon(engine), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(engineLabel(engine), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = on,
                    modifier = Modifier.semantics { contentDescription = context.getString(R.string.x_engine, engineLabel(engine)) },
                    onCheckedChange = onToggle,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                if (movable) {
                    // Its place in the order, then the buttons that change it.
                    Surface(shape = androidx.compose.foundation.shape.CircleShape, color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Text(
                            "${number ?: ""}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    FilledTonalIconButton(onClick = { onUp?.invoke() }, enabled = onUp != null, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = stringResource(R.string.move_x_up, engineLabel(engine)))
                    }
                    FilledTonalIconButton(onClick = { onDown?.invoke() }, enabled = onDown != null, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = stringResource(R.string.move_x_down, engineLabel(engine)))
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onOpen, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                    Text(stringResource(R.string.engine_updates_and_settings))
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** Passive background-browser Instagram extractor card on the Updates & engines page (moved here
 * from Browser settings so every download engine/route lives together). */
@Composable
private fun InstagramBrowserEngineCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var routeInstagram by remember { mutableStateOf(GalleryDlPreferences.isBrowserRouteInstagram(context)) }
    var igConfig by remember { mutableStateOf<com.comfort.app.util.InstagramExtractorConfig.Config?>(null) }
    var igUpdating by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        igConfig = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.comfort.app.util.InstagramExtractorConfig.current(context)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.browser_route_instagram),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.browser_route_instagram_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = routeInstagram,
                    onCheckedChange = { enabled ->
                        haptics.performHapticFeedback(if (enabled) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                        routeInstagram = enabled
                        GalleryDlPreferences.setBrowserRouteInstagram(context, enabled)
                    },
                )
            }
            if (routeInstagram) {
                val cfg = igConfig
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = when {
                            cfg == null -> "Config: …"
                            cfg.isRemote -> "Config: Remote v${cfg.version}"
                            else -> "Config: Built-in v${cfg.version}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (cfg?.isRemote == true) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    igConfig = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        com.comfort.app.util.InstagramExtractorConfig.resetToBuiltIn(context)
                                        com.comfort.app.util.InstagramExtractorConfig.current(context)
                                    }
                                    android.widget.Toast.makeText(context, "Reset to built-in config", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !igUpdating,
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Text("Reset")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            igUpdating = true
                            scope.launch {
                                val (res, updatedCfg) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    val r = com.comfort.app.util.InstagramExtractorConfig.ensureFresh(context, force = true)
                                    r to com.comfort.app.util.InstagramExtractorConfig.current(context)
                                }
                                igConfig = updatedCfg
                                igUpdating = false
                                val msg = when (res) {
                                    is com.comfort.app.util.InstagramExtractorConfig.UpdateResult.Updated -> "Updated to v${res.version}"
                                    is com.comfort.app.util.InstagramExtractorConfig.UpdateResult.UpToDate -> "Already up to date (v${res.version})"
                                    is com.comfort.app.util.InstagramExtractorConfig.UpdateResult.Failed -> "Update failed: ${res.message}"
                                }
                                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !igUpdating,
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Text(if (igUpdating) "Updating…" else "Update")
                    }
                }
            }
        }
    }
}

private fun engineLabel(engine: com.comfort.app.data.DownloadEngine) = when (engine) {
    com.comfort.app.data.DownloadEngine.YT_DLP -> "yt-dlp"
    com.comfort.app.data.DownloadEngine.GALLERY_DL -> "gallery-dl"
    com.comfort.app.data.DownloadEngine.INSTALOADER -> "Instaloader"
    com.comfort.app.data.DownloadEngine.SPOTIFY -> "Spotify"
}

@Composable
internal fun SettingsErrorBanner(message: String, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

/** The app's icon as the launcher shows it, drawn from the launcher's own vector — used wherever
 * the app shows its own icon (About, App Update, the update sheet), so none can show an outdated export. */
@Composable
internal fun AppIconTile(size: androidx.compose.ui.unit.Dp) {
    // painterResource() can't load mipmap-anydpi-v26/ic_launcher.xml directly (an
    // AdaptiveIconDrawable, not a plain vector/raster) — composed by hand here from the same two
    // layers instead: ic_launcher_background.xml (a plain white rect, approximated directly rather
    // than parsed) behind ic_launcher_foreground.xml, the actual wordmark, so it's always the
    // launcher's own artwork.
    // Colors come from the in-app theme, not @color/splash_icon (which the foreground
    // vector's own fill references): resources resolve against the *system* night
    // mode, so with the app's own Light/Dark setting overriding it the wordmark could
    // end up black-on-dark or the tile a stray white block. Light keeps the launcher's
    // own white tile and black wordmark; dark inverts to a raised dark tile.
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val tileColor = if (darkTheme) MaterialTheme.colorScheme.surfaceContainerHigh else Color.White
    val logoColor = if (darkTheme) MaterialTheme.colorScheme.onSurface else Color.Black
    Box(
        modifier = Modifier
            .size(size)
            .clip(MaterialTheme.shapes.medium)
            .background(tileColor),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            imageVector = ImageVector.vectorResource(id = com.comfort.app.R.drawable.ic_launcher_foreground),
            contentDescription = null,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(logoColor),
            // The vector is the whole adaptive-icon canvas, with the artwork in its safe zone (about
            // a third of the width): drawn larger than the tile, clipped by it, so the wordmark
            // fills the tile the way it does on the home screen.
            modifier = Modifier.requiredSize(size * 1.8f),
        )
    }
}

/** Each engine's icon, the same as on its Engines card. */
private fun engineIcon(engine: com.comfort.app.data.DownloadEngine): ImageVector = when (engine) {
    com.comfort.app.data.DownloadEngine.YT_DLP -> Icons.Outlined.Terminal
    com.comfort.app.data.DownloadEngine.GALLERY_DL -> Icons.Outlined.Image
    com.comfort.app.data.DownloadEngine.INSTALOADER -> FeatherIcons.Instagram
    com.comfort.app.data.DownloadEngine.SPOTIFY -> Icons.Outlined.MusicNote
}

/** [engineIcon] for an updater entry, which names its engine rather than using DownloadEngine. */
private fun engineIconByName(name: String): ImageVector? = when {
    name.contains("yt-dlp", ignoreCase = true) -> Icons.Outlined.Terminal
    name.contains("gallery-dl", ignoreCase = true) -> Icons.Outlined.Image
    name.contains("instaloader", ignoreCase = true) -> FeatherIcons.Instagram
    else -> null
}

@Composable
private fun engineRole(engine: com.comfort.app.data.DownloadEngine) = when (engine) {
    com.comfort.app.data.DownloadEngine.YT_DLP -> stringResource(R.string.video_and_audio_on_youtube_and)
    com.comfort.app.data.DownloadEngine.GALLERY_DL -> stringResource(R.string.images_and_galleries_from_hundreds_of)
    com.comfort.app.data.DownloadEngine.INSTALOADER -> stringResource(R.string.instagram_posts_reels_and_carousels)
    com.comfort.app.data.DownloadEngine.SPOTIFY -> stringResource(R.string.spotify_tracks_via_yt_dlp)
}

/** App-itself equivalent of QuickEngineUpdateSection() just below — same "only ever appears as
 * news, not a permanent fixture" reasoning (renders nothing once there's nothing to report), just
 * checking AppUpdater's GitHub Releases instead of PyPI. Listed first (a whole app release is
 * arguably bigger news than an extractor-fix engine bump) but otherwise fully independent of it —
 * both can be visible at once if both happen to have something new. */
@Composable
internal fun QuickAppUpdateSection() {
    val updates = updatesViewModel()
    val status by updates.appStatus.collectAsState()
    val downloadProgress by updates.appDownloadProgress.collectAsState()
    val downloadError by updates.appDownloadError.collectAsState()

    LaunchedEffect(Unit) { kotlinx.coroutines.delay(2_000); updates.ensureAppChecked() }

    val current = status
    if (current == null || !current.updateAvailable) return

    // A tap on the card shows the update's sheet (what's new, Update now); its button still
    // updates straight away.
    SettingsSection(title = stringResource(R.string.app_update_available), icon = Icons.Outlined.Download, onClick = { updates.showAppPrompt(current) }) {
        AppUpdateRow(
            status = current,
            downloadProgress = downloadProgress,
            onUpdate = { updates.startAppDownload(current) },
        )
        if (downloadError != null) {
            Spacer(Modifier.height(10.dp))
            SettingsErrorBanner(downloadError.orEmpty())
        }
    }
}

/** Persistent panel for Updates > this app's own update check — mirrors EnginesSection() below (a
 * persistent "Checking…"/"Up to date" utility panel, unlike QuickAppUpdateSection above which only
 * ever shows up as news) but for one thing, not a list. Always does its own fresh check regardless
 * of the cached flag/interval MainScreen's periodic one respects, same as EnginesSection. */
@Composable
private fun AppUpdateSection() {
    val updates = updatesViewModel()
    val status by updates.appStatus.collectAsState()
    val checking by updates.checkingApp.collectAsState()
    val downloadProgress by updates.appDownloadProgress.collectAsState()
    val downloadError by updates.appDownloadError.collectAsState()

    LaunchedEffect(Unit) { updates.checkApp() }

    SettingsSection(title = stringResource(R.string.app_update), icon = Icons.Outlined.SystemUpdate) {
        val current = status
        if (current == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.checking_for_updates), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            val rowModifier = if (current.updateAvailable) {
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .clickable { updates.showAppPrompt(current) }
                    .padding(vertical = 4.dp)
            } else {
                Modifier.fillMaxWidth()
            }
            Box(rowModifier) {
                AppUpdateRow(
                    status = current,
                    downloadProgress = downloadProgress,
                    onUpdate = { updates.startAppDownload(current) },
                )
            }
        }
        if (downloadError != null) {
            Spacer(Modifier.height(10.dp))
            SettingsErrorBanner(downloadError.orEmpty())
        }
        Spacer(Modifier.height(14.dp))
        OutlinedButton(onClick = { updates.checkApp() }, enabled = !checking, modifier = Modifier.fillMaxWidth(), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
            if (checking) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.check_for_updates))
            }
        }
    }
}

@Composable
private fun AppUpdateRow(status: AppUpdater.UpdateStatus, downloadProgress: Float?, onUpdate: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        AppIconTile(size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "Comfort",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                shownVersion(status.installedVersion.orEmpty()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            downloadProgress != null -> {
                val shownProgress = com.comfort.app.ui.music.rememberGlidingFraction(target = downloadProgress, liveSmoothMs = 250)
                CircularProgressIndicator(
                    progress = { shownProgress.value },
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    // Not surfaceVariant: in the light themes that's the card's own colour, and the track vanished.
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
            status.updateAvailable -> Button(
                onClick = onUpdate,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                shape = com.comfort.app.theme.ContinuousCapsuleShape,
            ) { Text(stringResource(R.string.update_to_v_x, status.latestVersion.orEmpty()), style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily)) }
            status.latestVersion != null -> Text(
                stringResource(R.string.up_to_date),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                color = MaterialTheme.colorScheme.primary,
            )
            else -> Text(
                stringResource(R.string.couldn_t_check),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Update all", under the engines when more than one has an update and none of them is
 * installing yet: they install side by side. */
@Composable
private fun UpdateAllEnginesButton(outdated: Int, anyUpdating: Boolean, onClick: () -> Unit) {
    if (outdated < 2 || anyUpdating) return
    Spacer(Modifier.height(12.dp))
    androidx.compose.material3.FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
        Icon(Icons.Outlined.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.update_all_engines, outdated))
    }
}

/** Compact teaser on the Settings root list, so an available engine update is both visible and
 * actionable without drilling into Updates > Engines first — mirrors that section's own check/update
 * logic (see EnginesSection() below) but renders nothing at all when everything's already current,
 * rather than always showing a "Checking…"/"Up to date" panel the way the About page's version
 * does (appropriate there as a persistent utility panel; here it should only ever appear as news,
 * not a permanent fixture). */
@Composable
internal fun QuickEngineUpdateSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val updates = updatesViewModel()
    val statuses by updates.engineStatuses.collectAsState()
    val updatingEngines by updates.updatingEngines.collectAsState()
    val errorText by updates.engineError.collectAsState()

    // Installs what it finds when auto-update is on, so opening Settings needs no manual tap.
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(2_000); updates.ensureEnginesChecked() }

    val outdated = statuses?.filter { it.updateAvailable && EngineUpdater.isOn(context, it.engine) } ?: return
    if (outdated.isEmpty()) return

    SettingsSection(title = stringResource(R.string.updates_available), icon = Icons.Outlined.Update) {
        outdated.forEachIndexed { index, status ->
            EngineUpdateRow(
                status = status,
                updating = status.engine.packageDirName in updatingEngines,
                onUpdate = { updates.updateEngine(status) },
            )
            if (index != outdated.lastIndex) Spacer(Modifier.height(12.dp))
        }
        UpdateAllEnginesButton(outdated.size, updatingEngines.isNotEmpty()) { updates.updateAllEngines() }
        if (errorText != null) {
            Spacer(Modifier.height(10.dp))
            SettingsErrorBanner(errorText.orEmpty())
        }
    }
}

/** yt-dlp and gallery-dl are bundled as static wheels (see PythonRuntime's own doc comment) that
 * only get refreshed when this app itself ships a new APK — but site extractors break against the
 * live site far more often than that. This lets either engine be updated independently, straight
 * from PyPI, without waiting on an app release — the in-app equivalent of yt-dlp's own `-U` flag. */
@Composable
private fun EnginesSection(onOpen: (com.comfort.app.data.DownloadEngine) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val updates = updatesViewModel()
    val statuses by updates.engineStatuses.collectAsState()
    val checking by updates.checkingEngines.collectAsState()
    val updatingEngines by updates.updatingEngines.collectAsState()
    val errorText by updates.engineError.collectAsState()
    var autoUpdate by remember { mutableStateOf(GalleryDlPreferences.isAutoUpdateEnginesEnabled(context)) }
    // A fresh check when the page opens (an engine's page checks again when its channel changes).
    LaunchedEffect(Unit) { updates.checkEngines() }

    SettingsSection(title = stringResource(R.string.engines), icon = Icons.Outlined.Extension) {
        IconToggleRow(
            icon = Icons.Outlined.SystemUpdateAlt,
            title = stringResource(R.string.auto_update),
            subtitle = stringResource(R.string.automatically_installs_newer_yt_dlp_gallery),
            checked = autoUpdate,
            onCheckedChange = {
                autoUpdate = it
                GalleryDlPreferences.setAutoUpdateEnginesEnabled(context, it)
                if (it) com.comfort.app.worker.EngineUpdateWorker.schedule(context) else com.comfort.app.worker.EngineUpdateWorker.cancel(context)
            },
        )
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(16.dp))

        val currentStatuses = statuses
        if (currentStatuses == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.checking_for_updates), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            currentStatuses.forEachIndexed { index, status ->
                // Each engine's channel and the rest are on its own page.
                Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { onOpen(EngineUpdater.downloadEngineOf(status.engine)) }.padding(vertical = 6.dp)) {
                    EngineUpdateRowContent(status, status.engine.packageDirName in updatingEngines) { updates.updateEngine(status) }
                }
                if (index != currentStatuses.lastIndex) Spacer(Modifier.height(4.dp))
            }
            UpdateAllEnginesButton(
                currentStatuses.count { it.updateAvailable && it.artifactUrl != null && EngineUpdater.isOn(context, it.engine) },
                updatingEngines.isNotEmpty(),
            ) { updates.updateAllEngines() }
        }
        if (errorText != null) {
            Spacer(Modifier.height(10.dp))
            SettingsErrorBanner(errorText.orEmpty())
        }
        Spacer(Modifier.height(14.dp))
        OutlinedButton(onClick = { updates.checkEngines() }, enabled = !checking, modifier = Modifier.fillMaxWidth(), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
            if (checking) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.check_for_updates))
            }
        }
    }
}

/** Plain single-row status, no card/channel-picker — used only by QuickEngineUpdateSection's
 * compact "Updates available" notice elsewhere in Settings, which lists just the outdated engines
 * with nothing else to configure. EngineCard below is the richer version for the About page's own
 * Engines section, which needs the channel picker too. */
@Composable
private fun EngineUpdateRow(status: EngineUpdater.VersionStatus, updating: Boolean, onUpdate: () -> Unit) {
    EngineUpdateRowContent(status, updating, onUpdate)
}

/** A version as shown: "v2026.10.26" for a release; a branch build ("master-3f9c2e1d…") as the
 * branch and a short commit, "master · 3f9c2e1", no "v" (it read "vmaster-…", and the long hash
 * squeezed the card). */
internal fun shownVersion(version: String, withV: Boolean = true, fork: EngineUpdater.Fork? = null): String {
    if (version.firstOrNull()?.isDigit() == true) return if (withV) "v$version" else version
    // A fork's build: "owner/repo@1a2b3c4" (its own page knows which fork).
    if (version.startsWith("custom-") && fork != null) return "${fork.label}@${version.removePrefix("custom-").take(7)}"
    val branch = version.substringBefore('-', version)
    val rest = version.substringAfter('-', "")
    val hash = Regex("[0-9a-fA-F]{7,}").find(rest)?.value
    return when {
        hash != null -> "$branch · ${hash.take(7)}"
        rest.isNotEmpty() -> "$branch · ${rest.take(12)}"
        else -> branch
    }
}

@Composable
private fun EngineUpdateRowContent(status: EngineUpdater.VersionStatus, updating: Boolean, onUpdate: () -> Unit) {
    val fork = EngineUpdater.forkOf(androidx.compose.ui.platform.LocalContext.current, status.engine)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        engineIconByName(status.engine.displayName)?.let {
            Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                status.engine.displayName,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                status.installedVersion?.let { shownVersion(it, fork = fork) } ?: stringResource(R.string.version_unknown),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            updating -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            status.updateAvailable -> Button(
                onClick = onUpdate,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.widthIn(max = 190.dp),
                shape = com.comfort.app.theme.ContinuousCapsuleShape,
            ) {
                Text(
                    stringResource(R.string.update_to_x, shownVersion(status.latestVersion.orEmpty(), withV = false, fork = fork)),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            status.latestVersion != null -> Text(
                stringResource(R.string.up_to_date),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                color = MaterialTheme.colorScheme.primary,
            )
            else -> Text(
                stringResource(R.string.couldn_t_check),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One engine's own card inside the Engines section — previously a single flat row shared by both
 * engines with the channel picker chips stacked loosely above it, easy to misread as one control
 * block rather than two separate engines. Giving each its own icon+name+version header (plus the
 * channel picker underneath, now clearly scoped to *this* card) makes the yt-dlp/gallery-dl split
 * visually obvious at a glance instead of requiring reading the row text to tell them apart. */
@Composable
private fun EngineCard(
    status: EngineUpdater.VersionStatus,
    channel: EngineUpdateChannel,
    onChannelChange: (EngineUpdateChannel) -> Unit,
    updating: Boolean,
    onUpdate: () -> Unit,
    fork: EngineUpdater.Fork? = null,
) {
    val icon = when (status.engine) {
        EngineUpdater.YT_DLP -> Icons.Outlined.Terminal
        EngineUpdater.INSTALOADER -> FeatherIcons.Instagram
        else -> Icons.Outlined.Image
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        status.engine.displayName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        status.installedVersion?.let { shownVersion(it, fork = fork) } ?: stringResource(R.string.version_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when {
                    updating -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    status.updateAvailable -> Button(
                        onClick = onUpdate,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) { Text(stringResource(R.string.update_to_x, shownVersion(status.latestVersion.orEmpty(), withV = false, fork = fork)), style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                    status.latestVersion != null -> Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                    ) {
                        Text(
                            stringResource(R.string.up_to_date),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    else -> Text(
                        stringResource(R.string.couldn_t_check),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            EngineChannelPicker(engine = status.engine, channel = channel, onChannelChange = onChannelChange)
        }
    }
}

/** Same 2-option Surface-chip-row picker as ProcessingSettingsScreen's own Output format picker
 * (see that screen's own comment on the pattern) — one per engine, its label for the non-Stable
 * option differing per engine (see EngineUpdater's own doc comment on why gallery-dl's is "Master"
 * rather than "Nightly": it has no nightly build, only its live Master branch source). */
@Composable
private fun EngineChannelPicker(
    engine: EngineUpdater.EngineInfo,
    channel: EngineUpdateChannel,
    onChannelChange: (EngineUpdateChannel) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val bleedingEdgeLabel = if (engine == EngineUpdater.YT_DLP) stringResource(R.string.nightly) else stringResource(R.string.master)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOfNotNull(
            EngineUpdateChannel.STABLE to stringResource(R.string.stable),
            EngineUpdateChannel.BLEEDING_EDGE to bleedingEdgeLabel,
            // yt-dlp's build of every commit to master, newer than Nightly by up to a day. The
            // other engines' second option already is their master branch.
            (EngineUpdateChannel.MASTER to stringResource(R.string.master)).takeIf { engine == EngineUpdater.YT_DLP },
            EngineUpdateChannel.CUSTOM to stringResource(R.string.custom),
        ).forEach { (value, label) ->
            val selected = channel == value
            Surface(
                modifier = Modifier
                    .weight(1f)
                    // Clipped first: the press highlight follows the chip's shape, not a rectangle.
                    .clip(MaterialTheme.shapes.medium)
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = {
                            if (!selected) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            }
                            onChannelChange(value)
                        },
                    ),
                shape = MaterialTheme.shapes.medium,
                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Box(modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The activity's [com.comfort.app.viewmodel.UpdatesViewModel] — one per activity, not per screen,
 * so Home, the Settings root and the Updates page all read and update the same state. */
@Composable
internal fun updatesViewModel(): com.comfort.app.viewmodel.UpdatesViewModel {
    var context = androidx.compose.ui.platform.LocalContext.current
    while (context !is androidx.activity.ComponentActivity && context is android.content.ContextWrapper) {
        context = context.baseContext
    }
    val owner = context as? androidx.lifecycle.ViewModelStoreOwner
        ?: error("updatesViewModel() needs to run inside an activity")
    return androidx.lifecycle.viewmodel.compose.viewModel(viewModelStoreOwner = owner)
}
