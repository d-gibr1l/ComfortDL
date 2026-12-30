package com.comfort.app.ui.main

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import com.comfort.app.viewmodel.rememberSheetViewModelStoreOwner
import android.content.ClipData
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.comfort.app.theme.SheetDragController
import com.comfort.app.theme.fillBelow
import com.comfort.app.theme.shouldDismissSheet
import kotlin.math.roundToInt
import coil.compose.AsyncImage
import kotlin.math.ceil
import kotlinx.coroutines.launch
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.ImageSaveFormat
import com.comfort.app.data.PrivateVault
import com.comfort.app.data.SavedLinks
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.GalleryDlListing
import com.comfort.app.util.GalleryItem
import com.comfort.app.util.ListingResult
import com.comfort.app.util.rememberIsNetworkAvailable
import com.comfort.app.viewmodel.ListingState
import com.comfort.app.viewmodel.SharePickerViewModel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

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

private enum class SharePickerSubScreen { COMMANDS, TEMPLATES, VIEW_TEMPLATES }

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


/** Shown when a link is shared in from another app (and instant mode is off): lets the user
 * preview the gallery's items and pick which ones to actually download, instead of always
 * fetching everything. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SharePickerScreen(
    url: String,
    onDismiss: () -> Unit,
    onDownload: (url: String, options: SharePickerOptions) -> Unit,
    modifier: Modifier = Modifier,
    onHeightChange: (Dp) -> Unit = {},
    // ShareActivity already runs this exact listing pass once itself, to decide whether this
    // gallery item-picker is even the right UI to show (see its own doc comment) or a single
    // detected video should skip straight to DownloadPreviewSheet instead. Reusing that result
    // here avoids a second, redundant network round trip for every share — real cost on sites
    // like Twitter/Reddit that need a fresh guest-token/auth request per listing attempt. Null
    // (the default) means "fetch it myself," unchanged from every other caller of this screen.
    preloadedResult: ListingResult? = null,
    // Listing again: "Retry preview", the network coming back, a login. The callers pass the
    // router's open(), which lists again and picks the sheet afresh — the router shows this picker
    // for any failed listing (a timeout, typically), and a single video that answers on the retry
    // belongs in the preview sheet (with Trim); retrying in place left it as a "1 of 1 selected"
    // picker. Null retries in place.
    onRetry: (() -> Unit)? = null,
    // Mixed photo+video posts: jumps straight to the video configure sheet without re-listing.
    onSwitchToVideoSheet: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    // The listing, the selection and the duplicate check live in SharePickerViewModel, scoped to
    // this sheet so every share starts fresh. The quality override and the login dialog stay here.
    val sheetViewModelOwner = rememberSheetViewModelStoreOwner()
    val picker: SharePickerViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        viewModelStoreOwner = sheetViewModelOwner,
        key = url,
    ) { SharePickerViewModel(context.applicationContext as android.app.Application, url, preloadedResult) }
    val state by picker.state.collectAsState()
    val items by picker.items.collectAsState()
    val errorMessage by picker.errorMessage.collectAsState()
    val selectedNums by picker.selectedNums.collectAsState()
    val itemFilter by picker.itemFilter.collectAsState()
    val selectedCount by picker.selectedCount.collectAsState()
    val allSelected by picker.allSelected.collectAsState()
    val isDuplicate by picker.isDuplicate.collectAsState()
    var showLoginDialog by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // Seeded from any matching per-site download rule, then the global Settings defaults.
    val siteProfile = remember(url) { com.comfort.app.data.SiteProfiles.forUrl(context, url) }
    var selectedQuality by remember { mutableStateOf<VideoQuality?>(null) }
    // Collapsible download options (matching DownloadPreviewSheet's defaults and mutual exclusion).
    var optionsExpanded by remember { mutableStateOf(false) }
    var privateDownload by remember { mutableStateOf(siteProfile?.isPrivate ?: PrivateVault.privateByDefault(context)) }
    var incognito by remember { mutableStateOf(!privateDownload && GalleryDlPreferences.isIncognitoDefault(context)) }
    var privateWarning by remember { mutableStateOf(false) }
    var imageSaveFormat by remember { mutableStateOf(siteProfile?.resolvedImageSaveFormat() ?: ImageSaveFormat.ORIGINAL) }
    var commands by remember { mutableStateOf<List<String>>(emptyList()) }
    var filenameTemplate by remember { mutableStateOf<String?>(siteProfile?.filenameTemplate) }
    var subScreen by remember { mutableStateOf<SharePickerSubScreen?>(null) }
    var savedCommands by remember { mutableStateOf<List<String>>(emptyList()) }
    var savedTemplate by remember { mutableStateOf<String?>(null) }
    if (privateWarning) {
        PrivateWarningDialog(
            onConfirm = {
                privateWarning = false
                PrivateVault.setWarned(context)
                privateDownload = true
                incognito = false
            },
            onDismiss = { privateWarning = false },
        )
    }
    fun openSubScreen(target: SharePickerSubScreen) {
        savedCommands = commands
        savedTemplate = filenameTemplate
        subScreen = target
    }
    fun revertSubScreen() {
        commands = savedCommands
        filenameTemplate = savedTemplate
        subScreen = null
    }
    fun commitSubScreen() {
        subScreen = null
    }
    BackHandler(enabled = subScreen != null) {
        if (subScreen == SharePickerSubScreen.VIEW_TEMPLATES) {
            subScreen = SharePickerSubScreen.TEMPLATES
        } else {
            revertSubScreen()
        }
    }
    val activeOptionsCount = activeSharePickerOptionCount(
        isPrivate = privateDownload,
        incognito = incognito,
        imageSaveFormat = imageSaveFormat,
        filenameTemplate = filenameTemplate,
        commandCount = commands.size,
    )
    val isNetworkAvailable = rememberIsNetworkAvailable()
    var wasNetworkUnavailable by remember { mutableStateOf(false) }
    LaunchedEffect(isNetworkAvailable) {
        if (!isNetworkAvailable) {
            wasNetworkUnavailable = true
        } else if (wasNetworkUnavailable && state == ListingState.ERROR) {
            wasNetworkUnavailable = false
            onRetry?.invoke() ?: picker.retry()
        }
    }

    val (photoNums, videoNums) = remember(items) { partitionGalleryItemNums(items) }
    // Whether any item this listing found is a video — gates both the play-icon overlay on that
    // item's thumbnail and the quality picker strip, since there's nothing to pick a quality for
    // in an all-image gallery.
    val hasVideoItems = videoNums.isNotEmpty()
    val isMixedCarousel = photoNums.isNotEmpty() && videoNums.isNotEmpty()

    LaunchedEffect(hasVideoItems) {
        if (hasVideoItems && selectedQuality == null) {
            selectedQuality = siteProfile?.resolvedVideoQuality() ?: GalleryDlPreferences.getVideoQuality(context)
        }
    }

    // Sizes the sheet to fit however many rows the picker actually needs (a 2-image post
    // shouldn't get the same tall sheet as a 40-image profile), capped so it never exceeds a
    // comfortable fraction of the screen — beyond that the grid scrolls internally instead.
    val configuration = LocalConfiguration.current
    // The bars' real heights (the Scaffold's padding: the handle and title above; the Download
    // button and the navigation bar below). Guessed at 84 dp each, the bottom one came up short
    // by the navigation bar, and the last row of a gallery that should have fit was cut off.
    var topBarHeight by remember { mutableStateOf(108.dp) }
    var bottomBarHeight by remember { mutableStateOf(124.dp) }
    val errorNeedsLogin = remember(errorMessage) {
        errorMessage?.let { msg ->
            listOf("login", "cookie", "sign in", "sign-in", "authentication").any { msg.contains(it, ignoreCase = true) }
        } == true
    }

    LaunchedEffect(
        state,
        items.size,
        hasVideoItems,
        errorNeedsLogin,
        optionsExpanded,
        subScreen,
        configuration.screenWidthDp,
        configuration.screenHeightDp,
        topBarHeight,
        bottomBarHeight,
    ) {
        // The quality picker strip (section label + a row of chips) only renders when the
        // listing actually contains a video — has to be accounted for here too, or the sheet
        // ends up too short and the strip gets clipped/scrolled instead of just fitting.
        val qualityStripHeight = if (hasVideoItems) 76.dp else 0.dp
        val baseTarget = if (state == ListingState.LOADED && items.isNotEmpty()) {
            val gridPadding = 24.dp
            val gridVerticalPadding = 16.dp
            val spacing = 8.dp
            // Matches the grid below: fewer than 3 items gets that many columns instead of always
            // reserving 3, so a lone item's cell actually fills the row's width instead of sitting
            // pinned to the left with two empty columns of dead space next to it.
            val columns = minOf(items.size, 3)
            val cellSize = (configuration.screenWidthDp.dp - gridPadding - spacing * (columns - 1)) / columns
            val rows = ceil(items.size / columns.toFloat()).toInt()
            // The compact 16:9-plus-caption treatment only ever applies to a single, full-row video
            // item (see the grid below) — a multi-item grid (whether all-video or mixed) uses the
            // same square cells as photos throughout, so the shorter estimate only applies to that
            // one specific case.
            val singleVideoItem = items.size == 1 && items.first().filename?.let(VideoSiteRouter::isVideoFilename) == true
            val rowHeight = if (singleVideoItem) cellSize * 9f / 16f + 36.dp else cellSize
            val gridHeight = rowHeight * rows + spacing * (rows - 1).coerceAtLeast(0) + gridVerticalPadding
            topBarHeight + qualityStripHeight + gridHeight + bottomBarHeight
        } else if (state == ListingState.ERROR) {
            // Top bar + icon + title + error message + up to five stacked actions
            // (Log in when auth-gated, Retry preview, Try downloading anyway, Save for later, Cancel).
            topBarHeight + if (errorNeedsLogin) 520.dp else 460.dp
        } else {
            280.dp
        }
        // Give Extra commands / Filename templates comfortable vertical room even on a 2-photo post.
        val target = if (subScreen != null) maxOf(baseTarget, 520.dp) else baseTarget
        val maxHeight = (configuration.screenHeightDp.dp * 0.92f).coerceAtLeast(120.dp)
        val minHeight = minOf(280.dp, maxHeight)
        onHeightChange(target.coerceIn(minHeight, maxHeight))
    }

    LaunchedEffect(state) {
        if (state == ListingState.UNAVAILABLE) {
            // No picker ever shown for this case (listing genuinely couldn't be previewed) — same
            // "no button, so no confirmation to already have given" reasoning as MultiLinkHandler,
            // not forced: a duplicate here still just folds into the normal skip-and-record.
            onDownload(url, SharePickerOptions())
        }
    }

    fun copyCurrentLink() {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(context.getString(R.string.link), url)))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(context, context.getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun saveLinkForLater() {
        val added = SavedLinks.add(context, url)
        Toast.makeText(
            context,
            context.getString(if (added) R.string.saved_for_later else R.string.already_saved_for_later),
            Toast.LENGTH_SHORT,
        ).show()
        onDismiss()
    }

    Box(modifier = modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // A drag-handle-style bar so the picker reads visually as a standard M3 bottom sheet
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 4.dp)
                        .width(32.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                )
                // Top action row matching the video configure sheet: Copy link + Save for later on
                // the left, Select all / Deselect all in the middle, Close on the right.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalIconButton(onClick = ::copyCurrentLink, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy_link))
                        }
                        FilledTonalIconButton(onClick = ::saveLinkForLater, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Outlined.SaveClock, contentDescription = stringResource(R.string.save_for_later))
                        }
                    }
                    if (state == ListingState.LOADED) {
                        TextButton(onClick = { picker.toggleAll() }, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                            Text(if (allSelected) stringResource(R.string.deselect_all) else stringResource(R.string.select_all))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state == ListingState.LOADED && onSwitchToVideoSheet != null) {
                            FilledTonalIconButton(onClick = onSwitchToVideoSheet, modifier = Modifier.size(44.dp)) {
                                Icon(Icons.AutoMirrored.Outlined.List, contentDescription = stringResource(R.string.switch_to_video_sheet))
                            }
                        }
                        FilledTonalIconButton(onClick = onDismiss, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Outlined.HighlightOff, contentDescription = stringResource(R.string.action_cancel))
                        }
                    }
                }
                // Selection count + Photos/Videos quick-select chips on mixed posts.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when (state) {
                            ListingState.LOADED -> stringResource(R.string.x_of_x_selected, selectedCount, items.size)
                            ListingState.ERROR -> stringResource(R.string.preview_unavailable)
                            else -> stringResource(R.string.loading)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (state == ListingState.LOADED && isMixedCarousel) {
                        var preFilterSelection by remember(url) { mutableStateOf<Set<Int>?>(null) }
                        val allNums = remember(items) { items.mapTo(LinkedHashSet()) { it.num } }
                        Spacer(Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            PreviewChip(
                                label = stringResource(R.string.file_type_photo),
                                selected = selectedNums == photoNums,
                                icon = Icons.Outlined.Image,
                                shape = FIRST_CHIP_SHAPE,
                                onClick = {
                                    val (next, saved) = toggleQuickFilterSelection(
                                        currentSelection = selectedNums,
                                        targetNums = photoNums,
                                        otherTargetNums = videoNums,
                                        allNums = allNums,
                                        savedBeforeFilter = preFilterSelection,
                                    )
                                    preFilterSelection = saved
                                    picker.selectNums(next)
                                },
                            )
                            PreviewChip(
                                label = stringResource(R.string.file_type_video),
                                selected = selectedNums == videoNums,
                                icon = Icons.Outlined.Movie,
                                shape = LAST_CHIP_SHAPE,
                                onClick = {
                                    val (next, saved) = toggleQuickFilterSelection(
                                        currentSelection = selectedNums,
                                        targetNums = videoNums,
                                        otherTargetNums = photoNums,
                                        allNums = allNums,
                                        savedBeforeFilter = preFilterSelection,
                                    )
                                    preFilterSelection = saved
                                    picker.selectNums(next)
                                },
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (state == ListingState.LOADED) {
                // "Start at…" (StartAtDialog), as the preview sheet's: added now, started then.
                var startAt by remember { mutableStateOf<Long?>(null) }
                LaunchedEffect(startAt) {
                    val at = startAt ?: return@LaunchedEffect
                    kotlinx.coroutines.delay((at - System.currentTimeMillis()).coerceAtLeast(0L))
                    startAt = null
                }
                var showStartAt by remember { mutableStateOf(false) }
                if (showStartAt) {
                    StartAtDialog(
                        initial = startAt,
                        onDismiss = { showStartAt = false },
                        onPicked = { at -> startAt = at; showStartAt = false },
                        onRemove = if (startAt != null) ({ startAt = null; showStartAt = false }) else null,
                    )
                }
                val startAtLabel = startAt?.let {
                    stringResource(R.string.starts_at_x, android.text.format.DateFormat.getTimeFormat(androidx.compose.ui.platform.LocalContext.current).format(java.util.Date(it)))
                }
                val optionsChevronRotation by animateFloatAsState(
                    targetValue = if (optionsExpanded) 180f else 0f,
                    animationSpec = tween(200),
                    label = "pickerOptionsChevron",
                )
                val sheetSurface = MaterialTheme.colorScheme.surface
                val chipContainerColor = sheetSurface.copy(alpha = 0.88f)
                var saveAsMenuOpen by remember { mutableStateOf(false) }
                var optionsPillHeightPx by remember { mutableFloatStateOf(0f) }
                val optionsBackdropAlpha by animateFloatAsState(
                    targetValue = if (optionsExpanded) 1f else 0f,
                    animationSpec = tween(220),
                    label = "pickerOptionsBackdropAlpha",
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            if (optionsBackdropAlpha > 0.001f) {
                                // Only appears while the expanded options are visible, starts
                                // strictly below the Options pill so the pill floats freely over
                                // the photos, and settles into a slightly see-through wash in one
                                // continuous gradient pass (no seam between fade and bottom fill).
                                val topPadPx = 6.dp.toPx()
                                val fadeStartY = (topPadPx + optionsPillHeightPx).coerceAtMost(size.height)
                                val totalHeight = size.height - fadeStartY
                                if (totalHeight > 0f) {
                                    val fadeFraction = (92.dp.toPx() / totalHeight).coerceIn(0.01f, 1f)
                                    val maxAlpha = 0.84f * optionsBackdropAlpha
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            colorStops = arrayOf(
                                                0.00f * fadeFraction to sheetSurface.copy(alpha = 0.00f),
                                                0.18f * fadeFraction to sheetSurface.copy(alpha = 0.07f * maxAlpha),
                                                0.36f * fadeFraction to sheetSurface.copy(alpha = 0.21f * maxAlpha),
                                                0.54f * fadeFraction to sheetSurface.copy(alpha = 0.43f * maxAlpha),
                                                0.72f * fadeFraction to sheetSurface.copy(alpha = 0.67f * maxAlpha),
                                                0.88f * fadeFraction to sheetSurface.copy(alpha = 0.88f * maxAlpha),
                                                fadeFraction to sheetSurface.copy(alpha = maxAlpha),
                                                1.00f to sheetSurface.copy(alpha = maxAlpha),
                                            ),
                                            startY = fadeStartY,
                                            endY = size.height,
                                        ),
                                        topLeft = Offset(0f, fadeStartY),
                                        size = Size(size.width, totalHeight),
                                    )
                                }
                            }
                        }
                        .padding(top = 6.dp, bottom = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Collapsible Options pill floating over the photos (never on the backdrop).
                    Surface(
                        onClick = { optionsExpanded = !optionsExpanded },
                        modifier = Modifier.onSizeChanged { optionsPillHeightPx = it.height.toFloat() },
                        shape = CircleShape,
                        shadowElevation = 2.dp,
                        color = if (optionsExpanded || activeOptionsCount > 0) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (optionsExpanded || activeOptionsCount > 0) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                        ) {
                            Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = if (activeOptionsCount > 0) {
                                    stringResource(R.string.picker_options_count, activeOptionsCount)
                                } else {
                                    stringResource(R.string.picker_options)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Icon(
                                Icons.Outlined.KeyboardArrowUp,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = optionsChevronRotation },
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = optionsExpanded,
                        enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                        exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // Row 1: Private · Incognito · Save as
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Spacer(modifier = Modifier.width(16.dp))
                                PreviewChip(
                                    label = stringResource(R.string.private_chip),
                                    selected = privateDownload,
                                    icon = Icons.Outlined.Lock,
                                    shape = FIRST_CHIP_SHAPE,
                                    containerColor = chipContainerColor,
                                    onClick = {
                                        when {
                                            privateDownload -> privateDownload = false
                                            !PrivateVault.canLock(context) ->
                                                Toast.makeText(context, context.getString(R.string.private_needs_screen_lock), Toast.LENGTH_LONG).show()
                                            !PrivateVault.warned(context) -> privateWarning = true
                                            else -> {
                                                privateDownload = true
                                                incognito = false
                                            }
                                        }
                                    },
                                )
                                PreviewChip(
                                    label = stringResource(R.string.incognito),
                                    selected = incognito,
                                    icon = ImageVector.vectorResource(id = R.drawable.ic_domino_mask),
                                    shape = MIDDLE_CHIP_SHAPE,
                                    containerColor = chipContainerColor,
                                    onClick = {
                                        incognito = !incognito
                                        if (incognito) privateDownload = false
                                    },
                                )
                                Box {
                                    PreviewChip(
                                        label = if (imageSaveFormat == ImageSaveFormat.ORIGINAL) {
                                            stringResource(R.string.save_as)
                                        } else {
                                            stringResource(R.string.save_as_x, imageSaveFormat.label)
                                        },
                                        selected = imageSaveFormat != ImageSaveFormat.ORIGINAL,
                                        icon = Icons.Outlined.Image,
                                        shape = LAST_CHIP_SHAPE,
                                        containerColor = chipContainerColor,
                                        onClick = { saveAsMenuOpen = true },
                                    )
                                    DropdownMenu(
                                        expanded = saveAsMenuOpen,
                                        onDismissRequest = { saveAsMenuOpen = false },
                                        shape = MaterialTheme.shapes.extraLarge,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        tonalElevation = 0.dp,
                                        shadowElevation = 3.dp,
                                        modifier = Modifier.width(264.dp),
                                    ) {
                                        Text(
                                            stringResource(R.string.save_pictures_as),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 6.dp),
                                        )
                                        ImageSaveFormat.entries.forEach { option ->
                                            val selected = option == imageSaveFormat
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                                    .clip(MaterialTheme.shapes.large)
                                                    .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                                    .selectable(selected = selected, role = Role.RadioButton) {
                                                        imageSaveFormat = option
                                                        saveAsMenuOpen = false
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = if (option == ImageSaveFormat.ORIGINAL) {
                                                            stringResource(R.string.save_as_original)
                                                        } else {
                                                            option.label
                                                        },
                                                        style = MaterialTheme.typography.titleSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                                                    )
                                                    Text(
                                                        text = stringResource(
                                                            when (option) {
                                                                ImageSaveFormat.ORIGINAL -> R.string.save_as_original_hint
                                                                ImageSaveFormat.JPG -> R.string.save_as_jpg_hint
                                                                ImageSaveFormat.PNG -> R.string.save_as_png_hint
                                                                ImageSaveFormat.WEBP -> R.string.save_as_webp_hint
                                                                ImageSaveFormat.CBZ -> R.string.save_as_cbz_hint
                                                            },
                                                        ),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                if (selected) {
                                                    Spacer(Modifier.width(8.dp))
                                                    Icon(
                                                        Icons.Outlined.Check,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.width(16.dp))
                            }
                            // Row 2: Filename Templates · Add extra commands
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Spacer(modifier = Modifier.width(16.dp))
                                PreviewChip(
                                    label = stringResource(R.string.filename_templates),
                                    selected = !filenameTemplate.isNullOrBlank(),
                                    icon = Icons.Outlined.Tag,
                                    shape = FIRST_CHIP_SHAPE,
                                    containerColor = chipContainerColor,
                                    onClick = { openSubScreen(SharePickerSubScreen.TEMPLATES) },
                                )
                                PreviewChip(
                                    label = if (commands.isNotEmpty()) stringResource(R.string.commands_x, commands.size) else stringResource(R.string.add_extra_commands),
                                    selected = commands.isNotEmpty(),
                                    icon = Icons.Outlined.Terminal,
                                    shape = LAST_CHIP_SHAPE,
                                    containerColor = chipContainerColor,
                                    onClick = { openSubScreen(SharePickerSubScreen.COMMANDS) },
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                            }
                        }
                    }

                    // 24dp horizontal inset matches MainScreen's own bottom nav pill's margin,
                    // so this button reads the same width as that pill rather than a narrower one.
                    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 10.dp)) {
                        // The preview sheet's split button: Download, and Start at… on its trailing half.
                        val outer = 28.dp
                        val inner = 4.dp
                        Row(modifier = Modifier.fillMaxWidth().height(56.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Button(
                                onClick = {
                                    onDownload(
                                        url,
                                        SharePickerOptions(
                                            itemFilter = itemFilter,
                                            // If all items are selected on a listing truncated at
                                            // MAX_ITEMS (200), the true gallery total is unknown.
                                            totalItems = if (itemFilter == null && items.size >= com.comfort.app.util.GalleryDlListing.MAX_ITEMS) 0 else selectedCount,
                                            videoQuality = if (hasVideoItems) selectedQuality else null,
                                            forceDuplicate = isDuplicate,
                                            startAt = startAt?.takeIf { it > System.currentTimeMillis() },
                                            extraCommands = commands.joinToString(" ").takeIf { it.isNotBlank() },
                                            filenameTemplate = filenameTemplate?.takeIf { it.isNotBlank() },
                                            imageSaveFormat = imageSaveFormat,
                                            incognito = incognito,
                                            isPrivate = privateDownload,
                                        ),
                                    )
                                },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                shape = RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner),
                                enabled = selectedNums.isNotEmpty(),
                            ) {
                                Icon(if (startAt != null) Icons.Outlined.Schedule else Icons.Outlined.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                // The selection's size when every selected item reported one (gallery-dl /
                                // Instaloader listings ask the media server) — never a partial sum.
                                val selectedSize = items.filter { it.num in selectedNums }
                                    .takeIf { picked -> picked.isNotEmpty() && picked.all { it.sizeBytes != null } }
                                    ?.sumOf { it.sizeBytes!! }
                                val sizeSuffix = selectedSize?.let { " · ${formatFilesize(it)}" } ?: ""
                                Text(
                                    startAtLabel?.let { "$it · $selectedCount" }
                                        ?: ((if (isDuplicate) stringResource(R.string.redownload_x, selectedCount) else stringResource(R.string.download_x, selectedCount)) + sizeSuffix),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Button(
                                onClick = { showStartAt = true },
                                enabled = selectedNums.isNotEmpty(),
                                modifier = Modifier.width(64.dp).fillMaxHeight(),
                                shape = RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer),
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Icon(Icons.Outlined.Schedule, contentDescription = stringResource(R.string.start_at), modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                }
            }
        },
    ) { paddingValues ->
        val padTop = paddingValues.calculateTopPadding()
        val padBottom = paddingValues.calculateBottomPadding()
        androidx.compose.runtime.SideEffect {
            topBarHeight = padTop
            if (state == ListingState.LOADED) bottomBarHeight = padBottom
        }
        // The grid runs under the Download bar (its own bottom padding keeps the last row clear of
        // it), so a scrolled grid goes all the way down instead of stopping at a blank band.
        Column(modifier = Modifier.padding(top = padTop, bottom = if (state == ListingState.LOADED) 0.dp else padBottom).fillMaxSize()) {
            // Shown above whatever the picker is doing (still loading, or already showing the
            // grid) — the ERROR state already explains itself in detail, so this would just be
            // redundant clutter there. A dropped connection here means the listing that's either
            // in flight or about to be acted on (tapping Download) is heading for the same kind of
            // silent failure the picker's own error card exists to catch, just before it happens.
            if (!isNetworkAvailable && state != ListingState.ERROR) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.WifiOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.no_internet_connection),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
            Box(modifier = Modifier.weight(1f)) {
            when (state) {
                ListingState.LOADING -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        // Material 3 Expressive's shape-morphing indicator.
                        androidx.compose.material3.LoadingIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(56.dp).semantics {
                                contentDescription = context.getString(R.string.loading_gallery_preview)
                            },
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            stringResource(R.string.looking_at_what_s_there),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                ListingState.ERROR -> {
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
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        Spacer(Modifier.height(20.dp))
                        if (errorNeedsLogin) {
                            Button(
                                onClick = { showLoginDialog = true },
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                shape = com.comfort.app.theme.ContinuousCapsuleShape,
                            ) {
                                Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.log_in))
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        OutlinedButton(
                            onClick = { onRetry?.invoke() ?: picker.retry() },
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.retry_preview))
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            // Same "no confirmed duplicate-aware button" reasoning as the
                            // UNAVAILABLE branch above — a genuine listing failure means there was
                            // never a real isDuplicate check to have shown the user in the first
                            // place, so this still just folds into the normal skip-and-record
                            // rather than forcing through.
                            onClick = { onDownload(url, SharePickerOptions()) },
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Text(stringResource(R.string.try_downloading_anyway))
                        }
                        Spacer(Modifier.height(10.dp))
                        // Offline, or the site's down: kept on Home's saved links for later.
                        OutlinedButton(
                            onClick = {
                                val added = com.comfort.app.data.SavedLinks.add(context, url)
                                android.widget.Toast.makeText(
                                    context,
                                    context.getString(if (added) R.string.saved_for_later else R.string.already_saved_for_later),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Icon(Icons.Outlined.SaveClock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.save_for_later))
                        }
                        Spacer(Modifier.height(10.dp))
                        TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth(), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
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
                            onDismiss = { showLoginDialog = false },
                            onCookiesSaved = {
                                showLoginDialog = false
                                // Cookies just changed — the same URL is worth re-listing rather
                                // than leaving the user stuck on the same error they just fixed.
                                onRetry?.invoke() ?: picker.retry()
                            },
                        )
                    }
                }
                ListingState.UNAVAILABLE -> {
                    // Handled by the LaunchedEffect above (falls back to a full download); this
                    // frame is only visible for an instant before onDismiss/onDownload fires.
                }
                ListingState.LOADED -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (hasVideoItems) {
                            Column(modifier = Modifier.padding(vertical = 8.dp)) {
                                Text(
                                    stringResource(R.string.video_quality),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    // Bleed past this section's own 16dp side margin (pulled out of
                                    // the parent Column above, which used to apply it around both
                                    // this row and the label) so the scrollable viewport spans the
                                    // full screen width instead of stopping short at that margin on
                                    // either side — same bug/fix as the Downloads settings page's
                                    // own Video quality row (ProcessingSettings.kt) and Home's
                                    // Recently-downloaded strip (MainScreen.kt): a trailing
                                    // Modifier.padding() looks identical at rest but caps the row's
                                    // own scrollable width, a bleed measured via a custom layout{}
                                    // plus content padding *after* horizontalScroll() doesn't.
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
                                            onClick = { selectedQuality = quality },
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
                        LazyVerticalGrid(
                            // Same reasoning as the height calculation above — caps at 3 but never
                            // reserves more columns than there are items to fill them.
                            columns = GridCells.Fixed(minOf(items.size, 3)),
                            // No top padding: the title row's own space is enough, and a scrolled
                            // grid then meets the title instead of vanishing into a blank band.
                            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp + padBottom),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                        // listIndex, not num — see GalleryItem's own doc comment: num is only
                        // guaranteed unique within one source's own file sequence, not across a
                        // listing spanning several separate posts (a subreddit-index URL, e.g.),
                        // and reused duplicate keys crash LazyVerticalGrid outright.
                        items(items, key = { it.listIndex }) { item ->
                            val selected = item.num in selectedNums
                            val isVideo = item.filename?.let(VideoSiteRouter::isVideoFilename) == true
                            val toggle = { picker.toggleItem(item.num) }

                            // The shorter 16:9-plus-caption treatment is reserved for the single,
                            // full-row video case — a lone video post filling the entire row at a
                            // full 1:1 square read as oversized for just a play icon. In a multi-item
                            // grid (a carousel mixing photos and videos, or several videos at once)
                            // every cell stays the same square size regardless of type instead —
                            // a video tile a different shape/size than its photo neighbors in the
                            // same grid looked broken rather than intentional (reported live: "make
                            // the video thumbnail the same size as the picture thumbnail").
                            val compactVideo = isVideo && items.size == 1
                            val itemType = stringResource(if (isVideo) R.string.video else R.string.image)
                            val itemName = item.title ?: item.filename ?: stringResource(R.string.item_x, item.num)
                            val itemA11yLabel = stringResource(
                                if (selected) R.string.item_a11y_selected else R.string.item_a11y_not_selected, itemType, itemName,
                            )
                            Column(
                                modifier = Modifier
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Checkbox
                                        this.selected = selected
                                        contentDescription = itemA11yLabel
                                    }
                                    .clickable(
                                        onClick = toggle,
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
                                val imageRequest = remember(item.url, url, context) {
                                    coil.request.ImageRequest.Builder(context)
                                        .data(item.url)
                                        .crossfade(true)
                                        // Many sites (Instagram included) reject hotlinked image
                                        // requests without a browser-like UA and a same-site
                                        // Referer, so the preview would otherwise come back blank.
                                        .addHeader(
                                            "User-Agent",
                                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36",
                                        )
                                        .addHeader("Referer", url)
                                        .build()
                                }
                                coil.compose.SubcomposeAsyncImage(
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
                                        .background(if (selected) Color.Black.copy(alpha = 0.15f) else Color.Black.copy(alpha = 0.35f))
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
                                            // Nudged right so the triangle's own visual weight
                                            // (its point sits left of the glyph's bounding box)
                                            // actually looks centered inside the circle.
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
                        }
                    }
                }
            }
            }
        }
    }

    // Overlay panel for Extra commands and Filename templates (reusing DownloadPreviewSheet's sub-screens).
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
                revertSubScreen()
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
        exit = if (subDragDismissed[0]) ExitTransition.None else fadeOut(tween(com.comfort.app.theme.SHEET_SOFT_EXIT_MS, easing = androidx.compose.animation.core.FastOutLinearInEasing)),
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
                                if (!moved) revertSubScreen()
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
        enter = slideInVertically(com.comfort.app.theme.sheetOpenSpec()) { it } + fadeIn(tween(240)),
        exit = if (subDragDismissed[0]) {
            ExitTransition.None
        } else {
            slideOutVertically(com.comfort.app.theme.sheetSoftHideSpec()) { it } +
                fadeOut(tween(com.comfort.app.theme.SHEET_SOFT_EXIT_MS, easing = androidx.compose.animation.core.FastOutLinearInEasing))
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
                shape = com.comfort.app.theme.SheetTopShape,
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
                                        totalItems = if (itemFilter == null && items.size >= com.comfort.app.util.GalleryDlListing.MAX_ITEMS) 0 else selectedCount,
                                    ),
                                    commands = commands,
                                    onCommandsChange = { commands = it },
                                    onCopy = { text ->
                                        scope.launch {
                                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(context.getString(R.string.current_command), text)))
                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                                Toast.makeText(context, context.getString(R.string.command_copied), Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                    onCancel = ::revertSubScreen,
                                    onDone = ::commitSubScreen,
                                )
                                SharePickerSubScreen.TEMPLATES -> FilenameTemplatesScreen(
                                    current = filenameTemplate ?: GalleryDlPreferences.getFilenameFormat(context),
                                    onApply = { filenameTemplate = it },
                                    onViewTemplates = { subScreen = SharePickerSubScreen.VIEW_TEMPLATES },
                                    onCancel = ::revertSubScreen,
                                    onDone = ::commitSubScreen,
                                )
                                SharePickerSubScreen.VIEW_TEMPLATES -> ViewTemplatesScreen(
                                    onBack = { subScreen = SharePickerSubScreen.TEMPLATES },
                                    onPick = {
                                        filenameTemplate = it
                                        subScreen = SharePickerSubScreen.TEMPLATES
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
}
