@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility

import androidx.compose.foundation.layout.statusBarsIgnoringVisibility

import androidx.compose.foundation.layout.windowInsetsPadding

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import android.content.ClipData
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.viewmodel.DownloadsViewModel
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.rememberIsNetworkAvailable
import com.comfort.app.util.rememberIsReducedMotionEnabled
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// The Scaffold has no top or bottom bar: the collapsing header measures the status bar itself and
// the list pads for the nav bar, so its content padding goes unused.
@android.annotation.SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    viewModel: DownloadsViewModel,
    onBack: () -> Unit,
    // The navigation bar over this screen (its Queue tab on, GestureSettings.queueInNavBar).
    navBarShown: Boolean = false,
    // The Queue as a tab of the navigation bar: no back arrow (the bar's other tabs leave it).
    asTab: Boolean = false,
    // False while MainScreen keeps this composed but hidden (keptTabs): no BackHandler, filter
    // swipe, chip nudge or duplicate SnackbarHost while off-screen.
    isVisible: Boolean = true,
) {
    val queueItems by viewModel.queueShownFlow.collectAsStateWithLifecycle()
    val isGloballyPaused by viewModel.isGloballyPaused.collectAsStateWithLifecycle()
    val downloadItemNames by com.comfort.app.data.DownloadNotes.items.collectAsStateWithLifecycle()
    val downloadNotes by com.comfort.app.data.DownloadNotes.notes.collectAsStateWithLifecycle()
    // A locked private download's card says nothing of what it's fetching (queueShownFlow): not
    // the song or video it's on, nor an engine's note, which can name it.
    val privateUnlocked by com.comfort.app.data.PrivateVault.unlocked.collectAsStateWithLifecycle()
    // The app's one snackbar host (MainScreen's): drawn here while the Queue is open, and under the
    // pages again once it closes, so a delete's Undo carries on there instead of being committed.
    val snackbars = LocalAppSnackbars.current
    // (Finished/failed snackbars: MainScreen's, on every page.)
    var helpOpen by remember { mutableStateOf(false) }
    if (helpOpen) QueueHelpSheet(onDismiss = { helpOpen = false })
    // Every delete on this screen (bulk, one item's "Remove", swipe-to-dismiss) is undoable —
    // see rememberUndoableDelete.
    val requestDelete = rememberUndoableDelete(viewModel)

    // Lets a QUEUED item's card explain *why* it's stuck (no usable network right now) instead of
    // just "Waiting to start…" forever with no visible reason — reproduced live: a WorkManager job
    // sitting on an unsatisfied CONNECTIVITY constraint because the current Wi-Fi network was
    // connected but never validated by the OS (some hotspot/captive-portal setups never do).
    val isNetworkAvailable = rememberIsNetworkAvailable()
    // Downloads held only for a connection (see the Running tab's empty state).
    val waitingForNetwork = if (isNetworkAvailable) 0 else queueItems.count { it.status == DownloadStatus.QUEUED }
    val queueContext = LocalContext.current
    // better-interface review: the scroll rise motion and the wavy progress indicator's wave
    // motion in QueueItemCard respect the OS-level reduce-motion setting.
    val reducedMotion = rememberIsReducedMotionEnabled()
    // Starts the delete exit animation immediately on tap (before hideForDeletion's 120 ms delay)
    // so the card responds on frame 0 instead of pausing before fading/collapsing out.
    val deleteAnimScope = rememberCoroutineScope()
    var pendingDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    fun deleteWithAnimation(ids: Set<String>) {
        if (ids.isEmpty()) return
        if (!reducedMotion) {
            pendingDeleteIds = pendingDeleteIds + ids
            deleteAnimScope.launch {
                delay(600L)
                pendingDeleteIds = pendingDeleteIds - ids
            }
        }
        requestDelete(ids)
    }
    var selectedFilter by remember { mutableStateOf("Running") }
    val filters = listOf("Running", "In Queue", "Paused", "Scheduled", "Errored", "Cancelled")

    // Multi-select: entered via a long-press on any card's thumbnail (see QueueItemCard/StoppedRow),
    // not a dedicated mode toggle — matches how the request was framed ("make cards selectable by
    // long pressing"). selectedIds is cleared (which also drops back out of selection mode, see
    // toggleSelected below) whenever the filter tab changes, since a selection tied to one status
    // list stops making sense once a different list is showing.
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // The selection's bulk edit sheet (QueueBulkEditSheet), for these downloads.
    var bulkEditIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // The selection's Start at… dialog, for these downloads (see startAtRows).
    var startAtIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    if (bulkEditIds.isNotEmpty()) {
        QueueBulkEditSheet(
            count = bulkEditIds.size,
            onApply = { quality, outputFormat, audioFormat ->
                viewModel.editDownloads(bulkEditIds, quality, outputFormat, audioFormat)
                bulkEditIds = emptySet()
                selectedIds = emptySet()
            },
            onDismiss = { bulkEditIds = emptySet() },
        )
    }
    val selectionMode = selectedIds.isNotEmpty()
    // Selected in In Queue (or being edited in the sheet): on hold, so none starts while you
    // decide what to do with them. Released when they're no longer selected, or the Queue closes.
    // Only while the app's in front: left with some selected (Home, another app), they stayed
    // held till it was opened again, the downloads after them starting instead.
    val resumed by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow
        .collectAsStateWithLifecycle(minActiveState = androidx.lifecycle.Lifecycle.State.CREATED)
    val inFront = resumed.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    // The bulk edit's and Start at…'s stay held while their sheet is open, in front or not: let go,
    // some started and the edit chosen after left them out.
    val holding = (if (isVisible && inFront && selectedFilter == "In Queue") selectedIds else emptySet()) +
        (if (isVisible) bulkEditIds + startAtIds else emptySet())
    LaunchedEffect(holding) { viewModel.holdQueued(holding) }
    DisposableEffect(Unit) { onDispose { viewModel.holdQueued(emptySet()) } }
    // Long-press a card and drag: every one to the finger gets picked (DragSelect.kt).
    val dragSelect = rememberDragSelectState()
    fun toggleSelected(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    // What the cards read about the selection: lambdas they call while drawing or laying out, so a
    // selection change redraws them without recomposing them. Passed as values, every visible card
    // recomposed on each change: 25-80 ms frames entering or leaving selection, 25 ms a tap, with
    // a long Queue (measured on the release build).
    val selecting: () -> Boolean = remember { { selectedIds.isNotEmpty() } }
    val selectionProgressState = animateFloatAsState(if (selectionMode) 1f else 0f, tween(160), label = "selection")
    val selectionProgress: () -> Float = remember { { selectionProgressState.value } }
    // Takes priority over MainScreen's own predictive-back handling for this whole screen (a
    // system back press/gesture while selecting should clear the selection, not leave Queue
    // entirely) — same pattern already proven in DownloadsHistoryScreen's own multi-select.
    // Reproduced live before this: back while selecting jumped straight out to Library instead.
    BackHandler(enabled = selectionMode && isVisible) { selectedIds = emptySet() }
    val swipePages by com.comfort.app.data.GestureSettings.swipeBetweenPages.collectAsState()
    val queueSwipePages by com.comfort.app.data.GestureSettings.queueSwipePages.collectAsState()
    val swipeQueueTabs = !(asTab && queueSwipePages)
    // Swiping sideways moves between the filters, in their chips' order (PageSwipe.kt). Not while
    // selecting, or when Queue is in the nav bar and set to swipe between app pages instead.
    val filterSwipe = rememberPageSwipeState(
        current = filters.indexOf(selectedFilter),
        allowed = isVisible && !selectionMode && swipePages && swipeQueueTabs,
        pageCount = filters.size,
        // Quick swipes one after another each move a filter on, as swiping songs does.
        quickSwipes = true,
        onSettled = { selectedFilter = filters[it] },
    )

    // The "Add cookies" error-card action opens this for the failing item's own site, then
    // retries that same download once cookies are extracted.
    var cookieLoginTarget by remember { mutableStateOf<Pair<String, String>?>(null) } // (loginUrl, downloadId)
    // Holds just the id, not a captured DownloadEntity snapshot — resolving it live against
    // queueItems below means the open sheet always reflects this download's current error instead
    // of freezing whatever errorMessage/erroredAt it had at the moment the sheet was opened (e.g.
    // an auto-retry re-erroring with different text while the sheet is still up). Also means the
    // sheet auto-dismisses if the row disappears entirely (deleted, or moved out of ERRORED).
    var errorSheetItemId by remember { mutableStateOf<String?>(null) }
    val errorSheetItem = errorSheetItemId?.let { id -> queueItems.find { it.id == id } }
    errorSheetItem?.let { item ->
        ErrorDetailsSheet(
            item = item,
            onDismiss = { errorSheetItemId = null }
        )
    }

    // "Start at…" for a selection: every selected download at one time. Those that have left the
    // statuses a time applies to meanwhile are left out; with none left, it closes.
    val startAtRows = if (startAtIds.isEmpty()) emptyList() else queueItems.filter {
        it.id in startAtIds && it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.PAUSED, DownloadStatus.RUNNING)
    }
    if (startAtRows.isNotEmpty()) {
        val anyRunning = startAtRows.any { it.status == DownloadStatus.RUNNING }
        val timed = startAtRows.filter { it.scheduledAt != null && it.status != DownloadStatus.RUNNING }
        StartAtDialog(
            // Their time when they all have the same one.
            initial = startAtRows.map { it.scheduledAt }.distinct().singleOrNull().takeIf { !anyRunning },
            onDismiss = { startAtIds = emptySet() },
            onPicked = { at -> viewModel.scheduleAt(startAtRows.map { it.id }, at); startAtIds = emptySet(); selectedIds = emptySet() },
            onRemove = if (timed.isEmpty()) null else ({ viewModel.scheduleAt(timed.map { it.id }, null); startAtIds = emptySet(); selectedIds = emptySet() }),
            note = if (anyRunning) stringResource(R.string.start_at_running_note) else null,
        )
    }

    // "Start at…" on a waiting or paused card. By id, like the error sheet: it closes by itself if
    // the download starts or goes meanwhile.
    var startAtItemId by remember { mutableStateOf<String?>(null) }
    val startAtItem = startAtItemId?.let { id ->
        queueItems.find { it.id == id && it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.SCHEDULED, DownloadStatus.PAUSED, DownloadStatus.RUNNING) }
    }
    startAtItem?.let { item ->
        val running = item.status == DownloadStatus.RUNNING
        StartAtDialog(
            initial = item.scheduledAt.takeIf { !running },
            onDismiss = { startAtItemId = null },
            onPicked = { at -> startAtItemId = null; viewModel.scheduleAt(item.id, at) },
            // A running one has no time of its own to take off.
            onRemove = if (item.scheduledAt != null && !running) ({ startAtItemId = null; viewModel.scheduleAt(item.id, null) }) else null,
            note = if (running) stringResource(R.string.start_at_running_note) else null,
        )
    }
    
    cookieLoginTarget?.let { (loginUrl, downloadId) ->
        CookieLoginDialog(
            loginUrl = loginUrl,
            onDismiss = { cookieLoginTarget = null },
            onCookiesSaved = {
                cookieLoginTarget = null
                viewModel.retryDownload(downloadId)
            },
        )
    }

    // Reflects reality even if every download ended up PAUSED one at a time (not via this FAB) —
    // the button should still offer "Resume" rather than staying stuck on "Pause" against a queue
    // that has nothing left to pause.
    val hasActiveDownload = queueItems.any {
        it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.SCHEDULED
    }
    val hasPausedDownload = queueItems.any { it.status == DownloadStatus.PAUSED }
    val showResumeAction = isGloballyPaused || (!hasActiveDownload && hasPausedDownload)

    // Hoisted above the Scaffold so the FAB can react to both the current filter tab (Errored/
    // Cancelled get "Retry All" instead of Pause/Resume) and what's actually in it. No more
    // catch-all "All" tab — every status has its own explicit chip now, so this is exhaustive.
    fun itemsFor(filter: String) =
        queueItems.filter { item ->
            when (filter) {
                "Running" -> item.status == DownloadStatus.RUNNING
                "In Queue" -> item.status == DownloadStatus.QUEUED
                "Scheduled" -> item.status == DownloadStatus.SCHEDULED
                "Paused" -> item.status == DownloadStatus.PAUSED
                "Errored" -> item.status == DownloadStatus.ERRORED
                "Cancelled" -> item.status == DownloadStatus.CANCELLED
                else -> false
            }
        }
    val filteredItems = remember(queueItems, selectedFilter) { itemsFor(selectedFilter) }
    val retryAllStatus = when (selectedFilter) {
        "Errored" -> DownloadStatus.ERRORED
        "Cancelled" -> DownloadStatus.CANCELLED
        else -> null
    }

    // A selection tied to one status list stops making sense once a different list is showing.
    LaunchedEffect(selectedFilter) { selectedIds = emptySet() }

    // queueItems updates live from a background StateFlow, so a selected item can finish, error
    // out into a different tab's status, or get deleted while it's still selected — e.g. it
    // auto-retries and moves out of the Errored tab, or a bulk action elsewhere removes it. Drop
    // any selected id the instant it's no longer in filteredItems, so the selection count/actions
    // never operate on a phantom id that isn't even on screen any more.
    LaunchedEffect(filteredItems) {
        val visibleIds = filteredItems.mapTo(HashSet()) { it.id }
        if (selectedIds.any { it !in visibleIds }) {
            selectedIds = selectedIds intersect visibleIds
        }
    }

    // With the bar over the Queue, its floating buttons and messages sit above the bar: the
    // Scaffold places them over its bottom inset, and nothing else here uses that inset (the
    // list clears the bar with its own padding).
    val barInset = if (navBarShown) {
        (navBarClearance() - androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding() - 16.dp).coerceAtLeast(0.dp)
    } else 0.dp
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = androidx.compose.material3.ScaffoldDefaults.contentWindowInsets
            .add(androidx.compose.foundation.layout.WindowInsets(bottom = barInset)),
        // No floating bottom nav bar overlaying this screen (it's a full-screen overlay on top of
        // MainScreen, not one of its tabs — see MainScreen's own showQueueScreen handling), so
        // unlike Library's own snackbarHost this needs no extra bottom padding to clear one.
        snackbarHost = { if (isVisible) DownloadEventSnackbarHost(snackbars) },
        // Selecting: across the width (the split button at the end, where the Pause/Resume button
        // sits, and the Scheduled tab's Start now at the start).
        floatingActionButtonPosition = if (selectionMode) FabPosition.Center else FabPosition.End,
        floatingActionButton = {
            if (selectionMode) {
                val selection = selectedIds
                val queueHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                SelectionActionBar(
                    filter = selectedFilter,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    // One bulk action each, not one per selected download: those ran all at once, in
                    // no particular order, and the cards moved a few at a time.
                    onPause = { queueHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff); viewModel.pauseDownloads(selection); selectedIds = emptySet() },
                    onCancel = { queueHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm); viewModel.cancelDownloads(selection); selectedIds = emptySet() },
                    onResume = { queueHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn); viewModel.retryDownloads(selection); selectedIds = emptySet() },
                    onRetry = { queueHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm); viewModel.retryDownloads(selection); selectedIds = emptySet() },
                    onStartNow = { queueHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm); viewModel.startNow(selection); selectedIds = emptySet() },
                    onStartAt = { queueHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); startAtIds = selection },
                    // Not cancelled first: the delete that runs once the Undo snackbar passes
                    // (DownloadDispatcher.deleteDownload) stops each one's job itself. Cancelling
                    // up front meant Undo brought running downloads back cancelled.
                    onDelete = { queueHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm); deleteWithAnimation(selection); selectedIds = emptySet() },
                )
            }
            if (!selectionMode) {
                val fabHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                if (retryAllStatus != null && filteredItems.isNotEmpty()) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            fabHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                            viewModel.retryAll(retryAllStatus)
                        },
                        icon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                        text = { Text(stringResource(R.string.retry_all), fontFamily = com.comfort.app.theme.HeaderFontFamily) },
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    )
                } else if (hasActiveDownload || hasPausedDownload || isGloballyPaused) {
                    // isGloballyPaused on its own (queue otherwise empty) still needs this FAB shown —
                    // it's the only surface anywhere in the app for isGloballyPaused/setGloballyPaused.
                    // Without it, pausing everything and then clearing the queue (cancel/delete every
                    // item) hid the only control that could flip it back off, leaving every download
                    // added afterward silently stuck PAUSED until the queue happened to gain a
                    // RUNNING/PAUSED item again on its own.
                    ExtendedFloatingActionButton(
                        onClick = {
                            fabHaptics.performHapticFeedback(
                                if (showResumeAction) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn
                                else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff,
                            )
                            if (showResumeAction) viewModel.resumeAll() else viewModel.pauseAll()
                        },
                        icon = {
                            Icon(
                                if (showResumeAction) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                                contentDescription = null,
                            )
                        },
                        // "All": it pauses or resumes the whole queue, not one download.
                        text = {
                            Text(
                                if (showResumeAction) stringResource(R.string.resume_all) else stringResource(R.string.pause_all),
                                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                            )
                        },
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    )
                }
            }
        },
    ) { _ ->
        // Same header concept as the Settings sub-pages (see SettingsSubScaffold): one pinned
        // overlay — back button above a large icon + title — that collapses into a compact bar
        // over the first stretch of scroll, hides while scrolling down, reappears on the way back
        // up, with the content reserving exactly its fully-expanded height. The filter chips ride
        // inside that overlay, right under the title, so they stay reachable in the compact bar
        // too — hence the small bottom padding (the chip row brings its own spacing).
        // One list state per filter: the list a swipe brings in carries on as the current one,
        // where it already is, with the header following it.
        val listStates = remember { HashMap<String, androidx.compose.foundation.lazy.LazyListState>() }
        fun listStateFor(filter: String) = listStates.getOrPut(filter) { androidx.compose.foundation.lazy.LazyListState() }
        val listState = listStateFor(selectedFilter)
        val headerState = rememberLazyCollapsingHeaderState(
            listState,
            expandedTopPadding = 76.dp,
            expandedBottomPadding = 0.dp,
            collapsedBottomPadding = 0.dp,
        )
        val density = LocalDensity.current
        val defaultHeaderHeightPx = remember(density) { with(density) { 180.dp.roundToPx() } }
        var maxHeaderHeightPx by remember { mutableStateOf(defaultHeaderHeightPx) }
        // While selecting, the overlay is just the "N selected" bar and the chips (the header's
        // space closes up to the bar's height, see below), and the list starts under them.
        var selectionHeaderHeightPx by remember { mutableStateOf(0) }
        // Bottom clearance comes solely from the LazyColumn's own contentPadding, since reserving
        // Scaffold's FAB-driven bottom inset as well double-counted it.
        val topReserve = with(density) {
            (if (selectionMode && selectionHeaderHeightPx > 0) selectionHeaderHeightPx else maxHeaderHeightPx).toDp()
        }
        // Selecting with the header scrolled away brings it back, with the selection bar in it.
        LaunchedEffect(selectionMode) { if (selectionMode) headerState.reveal.show() }
        // Each filter keeps its own place (its own list state): coming back shows it where it was
        // left, not from the top.
        // The header across a filter switch: out, as the incoming filter's place has it — the
        // compact bar if that list is scrolled down, the full header if it's at its top. During a
        // swipe it moves there with the swipe; a chip tap (or anything else that switches) eases
        // there from where it was. (It used to pop straight in on landing, full size.)
        // 1 at a switch (set at once, so no frame shows the new state first), easing to 0.
        val headerCarry = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        val headerFrom = remember { floatArrayOf(0f, 0f, 0f) } // collapse fraction, hidden px, 1 = ease
        // As last composed: collapse fraction shown, and how far a swipe had gone toward the next.
        val headerShown = remember { floatArrayOf(0f, 0f) }
        fun swipeToward(): Float = if (filterSwipe.neighbor != null) kotlin.math.abs(filterSwipe.offset).coerceIn(0f, 1f) else 0f
        val collapseRangePx = with(density) { 120.dp.toPx() }
        fun collapseOf(state: androidx.compose.foundation.lazy.LazyListState): Float =
            if (state.firstVisibleItemIndex > 0) 1f else (state.firstVisibleItemScrollOffset / collapseRangePx).coerceIn(0f, 1f)
        fun shownCollapse(): Float {
            val toward = swipeToward()
            val incoming = filterSwipe.neighbor?.let { filters.getOrNull(it) }?.let { collapseOf(listStateFor(it)) } ?: 0f
            val own = headerState.collapseFraction + (incoming - headerState.collapseFraction) * toward
            return own + (headerFrom[0] - own) * headerCarry.floatValue
        }
        fun shownHiddenPx(): Float {
            val own = headerState.reveal.hiddenPx * (1f - swipeToward())
            return own + (headerFrom[1] - own) * headerCarry.floatValue
        }
        var lastFilter by remember { mutableStateOf(selectedFilter) }
        if (lastFilter != selectedFilter) {
            lastFilter = selectedFilter
            // A swipe has already carried the header there as it landed: nothing to ease. A tap
            // (or anything else) eases from where the header was.
            val swiped = headerShown[1] > 0.5f
            headerFrom[0] = if (swiped) 0f else headerShown[0]
            headerFrom[1] = if (swiped) 0f else headerState.reveal.hiddenPx
            headerFrom[2] = if (swiped) 0f else 1f
            headerCarry.floatValue = headerFrom[2]
            // The header is out on the incoming filter (the reveal is shared: it kept the last
            // list's hidden amount otherwise).
            headerState.reveal.show()
        }
        LaunchedEffect(selectedFilter) {
            if (headerFrom[2] == 0f) return@LaunchedEffect
            headerFrom[2] = 0f
            androidx.compose.animation.core.animate(1f, 0f, animationSpec = androidx.compose.animation.core.tween(280, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { v, _ -> headerCarry.floatValue = v }
            headerFrom[0] = 0f; headerFrom[1] = 0f
        }
        val headerExpandedTop = landscapeHeaderTop(76.dp)
        val scrollConnection = remember(selectionMode, headerState.nestedScrollConnection) {
            if (selectionMode) object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {}
            else headerState.nestedScrollConnection!!
        }
        val queueConfig = androidx.compose.ui.platform.LocalConfiguration.current
        val countFormatter = remember(queueConfig) { java.text.NumberFormat.getIntegerInstance() }
        val sharedTimeContext = rememberQueueTimeContext(queueContext, isVisible, queueConfig)
        Box(modifier = Modifier.fillMaxSize().nestedScroll(scrollConnection).pageSwipeArea(filterSwipe)) {
            // better-interface review: this filter row (6 chips: Running/In Queue/Scheduled/
            // Paused/Errored/Cancelled) has the same undiscoverable-overflow problem the Library
            // toolbar row had — nothing on screen hints that "Cancelled" sits off past the visible
            // edge on a typical phone width. Same fix applied here: a one-time nudge (auto-scroll
            // right, then back) on first appearance, gated behind reduced motion. Scrolls by a
            // deliberately oversized distance rather than a small hinting bump — animateScrollBy
            // clamps at the real end on its own, so this reliably reveals "Cancelled" regardless
            // of how many chips are hidden, instead of a small nudge that (reported live) stopped
            // short of it.
            val filterListState = rememberLazyListState()
            val filterNudgePx = with(LocalDensity.current) { 1000.dp.toPx() }
            // Keyed on reducedMotion (not Unit) so toggling it mid-delay restarts this effect with
            // the current value instead of running out the rest of the delay against whatever
            // reducedMotion happened to read when the effect first started — that stale captured
            // value, not a live re-read, is what the check below sees since it's a plain Boolean,
            // not a State, by the time it's used here.
            // Only the first few times the page opens (GalleryDlPreferences.takeQueueChipsHint):
            // on every visit it was more distraction than hint.
            val hintContext = LocalContext.current
            LaunchedEffect(reducedMotion, isVisible) {
                if (!isVisible) return@LaunchedEffect
                delay(500)
                if (!reducedMotion && filterListState.canScrollForward &&
                    com.comfort.app.data.GalleryDlPreferences.takeQueueChipsHint(hintContext)) {
                    filterListState.animateScrollBy(filterNudgePx, animationSpec = tween(450))
                    delay(250)
                    filterListState.animateScrollBy(-filterNudgePx, animationSpec = tween(450))
                }
            }
            LaunchedEffect(selectedFilter) {
                val index = filters.indexOf(selectedFilter)
                val info = filterListState.layoutInfo
                val chip = info.visibleItemsInfo.firstOrNull { it.index == index }
                if (chip == null || chip.offset < info.viewportStartOffset || chip.offset + chip.size > info.viewportEndOffset) {
                    filterListState.animateScrollToItem(index)
                }
            }
            // The pinned overlay: the Settings-style header plus the filter chips under it, one
            // unit that collapses and hides/reappears together. In selection mode the header part
            // gives way to Scaffold's selection TopAppBar, but the chips stay. zIndex keeps it (and
            // the scrim) drawn above the list declared after it.
            StatusBarScrim(
                alpha = { headerState.reveal.heightPx.let { h -> if (h > 0f) shownHiddenPx().coerceIn(0f, h) / h else 1f - headerState.reveal.fraction } },
                modifier = Modifier.align(Alignment.TopStart).zIndex(2f),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .zIndex(1f)
                    .fillMaxWidth()
                    // compactHeaderReveal, with the filter-switch blend above.
                    .graphicsLayer { translationY = -shownHiddenPx() }
                    .onSizeChanged { headerState.reveal.heightPx = it.height.toFloat() }
                    .background(MaterialTheme.colorScheme.background)
                    // Measured outside the status bar inset (same as SettingsSubScaffold) so the
                    // reserved space includes it.
                    .onSizeChanged {
                        if (selecting()) selectionHeaderHeightPx = it.height
                        else maxHeaderHeightPx = maxOf(maxHeaderHeightPx, it.height)
                    }
                    .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility),
            ) {
                // Both always built, one shown, switched while laying out (hiddenWhile): building
                // and dropping one or the other was most of the long frame starting or ending a
                // selection. The selection bar sits at the top of the header's space, where it always was.
                Box(contentAlignment = Alignment.BottomStart) {
                    QueueCollapsingHeader(
                        headerState = headerState,
                        headerExpandedTop = headerExpandedTop,
                        shownCollapse = ::shownCollapse,
                        swipeToward = ::swipeToward,
                        headerShown = headerShown,
                        asTab = asTab,
                        onBack = onBack,
                        onHelpOpen = { helpOpen = true },
                        selecting = selecting,
                    )
                    TopAppBar(
                        // The count rolls up or down as cards are picked, rather than the text just
                        // swapping.
                        title = {
                            androidx.compose.animation.AnimatedContent(
                                targetState = selectedIds.size,
                                transitionSpec = {
                                    val up = targetState > initialState
                                    (androidx.compose.animation.slideInVertically(tween(180)) { if (up) it else -it } + fadeIn(tween(180)))
                                        .togetherWith(androidx.compose.animation.slideOutVertically(tween(180)) { if (up) -it else it } + fadeOut(tween(120)))
                                },
                                label = "selected count",
                            ) { count ->
                                Text(stringResource(R.string.x_selected, count), fontWeight = FontWeight.Bold)
                            }
                        },
                        navigationIcon = {
                            FilledTonalIconButton(
                                onClick = { selectedIds = emptySet() },
                                modifier = Modifier.padding(start = 8.dp),
                            ) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cancel_selection))
                            }
                        },
                        actions = {
                            val allSelected = filteredItems.isNotEmpty() && filteredItems.all { it.id in selectedIds }
                            // A labelled pill with a three-state box (none, some, all) rather than a bare
                            // glyph: what a tap does (select all, or clear) is in its words.
                            val boxState = when {
                                allSelected -> androidx.compose.ui.state.ToggleableState.On
                                selectedIds.isEmpty() -> androidx.compose.ui.state.ToggleableState.Off
                                else -> androidx.compose.ui.state.ToggleableState.Indeterminate
                            }
                            Surface(
                                onClick = { selectedIds = if (allSelected) emptySet() else filteredItems.map { it.id }.toSet() },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(end = 12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 4.dp, end = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TriStateCheckbox(state = boxState, onClick = null, modifier = Modifier.padding(8.dp).size(20.dp))
                                    Text(
                                        if (allSelected) stringResource(R.string.deselect_all) else stringResource(R.string.select_all),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                            // Bulk edit: quality and formats for the selected downloads. Not on the
                            // Running tab (a running engine already has its options). Up here, not
                            // on the bottom bar, which is already full on a small phone.
                            if (selectedFilter != "Running") {
                                IconButton(onClick = { bulkEditIds = selectedIds }) {
                                    Icon(Icons.Outlined.Tune, contentDescription = stringResource(R.string.edit))
                                }
                            }
                            // The actions are on the floating bar at the bottom (SelectionActionBar).
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        // The overlay already clears the status bar.
                        windowInsets = WindowInsets(0),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .hiddenWhile({ !selecting() })
                            .graphicsLayer { alpha = selectionProgress() },
                    )
                }
            val countsByStatus = remember(queueItems) { queueItems.groupingBy { it.status }.eachCount() }
            LazyRow(
                state = filterListState,
                // contentPadding (not an outer Modifier.padding) so the scrollable viewport spans
                // the full screen width — chips scroll flush to the true edge instead of getting
                // clipped mid-chip right at an inset boundary, which read as "cut off."
                modifier = Modifier
                    .fillMaxWidth()
                    // No top padding under the title: the count badges poking above the chips
                    // still show, since a horizontal row only clips left/right. Under the
                    // selection TopAppBar they need room, or the bar (drawn over this) cuts them.
                    .padding(bottom = 8.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filters, key = { it }) { filter ->
                    val count = when (filter) {
                        "Running" -> countsByStatus[DownloadStatus.RUNNING] ?: 0
                        "In Queue" -> countsByStatus[DownloadStatus.QUEUED] ?: 0
                        "Scheduled" -> countsByStatus[DownloadStatus.SCHEDULED] ?: 0
                        "Paused" -> countsByStatus[DownloadStatus.PAUSED] ?: 0
                        "Errored" -> countsByStatus[DownloadStatus.ERRORED] ?: 0
                        "Cancelled" -> countsByStatus[DownloadStatus.CANCELLED] ?: 0
                        else -> 0
                    }
                    BadgedBox(
                        badge = {
                            if (count > 0) {
                                Badge(
                                    containerColor = if (selectedFilter == filter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                                    // A long count grows back over the chip, not past its
                                    // end: "1,234" on the last chip ran off the screen's edge.
                                    // placeRelative: rightward in a right-to-left language, where
                                    // the badge sits on the chip's left corner.
                                    modifier = Modifier.layout { measurable, constraints ->
                                        val badge = measurable.measure(constraints)
                                        val grow = (badge.width - 16.dp.roundToPx()).coerceAtLeast(0)
                                        layout(badge.width, badge.height) { badge.placeRelative(-grow, 0) }
                                    },
                                ) {
                                    // The full count, not badgeCountText's "99+": a chip has room
                                    // for it, unlike the icon badges that cap is for.
                                    Text(
                                        countFormatter.format(count),
                                        fontFamily = com.comfort.app.theme.HeaderFontFamily,
                                    )
                                }
                            }
                        }
                    ) {
                        val chipHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = {
                                if (selectedFilter != filter) {
                                    chipHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                }
                                selectedFilter = filter
                            },
                            label = { Text(queueFilterLabel(filter), fontFamily = com.comfort.app.theme.HeaderFontFamily) },
                            shape = com.comfort.app.theme.PillShape
                        )
                    }
                }
            }
            }

            // The filter's list (or its empty state) — and while a sideways swipe moves between
            // filters, the neighbouring filter's beside it (PageSwipe.kt). Keyed per filter, so the
            // list a swipe brings in stays the same instance once it's the current one.
            val currentIndex = filters.indexOf(selectedFilter)
            // The tabs either side are kept built (measured, not placed: not drawn, not touchable),
            // so a swipe doesn't have to build the page it brings in. Building it as the swipe
            // started stalled a frame (~80ms for the Errored tab's cards), and the swipe's speed
            // read as 0 across the stall, so a quick flick snapped back.
            val shownFilters = (
                listOf(selectedFilter) +
                    listOfNotNull(filters.getOrNull(currentIndex - 1), filters.getOrNull(currentIndex + 1), filterSwipe.neighbor?.let { filters[it] })
            ).distinct()
            val outerPageSwipe = LocalPageSwipe.current
            CompositionLocalProvider(
                LocalPageSwipe provides if (swipeQueueTabs) filterSwipe else outerPageSwipe,
                LocalQueueTimeContext provides sharedTimeContext,
            ) {
            for (filter in shownFilters) key(filter) {
                val pageIndex = filters.indexOf(filter)
                val pageItems = remember(queueItems, filter) { itemsFor(filter) }
                val pageListState = listStateFor(filter)
                val pageRiseClock = rememberRiseClock(pageListState)
                val exitTracker = remember { QueueExitTracker() }
                var exitingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
                val currentLiveIds = remember(pageItems) { pageItems.mapTo(HashSet(pageItems.size)) { it.id } }
                val activeTab = isVisible && filter == selectedFilter && !reducedMotion
                val effectiveExitingIds: Set<String> = if (!activeTab) {
                    emptySet()
                } else {
                    val removed = if (exitTracker.initialized) exitTracker.lastLiveIds - currentLiveIds else emptySet()
                    val returned = if (exitTracker.initialized) (currentLiveIds - exitTracker.lastLiveIds) intersect exitingIds else emptySet()
                    val hasPendingForTab = pendingDeleteIds.isNotEmpty() && pendingDeleteIds.any { it in currentLiveIds }
                    val visibleKeys = if (removed.isNotEmpty() || hasPendingForTab) {
                        Snapshot.withoutReadObservation {
                            pageListState.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }
                        }
                    } else {
                        emptySet()
                    }
                    val newlyExiting = removed.filterTo(HashSet()) { it in visibleKeys }
                    val startingDelete = if (hasPendingForTab) {
                        pendingDeleteIds.filterTo(HashSet()) { it in currentLiveIds && it in visibleKeys }
                    } else {
                        emptySet()
                    }
                    (exitingIds - returned) + newlyExiting + startingDelete
                }
                val displayItems = mergeQueueDisplayItems(exitTracker.lastDisplay, pageItems, effectiveExitingIds)
                SideEffect {
                    exitTracker.lastDisplay = displayItems
                    exitTracker.lastLiveIds = currentLiveIds
                    exitTracker.initialized = true
                    if (exitingIds != effectiveExitingIds) {
                        exitingIds = effectiveExitingIds
                    }
                }
                // Opened over the Library (no bar over it), the list keeps the bar's bottom
                // padding to scroll clear of Retry All, but nothing covers that space: cards rise
                // from the screen's real bottom. Measured from the padding, a card resting there in
                // plain view stayed shrunk and 16dp low, a wide gap above it (2026-12-09).
                val riseCovered = if (navBarShown) null else
                    androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()
                Box(
                    modifier = Modifier.fillMaxSize().then(
                        when {
                            filterSwipe.involves(pageIndex) -> Modifier.pageSwipeLayer(filterSwipe, pageIndex, currentIndex)
                            filter == selectedFilter -> Modifier
                            else -> Modifier.layout { measurable, constraints ->
                                measurable.measure(constraints)
                                layout(0, 0) {}
                            }
                        }
                    )
                ) {
                AnimatedVisibility(
                    visible = displayItems.isEmpty(),
                    enter = if (reducedMotion) EnterTransition.None else fadeIn(tween(240, easing = FastOutSlowInEasing)),
                    exit = if (reducedMotion) ExitTransition.None else fadeOut(tween(120)),
                ) {
                    // Outside the list, centered in the space actually left below the header (and
                    // above the bottom nav), so it moves down along with the taller header.
                    // Tab-specific copy — "Paste a link on Home to start one" only actually helps on
                    // the tabs that describe genuinely-no-work-at-all (Running/In Queue/Scheduled);
                    // Paused/Errored/Cancelled describe downloads that already went through some other
                    // state, so the same generic line there read as a non sequitur (reported live:
                    // the Paused tab said "No downloads in queue" while Errored/Cancelled next to it
                    // had real counts, which read as those two other tabs error being wrong).
                    val (emptyTitle, emptySubtitle) = when (filter) {
                        "Paused" -> stringResource(R.string.no_paused_downloads) to stringResource(R.string.downloads_you_pause_will_show_up)
                        "Errored" -> stringResource(R.string.no_errored_downloads) to stringResource(R.string.failed_downloads_will_show_up_here)
                        "Cancelled" -> stringResource(R.string.no_cancelled_downloads) to stringResource(R.string.downloads_you_cancel_will_show_up)
                        "Scheduled" -> stringResource(R.string.no_scheduled_downloads) to stringResource(R.string.downloads_waiting_for_their_schedule_window)
                        // Nothing running only because there's no usable connection: say so, rather than
                        // "No downloads in queue" with the In Queue chip showing a count beside it.
                        else -> if (filter == "Running" && waitingForNetwork > 0) {
                            stringResource(R.string.waiting_for_a_network_connection) to networkWaitSubtitle(queueContext, waitingForNetwork)
                        } else {
                            stringResource(R.string.no_downloads_in_queue) to stringResource(R.string.paste_a_link_on_home_to)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = topReserve, bottom = navBarClearance()),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyState(
                            icon = if (filter == "Running" && waitingForNetwork > 0) Icons.Outlined.WifiOff else Icons.Outlined.Inbox,
                            title = emptyTitle,
                            subtitle = emptySubtitle,
                        )
                    }
                }
                LazyColumn(
                    state = pageListState,
                    // Extra bottom inset beyond the normal 16dp: the Pause/Resume/Retry All FAB floats
                    // over the content rather than reserving space for itself, so without this the
                    // last card(s) end up scrolled underneath it, partly unreadable and with their own
                    // action buttons unreachable. navBarClearance() (not a flat 100dp guess) so this
                    // also clears the real system nav bar inset on devices where it's taller than this
                    // app's own FAB assumed — see its doc comment (MainScreen.kt) for the full story.
                    // Each card carries its own 12dp bottom spacing inside its collapsing wrapper so
                    // removing a card collapses the full card+gap height to 0px with no jump.
                    contentPadding = PaddingValues(bottom = (navBarClearance() - 12.dp).coerceAtLeast(0.dp)),
                    // While a drag selects, the list doesn't scroll by the finger (DragSelect.kt).
                    userScrollEnabled = !dragSelect.active,
                    modifier = Modifier.fillMaxSize().dragToSelect(
                        dragSelect, remember(pageItems) { pageItems.map { it.id } },
                        itemAt = { pageListState.idAt(it) },
                        scrollBy = { pageListState.scrollBy(it) },
                        onSelectionChange = { selectedIds = it },
                        topInset = topReserve,
                        bottomInset = navBarClearance(),
                    ),
                ) {
                    // The header's reserved space as a real item 0, not top contentPadding: the
                    // header's collapse is driven by item 0's own scroll offset (see
                    // rememberLazyCollapsingHeaderState), which is only exact while item 0 is still on
                    // screen. With the first *card* as item 0, a card shorter than the 120dp collapse
                    // range scrolled off part-way through, the index ticked to 1, and collapseFraction
                    // jumped straight to 1 — reported live as the header snapping into its compact form.
                    // This spacer is always taller than that range.
                    item(key = "queue-header-space", contentType = "header") {
                        // Clamped: topReserve is 0 until the header's first measure.
                        Spacer(Modifier.height((topReserve + 8.dp).coerceAtLeast(0.dp)))
                    }
                        items(
                            displayItems,
                            key = { it.id },
                            contentType = { if (it.status == DownloadStatus.CANCELLED || it.status == DownloadStatus.PAUSED) "stopped" else "card" },
                        ) { item ->
                            val riseSlot = remember(item.id) { RiseSlot() }
                            val isSelected = item.id in selectedIds
                            val isExiting = item.id in effectiveExitingIds
                            val inLiveItemsState = rememberUpdatedState(item.id in currentLiveIds)
                            val exitProgress = remember(item.id) { Animatable(0f) }
                            LaunchedEffect(isExiting, reducedMotion) {
                                if (reducedMotion) {
                                    exitProgress.snapTo(0f)
                                } else if (isExiting) {
                                    exitProgress.animateTo(1f, tween(QUEUE_EXIT_DURATION_MS, easing = FastOutSlowInEasing))
                                    if (inLiveItemsState.value) {
                                        kotlinx.coroutines.withTimeoutOrNull(400L) {
                                            snapshotFlow { inLiveItemsState.value }.first { !it }
                                        }
                                    }
                                    exitingIds = exitingIds - item.id
                                    pendingDeleteIds = pendingDeleteIds - item.id
                                } else if (exitProgress.value > 0f) {
                                    // Restored mid-exit (e.g. Undo): smoothly expand and fade back in.
                                    exitProgress.animateTo(0f, tween(QUEUE_ENTER_DURATION_MS, easing = FastOutSlowInEasing))
                                }
                            }
                            DisposableEffect(item.id) {
                                onDispose {
                                    if (!inLiveItemsState.value && item.id in exitingIds) {
                                        exitingIds = exitingIds - item.id
                                    }
                                }
                            }
                            val stopped = item.status == DownloadStatus.CANCELLED || item.status == DownloadStatus.PAUSED
                            // No swipe-to-remove on Queue cards: a sideways swipe anywhere here moves
                            // between the filters (PageSwipe.kt). On a card it went to the card's own
                            // swipe, and the card's page-turning edge strips sit in Android's
                            // back-gesture zone, so fast swipes almost never turned the page. Every
                            // card has its own delete/Cancel button.
                            // The card's selecting: a long-press anywhere on it starts (or extends)
                            // the selection, a tap while selecting ticks it, and TalkBack hears it as
                            // a checkbox. Here, not in the card, so a selection change recomposes
                            // only this. A tap on one of the card's own buttons is theirs (the
                            // deepest element takes a tap first), so they keep working outside it.
                            Box(
                                Modifier
                                    .animateItem(
                                        fadeInSpec = if (reducedMotion) null else tween(QUEUE_ENTER_DURATION_MS, easing = FastOutSlowInEasing),
                                        placementSpec = if (reducedMotion) null else spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                            visibilityThreshold = IntOffset.VisibilityThreshold,
                                        ),
                                        fadeOutSpec = if (reducedMotion) null else tween(QUEUE_FALLBACK_FADE_OUT_MS, easing = FastOutSlowInEasing),
                                    )
                                    .queueCardExit(exitProgress = { exitProgress.value }, isExiting = isExiting)
                                    .riseIn(pageRiseClock, item.id, riseSlot, enabled = !reducedMotion && !isExiting, coveredBottom = riseCovered)
                                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                                    .clip(if (stopped) MaterialTheme.shapes.large else MaterialTheme.shapes.medium)
                                    .combinedClickable(
                                        enabled = !isExiting,
                                        onClick = { if (selectionMode) toggleSelected(item.id) },
                                        onLongClick = { selectedIds = dragSelect.start(item.id, selectedIds) },
                                    )
                                    .semantics {
                                        if (selectionMode) {
                                            selected = isSelected
                                            role = Role.Checkbox
                                        }
                                    }
                            ) {
                                if (stopped) {
                                    StoppedRow(
                                        item = item,
                                        onResume = { if (!isExiting) viewModel.retryDownload(item.id) },
                                        onStartNow = { if (!isExiting) viewModel.startNow(item.id) },
                                        onStartAt = { if (!isExiting) startAtItemId = item.id },
                                        onDelete = { if (!isExiting) deleteWithAnimation(setOf(item.id)) },
                                        selecting = selecting,
                                        selected = { item.id in selectedIds },
                                        selectionProgress = selectionProgress,
                                        onToggleSelect = { if (!isExiting) toggleSelected(item.id) },
                                    )
                                } else {
                                    QueueItemCard(
                                        item = item,
                                        isNetworkAvailable = isNetworkAvailable,
                                        reducedMotion = reducedMotion,
                                        currentItemName = downloadItemNames[item.id]?.takeIf { privateUnlocked || !item.isPrivate },
                                        downloadNote = downloadNotes[item.id]?.takeIf { privateUnlocked || !item.isPrivate },
                                        onCancel = { if (!isExiting) viewModel.cancelDownload(item.id) },
                                        onDelete = { if (!isExiting) deleteWithAnimation(setOf(item.id)) },
                                        onPauseResume = { if (!isExiting) viewModel.pauseDownload(item.id) },
                                        onRetry = { if (!isExiting) viewModel.retryDownload(item.id) },
                                        onStartNow = { if (!isExiting) viewModel.startNow(item.id) },
                                        onStartAt = { if (!isExiting) startAtItemId = item.id },
                                        onAddCookies = {
                                            if (!isExiting) {
                                                val host = runCatching { android.net.Uri.parse(item.url).host }.getOrNull()
                                                val targetUrl = if (!host.isNullOrBlank()) "https://$host" else item.url
                                                cookieLoginTarget = targetUrl to item.id
                                            }
                                        },
                                        onShowError = { if (!isExiting) errorSheetItemId = item.id },
                                        selecting = selecting,
                                        selected = { item.id in selectedIds },
                                        selectionProgress = selectionProgress,
                                        onToggleSelect = { if (!isExiting) toggleSelected(item.id) },
                                    )
                                }
                            }
                        }
                }
                }
            }
            }

            // Right-edge Material 3 fast scroller for the active Queue tab. Keyed by selectedFilter
            // so switching tabs doesn't flash the thumb until the user scrolls the new tab.
            val queueScrubScope = rememberCoroutineScope()
            val systemNavBottom = androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility
                .asPaddingValues().calculateBottomPadding()
            val hasRightFab = !selectionMode && (
                (retryAllStatus != null && filteredItems.isNotEmpty()) ||
                    hasActiveDownload || hasPausedDownload || isGloballyPaused
                )
            val queueFastScrollerBottom = (if (navBarShown) navBarClearance() else systemNavBottom) +
                (if (hasRightFab) 72.dp else 8.dp)
            key(selectedFilter) {
                val queueScrubJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
                FastScroller(
                    fraction = { lazyListScrollFraction(listState, headerItems = 1) },
                    scrollable = { lazyListIsScrollableEnough(listState, filteredItems.size, headerItems = 1) },
                    isScrolling = { listState.isScrollInProgress },
                    scrollActivityKey = { listState.firstVisibleItemIndex * 100_000 + listState.firstVisibleItemScrollOffset },
                    onScrubStart = {
                        if (!selectionMode && listState.firstVisibleItemIndex > 0) {
                            headerState.reveal.hide()
                        }
                    },
                    onScrub = { frac ->
                        queueScrubJob[0]?.cancel()
                        queueScrubJob[0] = queueScrubScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            listState.scrubToFraction(frac, filteredItems.size, headerItems = 1)
                        }
                    },
                    onScrubEnd = {
                        if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 4) {
                            headerState.reveal.show()
                        }
                    },
                    enabled = isVisible && !dragSelect.active && filterSwipe.neighbor == null && filteredItems.isNotEmpty(),
                    reducedMotion = reducedMotion,
                    topPadding = topReserve + 4.dp,
                    // Clear the floating nav bar only when it's actually shown, and clear the
                    // bottom-right FAB only when one is visible.
                    bottomPadding = queueFastScrollerBottom,
                    bubbleLabel = { frac ->
                        if (filteredItems.isEmpty()) null
                        else {
                            val idx = (frac * (filteredItems.size - 1)).toInt().coerceIn(0, filteredItems.lastIndex)
                            formatPositionLabel(idx, filteredItems.size)
                        }
                    },
                    hapticKey = { frac, _ ->
                        if (filteredItems.isEmpty()) null
                        else {
                            val idx = (frac * (filteredItems.size - 1)).toInt().coerceIn(0, filteredItems.lastIndex)
                            positionHapticBucket(idx, filteredItems.size)
                        }
                    },
                    modifier = Modifier.zIndex(0.5f),
                )
            }
        }
    }
}

/** While selecting: the actions that fit the tab, as a split button floating at the bottom (like
 * the preview sheet's Download | Start at…): the tab's actions in the navigation pill's colours,
 * then Delete as the trailing half, in light red. The segments are laid out here, rounded at the
 * outer ends and nearly square where they meet, 2 dp apart. */
@Composable
private fun SelectionActionBar(
    filter: String,
    modifier: Modifier = Modifier,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onStartNow: () -> Unit,
    onStartAt: () -> Unit,
    onDelete: () -> Unit,
) {
    class Action(val icon: androidx.compose.ui.graphics.vector.ImageVector, val label: String, val onClick: () -> Unit)
    val actions = when (filter) {
        "Running", "In Queue" -> listOf(
            Action(Icons.Outlined.Pause, stringResource(R.string.widget_music_pause), onPause),
            Action(Icons.Outlined.Close, stringResource(R.string.action_cancel), onCancel),
        )
        // Start now is a button of its own at the start (below). No Cancel: with it the bar filled
        // the width in English and overflowed in longer languages.
        "Scheduled" -> listOf(Action(Icons.Outlined.Pause, stringResource(R.string.widget_music_pause), onPause))
        "Paused", "Cancelled" -> listOf(Action(Icons.Outlined.PlayArrow, stringResource(R.string.resume), onResume))
        "Errored" -> listOf(Action(Icons.Outlined.Refresh, stringResource(R.string.retry), onRetry))
        else -> emptyList()
    }
    val outer = 28.dp
    val inner = 4.dp
    val elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp, pressedElevation = 6.dp)
    Row(modifier = modifier.height(56.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        // The Scheduled tab's Start now (past the schedule window, like each card's own), apart
        // from the split button, at the start.
        if (filter == "Scheduled") {
            Button(
                onClick = onStartNow,
                modifier = Modifier.fillMaxHeight(),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                elevation = elevation,
                contentPadding = PaddingValues(horizontal = 20.dp),
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.up_next), maxLines = 1)
            }
        }
        // Start at…, for all of them at once: its icon only, beside Up next (the bar is full).
        if (filter in setOf("Running", "In Queue", "Scheduled", "Paused")) {
            Button(
                onClick = onStartAt,
                modifier = Modifier.fillMaxHeight(),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ),
                elevation = elevation,
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                Icon(Icons.Outlined.Schedule, contentDescription = stringResource(R.string.start_at), modifier = Modifier.size(22.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        actions.forEachIndexed { index, action ->
            Button(
                onClick = action.onClick,
                modifier = Modifier.fillMaxHeight(),
                shape = RoundedCornerShape(
                    topStart = if (index == 0) outer else inner, bottomStart = if (index == 0) outer else inner,
                    topEnd = inner, bottomEnd = inner,
                ),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                elevation = elevation,
                contentPadding = PaddingValues(horizontal = 20.dp),
            ) {
                Icon(action.icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(action.label, maxLines = 1)
            }
        }
        // The trailing half: Delete, its icon only, in light red (red on the blue didn't read).
        Button(
            onClick = onDelete,
            modifier = Modifier.fillMaxHeight(),
            shape = RoundedCornerShape(
                topStart = if (actions.isEmpty()) outer else inner, bottomStart = if (actions.isEmpty()) outer else inner,
                topEnd = outer, bottomEnd = outer,
            ),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
            elevation = elevation,
            contentPadding = PaddingValues(start = 16.dp, end = 20.dp),
        ) {
            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete), modifier = Modifier.size(22.dp))
        }
    }
}

/** A filter's name as shown; the filters themselves are keyed by their English names. */
@Composable
private fun queueFilterLabel(filter: String): String = stringResource(
    when (filter) {
        "Running" -> R.string.queue_filter_running
        "In Queue" -> R.string.queue_filter_in_queue
        "Paused" -> R.string.queue_filter_paused
        "Scheduled" -> R.string.queue_filter_scheduled
        "Errored" -> R.string.queue_filter_errored
        else -> R.string.queue_filter_cancelled
    }
)

private const val QUEUE_EXIT_DURATION_MS = 260
private const val QUEUE_ENTER_DURATION_MS = 220
private const val QUEUE_FALLBACK_FADE_OUT_MS = 180

private class QueueExitTracker {
    var lastDisplay: List<DownloadEntity> = emptyList()
    var lastLiveIds: Set<String> = emptySet()
    var initialized: Boolean = false
}

/** Merges [current] live items with any [exitingIds] snapshots from [previous] that have already
 * left [current], keeping each exiting card anchored at its exact original position until its
 * collapse animation finishes. */
internal fun mergeQueueDisplayItems(
    previous: List<DownloadEntity>,
    current: List<DownloadEntity>,
    exitingIds: Set<String>,
): List<DownloadEntity> {
    if (exitingIds.isEmpty()) return current
    val currentIds = current.mapTo(HashSet(current.size)) { it.id }
    val beforeAnchor = HashMap<String?, MutableList<DownloadEntity>>()
    val pending = mutableListOf<DownloadEntity>()
    for (item in previous) {
        if (item.id in currentIds) {
            if (pending.isNotEmpty()) {
                beforeAnchor.getOrPut(item.id) { mutableListOf() }.addAll(pending)
                pending.clear()
            }
        } else if (item.id in exitingIds) {
            pending.add(item)
        }
    }
    if (pending.isNotEmpty()) {
        beforeAnchor.getOrPut(null) { mutableListOf() }.addAll(pending)
    }
    if (beforeAnchor.isEmpty()) return current
    val merged = ArrayList<DownloadEntity>(current.size + exitingIds.size)
    for (item in current) {
        beforeAnchor[item.id]?.let { merged.addAll(it) }
        merged.add(item)
    }
    beforeAnchor[null]?.let { merged.addAll(it) }
    return merged
}

/** Smooth exit animation for a Queue card leaving its tab: fades out, lifts slightly, and subtly
 * scales down while smoothly collapsing its full height (including bottom spacing) to zero so
 * remaining cards below glide upward in lockstep without overlap or snapping. */
internal fun Modifier.queueCardExit(
    exitProgress: () -> Float,
    isExiting: Boolean,
): Modifier = this
    .then(if (isExiting) Modifier.clipToBounds() else Modifier)
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val p = exitProgress().coerceIn(0f, 1f)
        if (p <= 0f) {
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        } else {
            val collapseT = ((p - 0.15f) / 0.85f).coerceIn(0f, 1f)
            val eased = collapseT * collapseT * (3f - 2f * collapseT)
            val h = (placeable.height * (1f - eased)).toInt().coerceAtLeast(0)
            layout(placeable.width, h) {
                if (h > 0) placeable.place(0, 0)
            }
        }
    }
    .graphicsLayer {
        val p = exitProgress().coerceIn(0f, 1f)
        if (p > 0f) {
            val fadeT = (p / 0.65f).coerceIn(0f, 1f)
            alpha = 1f - fadeT
            val scaleT = (p / 0.70f).coerceIn(0f, 1f)
            val s = 1f - 0.06f * scaleT
            scaleX = s
            scaleY = s
            translationY = -6.dp.toPx() * fadeT
        }
    }

/** Non-inline header wrapper that reads [shownCollapse] and [headerState.bottomPadding] inside
 * its own restart scope so vertical scrolling and filter swipes don't recompose QueueScreen's lists. */
@Composable
private fun QueueCollapsingHeader(
    headerState: CollapsingHeaderState,
    headerExpandedTop: androidx.compose.ui.unit.Dp,
    shownCollapse: () -> Float,
    swipeToward: () -> Float,
    headerShown: FloatArray,
    asTab: Boolean,
    onBack: () -> Unit,
    onHelpOpen: () -> Unit,
    selecting: () -> Boolean,
) {
    val shownCollapseFraction = shownCollapse()
    headerShown[0] = shownCollapseFraction
    headerShown[1] = swipeToward()
    val shownTopPadding = androidx.compose.ui.unit.lerp(headerExpandedTop, 8.dp, shownCollapseFraction)
    SettingsSubPageHeader(
        title = stringResource(R.string.queue),
        topicIcon = Icons.Outlined.DownloadForOffline,
        onBack = onBack,
        showBack = !asTab,
        topPadding = shownTopPadding,
        bottomPadding = headerState.bottomPadding,
        collapseFraction = shownCollapseFraction,
        includeHorizontalPadding = true,
        // What the Queue's controls do and what its errors mean (QueueHelpSheet).
        trailing = {
            IconButton(onClick = onHelpOpen) {
                Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.queue_help_title), modifier = Modifier.size(26.dp))
            }
        },
        // Collapsed while selecting: no space left between the bar and the chips.
        modifier = Modifier.hiddenWhile(selecting, collapse = true),
    )
}

@Immutable
internal data class QueueTimeContext(
    val nowMs: Long,
    val dayKey: Int,
    val is24Hour: Boolean,
    val scheduleEnabled: Boolean,
    val scheduleStartMin: Int,
    val scheduleEndMin: Int,
)

internal val LocalQueueTimeContext = compositionLocalOf<QueueTimeContext?> { null }

@Composable
private fun rememberQueueTimeContext(
    context: android.content.Context,
    isVisible: Boolean,
    config: android.content.res.Configuration,
): QueueTimeContext {
    var nowMs by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    var dayKey by remember { androidx.compose.runtime.mutableIntStateOf(currentCalendarDayKey()) }
    var scheduleEnabled by remember(context) { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isScheduleEnabled(context)) }
    var scheduleStartMin by remember(context) { androidx.compose.runtime.mutableIntStateOf(com.comfort.app.data.GalleryDlPreferences.getScheduleStartMinutes(context)) }
    var scheduleEndMin by remember(context) { androidx.compose.runtime.mutableIntStateOf(com.comfort.app.data.GalleryDlPreferences.getScheduleEndMinutes(context)) }
    val is24Hour = remember(context, config, isVisible) { android.text.format.DateFormat.is24HourFormat(context) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, isVisible, context) {
        if (!isVisible) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                nowMs = System.currentTimeMillis()
                dayKey = currentCalendarDayKey()
                scheduleEnabled = com.comfort.app.data.GalleryDlPreferences.isScheduleEnabled(context)
                scheduleStartMin = com.comfort.app.data.GalleryDlPreferences.getScheduleStartMinutes(context)
                scheduleEndMin = com.comfort.app.data.GalleryDlPreferences.getScheduleEndMinutes(context)
                delay(30_000L)
            }
        }
    }
    return remember(nowMs, dayKey, is24Hour, scheduleEnabled, scheduleStartMin, scheduleEndMin) {
        QueueTimeContext(
            nowMs = nowMs,
            dayKey = dayKey,
            is24Hour = is24Hour,
            scheduleEnabled = scheduleEnabled,
            scheduleStartMin = scheduleStartMin,
            scheduleEndMin = scheduleEndMin,
        )
    }
}

