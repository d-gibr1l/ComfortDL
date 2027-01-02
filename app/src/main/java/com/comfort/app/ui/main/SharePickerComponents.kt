package com.comfort.app.ui.main

import android.content.ClipData
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.comfort.app.R
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.ImageSaveFormat
import com.comfort.app.data.SavedLinks
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.theme.ContinuousCapsuleShape
import com.comfort.app.theme.SHEET_SOFT_EXIT_MS
import com.comfort.app.theme.SheetDragController
import com.comfort.app.theme.SheetTopShape
import com.comfort.app.theme.fillBelow
import com.comfort.app.theme.sheetOpenSpec
import com.comfort.app.theme.sheetSoftHideSpec
import com.comfort.app.theme.shouldDismissSheet
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.util.GalleryItem
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Per-download overrides chosen on [SharePickerScreen] (the multiple-picture configure sheet). */
data class SharePickerOptions(
    val itemFilter: String? = null,
    val totalItems: Int = 0,
    val videoQuality: VideoQuality? = null,
    val forceDuplicate: Boolean = false,
    val startAt: Long? = null,
    val extraCommands: String? = null,
    val filenameTemplate: String? = null,
    val imageSaveFormat: ImageSaveFormat = ImageSaveFormat.ORIGINAL,
    val incognito: Boolean = false,
    val isPrivate: Boolean = false,
)

internal enum class SharePickerSubScreen { COMMANDS, TEMPLATES, VIEW_TEMPLATES }

/** Splits [items] into `(photoNums, videoNums)` for the mixed-carousel quick-select chips. */
internal fun partitionGalleryItemNums(items: List<GalleryItem>): Pair<Set<Int>, Set<Int>> {
    val photos = LinkedHashSet<Int>()
    val videos = LinkedHashSet<Int>()
    for (item in items) {
        if (item.filename?.let(VideoSiteRouter::isVideoFilename) == true) {
            videos += item.num
        } else {
            photos += item.num
        }
    }
    return photos to videos
}

/** Computes `(nextSelection, nextPreFilterSelection)` when tapping the Photos or Videos quick-select
 * chip in [SharePickerScreen]: first tap selects [targetNums] and remembers the prior selection;
 * tapping the active chip a second time restores the prior selection (or all items if none was
 * saved). */
internal fun toggleQuickFilterSelection(
    currentSelection: Set<Int>,
    targetNums: Set<Int>,
    otherTargetNums: Set<Int>,
    allNums: Set<Int>,
    savedBeforeFilter: Set<Int>?,
): Pair<Set<Int>, Set<Int>?> {
    if (currentSelection == targetNums) {
        return (savedBeforeFilter ?: allNums) to null
    }
    val nextSaved = if (currentSelection != otherTargetNums) currentSelection else savedBeforeFilter
    return targetNums to nextSaved
}

/** Counts active overrides shown on the collapsed "Options · N" pill in [SharePickerScreen]. */
internal fun activeSharePickerOptionCount(
    isPrivate: Boolean,
    incognito: Boolean,
    imageSaveFormat: ImageSaveFormat,
    filenameTemplate: String?,
    commandCount: Int,
): Int =
    (if (isPrivate) 1 else 0) +
        (if (incognito) 1 else 0) +
        (if (imageSaveFormat != ImageSaveFormat.ORIGINAL) 1 else 0) +
        (if (!filenameTemplate.isNullOrBlank()) 1 else 0) +
        (if (commandCount > 0) 1 else 0)

@Composable
internal fun SharePickerErrorContent(
    url: String,
    errorMessage: String?,
    errorNeedsLogin: Boolean,
    showLoginDialog: Boolean,
    onShowLoginDialogChange: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onDownloadAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Outlined.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.couldn_t_load_a_preview),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            errorMessage.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        if (errorNeedsLogin) {
            Button(
                onClick = { onShowLoginDialogChange(true) },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = ContinuousCapsuleShape,
            ) {
                Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.log_in))
            }
            Spacer(Modifier.height(10.dp))
        }
        OutlinedButton(
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = ContinuousCapsuleShape,
        ) {
            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.retry_preview))
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            // Same "no confirmed duplicate-aware button" reasoning as the UNAVAILABLE branch:
            // a genuine listing failure means there was never a real isDuplicate check shown,
            // so this folds into normal skip-and-record rather than forcing through.
            onClick = onDownloadAnyway,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = ContinuousCapsuleShape,
        ) {
            Text(stringResource(R.string.try_downloading_anyway))
        }
        Spacer(Modifier.height(10.dp))
        // Offline, or the site's down: kept on Home's saved links for later.
        OutlinedButton(
            onClick = {
                val added = SavedLinks.add(context, url)
                Toast.makeText(
                    context,
                    context.getString(if (added) R.string.saved_for_later else R.string.already_saved_for_later),
                    Toast.LENGTH_SHORT,
                ).show()
                onDismiss()
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = ContinuousCapsuleShape,
        ) {
            Icon(Icons.Outlined.SaveClock, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.save_for_later))
        }
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth(), shape = ContinuousCapsuleShape) {
            Text(stringResource(R.string.action_cancel))
        }
    }
    if (showLoginDialog) {
        val loginHost = remember(url) {
            runCatching { android.net.Uri.parse(url).host }.getOrNull()
        }
        val targetLoginUrl = remember(url, loginHost) {
            if (!loginHost.isNullOrBlank()) "https://$loginHost" else url
        }
        CookieLoginDialog(
            loginUrl = targetLoginUrl,
            onDismiss = { onShowLoginDialogChange(false) },
            onCookiesSaved = {
                onShowLoginDialogChange(false)
                // Cookies just changed — the same URL is worth re-listing rather
                // than leaving the user stuck on the same error they just fixed.
                onRetry()
            },
        )
    }
}

@Composable
internal fun SharePickerVideoQualityRow(
    selectedQuality: VideoQuality?,
    onSelectQuality: (VideoQuality) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(
            stringResource(R.string.video_quality),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        Row(
            // Bleed past this section's own 16dp side margin so the scrollable viewport spans the
            // full screen width instead of stopping short at that margin on either side.
            modifier = Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val bleed = 16.dp.roundToPx()
                    val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + bleed * 2))
                    layout(placeable.width - bleed * 2, placeable.height) {
                        placeable.placeRelative(-bleed, 0)
                    }
                }
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VideoQuality.entries.forEach { quality ->
                val isSelected = selectedQuality == quality
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    onClick = { onSelectQuality(quality) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .semantics {
                            role = Role.RadioButton
                            this.selected = isSelected
                        },
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            quality.displayLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SharePickerGridItem(
    item: GalleryItem,
    refererUrl: String,
    selected: Boolean,
    isVideo: Boolean,
    compactVideo: Boolean,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val itemType = stringResource(if (isVideo) R.string.video else R.string.image)
    val itemName = item.title ?: item.filename ?: stringResource(R.string.item_x, item.num)
    val itemA11yLabel = stringResource(
        if (selected) R.string.item_a11y_selected else R.string.item_a11y_not_selected,
        itemType,
        itemName,
    )
    Column(
        modifier = Modifier
            .semantics(mergeDescendants = true) {
                role = Role.Checkbox
                this.selected = selected
                contentDescription = itemA11yLabel
            }
            .clickable(
                onClick = onToggle,
                onClickLabel = if (selected) stringResource(R.string.deselect_item) else stringResource(R.string.select_item),
                role = Role.Checkbox,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .aspectRatio(if (compactVideo) 16f / 9f else 1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            val imageRequest = remember(item.url, refererUrl, context) {
                ImageRequest.Builder(context)
                    .data(item.url)
                    .crossfade(true)
                    // Many sites (Instagram included) reject hotlinked image requests without a
                    // browser-like UA and a same-site Referer, so the preview would otherwise come back blank.
                    .addHeader(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36",
                    )
                    .addHeader("Referer", refererUrl)
                    .build()
            }
            SubcomposeAsyncImage(
                model = imageRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                },
                error = {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (selected) Color.Black.copy(alpha = 0.15f) else Color.Black.copy(alpha = 0.35f)),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f)),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(13.dp))
                }
            }
            if (isVideo) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        // Nudged right so the triangle's own visual weight looks centered inside the circle.
                        modifier = Modifier.size(16.dp).padding(start = 2.dp),
                    )
                }
            }
        }
        if (compactVideo && item.title != null) {
            Text(
                item.title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

@Composable
internal fun BoxScope.SharePickerSubScreenOverlay(
    subScreen: SharePickerSubScreen?,
    url: String,
    selectedQuality: VideoQuality?,
    commands: List<String>,
    onCommandsChange: (List<String>) -> Unit,
    filenameTemplate: String?,
    onFilenameTemplateChange: (String?) -> Unit,
    incognito: Boolean,
    privateDownload: Boolean,
    itemFilter: String?,
    totalItems: Int,
    onSubScreenChange: (SharePickerSubScreen?) -> Unit,
    onRevert: () -> Unit,
    onCommit: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val subOpen = subScreen != null
    val subDrag = remember { SheetDragController() }
    val subDragDismissed = remember { BooleanArray(1) }
    var subHeightPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(subOpen) {
        if (subOpen) {
            subDragDismissed[0] = false
            subDrag.snapTo(0f)
        }
    }
    val subDensity = LocalDensity.current
    val subExitOvershootPx = remember(subDensity) { with(subDensity) { 64.dp.toPx() } }
    fun releaseSubOverlay(velocityPx: Float) {
        if (subDrag.dismissing) return
        val h = subHeightPx.takeIf { it > 0f } ?: with(subDensity) { 460.dp.toPx() }
        if (shouldDismissSheet(subDrag.offset, velocityPx, h, subDensity.density)) {
            subDrag.animateDismiss(
                scope = scope,
                targetHeightPx = h,
                initialVelocity = velocityPx,
                extraPx = subExitOvershootPx,
            ) {
                subDragDismissed[0] = true
                onRevert()
            }
        } else {
            subDrag.animateToOpen(scope = scope, initialVelocity = velocityPx)
        }
    }
    val subNestedScroll = remember(subDensity) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0f || subDrag.offset <= 0f) return Offset.Zero
                val used = maxOf(available.y, -subDrag.offset)
                subDrag.dragBy(used)
                return Offset(0f, used)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                subDrag.dragBy(available.y)
                return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (subDrag.offset <= 0f) return Velocity.Zero
                releaseSubOverlay(available.y)
                return available
            }
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (subDrag.offset > 0f && !subDrag.isAnimating) {
                    releaseSubOverlay(0f)
                }
                return Velocity.Zero
            }
        }
    }
    val subDragState = rememberDraggableState { d -> subDrag.dragBy(d) }
    AnimatedVisibility(
        visible = subOpen,
        enter = fadeIn(tween(240)),
        exit = if (subDragDismissed[0]) ExitTransition.None else fadeOut(tween(SHEET_SOFT_EXIT_MS, easing = FastOutLinearInEasing)),
        modifier = Modifier.matchParentSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val factor = if (subHeightPx > 0f) {
                        (1f - subDrag.offset / subHeightPx).coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    val alpha = 0.35f * factor
                    if (alpha > 0f) drawRect(Color.Black.copy(alpha = alpha))
                }
                // Consume both taps and drags on the dimmed backdrop so dragging never pulls the
                // outer SharePicker sheet underneath.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        down.consume()
                        val slop = viewConfiguration.touchSlop
                        var moved = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (!moved) onRevert()
                                break
                            }
                            if ((change.position - down.position).getDistance() > slop) {
                                moved = true
                            }
                        }
                    }
                },
        )
    }
    AnimatedVisibility(
        visible = subOpen,
        enter = slideInVertically(sheetOpenSpec()) { it } + fadeIn(tween(240)),
        exit = if (subDragDismissed[0]) {
            ExitTransition.None
        } else {
            slideOutVertically(sheetSoftHideSpec()) { it } +
                fadeOut(tween(SHEET_SOFT_EXIT_MS, easing = FastOutLinearInEasing))
        },
        modifier = Modifier.matchParentSize(),
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { subHeightPx = it.height.toFloat() }
                    .nestedScroll(subNestedScroll)
                    .offset { IntOffset(0, subDrag.offset.roundToInt()) }
                    .fillBelow(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .pointerInput(subDrag) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (subDrag.dismissing) event.changes.forEach { it.consume() }
                            }
                        }
                    }
                    .draggable(
                        orientation = Orientation.Vertical,
                        enabled = !subDrag.dismissing,
                        state = subDragState,
                        onDragStarted = { subDrag.cancelAnimation() },
                        onDragStopped = { velocity -> releaseSubOverlay(velocity) },
                    ),
                shape = SheetTopShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 0.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(bottom = 8.dp)
                            .width(32.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
                    )
                    Box(modifier = Modifier.heightIn(max = 460.dp)) {
                        var lastSub by remember { mutableStateOf(SharePickerSubScreen.COMMANDS) }
                        subScreen?.let { lastSub = it }
                        Crossfade(targetState = lastSub, label = "sharePickerSubScreen") { currentSub ->
                            when (currentSub) {
                                SharePickerSubScreen.COMMANDS -> ExtraCommandsScreen(
                                    url = url,
                                    options = DownloadOptions(
                                        quality = selectedQuality ?: GalleryDlPreferences.getVideoQuality(context),
                                        outputFormat = GalleryDlPreferences.getOutputFormat(context),
                                        saveThumbnail = false,
                                        clipRange = null,
                                        extraCommands = commands.joinToString(" ").takeIf { it.isNotBlank() },
                                        filenameTemplate = filenameTemplate?.takeIf { it.isNotBlank() },
                                        engine = null,
                                        incognito = incognito,
                                        privateDownload = privateDownload,
                                        itemFilter = itemFilter,
                                        totalItems = totalItems,
                                    ),
                                    commands = commands,
                                    onCommandsChange = onCommandsChange,
                                    onCopy = { text ->
                                        scope.launch {
                                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(context.getString(R.string.current_command), text)))
                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                                Toast.makeText(context, context.getString(R.string.command_copied), Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                    onCancel = onRevert,
                                    onDone = onCommit,
                                )
                                SharePickerSubScreen.TEMPLATES -> FilenameTemplatesScreen(
                                    current = filenameTemplate ?: GalleryDlPreferences.getFilenameFormat(context),
                                    onApply = onFilenameTemplateChange,
                                    onViewTemplates = { onSubScreenChange(SharePickerSubScreen.VIEW_TEMPLATES) },
                                    onCancel = onRevert,
                                    onDone = onCommit,
                                )
                                SharePickerSubScreen.VIEW_TEMPLATES -> ViewTemplatesScreen(
                                    onBack = { onSubScreenChange(SharePickerSubScreen.TEMPLATES) },
                                    onPick = {
                                        onFilenameTemplateChange(it)
                                        onSubScreenChange(SharePickerSubScreen.TEMPLATES)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
