package com.comfort.app.ui.main

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.AudioFormat
import com.comfort.app.data.BatchLinkParser
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.ImageSaveFormat
import com.comfort.app.data.LinkCleaner
import com.comfort.app.data.OutputFormat
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.sheetImePadding
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.outlined.ArrowDownward
import com.comfort.app.ui.icons.outlined.ArrowUpward
import com.comfort.app.ui.icons.outlined.Checklist
import com.comfort.app.ui.icons.outlined.ContentPaste
import com.comfort.app.ui.icons.outlined.Deselect
import com.comfort.app.ui.icons.outlined.FileOpen
import com.comfort.app.ui.icons.outlined.Schedule
import com.comfort.app.ui.icons.outlined.SelectAll
import com.comfort.app.util.rememberIsReducedMotionEnabled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Batch link import review sheet: pick a `.txt` file of URLs or paste a multi-line list,
 * review/select which links to download, choose shared quality/format/schedule options, and
 * enqueue them all in one go.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatchImportSheet(
    initialUrls: List<String> = emptyList(),
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val snackbars = LocalAppSnackbars.current
    val scope = rememberCoroutineScope()

    var urls by remember {
        mutableStateOf(
            initialUrls
                .map { LinkCleaner.cleanIfOn(context, it.trim()) }
                .distinct(),
        )
    }
    var selectedUrls by remember { mutableStateOf(urls.toSet()) }
    var alreadyDownloaded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var manualInput by remember { mutableStateOf("") }
    var showManualInput by remember { mutableStateOf(initialUrls.isEmpty()) }

    // Shared overrides (null = follow global / per-site download rule).
    var videoQuality by remember { mutableStateOf<VideoQuality?>(null) }
    var outputFormat by remember { mutableStateOf<OutputFormat?>(null) }
    var audioFormat by remember { mutableStateOf<AudioFormat?>(null) }
    var imageSaveFormat by remember { mutableStateOf<ImageSaveFormat?>(null) }
    var isPrivate by remember { mutableStateOf<Boolean?>(null) }
    var scheduledAt by remember { mutableStateOf<Long?>(null) }
    var showSchedulePicker by remember { mutableStateOf(false) }
    var enqueueing by remember { mutableStateOf(false) }

    // Drop a picked start time once it passes while the sheet stays open (matches DownloadPreviewSheet).
    LaunchedEffect(scheduledAt) {
        val at = scheduledAt ?: return@LaunchedEffect
        kotlinx.coroutines.delay((at - System.currentTimeMillis()).coerceAtLeast(0L))
        scheduledAt = null
    }

    fun mergeUrls(incoming: List<String>, selectNew: Boolean = true) {
        if (incoming.isEmpty()) {
            Toast.makeText(context, context.getString(R.string.batch_import_no_links), Toast.LENGTH_SHORT).show()
            return
        }
        val cleaned = incoming.map { LinkCleaner.cleanIfOn(context, it.trim()) }.filter { it.isNotBlank() }
        val existingSet = urls.toSet()
        val added = cleaned.filter { it !in existingSet }.distinct()
        if (added.isEmpty()) return
        urls = urls + added
        if (selectNew) selectedUrls = selectedUrls + added
        showManualInput = false
    }

    LaunchedEffect(urls) {
        if (urls.isEmpty()) {
            alreadyDownloaded = emptySet()
            return@LaunchedEffect
        }
        alreadyDownloaded = withContext(Dispatchers.IO) {
            urls.filterTo(HashSet()) { url ->
                runCatching { DownloadDispatcher.isDownloaded(context, url) }.getOrDefault(false)
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val extracted = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BatchLinkParser.readFromStream(stream)
                    }
                }.getOrNull().orEmpty()
            }
            mergeUrls(extracted)
        }
    }

    val defaultLabel = stringResource(R.string.site_profiles_default)
    val selectedList = remember(urls, selectedUrls) { urls.filter { it in selectedUrls } }
    val allSelected = urls.isNotEmpty() && selectedList.size == urls.size

    AppBottomSheet(
        onDismissRequest = { if (!enqueueing) onDismiss() },
        modifier = Modifier.windowInsetsPadding(
            WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top),
        ),
        sheetState = rememberSturdySheetState(resetKey = urls.size to showManualInput),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetImePadding(),
        ) {
            SheetHeader(
                icon = Icons.Outlined.Checklist,
                title = stringResource(R.string.batch_import_title),
                subtitle = stringResource(R.string.batch_import_subtitle),
                modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 12.dp),
            )

            val scrollState = rememberScrollState()
            val haptics = LocalHapticFeedback.current
            val reducedMotion = rememberIsReducedMotionEnabled()
            val fabThresholdPx = with(LocalDensity.current) { 48.dp.roundToPx() }
            val canScrollUp by remember {
                derivedStateOf { scrollState.maxValue > fabThresholdPx && scrollState.value > fabThresholdPx }
            }
            val canScrollDown by remember {
                derivedStateOf { scrollState.maxValue > fabThresholdPx && scrollState.value < scrollState.maxValue - fabThresholdPx }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(bottom = 12.dp),
            ) {
                Spacer(Modifier.height(4.dp))

                // Quick source actions: pick a .txt file or paste a multi-line list from clipboard.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = { filePicker.launch(arrayOf("text/plain", "text/*", "*/*")) },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.batch_import_pick_file), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                val text = runCatching {
                                    clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                                        ?.getItemAt(0)?.coerceToText(context)?.toString()
                                }.getOrNull().orEmpty()
                                mergeUrls(BatchLinkParser.extractUrls(text))
                            }
                        },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.batch_import_paste_list), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                if (showManualInput) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = manualInput,
                        onValueChange = { manualInput = it },
                        placeholder = { Text(stringResource(R.string.batch_import_text_placeholder)) },
                        minLines = 3,
                        maxLines = 6,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    )
                    if (manualInput.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.CenterEnd) {
                            FilledTonalButton(
                                onClick = {
                                    val found = BatchLinkParser.extractUrls(manualInput)
                                    mergeUrls(found)
                                    if (found.isNotEmpty()) manualInput = ""
                                },
                                modifier = Modifier.height(40.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                shape = com.comfort.app.theme.ContinuousCapsuleShape,
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.batch_import_add_links), fontFamily = HeaderFontFamily)
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { showManualInput = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .height(42.dp),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.batch_import_paste_more),
                            fontFamily = HeaderFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (urls.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.x_of_x_selected, selectedList.size, urls.size),
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = HeaderFontFamily),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                selectedUrls = if (allSelected) emptySet() else urls.toSet()
                            },
                            modifier = Modifier.weight(1f).height(40.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Icon(
                                if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (allSelected) stringResource(R.string.deselect_all) else stringResource(R.string.select_all),
                                fontFamily = HeaderFontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                urls = emptyList()
                                selectedUrls = emptySet()
                                showManualInput = true
                            },
                            modifier = Modifier.weight(1f).height(40.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.clear_all),
                                fontFamily = HeaderFontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            urls.forEachIndexed { index, itemUrl ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                    )
                                }
                                val checked = itemUrl in selectedUrls
                                val siteLabel = remember(itemUrl) {
                                    VideoSiteRouter.siteName(itemUrl, context.getString(R.string.this_link))
                                }
                                val downloaded = itemUrl in alreadyDownloaded
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            selectedUrls = if (checked) selectedUrls - itemUrl else selectedUrls + itemUrl
                                        }
                                        .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            selectedUrls = if (isChecked) selectedUrls + itemUrl else selectedUrls - itemUrl
                                        },
                                    )
                                    Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                siteLabel,
                                                style = MaterialTheme.typography.labelLarge.copy(fontFamily = HeaderFontFamily),
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                            )
                                            if (downloaded) {
                                                Text(
                                                    stringResource(R.string.batch_import_already_downloaded),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        Text(
                                            itemUrl.removePrefix("https://").removePrefix("http://").removePrefix("www."),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            urls = urls.filterNot { it == itemUrl }
                                            selectedUrls = selectedUrls - itemUrl
                                        },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.Outlined.Close,
                                            contentDescription = stringResource(R.string.delete),
                                            modifier = Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Shared options (edge-to-edge scrolling chips).
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringResource(R.string.batch_import_shared_options),
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = HeaderFontFamily),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )

                    BatchChipRow(
                        label = stringResource(R.string.video_quality),
                        options = listOf(null to defaultLabel) + VideoQuality.entries.map { it to it.label },
                        selected = videoQuality,
                        onSelect = { videoQuality = it },
                    )
                    BatchChipRow(
                        label = stringResource(R.string.site_profiles_video_format),
                        options = listOf(null to defaultLabel) + OutputFormat.entries.map { it to it.label },
                        selected = outputFormat,
                        onSelect = { outputFormat = it },
                    )
                    BatchChipRow(
                        label = stringResource(R.string.audio_format),
                        options = listOf(null to defaultLabel) + AudioFormat.entries.map { it to it.label },
                        selected = audioFormat,
                        onSelect = { audioFormat = it },
                    )
                    BatchChipRow(
                        label = stringResource(R.string.site_profiles_image_format),
                        options = listOf(null to defaultLabel) + ImageSaveFormat.entries
                            .filter { it != ImageSaveFormat.ORIGINAL }
                            .map { it to it.label },
                        selected = imageSaveFormat,
                        onSelect = { imageSaveFormat = it },
                    )
                    BatchChipRow(
                        label = stringResource(R.string.site_profiles_private),
                        options = listOf(
                            null to defaultLabel,
                            true to stringResource(R.string.site_profiles_always_private),
                            false to stringResource(R.string.site_profiles_never_private),
                        ),
                        selected = isPrivate,
                        onSelect = { isPrivate = it },
                    )
                }
            }

            val animDuration = if (reducedMotion) 180 else 300
            val upProgress by animateFloatAsState(
                targetValue = if (canScrollUp) 1f else 0f,
                animationSpec = tween(animDuration, easing = FastOutSlowInEasing),
                label = "batchFabUp",
            )
            val downProgress by animateFloatAsState(
                targetValue = if (canScrollDown) 1f else 0f,
                animationSpec = tween(animDuration, easing = FastOutSlowInEasing),
                label = "batchFabDown",
            )
            val stackGapPx = with(LocalDensity.current) { 52.dp.toPx() }
            val fabElevation = FloatingActionButtonDefaults.elevation(
                defaultElevation = 2.dp,
                pressedElevation = 2.dp,
                focusedElevation = 2.dp,
                hoveredElevation = 2.dp,
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 12.dp),
                contentAlignment = Alignment.BottomEnd,
            ) {
                if (upProgress > 0.01f) {
                    SmallFloatingActionButton(
                        onClick = {
                            if (!canScrollUp) return@SmallFloatingActionButton
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            scope.launch {
                                if (reducedMotion) scrollState.scrollTo(0)
                                else scrollState.animateScrollTo(0, tween(380, easing = FastOutSlowInEasing))
                            }
                        },
                        modifier = Modifier.graphicsLayer {
                            translationY = -stackGapPx * downProgress
                            alpha = upProgress
                            val s = if (reducedMotion) 1f else 0.8f + 0.2f * upProgress
                            scaleX = s
                            scaleY = s
                        },
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        elevation = fabElevation,
                    ) {
                        Icon(
                            Icons.Outlined.ArrowUpward,
                            contentDescription = stringResource(R.string.scroll_to_top),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (downProgress > 0.01f) {
                    SmallFloatingActionButton(
                        onClick = {
                            if (!canScrollDown) return@SmallFloatingActionButton
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            scope.launch {
                                if (reducedMotion) scrollState.scrollTo(scrollState.maxValue)
                                else scrollState.animateScrollTo(scrollState.maxValue, tween(380, easing = FastOutSlowInEasing))
                            }
                        },
                        modifier = Modifier.graphicsLayer {
                            alpha = downProgress
                            val s = if (reducedMotion) 1f else 0.8f + 0.2f * downProgress
                            scaleX = s
                            scaleY = s
                        },
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        elevation = fabElevation,
                    ) {
                        Icon(
                            Icons.Outlined.ArrowDownward,
                            contentDescription = stringResource(R.string.scroll_to_bottom),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            }

            // Pinned split Download + Start at… button above keyboard / nav bar (matches DownloadPreviewSheet).
            val outer = 28.dp
            val inner = 4.dp
            val actionEnabled = selectedList.isNotEmpty() && !enqueueing
            val startAtLabel = scheduledAt?.let { at ->
                stringResource(
                    R.string.starts_at_x,
                    android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(at)),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding()
                    .height(56.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Button(
                    onClick = {
                        if (selectedList.isEmpty() || enqueueing) return@Button
                        enqueueing = true
                        val effectiveStartAt = scheduledAt?.takeIf { it > System.currentTimeMillis() }
                        scope.launch {
                            val results = withContext(Dispatchers.IO) {
                                selectedList.map { link ->
                                    val title = context.getString(
                                        R.string.downloading_from_x,
                                        VideoSiteRouter.siteName(link, context.getString(R.string.this_link)),
                                    )
                                    DownloadDispatcher.enqueueDownload(
                                        context = context,
                                        url = link,
                                        title = title,
                                        videoQuality = videoQuality,
                                        outputFormat = outputFormat,
                                        audioFormat = audioFormat,
                                        imageSaveFormat = imageSaveFormat,
                                        scheduledAt = effectiveStartAt,
                                        isPrivate = isPrivate,
                                    )
                                }
                            }
                            snackbars.showAdded(results, context)
                            enqueueing = false
                            onDismiss()
                        }
                    },
                    enabled = actionEnabled,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    shape = RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner),
                ) {
                    if (enqueueing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            if (scheduledAt != null) Icons.Outlined.Schedule else Icons.Outlined.ArrowDownward,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        val count = selectedList.size
                        val label = when {
                            count == 0 -> stringResource(R.string.batch_import_title)
                            startAtLabel != null -> "$startAtLabel ($count)"
                            else -> pluralStringResource(R.plurals.batch_import_download_count, count, count)
                        }
                        Text(
                            label,
                            fontFamily = HeaderFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Button(
                    onClick = { showSchedulePicker = true },
                    enabled = actionEnabled,
                    modifier = Modifier.width(64.dp).fillMaxHeight(),
                    shape = RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Icon(
                        Icons.Outlined.Schedule,
                        contentDescription = stringResource(R.string.start_at),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }

    if (showSchedulePicker) {
        StartAtDialog(
            initial = scheduledAt,
            onDismiss = { showSchedulePicker = false },
            onPicked = { at ->
                scheduledAt = at
                showSchedulePicker = false
            },
            onRemove = if (scheduledAt != null) {
                {
                    scheduledAt = null
                    showSchedulePicker = false
                }
            } else null,
        )
    }
}

@Composable
private fun <T> BatchChipRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Spacer(Modifier.height(10.dp))
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp),
    )
    Spacer(Modifier.height(6.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (value, title) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(title) },
            )
        }
    }
}
