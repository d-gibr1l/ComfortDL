@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import com.comfort.app.theme.AppBottomSheet
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility

import androidx.compose.foundation.layout.windowInsetsPadding

import androidx.compose.ui.res.stringResource
import com.comfort.app.viewmodel.LinkRouterViewModel
import com.comfort.app.viewmodel.LinkRoute
import com.comfort.app.util.isMixedPhotoVideo
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.comfort.app.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.ui.icons.filled.DownloadForOffline
import kotlinx.coroutines.launch
import compose.icons.feathericons.*
import com.comfort.app.viewmodel.DownloadsViewModel

// The Home wordmark's display face — a purchased/downloaded font, not one of Google Fonts'
// downloadable-at-runtime families, so it ships as a bundled resource like any other static asset.
internal val CrystalRadioKit = FontFamily(Font(R.font.crystal_radio_kit))

internal data class NavTab(
    @androidx.annotation.StringRes val labelRes: Int,
    @androidx.annotation.DrawableRes val iconRes: Int = 0,
    @androidx.annotation.DrawableRes val selectedIconRes: Int = 0,
    // Instead of the drawables: a Material icon (the Queue's, as on the Library's header).
    val vector: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val selectedVector: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    val label: String @Composable get() = stringResource(labelRes)
    val icon: androidx.compose.ui.graphics.vector.ImageVector @Composable get() = vector ?: androidx.compose.ui.graphics.vector.ImageVector.vectorResource(id = iconRes)
    val selectedIcon: androidx.compose.ui.graphics.vector.ImageVector @Composable get() = selectedVector ?: androidx.compose.ui.graphics.vector.ImageVector.vectorResource(id = selectedIconRes)
}

// Material Symbols (res/drawable/ic_nav_*): Home, Photo Library and Settings Heart, outlined, and
// filled for the open tab.
internal val tabs = listOf(
    NavTab(R.string.nav_home, R.drawable.ic_nav_home, R.drawable.ic_nav_home_filled),
    NavTab(R.string.nav_library, R.drawable.ic_nav_photo_library, R.drawable.ic_nav_photo_library_filled),
    NavTab(R.string.nav_settings, R.drawable.ic_nav_settings_heart, R.drawable.ic_nav_settings_heart_filled),
)

/** The Queue's tab, shown when Look & feel › Navigation bar puts it there. It opens the Queue over
 * the tab that's open, the way the other tabs open (a fade, not the Queue's usual slide). */
internal const val QUEUE_TAB = 3
internal val queueTab = NavTab(
    R.string.queue,
    vector = androidx.compose.material.icons.Icons.Outlined.DownloadForOffline,
    selectedVector = androidx.compose.material.icons.Icons.Filled.DownloadForOffline,
)

/** The tabs in the order the bar shows them: the Queue, when shown, between Library and Settings. */
internal fun navTabOrder(showQueueTab: Boolean): List<Int> = if (showQueueTab) listOf(0, 1, QUEUE_TAB, 2) else listOf(0, 1, 2)

internal fun navTab(index: Int): NavTab = if (index == QUEUE_TAB) queueTab else tabs[index]

// FloatingNavBar's own footprint: 16dp padding + 68dp pill + 16dp padding. Screens that now
// overlay it (instead of Scaffold reserving space for it) use this so their own scrollable
// content and floating buttons can still clear the pill instead of sitting behind it.
//
// This is only the pill's own visual size, deliberately not the real system navigation bar's
// height on top of it — enableEdgeToEdge() (MainActivity.onCreate) makes the system bars
// transparent and lets this app's content draw underneath them, which is only *half* of a real
// edge-to-edge setup. The other half is making sure nothing interactive (this pill itself, or the
// last item in a list using this constant) ends up sitting *behind* the real system nav bar
// instead of just behind its own transparent space — reproduced live: hardcoding a flat 100dp
// everywhere happened to clear this device's own nav bar by luck, but nothing here was actually
// reading its real height (WindowInsets.navigationBars), so a taller one (3-button nav, or a
// gesture nav with a taller inset on a different OEM skin) had no guarantee of being cleared at
// all. [navBarClearance] is the fix — this raw constant is kept only for the one place that isn't
// a screen-content clearance value (FloatingNavBar's own internal pill height math, further down).
val NAV_BAR_RESERVED_HEIGHT = 100.dp

/** [NAV_BAR_RESERVED_HEIGHT] plus the real system navigation bar inset — use this (not the bare
 * constant) for any scrollable content's bottom clearance or a floating button's own bottom
 * padding, so the reserved space actually adapts to the device's real nav bar height (3-button vs
 * gesture, and however tall a given OEM skin makes either) instead of assuming a fixed guess
 * happens to already cover it. See [NAV_BAR_RESERVED_HEIGHT]'s own doc comment for the full story. */
@Composable
fun navBarClearance(): Dp = navBarOnlyClearance() + LocalMiniPlayerInset.current

/** [navBarClearance] without the mini player: where the mini player itself sits. */
@Composable
private fun navBarOnlyClearance(): Dp {
    // The bar's height whether it shows or not. Outside the media viewer the system bars always
    // show, so this is what shows; the viewer hides and shows them with its controls, and read
    // as shown, every screen kept under it (Home, the Library, the Queue, the bar) was rebuilt
    // and re-laid out on each step of the bars' animation, ~0.5 s of 80-250 ms frames on an A03
    // Core that stuttered the video and its controls (traced 2026-12-09). The same in
    // HomeScreen, LibraryHeader, LibraryRecyclerList, NavBars, QueueScreen and StatusBarScrim.
    val inset = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()
    // No floating pill on wide windows (a side rail replaces it), so only a small margin is needed.
    return if (LocalUseNavRail.current) 16.dp + inset else NAV_BAR_RESERVED_HEIGHT + inset
}

/** The mini player's height while it shows (else 0), so every page's bottom clearance
 * ([navBarClearance]) keeps its last row and buttons above it too. */
val LocalMiniPlayerInset = androidx.compose.runtime.compositionLocalOf { 0.dp }

/** True when the window is wide enough (tablet, or a phone in landscape) that navigation is a side
 * rail instead of the floating bottom pill. Set once in [MainScreen]. */
val LocalUseNavRail = androidx.compose.runtime.compositionLocalOf { false }

/** Window width (dp) from which navigation becomes a side rail — Material's "medium" breakpoint. */
private const val NAV_RAIL_MIN_WIDTH_DP = 600

/** Widest a text/form-style screen (Home, Settings, Queue) gets before it's centered instead of
 * stretching edge to edge across a tablet. */
val CONTENT_MAX_WIDTH = 720.dp

/** Centers [content] at most [CONTENT_MAX_WIDTH] wide; a no-op on phone-width windows. */
@Composable
fun ConstrainedWidth(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH).fillMaxHeight()) { content() }
    }
}

/** A launcher shortcut to act on ([action], MainActivity.SHORTCUT_*); [seq] makes a repeat a new value. */
data class ShortcutRequest(val action: String, val seq: Int)

/** A notification or intent request to open a downloaded item in Comfort; [seq] makes repeats re-trigger. */
data class OpenDownloadRequest(val downloadId: String, val seq: Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: DownloadsViewModel = viewModel(),
    openQueueSignal: Int = 0,
    shortcut: ShortcutRequest? = null,
    openDownload: OpenDownloadRequest? = null,
    splashDone: Boolean = true,
) {
    var selectedTab by remember { mutableStateOf(0) }
    // Where back from a tab goes: Settings opened from the Library goes back to the Library, then
    // Home; every other back goes Home (never back to Settings: the Library opened from Settings
    // goes Home). 0 for Home.
    var previousTab by remember { mutableStateOf(0) }
    var lastTab by remember { mutableStateOf(0) }
    var goingBack by remember { mutableStateOf(false) }
    LaunchedEffect(selectedTab) {
        previousTab = if (!goingBack && lastTab == 1 && selectedTab == 2) 1 else 0
        goingBack = false
        lastTab = selectedTab
    }
    var showQueueScreen by remember { mutableStateOf(false) }
    // The app's one snackbar host and its rules (AppSnackbars), with this screen's scope so a
    // delete's Undo outlives the screen it came from. Drawn in exactly one place at a time (below).
    val snackbarScope = rememberCoroutineScope()
    val snackbarContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val appSnackbars = remember { AppSnackbars(SnackbarHostState(), snackbarScope, snackbarContext) }
    val librarySnackbarHostState = appSnackbars.host
    // The media viewer's deletes (see MediaViewerHost).
    val viewerDelete = rememberUndoableDelete(viewModel, snackbars = appSnackbars)
    val viewerDeleteFromPhone = rememberDeleteFromPhone(viewModel, snackbars = appSnackbars)
    // Which sheet a link opened from Home is showing (listing it / preview / item picker), and the
    // download it starts — LinkRouterViewModel, shared with the share sheet's own flow.
    val router: LinkRouterViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val route by router.route.collectAsState()
    // Hoisted here (not owned inside MoreScreen) specifically so it survives switching away from
    // and back to the Settings tab — see MoreScreen's own doc comment for why a local remember
    // there wasn't enough.
    var settingsRoute by remember { mutableStateOf(SettingsRoute.ROOT) }
    // Set alongside settingsRoute only when navigating in from a Settings-search result (see
    // SettingsRootScreen's subpage results list) — tells that sub-screen which one row to scroll
    // to and flash. Hoisted for the same reason settingsRoute is: MoreScreen itself is torn down
    // and rebuilt on every Settings-tab revisit, so anything that needs to survive that has to live
    // up here instead.
    var settingsHighlightKey by remember { mutableStateOf<String?>(null) }
    // Bumped by tapping the Settings tab on a sub-page: MoreScreen plays its back animation to
    // the main list (the same as the page's back button) rather than jumping there.
    var settingsBackSignal by remember { mutableIntStateOf(0) }
    // Same RUNNING+QUEUED count already shown inside the Library screen's own queue-icon badge
    // (DownloadsHistoryScreen) — kept consistent with that existing definition of "active" rather
    // than introducing a second, differently-scoped count just for this badge.
    val activeDownloadsCount by viewModel.activeDownloadsCount.collectAsStateWithLifecycle()

    // Rate-limited auto-check for a newer yt-dlp/gallery-dl release — seeded from the cached
    // result of the last check (so the badge shows immediately without waiting on a fresh network
    // round trip), then only actually re-hits PyPI if ENGINE_UPDATE_CHECK_INTERVAL_MS has actually
    // elapsed since the last one, so relaunching the app repeatedly doesn't spam it. The Engines
    // section in Settings > About always does its own fresh check regardless of this cache.
    val context = androidx.compose.ui.platform.LocalContext.current

    // Reactive MediaStore observer while Comfort is in the foreground (zero background battery
    // once onStop runs) + immediate verification on ON_RESUME when returning from Gallery / Files.
    val mainLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val mediaObserverScope = rememberCoroutineScope()
    DisposableEffect(mainLifecycleOwner, viewModel) {
        val observer = com.comfort.app.util.MediaStoreDeleteObserver(
            context = context.applicationContext,
            scope = mediaObserverScope,
            onMediaChanged = { viewModel.onExternalMediaChange() },
        )
        mainLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            mainLifecycleOwner.lifecycle.removeObserver(observer)
            observer.stop()
        }
    }

    // Engine and app update checks, once per launch and rate-limited — see UpdatesViewModel.
    val updates = updatesViewModel()
    val anyUpdateAvailable by updates.anyUpdateAvailable.collectAsState()
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(3_000)
        updates.runLaunchChecks()
    }
    // What those checks found: a new Comfort, or engine updates waiting with auto-update off.
    UpdatePromptDialog(updates)
    // "Delete from phone" on gallery files Android won't let the app delete on its own (made
    // before a reinstall, say): the system's own dialog asks the user (DownloadsViewModel.deleteConsent).
    val deleteConsentLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult(),
    ) {}
    LaunchedEffect(viewModel) {
        viewModel.deleteConsent.collect { sender ->
            runCatching { deleteConsentLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build()) }
        }
    }

    // Deliberately not Scaffold's own bottomBar slot: Scaffold reserves that whole slot's
    // measured region — pill height plus FloatingNavBar's own 24dp/16dp padding — and paints
    // containerColor behind all of it, not just the pill itself. That turned the padding around
    // the floating pill into a solid opaque block sitting on top of (and cutting off) whatever
    // list content would otherwise be visible there. Overlaying it on a plain Box instead lets
    // content scroll underneath the pill's transparent padding for real, which is what "floating"
    // is supposed to look like.
    // Hoisted out of the content Box below so the side rail (wide windows) and the floating pill
    // (narrow ones) can share the same tab-switching logic.
    // Home is always composed under everything, as the one and only Home: it's what a
    // non-Home tab's back reveals, and it's simply the visible page on tab 0. There used to be
    // a second Home inside the animated box below for tab 0 — so every back to Home threw this
    // copy away and built a brand-new one mid-transition, which showed as a flicker at the end
    // of the back animation (reported live). Now back just removes the page on top.
    // Back from a non-Home tab returns to Home first, matching standard bottom-nav behavior,
    // instead of immediately falling through to the empty nav backstack and quitting the app.
    val queueInNav by com.comfort.app.data.GestureSettings.queueInNavBar.collectAsState()
    val tabOrder = navTabOrder(queueInNav)
    // If the Queue tab is turned off while on it, fall back to Home; if turned on while the
    // Queue overlay is up, promote it into the tab slot cleanly.
    LaunchedEffect(queueInNav) {
        if (!queueInNav) {
            if (selectedTab == QUEUE_TAB) selectedTab = 0
            if (previousTab == QUEUE_TAB) previousTab = 0
        } else if (showQueueScreen) {
            showQueueScreen = false
            selectedTab = QUEUE_TAB
        }
    }
    // Disabled while QueueScreen overlay is up — its own predictive-back handler takes over.
    // Back from a tab: to the tab before it (previousTab), else Home.
    val tabBack = rememberBackRevealState(enabled = !showQueueScreen && selectedTab != 0) {
        goingBack = true
        selectedTab = previousTab
    }
    val queueBack = rememberBackRevealState(enabled = showQueueScreen) {
        showQueueScreen = false
    }
    // Opening the Queue plays the push when it's an overlay; when it's a tab in the bar, switch
    // to that tab instead.
    var openQueueViaTab: (() -> Unit)? = null
    val openQueue = {
        if (queueInNav) {
            openQueueViaTab?.invoke() ?: run { selectedTab = QUEUE_TAB }
        } else if (!showQueueScreen) {
            queueBack.animateEnter { showQueueScreen = true }
        }
    }

    // A download-in-progress notification tap bumps this (MainActivity.openQueueSignal) — jump
    // straight to Queue regardless of which tab was showing. Keyed on the signal itself (not
    // Unit) so a second tap while already on Queue still re-triggers this instead of being a no-op
    // LaunchedEffect restart.
    LaunchedEffect(openQueueSignal) {
        if (openQueueSignal > 0) openQueue()
    }
    // The tab being left during a switch between two tabs (Library <-> Settings): kept on
    // screen as the page behind, so it slides out like any page does. Without it the old tab
    // vanished at once and the screen was empty for ~80ms before the new one came in (Home,
    // the usual page behind, is hidden while another tab is up). Cleared when the switch ends.
    var outgoingTab by remember { mutableStateOf<Int?>(null) }
    // The tab a back returns to (previousTab), kept behind this one so a back gesture reveals it.
    val backTab = previousTab.takeIf { it != 0 && selectedTab != 0 && it != selectedTab }
    // Settings stays composed once built, hidden when not shown, instead of being thrown away
    // on every tab switch. Measured on-device: every open cost one ~87ms frame (~47ms
    // composing the page, ~38ms layout+draw) — rebuilt from scratch each time, which also
    // re-ran its "Updates available" engine check. It's nearly static, so keeping it costs
    // little. Built ~2s after launch while idle, so even the first open only has to draw it.
    // Library is kept the same way, but only while nothing is downloading: it recomposes on
    // every progress tick, which a hidden copy would pay for too. Kept, it opens with nothing
    // to build; otherwise enterTab builds it the frame before its slide (measured on the
    // benchmark build: a ~75ms frame inside the slide without either).
    var keepSettings by remember { mutableStateOf(false) }
    var keepLibrary by remember { mutableStateOf(false) }
    var keepQueue by remember { mutableStateOf(false) }
    val shouldKeepLibrary = keepLibrary && activeDownloadsCount == 0
    val shouldKeepQueue = queueInNav && keepQueue && activeDownloadsCount == 0
    // The Library's scroll position, held here: the Library itself is rebuilt each visit while
    // something's downloading (above), and its place in the list went with it.
    val libraryListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val libraryGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    var preparingTab by remember { mutableStateOf<Int?>(null) }
    val tabScope = rememberCoroutineScope()
    fun enterTab(index: Int, enter: () -> Unit) {
        if (preparingTab != null) return
        if ((index == 2 && keepSettings) || (index == 1 && shouldKeepLibrary) || (index == QUEUE_TAB && shouldKeepQueue)) { enter(); return }
        preparingTab = index
        tabScope.launch {
            // The next frame composes and measures it (hidden); the one after starts the slide.
            withFrameNanos { }
            withFrameNanos { }
            enter()
            preparingTab = null
        }
    }
    // Swiping sideways between the pages (PageSwipe.kt). Not while the Queue covers them or a
    // tap's own transition is still running.
    // Settings › Look & feel › Swipe between pages.
    val swipePages by com.comfort.app.data.GestureSettings.swipeBetweenPages.collectAsState()
    val currentPos = tabOrder.indexOf(selectedTab).coerceAtLeast(0)
    val pageSwipe = rememberPageSwipeState(
        current = currentPos,
        pageCount = tabOrder.size,
        // Nor while a back or an open moves the pages: a swipe took them over mid-way (a jump),
        // and the back's selectedTab = 0 then landed under it.
        allowed = swipePages && !showQueueScreen && outgoingTab == null && preparingTab == null && !tabBack.busy && !queueBack.busy,
        onSettled = { selectedTab = tabOrder[it] },
    )
    val swipeNeighborTab = pageSwipe.neighbor?.let { tabOrder.getOrNull(it) }
    val swipeLandingTab = pageSwipe.landing?.let { tabOrder.getOrNull(it) }
    val latestSplashDone by rememberUpdatedState(splashDone)
    suspend fun awaitIdleForPrewarm() {
        androidx.compose.runtime.snapshotFlow {
            latestSplashDone &&
                outgoingTab == null &&
                preparingTab == null &&
                pageSwipe.neighbor == null &&
                !tabBack.busy &&
                !queueBack.busy &&
                !libraryGridState.isScrollInProgress &&
                !libraryListState.isScrollInProgress
        }.first { it }
    }
    LaunchedEffect(Unit) {
        // Wait until the splash screen fade-out finishes so Library pre-warming never drops frames
        // during the launch animation, then warm Library right away and stagger Queue & Settings.
        awaitIdleForPrewarm()
        kotlinx.coroutines.delay(50)
        awaitIdleForPrewarm()
        keepLibrary = true
        kotlinx.coroutines.delay(850)
        awaitIdleForPrewarm()
        keepQueue = true
        kotlinx.coroutines.delay(450)
        awaitIdleForPrewarm()
        keepSettings = true
    }
    // Home as the nav bar's open tab from the moment it's tapped: selectedTab only becomes 0 once
    // the page before it has faded out (~150 ms), and the bar waited for it, showing only the
    // tap's ripple. The other tabs open in two frames (enterTab) — moved at the tap, the highlight
    // ran through those frames' page building and jumped.
    var navTab by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(selectedTab) { navTab = null }
    val onTabSelect: (Int) -> Unit = onTabSelect@{ index ->
        // When Queue is an overlay (queueInNav off): a tab tapped closes it.
        if (showQueueScreen && pageSwipe.neighbor == null) {
            if (index == selectedTab) {
                queueBack.animateBack(slide = false)
                return@onTabSelect
            }
            showQueueScreen = false
        }
        if (index == 0 && pageSwipe.neighbor == null && selectedTab != 0) navTab = 0
        when {
            // A swipe still settling would set its own page when it lands, over this tap's.
            pageSwipe.neighbor != null -> Unit
            // Tapping the already-selected Library tab again jumps to the Queue, matching
            // the "tap again for more" pattern used elsewhere in the app.
            // Not with the Queue's own tab in the bar.
            index == 1 && selectedTab == 1 && !queueInNav -> openQueue()
            // Tapping the already-selected Settings tab again backs all the way out to the
            // main Settings list, instead of leaving whatever subpage was open in place —
            // selectedTab is already 2 here, so a bare `selectedTab = index` wouldn't have
            // changed anything.
            index == 2 && selectedTab == 2 -> {
                if (settingsRoute != SettingsRoute.ROOT) settingsBackSignal++
                settingsHighlightKey = null
            }
            index == selectedTab -> Unit
            // Home is the page every other tab sits on: going there is a back.
            // A plain crossfade between tabs, no slide.
            index == 0 -> {
                // Home itself, not the tab before: Home is the page behind for this one.
                previousTab = 0
                tabBack.animateBack(slide = false)
            }
            // Another tab opens with the push, the page it covers sliding away behind it:
            // Home, or when switching between two tabs, the tab being left (outgoingTab).
            selectedTab == 0 -> enterTab(index) { tabBack.animateEnter(slide = false) { selectedTab = index } }
            else -> {
                val leaving = selectedTab
                enterTab(index) {
                    tabBack.animateEnter(slide = false, onFinished = { outgoingTab = null }) {
                        outgoingTab = leaving
                        selectedTab = index
                    }
                }
            }
        }
    }
    openQueueViaTab = { onTabSelect(QUEUE_TAB) }

    // The launcher icon's shortcuts (MainActivity.SHORTCUT_*): straight to their page. Paste &
    // download and Search hand over to Home and Library, which act on their signal.
    var pasteDownloadSignal by remember { mutableIntStateOf(0) }
    // The music player's full screen (ui/music), over everything; the mini player opens it.
    var showNowPlaying by remember { mutableStateOf(false) }
    var playerOpenMode by remember { mutableStateOf(PlayerOpenMode.SLIDE_UP) }
    val playerReducedMotion = com.comfort.app.util.rememberIsReducedMotionEnabled()
    // The player fully up, settled and not being dragged: it covers everything, so what's under it
    // isn't drawn. It was, every frame, the Library's list and all (~a third of each frame's
    // drawing time on a Galaxy A22).
    var playerSettled by remember { mutableStateOf(false) }
    var playerDragged by remember { mutableStateOf(false) }
    val music by com.comfort.app.music.MusicPlayer.state.collectAsState()
    // Shows music already playing when the app is reopened.
    LaunchedEffect(Unit) { com.comfort.app.music.MusicPlayer.connect(context) }
    var librarySearchSignal by remember { mutableIntStateOf(0) }
    LaunchedEffect(shortcut) {
        val request = shortcut ?: return@LaunchedEffect
        if (request.action == com.comfort.app.MainActivity.SHORTCUT_OPEN_QUEUE) {
            openQueue()
        } else {
            showQueueScreen = false
            when (request.action) {
                com.comfort.app.MainActivity.SHORTCUT_PASTE_DOWNLOAD -> { selectedTab = 0; pasteDownloadSignal++ }
                com.comfort.app.MainActivity.SHORTCUT_OPEN_LIBRARY -> selectedTab = 1
                com.comfort.app.MainActivity.SHORTCUT_SEARCH_LIBRARY -> { selectedTab = 1; librarySearchSignal++ }
                // The music notification's tap.
                com.comfort.app.MainActivity.ACTION_OPEN_NOW_PLAYING -> {
                    playerOpenMode = PlayerOpenMode.FIRST_FALLBACK
                    showNowPlaying = true
                }
                // The app-update notification's tap.
                com.comfort.app.MainActivity.ACTION_OPEN_APP_UPDATE -> {
                    updates.openAppUpdateFromNotification()
                }
            }
        }
    }

    val useNavRail = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= NAV_RAIL_MIN_WIDTH_DP
    // The media viewer (Photon Gallery's, ui/viewer), opened from a Library item over everything.
    var mediaViewer by remember { mutableStateOf<com.comfort.app.ui.viewer.MediaViewerRequest?>(null) }
    LaunchedEffect(music.song == null) {
        if (music.song == null) {
            showNowPlaying = false
            com.comfort.app.ui.music.CoverFlight.finishOpen()
            if (mediaViewer == null) com.comfort.app.ui.viewer.ViewerOrigin.closed()
        }
    }
    // Auto-lock closes any open private viewer, comic, or private audio immediately (even when
    // locked in the background, so private media doesn't linger on screen or in the music player).
    LaunchedEffect(Unit) {
        com.comfort.app.data.PrivateVault.unlocked.collect { unlocked ->
            if (!unlocked) {
                if (mediaViewer?.downloads?.any { it.isPrivate } == true) {
                    mediaViewer = null
                    com.comfort.app.ui.viewer.ViewerOrigin.closed()
                }
                if (com.comfort.app.ui.comic.ComicReaderRequest.request?.uri?.let {
                        com.comfort.app.data.PrivateVault.isPrivateUri(context, it)
                    } == true
                ) {
                    com.comfort.app.ui.comic.ComicReaderRequest.request = null
                }
                val currentSong = com.comfort.app.music.MusicPlayer.state.value.song
                if (currentSong != null && com.comfort.app.data.PrivateVault.isPrivateUri(context, currentSong.uri)) {
                    com.comfort.app.music.MusicPlayer.stop()
                    showNowPlaying = false
                }
            }
        }
    }
    LaunchedEffect(music.song) {
        val currentSong = music.song ?: return@LaunchedEffect
        if (!com.comfort.app.data.PrivateVault.unlocked.value &&
            com.comfort.app.data.PrivateVault.isPrivateUri(context, currentSong.uri)
        ) {
            com.comfort.app.music.MusicPlayer.stop()
            showNowPlaying = false
        }
    }
    // The in-app browser, hosted over everything (nav pill included) with predictive back.
    var browserRequest by remember { mutableStateOf<WebBrowserRequest?>(null) }
    var browserBackState by remember { mutableStateOf<BackRevealState?>(null) }
    val browserHost = remember {
        object : WebBrowserHost {
            override fun open(request: WebBrowserRequest) {
                val state = browserBackState
                if (state != null) {
                    state.animateEnter { browserRequest = request }
                } else {
                    browserRequest = request
                }
            }
            override fun close(request: WebBrowserRequest) {
                if (browserRequest === request) {
                    browserRequest = null
                }
            }
        }
    }
    // Reopened after the app was stopped, the last song comes back paused: the mini player waits on
    // the Library page (where the music is) rather than sitting on every page, until something plays.
    val playedThisRun by com.comfort.app.music.MusicPlayer.playedThisRun.collectAsState()
    // Not hidden under the media viewer (which covers it anyway): hidden there, it came back a
    // moment after the viewer closed, at once over the Library's last card, and the room the list
    // keeps for it grew in that frame, so the last cards jumped (the bottom one shrank and dropped).
    // With the Queue's tab, the mini player sits over the Queue (after the bar): Library-only, it
    // stays while the Queue fades in or out (its alpha below follows the Queue), or it went at the
    // first frame of the Queue's crossfade and came back only after its last.
    val showMiniPlayer = music.song != null && !showNowPlaying &&
        (playedThisRun || ((selectedTab == 1 || outgoingTab == 1) && !showQueueScreen))
    // Shown or hidden by a change of page (the Library-only case above): it fades with the
    // Library page itself, and only the Library keeps room for it. Sliding it down over the navigation pill while the
    // space under every page shrank frame by frame, during the page change itself, stuttered.
    val miniPlayerByPage = !playedThisRun
    // Whether the mini player shows once Now Playing is closed: then its cover goes into it.
    val miniPlayerNext = music.song != null &&
        (playedThisRun || ((selectedTab == 1 || outgoingTab == 1) && !showQueueScreen))
    SideEffect { com.comfort.app.ui.music.CoverFlight.miniPlayerNext = miniPlayerNext }

    // Completed download notification tap or "Open" action button: open in Comfort.
    val unlockPrivateForNotification = rememberPrivateUnlock()
    LaunchedEffect(openDownload) {
        val request = openDownload ?: return@LaunchedEffect
        val targetId = request.downloadId
        showQueueScreen = false

        val history = viewModel.historyFlow.value
        val entity = history.firstOrNull { it.id == targetId }
            ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.comfort.app.data.AppDatabase.getDatabase(context).downloadDao().getById(targetId)
            }

        fun openResolved(target: com.comfort.app.data.DownloadEntity) {
            selectedTab = 1
            val comicUri = target.mediaUri?.let(android.net.Uri::parse)?.takeIf { uri ->
                com.comfort.app.data.ComicSites.isComicUri(context, uri, target.downloadPath, target.thumbnailPath)
            }
            if (comicUri != null) {
                com.comfort.app.ui.comic.ComicReaderRequest.request = com.comfort.app.ui.comic.ComicRequest(comicUri, target.title.ifBlank { context.getString(R.string.comic) })
            } else if (com.comfort.app.data.PlayerChoice.openExternallyIfChosen(context, target)) {
                // Settings › Look & feel › Players: opened in the phone's player.
            } else if (target.isAudio) {
                mediaViewer = null; com.comfort.app.ui.viewer.ViewerOrigin.closed()
                val audioList = if (history.any { it.id == target.id } && !com.comfort.app.music.MusicSettings.playTappedOnly.current) {
                    history.filter { it.isAudio && it.isPrivate == target.isPrivate }
                } else {
                    listOf(target)
                }
                val alreadyPlaying = music.song != null
                com.comfort.app.music.MusicPlayer.play(context, audioList, target.id)
                if (!alreadyPlaying) {
                    playerOpenMode = PlayerOpenMode.FIRST_FALLBACK
                    showNowPlaying = true
                }
            } else {
                showNowPlaying = false
                val viewableList = if (history.any { it.id == target.id }) {
                    history.filter { !it.isAudio && it.isPrivate == target.isPrivate }
                } else {
                    listOf(target)
                }
                com.comfort.app.ui.viewer.ViewerOrigin.closed()
                mediaViewer = com.comfort.app.ui.viewer.MediaViewerRequest(
                    downloads = viewableList,
                    startId = target.id,
                )
            }
        }

        if (entity != null) {
            if (entity.isPrivate && !com.comfort.app.data.PrivateVault.unlocked.value) {
                unlockPrivateForNotification { openResolved(entity) }
            } else {
                openResolved(entity)
            }
        } else {
            selectedTab = 1
        }
    }
    CompositionLocalProvider(
        LocalUseNavRail provides useNavRail,
        LocalAppSnackbars provides appSnackbars,
        LocalWebBrowserHost provides browserHost,
        // A song plays in the music player (its neighbours in the list as the queue); anything
        // else opens the media viewer, which pages through the pictures and videos only.
        com.comfort.app.ui.viewer.LocalOpenMediaViewer provides { request ->
            // startId can be one file of a download ("id#2", from its items sheet): that download.
            val tapped = request.downloads.firstOrNull { it.id == request.startId }
                ?: request.downloads.firstOrNull { request.startId.startsWith(it.id + "#") }
            // A comic (a chapter saved as .cbz): the comic reader.
            val comicUri = tapped?.mediaUri?.let(android.net.Uri::parse)?.takeIf { uri ->
                com.comfort.app.data.ComicSites.isComicUri(context, uri, tapped.downloadPath, tapped.thumbnailPath)
            }
            if (tapped != null && comicUri != null) {
                com.comfort.app.ui.comic.ComicReaderRequest.request = com.comfort.app.ui.comic.ComicRequest(comicUri, tapped.title.ifBlank { context.getString(R.string.comic) })
            } else if (tapped != null && com.comfort.app.data.PlayerChoice.openExternallyIfChosen(context, tapped)) {
                // Opened there.
            } else if (tapped?.isAudio == true) {
                // Music settings: Play only the tapped song.
                val queue = if (com.comfort.app.music.MusicSettings.playTappedOnly.current) listOf(tapped) else request.downloads
                // From the song's own id when it's one song of a playlist (MusicPlayer's songsFor).
                // With a song already in the mini player, the new one just plays there: the player
                // opens for the first song only.
                val alreadyPlaying = music.song != null
                val origin = if (!alreadyPlaying) com.comfort.app.ui.viewer.ViewerOrigin.take(request.startId) else null
                if (alreadyPlaying) com.comfort.app.ui.viewer.ViewerOrigin.closed()
                com.comfort.app.music.MusicPlayer.play(context, queue, request.startId)
                if (!alreadyPlaying) {
                    if (origin != null && !playerReducedMotion && com.comfort.app.ui.music.CoverFlight.startOpen(request.startId, origin)) {
                        com.comfort.app.ui.viewer.ViewerOrigin.viewingId = request.startId
                        com.comfort.app.ui.viewer.ViewerOrigin.cardHidden = true
                        playerOpenMode = PlayerOpenMode.COVER_FLIGHT
                    } else {
                        com.comfort.app.ui.viewer.ViewerOrigin.closed()
                        playerOpenMode = PlayerOpenMode.FIRST_FALLBACK
                    }
                    showNowPlaying = true
                }
            } else {
                com.comfort.app.ui.viewer.ViewerOrigin.closed()
                mediaViewer = request.copy(downloads = request.downloads.filter { !it.isAudio })
            }
        },
        com.comfort.app.ui.music.LocalPlaySongs provides { songs, shuffle ->
            val alreadyPlaying = music.song != null
            com.comfort.app.music.MusicPlayer.play(context, songs, null, shuffle)
            if (!alreadyPlaying) {
                playerOpenMode = PlayerOpenMode.FIRST_FALLBACK
                showNowPlaying = true
            }
        },
        // Animated with the bar's own slide: switched at once, pages' bottom space jumped.
        LocalMiniPlayerInset provides androidx.compose.animation.core.animateDpAsState(
            // Kept under Now Playing once settled so the mini player's room is already reserved
            // before it comes back on close, without shifting the Library/Home list underneath
            // while the first song's cover is flying open.
            if (showMiniPlayer || (showNowPlaying && miniPlayerNext && playerSettled)) com.comfort.app.ui.music.MINI_PLAYER_HEIGHT else 0.dp,
            animationSpec = if (miniPlayerByPage) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(visibilityThreshold = 0.5.dp),
            label = "miniPlayerInset",
        ).value,
    ) {
    // "Finished" and "failed" for downloads, on whichever page is open (they were only seen with
    // the Queue open), but not over the media viewer: held until it closes.
    DownloadEventSnackbarsHost(viewModel = viewModel, holdWhile = { mediaViewer != null })
    var rootHeightPx by remember { mutableFloatStateOf(0f) }
    Box(modifier = Modifier.fillMaxSize().onSizeChanged { rootHeightPx = it.height.toFloat() }) {
    // No background of its own: MainActivity's Surface paints it, and every page paints its own
    // over that — a third full-screen fill under each frame for nothing.
    // Clear of a navigation bar (or camera cutout) on the side, as 3-button navigation has in
    // landscape: the right-hand cards ran under its buttons (seen on an Android 9 emulator).
    Row(
        modifier = Modifier.fillMaxSize()
            .then(browserBackState?.let { Modifier.predictiveBackBehind(it, active = browserRequest != null) } ?: Modifier)
            .windowInsetsPadding(
                androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility
                    .union(androidx.compose.foundation.layout.WindowInsets.displayCutout)
                    .only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal),
            )
            .graphicsLayer { alpha = if (playerSettled && !playerDragged) 0f else 1f },
    ) {
    if (useNavRail) {
        SideNavRail(
            selectedTab = navTab ?: swipeLandingTab ?: selectedTab,
            showQueueTab = queueInNav,
            activeDownloadsCount = activeDownloadsCount,
            hasEngineUpdate = anyUpdateAvailable,
            onSelect = onTabSelect,
        )
    }
    // clipToBounds: pages parked behind the front one are shifted left (predictiveBackBehind) and
    // are invisible but still hit-testable — unclipped, on a wide window they landed on top of the
    // rail and swallowed its taps (Home's text field opened the keyboard instead of switching tab).
    Box(modifier = Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
        // Everything under the Queue (Home + the current tab) — it's what closing the Queue
        // reveals, so it trails/fades in as one layer (see predictiveBackBehind).
        Box(modifier = Modifier.fillMaxSize().predictiveBackBehind(queueBack, active = showQueueScreen).pageSwipeArea(pageSwipe)) {
        CompositionLocalProvider(LocalPageSwipe provides pageSwipe) {
        Box(
            modifier = Modifier.fillMaxSize().then(
                when {
                    // A swipe to or from Home: beside the other page, following the finger.
                    pageSwipe.involves(0) -> Modifier.pageSwipeLayer(pageSwipe, 0, currentPos)
                    // Between two tabs Home stays hidden; the outgoing tab is the page behind instead.
                    outgoingTab != null || backTab != null -> Modifier.graphicsLayer { alpha = 0f }
                    else -> Modifier.predictiveBackBehind(tabBack, active = selectedTab != 0)
                }
            )
        ) {
            // Remembered, so Home doesn't see new lambdas on every MainScreen recomposition.
            val onConfigureUrl = remember(router) { { url: String -> router.open(url) } }
            val onOpenLibraryTab = remember { { selectedTab = 1 } }
            // Library-only mini player: Home keeps no room for it (its Paste button sat raised
            // until a page change from the Library had ended, then dropped).
            CompositionLocalProvider(LocalMiniPlayerInset provides if (miniPlayerByPage) 0.dp else LocalMiniPlayerInset.current) {
            ConstrainedWidth {
            HomeScreen(
                onConfigure = onConfigureUrl,
                viewModel = viewModel,
                onOpenLibrary = onOpenLibraryTab,
                onOpenQueue = openQueue,
                pasteDownloadSignal = pasteDownloadSignal,
                // A lambda, read only by the strip's drift: as a plain value, leaving Home
                // recomposed all of it (6.4 ms of the Library's opening frame, traced).
                active = { (selectedTab == 0 || pageSwipe.involves(0)) && !showQueueScreen && mediaViewer == null && !showNowPlaying },
            )
            }
            }
        }

        // Only the non-Home tabs, on top of the Home above (see its comment) — plus, during a
        // tab-to-tab switch, the tab being left, underneath the new one. Keyed per tab so the
        // outgoing tab keeps its composed instance (rebuilding it would stall the frame).
        val shownTabs = listOfNotNull(outgoingTab, backTab, selectedTab.takeIf { it != 0 }).distinct()
        // The page a swipe is bringing in is built as the swipe starts, if it wasn't already.
        val keptTabs = (
            shownTabs + listOfNotNull(
                2.takeIf { keepSettings },
                1.takeIf { shouldKeepLibrary },
                QUEUE_TAB.takeIf { shouldKeepQueue },
                preparingTab,
                swipeNeighborTab?.takeIf { it != 0 },
            )
        ).distinct()
        val pageColor = MaterialTheme.colorScheme.background
        for (tab in keptTabs) key(tab) {
            val pos = tabOrder.indexOf(tab)
            val inSwipe = pos >= 0 && pageSwipe.involves(pos)
            Box(
                // Opaque so a centered, width-capped page (Home/Settings on a wide window) doesn't
                // show whatever's underneath in the gutters either side of it.
                modifier = if (!inSwipe && (tab == outgoingTab || tab == backTab)) {
                    Modifier.fillMaxSize()
                        .zIndex(-0.5f)
                        // Behind the open tab, out of reach until it's what's shown.
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                        .predictiveBackBehind(tabBack, active = true)
                        .background(MaterialTheme.colorScheme.background)
                } else {
                    // Kept but not shown: laid out and drawn, invisible and underneath Home, so
                    // showing it is only a change of its layer's alpha. Left unplaced (as it was),
                    // the opening frame still had to lay out and draw the whole page from scratch:
                    // 46 ms, about five dropped frames at 120 Hz (traced on the benchmark build:
                    // 14 ms layout, 12 ms drawing). The same modifiers either way, so the switch
                    // doesn't rebuild them; the hidden copy can't be touched or read out.
                    //
                    // Moved by a swipe ([inSwipe]), the same chain, only its values change: side by
                    // side with the other page, never over it, its background moving with it (inside
                    // the layer), or it would stay put and cover the page coming in beside it. A
                    // chain of its own for the swipe took the page's pointer-input nodes out as the
                    // swipe was taken, cancelling the gesture under them mid-way, and Compose's
                    // bridge to the Library's list (an Android view) then ignored the next touch: the
                    // card swipe after a page swipe turned the page instead.
                    val hidden = !inSwipe && tab != selectedTab
                    Modifier.fillMaxSize()
                        .zIndex(if (hidden) -1f else 0f)
                        .graphicsLayer {
                            alpha = if (hidden) 0f else 1f
                            translationX = if (inSwipe) (pos - currentPos + pageSwipe.offset) * size.width * pageSwipe.dir else 0f
                        }
                        .pointerInput(hidden) {
                            if (!hidden) return@pointerInput
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                        // Only while something's under it — the tab being left during a switch, or
                        // Home during a back gesture. At rest, under it is the activity's Surface in
                        // the same colour (Home's alpha is 0), and painting it again cost every
                        // frame a full-screen fill (TODO: Library opening, the rest).
                        // Inside predictiveBackReveal's layer, so it fades and slides with the
                        // page: outside it, the fill was opaque from the first frame of an opening
                        // while the page faded in, hiding Home under a blank screen for ~9 frames
                        // (a flicker on every tap of Library or Settings, recorded on the phone).
                        .predictiveBackReveal(tabBack)
                        .pageBackground(pageColor) {
                            outgoingTab != null ||
                                tabBack.revealing ||
                                queueBack.revealing ||
                                browserBackState?.revealing == true ||
                                BackBackdrop.dim > 0f ||
                                (!inSwipe && backTab != null)
                        }
                        .then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier)
                }
            ) {
                when (tab) {
                    1 -> DownloadsHistoryScreen(
                        listState = libraryListState,
                        gridState = libraryGridState,
                        viewModel = viewModel,
                        // Its header's queue button only without the Queue's own tab.
                        onOpenQueue = if (queueInNav) null else openQueue,
                        isQueueOpen = showQueueScreen || selectedTab == QUEUE_TAB,
                        isViewerOpen = mediaViewer != null,
                        openSearchSignal = librarySearchSignal,
                        isVisible = tab == selectedTab || tab == outgoingTab,
                    )
                    QUEUE_TAB -> ConstrainedWidth {
                        QueueScreen(
                            viewModel = viewModel,
                            onBack = { tabBack.animateBack() },
                            navBarShown = !useNavRail,
                            asTab = true,
                            isVisible = tab == selectedTab,
                        )
                    }
                    2 -> CompositionLocalProvider(LocalMiniPlayerInset provides if (miniPlayerByPage) 0.dp else LocalMiniPlayerInset.current) { ConstrainedWidth {
                    val onNavigateSettings = remember { { route: SettingsRoute, key: String? -> settingsRoute = route; settingsHighlightKey = key } }
                    MoreScreen(
                        route = settingsRoute,
                        highlightKey = settingsHighlightKey,
                        onNavigate = onNavigateSettings,
                        isVisible = selectedTab == 2,
                        backSignal = settingsBackSignal,
                    )
                    } }
                }
            }
        }
        }
        }

        // A soft floor behind the floating nav pill on every page it floats over (Home, Library,
        // Settings): content fades into the page colour instead of meeting the pill at a hard edge.
        // It also takes every touch in that strip, so what's faded out under the pill (a grid
        // tile, a settings row) can't be tapped or dragged by a touch that missed the pill.
        // With the Queue in the bar, the bar stays over the Queue too: drawn after it, below, and
        // always there (not only while the Queue is open), or moving between the two places made
        // it a new bar each time, its highlight snapping to the tab instead of sliding.
        if (!useNavRail) {
            val navScrimBg = MaterialTheme.colorScheme.background
            val scrimClipPath = remember { androidx.compose.ui.graphics.Path() }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(navBarClearance())
                    // Keep the bottom fade visible during predictive back without changing colour
                    // over the bright swiping page or leaving a light band over the dimmed backdrop:
                    // draw un-dimmed inside the swiping page's rounded rect and dimmed outside it.
                    .drawBehind {
                        val state = BackBackdrop.activeState
                        val dim = state?.behindDim?.value ?: 0f
                        val normalBrush = Brush.verticalGradient(listOf(Color.Transparent, navScrimBg))
                        if (state == null || dim <= 0f || rootHeightPx <= 0f) {
                            drawRect(normalBrush)
                        } else {
                            val scale = state.frontScale.value
                            val fw = size.width * scale
                            val fh = rootHeightPx * scale
                            val fLeft = (size.width - fw) / 2f + state.frontX.value * size.width * state.dir
                            val fTop = (rootHeightPx - fh) / 2f - (rootHeightPx - size.height)
                            val fr = state.cornerPx * state.corner.value
                            scrimClipPath.reset()
                            scrimClipPath.addRoundRect(
                                androidx.compose.ui.geometry.RoundRect(
                                    fLeft, fTop, fLeft + fw, fTop + fh,
                                    androidx.compose.ui.geometry.CornerRadius(fr),
                                )
                            )
                            val dimmedBg = androidx.compose.ui.graphics.Color.Black.copy(alpha = dim)
                                .let { c ->
                                    // compositeOver(navScrimBg): exact match for dimmed backdrop
                                    val a = c.alpha
                                    androidx.compose.ui.graphics.Color(
                                        red = c.red * a + navScrimBg.red * (1f - a),
                                        green = c.green * a + navScrimBg.green * (1f - a),
                                        blue = c.blue * a + navScrimBg.blue * (1f - a),
                                        alpha = 1f,
                                    )
                                }
                            val dimmedBrush = Brush.verticalGradient(listOf(Color.Transparent, dimmedBg))
                            clipPath(
                                scrimClipPath,
                                clipOp = androidx.compose.ui.graphics.ClipOp.Intersect,
                            ) {
                                drawRect(normalBrush)
                            }
                            clipPath(
                                scrimClipPath,
                                clipOp = androidx.compose.ui.graphics.ClipOp.Difference,
                            ) {
                                drawRect(dimmedBrush)
                            }
                        }
                    }
            )
            // Block touches only from the vertical midpoint of the nav pill down to the screen
            // bottom (systemNavBar + 16dp bottom margin + 34dp lower half of the 68dp pill =
            // navBarOnlyClearance() - 50dp). Everything above the pill's midline (beside its
            // upper half, the 16dp gap above it, and beside the mini player) passes straight
            // through to the cards and list underneath.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height((navBarOnlyClearance() - 50.dp).coerceAtLeast(0.dp))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    }
            )
            FloatingNavBar(
                // A tap's tab at once (navTab), and a swipe's as it's let go (swipeLandingTab).
                selectedTab = navTab ?: swipeLandingTab ?: selectedTab,
                showQueueTab = queueInNav,
                activeDownloadsCount = activeDownloadsCount,
                hasEngineUpdate = anyUpdateAvailable,
                onSelect = onTabSelect,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        // Just above the navigation pill (or the bottom edge, beside a rail), on every page.
        androidx.compose.animation.AnimatedVisibility(
            // Also under Now Playing while it's dragged down towards it, there as the player fades.
            visible = showMiniPlayer || (showNowPlaying && playerDragged && miniPlayerNext),
            // Shown by the page: it fades in with the page itself (the alpha below), nothing of its own.
            // Or there at once under the closing player, when its cover flies into this one.
            enter = if (miniPlayerByPage || showNowPlaying || com.comfort.app.ui.music.CoverFlight.flight != null) androidx.compose.animation.EnterTransition.None
                else androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
            // Gone at once: it has already faded with the page (the alpha below). A fade of its own,
            // started as the page change ended, brought it back at full for a moment first.
            exit = if (miniPlayerByPage || showNowPlaying) androidx.compose.animation.ExitTransition.None
                else androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = navBarOnlyClearance() - if (useNavRail) 0.dp else 8.dp)
                .padding(horizontal = 16.dp)
                .widthIn(max = CONTENT_MAX_WIDTH)
                // Library-only (miniPlayerByPage): it fades with the Library page, frame for frame, as
                // Home is opened or a back swipe drags it — it stayed up over Home for ~200 ms before,
                // since the page counts as left only once that transition is over.
                // Read as it's drawn: in the frame the page change lands, it's no longer the Library
                // and draws nothing, though it's only removed in the next frame (it flashed back).
                // Leaving the Library for another tab (Settings): that page fades in over it, so this
                // fades out as it does, rather than going before the Library has.
                .graphicsLayer {
                    if (miniPlayerByPage) alpha = when {
                        selectedTab == 1 -> tabBack.frontAlpha.value
                        outgoingTab == 1 -> 1f - tabBack.frontAlpha.value
                        else -> 0f
                    }
                },
        ) {
            com.comfort.app.ui.music.MiniPlayer(onOpen = {
                playerOpenMode = PlayerOpenMode.SLIDE_UP
                showNowPlaying = true
            })
        }

        // Composed after FloatingNavBar (draws on top of it) and inset by the same
        // navBarClearance() the FAB below already uses to clear the pill — otherwise this
        // renders invisibly empty until Library's "Download removed" Undo snackbar actually
        // fires, same as SnackbarHost always does when it has nothing queued.
        // DownloadEventSnackbarHost (Components.kt), not the plain default SnackbarHost — same
        // themed surfaceContainerHigh card + accent Undo button QueueScreen's own equivalent
        // delete-undo Snackbar already uses, instead of Material's flat default bar this one
        // still had, unthemed against the rest of the app.
        // Only here when nothing covers it: the Queue draws this same host in its own Scaffold (two
        // live copies showed every snackbar twice, and TalkBack read each one twice). The media
        // viewer has none: a snackbar waits until it's closed (a delete's Undo too, its time
        // counted from then), since one over the photos and videos was in the way.
        if (!showQueueScreen && selectedTab != QUEUE_TAB && mediaViewer == null) {
            // Above a floating button showing at the bottom (Paste, scroll to top), not over it.
            val fabClearance by androidx.compose.animation.core.animateDpAsState(FabInset.current, label = "snackbarOverFab")
            DownloadEventSnackbarHost(
                appSnackbars,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navBarClearance() + fabClearance),
            )
        }
        // Engine updates (tapped in Settings, or automatic at launch), on any tab: "Updating yt-dlp
        // and gallery-dl…" while they run, then one summary in its place once the last has ended —
        // two engines updating at once gave two messages, one replacing the other.
        val updatingNames by updates.updatingEngineNames.collectAsState()
        val updatingText = if (updatingNames.isEmpty()) null else stringResource(R.string.updating_engines_x, joinNames(updatingNames))
        LaunchedEffect(updatingText) {
            val text = updatingText ?: return@LaunchedEffect
            appSnackbars.showEvent("engines") {
                appSnackbars.show(DownloadEventVisuals(isSuccess = true, message = text, inProgress = true))
            }
        }
        val engineUpdatedOne = stringResource(R.string.engine_updated_to)
        val enginesUpdatedMany = stringResource(R.string.engines_updated_x)
        val enginesFailed = stringResource(R.string.couldn_t_update_engines_x)
        LaunchedEffect(updates) {
            updates.engineUpdated.collect { summary ->
                val lines = buildList {
                    when (summary.updated.size) {
                        0 -> {}
                        1 -> add(engineUpdatedOne.format(summary.updated[0].first, summary.updated[0].second))
                        else -> add(enginesUpdatedMany.format(joinNames(summary.updated.map { it.first })))
                    }
                    if (summary.failed.isNotEmpty()) add(enginesFailed.format(joinNames(summary.failed)))
                }
                appSnackbars.showEvent("engines") {
                    appSnackbars.show(DownloadEventVisuals(isSuccess = summary.failed.isEmpty(), message = lines.joinToString("\n")))
                }
            }
        }

        // Rendered on top of (not instead of) the tab content above, specifically so the tab
        // underneath is actually visible while mid-swipe — an early-return here (the previous
        // approach) would mean there's nothing behind QueueScreen to peek at during the gesture.
        if (showQueueScreen) {
            Box(modifier = Modifier.fillMaxSize().predictiveBackReveal(queueBack).background(MaterialTheme.colorScheme.background)) {
                ConstrainedWidth {
                QueueScreen(
                    viewModel = viewModel,
                    // Same peel-away as the back gesture, not an instant jump back.
                    onBack = { queueBack.animateBack() },
                    navBarShown = false,
                    asTab = false,
                )
                }
            }
        }

        // A multi-item card's items (its stack button, in the Library or the Queue), over both.
        BatchViewHost { viewModel.historyFlow.value }

        // A blocked site's link: said so, and nothing opens.
        (route as? LinkRoute.Blocked)?.let { blocked ->
            val message = stringResource(R.string.site_x_is_blocked, blocked.site)
            LaunchedEffect(blocked) {
                router.close()
                appSnackbars.showEvent("blocked") {
                    appSnackbars.show(DownloadEventVisuals(isSuccess = false, message = message))
                }
            }
        }

        // Neither engine knows the site: the in-app browser, to find the media on the page.
        (route as? LinkRoute.Browse)?.let { browse ->
            WebBrowser(startUrl = browse.url, onDismiss = { router.close() })
        }

        (route as? LinkRoute.Preview)?.let { preview ->
            DownloadPreviewSheet(
                url = preview.url,
                preloadedPreview = preview.preloaded,
                onDismiss = { router.close() },
                onDownload = { options ->
                    router.download(preview.url, options) { appSnackbars.showAdded(it, snackbarContext) }
                    router.close()
                },
                onSwitchToPhotoSheet = if (preview.listing != null) ({ router.switchSheet() }) else null,
                onPreviewError = { err, timedOut -> router.fallbackToError(preview.url, err, timedOut) },
            )
        }

        // Brief — the listing pass above usually resolves in well under a second — but real
        // enough on a slow/rate-limited site that a bare frozen Download button would otherwise
        // look broken with no feedback at all.
        if (route is LinkRoute.Listing) {
            // As sturdy as the download sheet: a short or slow pull springs back.
            AppBottomSheet(onDismissRequest = { router.close() }, sheetState = rememberSturdySheetState(), black = true) {
                LightStatusIconsOnSheet()
                Column(
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // Material 3 Expressive's shape-morphing indicator.
                    androidx.compose.material3.LoadingIndicator(color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.looking_at_what_s_there),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // The router's listing decided this is a real multi-item gallery rather than a
        // single/multi-video case — same SharePickerScreen the share-sheet flow already uses,
        // fed the same already-fetched result so it isn't listed a second time.
        (route as? LinkRoute.Picker)?.let { picker ->
            var sheetHeight by remember { mutableStateOf(400.dp) }
            val animatedHeight by androidx.compose.animation.core.animateDpAsState(targetValue = sheetHeight, label = "sharePickerSheetHeight")
            AppBottomSheet(
                onDismissRequest = { router.close() },
                // As hard to swipe away as the download sheet (the default closed on a short pull).
                sheetState = rememberSturdySheetState(),
                containerColor = MaterialTheme.colorScheme.surface,
                dragHandle = null,
                black = true,
            ) {
                LightStatusIconsOnSheet()
                Box(modifier = Modifier.fillMaxWidth().height(animatedHeight)) {
                    SharePickerScreen(
                        url = picker.url,
                        onDismiss = { router.close() },
                        onDownload = { downloadUrl, opts ->
                            router.download(
                                url = downloadUrl,
                                itemFilter = opts.itemFilter,
                                totalItems = opts.totalItems,
                                videoQuality = opts.videoQuality,
                                forceDuplicate = opts.forceDuplicate,
                                scheduledAt = opts.startAt,
                                extraCommands = opts.extraCommands,
                                filenameTemplate = opts.filenameTemplate,
                                imageSaveFormat = opts.imageSaveFormat,
                                incognito = opts.incognito,
                                isPrivate = opts.isPrivate,
                            ) {
                                appSnackbars.showAdded(listOf(it), snackbarContext)
                            }
                            router.close()
                        },
                        onHeightChange = { sheetHeight = it },
                        preloadedResult = picker.listing,
                        onRetry = { router.open(picker.url) },
                        onSwitchToVideoSheet = if (picker.listing.isMixedPhotoVideo()) ({ router.switchSheet() }) else null,
                    )
                }
            }
        }
    }
    }
    // In-app browser over everything (nav pill included) with predictive back back to Home / Settings.
    val browserBack = rememberBackRevealState(enabled = browserRequest != null) {
        val closing = browserRequest
        browserRequest = null
        closing?.onDismissed?.invoke()
    }
    SideEffect { browserBackState = browserBack }
    browserRequest?.let { req ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .predictiveBackReveal(browserBack)
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        ) {
            androidx.compose.runtime.key(req) {
                WebBrowserContent(
                    startUrl = req.startUrl,
                    onDismiss = { browserBack.animateBack() },
                    primaryAction = req.primaryAction,
                    startDesktop = req.startDesktop,
                    inDialog = false,
                )
            }
        }
    }
    // Back out of the viewer follows the finger, as out of the Queue (predictive back). After the
    // pages' own handlers, so it's the one back reaches first; the viewer's own sheets and menus
    // are composed later still and close before it.
    val viewerBack = rememberBackRevealState(enabled = mediaViewer != null) {
        mediaViewer = null; com.comfort.app.ui.viewer.ViewerOrigin.closed()
        // A video with sound paused the music: it plays on once the viewer is gone.
        com.comfort.app.music.MusicPlayer.resumeAfterInterruption()
    }
    // A video's player view built ahead, with the viewer shut: 2 s after the app comes up or the
    // viewer closes, at a quiet moment (PlayerViewPool), not as the next video opens.
    val poolContext = androidx.compose.ui.platform.LocalContext.current
    val poolOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(mediaViewer == null) {
        if (mediaViewer == null) com.comfort.app.ui.viewer.PlayerViewPool.prepare(poolContext, poolOwner, 2000L)
    }
    // Shrinking back into a card: a swipe sideways turns the page then (the viewer's own touches
    // took it, and it was lost). The catcher over the viewer (below) takes the swipe, kept until
    // that swipe settles, past the viewer's going; the viewer fades out as the page moves.
    var viewerClosingNow by remember { mutableStateOf(false) }
    var viewerSwipeCatcher by remember { mutableStateOf(false) }
    LaunchedEffect(viewerClosingNow, pageSwipe.neighbor) {
        if (viewerClosingNow) viewerSwipeCatcher = true
        else if (pageSwipe.neighbor == null) viewerSwipeCatcher = false
    }
    // The media viewer over everything, the nav rail included (on a tablet it opened beside it).
    mediaViewer?.let { request ->
        // Opening: out of the tapped thumbnail (ViewerOrigin) — clipped to it and scaled down to
        // it, the Library showing around it, then grown to the whole screen. With no thumbnail to
        // grow from (Home's Recently downloaded, a notification): a fade in while scaling up a little.
        // Closing: back into the thumbnail of the item it shows then, the same way in reverse, when
        // that card is on the screen (otherwise the usual slide out).
        var viewerLook by remember(request) { mutableStateOf(com.comfort.app.ui.viewer.ViewerOrigin.take(request.startId)) }
        val look = viewerLook
        val origin = look?.rect
        // The card's whole picture on the screen (its crop and parallax as the card showed it):
        // where the viewer's own picture starts and ends, so the card's copy fading over it lines
        // up with it (the viewer centred on the card instead, the two showed side by side, a
        // ghost of every pole and street light, through the fade).
        val pictureStart = look?.let { lk ->
            val pic = lk.picture ?: return@let null
            val src = lk.pictureSrc ?: return@let null
            if (src.width() <= 0f || pic.width <= 0) return@let null
            val k0 = lk.rect.width / src.width()
            androidx.compose.ui.geometry.Rect(
                lk.rect.left - src.left * k0, lk.rect.top - src.top * k0,
                lk.rect.left + (pic.width - src.left) * k0, lk.rect.top + (pic.height - src.top) * k0,
            )
        }
        val viewerDensity = androidx.compose.ui.platform.LocalDensity.current.density
        val viewerOpen = remember(request) { androidx.compose.animation.core.Animatable(0f) }
        // Not shown while it waits to grow: the Library's own thumbnail stays as it is meanwhile
        // (shown, it sat there frozen, the video's first frame in place of the thumbnail).
        var viewerGrowing by remember(request) { mutableStateOf(false) }
        // Pulled down: where the picture is (the shrink back into the card starts from there).
        val dismissPose = remember(request) {
            com.comfort.app.ui.viewer.ViewerDismissPose().apply {
                // Growing out of a card: the picture alone at first (its shape from the card's
                // own picture until the viewer knows it), the rest coming in at the end.
                if (origin != null) hostFade = 1f
                look?.picture?.takeIf { it.height > 0 }?.let { contentAspect = it.width.toFloat() / it.height }
            }
        }
        // The card's picture is the one in the viewer, by its shape. A carousel's card shows its
        // first picture: closing on another (a wide one, the first tall) lined it up with the
        // first one's whole picture, so it shrank to a strip inside the card, and the card's
        // copy fading in over it was stretched to its shape (recorded). Then the viewer's picture
        // covers the card, cropped to it, and the copy is the card's crop of its own picture.
        // By shape: a later picture of the same shape (a carousel of 3:4 photos) lines up with the
        // card's picture and crossfades into it as the first does, which looked right (told so).
        val cardIsThisPicture: () -> Boolean = {
            val pic = viewerLook?.picture
            val a = dismissPose.contentAspect
            pic != null && pic.height > 0 && (a <= 0f || kotlin.math.abs(pic.width.toFloat() / pic.height / a - 1f) < 0.03f)
        }
        LaunchedEffect(request) {
            // Let the initial composition/layout frame settle before starting the grow timer so
            // slow first-frame setup doesn't jump the animation forward — kept brief now that
            // off-screen neighbor pages and PlayerView spares don't compete with open.
            var last = androidx.compose.runtime.withFrameNanos { it }
            val holdUntil = last + 150_000_000L
            var onTime = 0
            while (onTime < 2 && last < holdUntil) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                onTime = if (now - last < 22_000_000L) onTime + 1 else 0
                last = now
            }
            // Material's standard curve: an even start (a steep one put most of the growth into
            // the first frames, where a slow one shows most).
            viewerGrowing = true
            com.comfort.app.ui.viewer.ViewerOrigin.stopVideos = false
            // The card's own thumbnail emptied (it's out in the viewer, as in Samsung's Gallery),
            // in the same frame its copy is first drawn over it.
            if (com.comfort.app.ui.viewer.ViewerOrigin.viewingId == null) com.comfort.app.ui.viewer.ViewerOrigin.viewingId = request.startId
            com.comfort.app.ui.viewer.ViewerOrigin.cardHidden = true
            viewerOpen.animateTo(1f, androidx.compose.animation.core.tween(VIEWER_GROW_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { dismissPose.hostFade = viewerChromeHidden(value) }
            if (viewerOpen.value >= 1f) dismissPose.viewerSettled = true
        }
        val viewerScope = androidx.compose.runtime.rememberCoroutineScope()
        // Gone at once (a page swiped to as it shrank back): faded out, not into a card that's
        // sliding away with its page.
        val viewerCut = remember(request) { androidx.compose.animation.core.Animatable(1f) }
        LaunchedEffect(request) {
            androidx.compose.runtime.snapshotFlow { viewerGrowing && viewerOpen.targetValue == 0f }
                .collect { viewerClosingNow = it }
        }
        androidx.compose.runtime.DisposableEffect(request) { onDispose { viewerClosingNow = false } }
        LaunchedEffect(request) {
            androidx.compose.runtime.snapshotFlow { viewerClosingNow && pageSwipe.neighbor != null }.first { it }
            // The card shows its own picture again as its page moves; the videos stop.
            com.comfort.app.ui.viewer.ViewerOrigin.cardHidden = false
            com.comfort.app.ui.viewer.ViewerOrigin.stopVideos = true
            viewerCut.animateTo(0f, androidx.compose.animation.core.tween(VIEWER_CUT_MS))
        }
        // The thumbnail to shrink back into: the tab on the screen's (the Library's card, Home's
        // Recently downloaded). The Library stays composed behind the other tabs, so asking it from
        // Home took the viewer into its card, wherever that sat under Home (over Supported sources).
        val libraryCardFor: (String) -> com.comfort.app.ui.viewer.ViewerOrigin.Look? = { id ->
            when {
                showQueueScreen -> null
                selectedTab == 1 -> com.comfort.app.ui.viewer.ViewerOrigin.locate(id)
                selectedTab == 0 -> com.comfort.app.ui.viewer.ViewerOrigin.locateOnHome(id)
                else -> null
            }
        }
        val dismissInto: () -> Boolean = {
            val into = libraryCardFor(com.comfort.app.ui.viewer.ViewerOrigin.viewingId ?: request.startId)
            if (into == null) false else {
                viewerLook = into
                viewerGrowing = true
                dismissPose.viewerSettled = false
                // Pinched and turned: it turns back upright in step with the shrink, the host
                // turning it (its outline with it), the shorter way round.
                val turnFrom = ((dismissPose.turn % 360f + 540f) % 360f) - 180f
                viewerScope.launch {
                    try {
                        viewerOpen.animateTo(0f, androidx.compose.animation.core.tween(VIEWER_DRAG_SHRINK_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)) {
                            // Handed over once the shrink has started: at its first frame (still 1)
                            // the host's layer does nothing, so turning off MediaViewerScreen's
                            // clip early flashed sharp 90° square corners on release (recorded).
                            if (value < 1f) {
                                dismissPose.hostShrinking = true
                                if (turnFrom != 0f) {
                                    dismissPose.hostTurns = true
                                    dismissPose.turn = turnFrom * value
                                }
                            }
                            dismissPose.hostFade = viewerChromeHidden(value)
                            if (value < VIEWER_STOP_VIDEOS_AT) com.comfort.app.ui.viewer.ViewerOrigin.stopVideos = true
                        }
                        if (mediaViewer == request) {
                            // Reveal the underlying Library card one frame before disposing the
                            // viewer (the opaque thumbnail copy sits pixel-matched over it at p=0),
                            // splitting RecyclerView invalidation from MediaViewerHost teardown.
                            com.comfort.app.ui.viewer.ViewerOrigin.cardHidden = false
                            androidx.compose.runtime.withFrameNanos { }
                            if (mediaViewer == request) {
                                mediaViewer = null; com.comfort.app.ui.viewer.ViewerOrigin.closed()
                                com.comfort.app.music.MusicPlayer.resumeAfterInterruption()
                            }
                        }
                    } finally {
                        dismissPose.hostShrinking = false
                    }
                }
                true
            }
        }
        androidx.compose.runtime.DisposableEffect(request) {
            viewerBack.closeInto = closeInto@{
                val into = libraryCardFor(com.comfort.app.ui.viewer.ViewerOrigin.viewingId ?: request.startId)
                if (into == null) {
                    // No card to shrink into: Back slides the viewer away as a page, and it's gone
                    // at the end. The videos stop now, as the slide starts: still playing when
                    // the viewer went, their release held the screen still (as the shrink's did).
                    com.comfort.app.ui.viewer.ViewerOrigin.stopVideos = true
                    return@closeInto null
                }
                val shrink: suspend () -> Unit = {
                    viewerLook = into
                    viewerGrowing = true
                    dismissPose.viewerSettled = false
                    try {
                        viewerOpen.animateTo(0f, androidx.compose.animation.core.tween(VIEWER_SHRINK_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)) {
                            if (value < 1f) dismissPose.hostShrinking = true
                            dismissPose.hostFade = viewerChromeHidden(value)
                            if (value < VIEWER_STOP_VIDEOS_AT) com.comfort.app.ui.viewer.ViewerOrigin.stopVideos = true
                        }
                        com.comfort.app.ui.viewer.ViewerOrigin.cardHidden = false
                        androidx.compose.runtime.withFrameNanos { }
                    } finally {
                        dismissPose.hostShrinking = false
                    }
                }
                shrink
            }
            onDispose { viewerBack.closeInto = null }
        }
        // Behind the growing picture: the viewer's background coming in (going, as it shrinks
        // back), all over the screen; none when it was pulled down (already gone then).
        val navFloor = NavFloor(
            with(androidx.compose.ui.platform.LocalDensity.current) { navBarClearance().toPx() },
            MaterialTheme.colorScheme.background,
        )
        if (origin != null) {
            val scrimColor = MaterialTheme.colorScheme.surfaceContainerLowest
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val p = viewerOpen.value
                if (!viewerGrowing || p >= 1f) return@Canvas
                val a = p * (1f - dismissPose.dragFade(density)) * viewerCut.value
                if (a > 0f) drawRect(scrimColor, alpha = a)
            }
        }
        val viewerNavPillHole = remember { androidx.compose.ui.graphics.Path() }
        val pictureCornersBuf = remember { FloatArray(2) }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = viewerCut.value }
                // A card partly behind the nav pill: grown out from behind it, gone back in behind
                // it (the pill's shape cut out, sliding down off the screen as it grows).
                .drawWithContent {
                    val p = viewerOpen.value
                    val layerBounds = if (origin != null && viewerGrowing && p < 1f && (!dismissPose.hostTurns || dismissPose.turn == 0f)) {
                        viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() }).box
                    } else null
                    withoutNavPill(look, p, viewerGrowing, navFloor, viewerNavPillHole, layerBounds) { this@drawWithContent.drawContent() }
                }
                .graphicsLayer {
                    // Waiting: all but invisible, not invisible: at 0 it isn't drawn at all, and
                    // its first, slow draws (the video's view) came in the growth instead, which
                    // stood still for 60 ms and then jumped.
                    val waiting = !viewerGrowing
                    val p = viewerOpen.value
                    if (p >= 1f) return@graphicsLayer
                    val w = size.width
                    val h = size.height
                    if (waiting) alpha = 0.004f
                    if (origin == null || w <= 0f || h <= 0f) {
                        alpha = if (waiting) 0.004f else p
                        val s = 0.92f + 0.08f * p
                        scaleX = s
                        scaleY = s
                        return@graphicsLayer
                    }
                    // The whole viewer scaled to cover the thumbnail, centred on it, and clipped
                    // to it; both eased out to the full screen (or, pulled down, to where the
                    // picture was let go: the viewer's own pull is inside this layer, so it's
                    // taken out of it here).
                    val f = viewerFrame(origin, w, h, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                    val s = f.scale / f.pullScale
                    val tx = f.left - f.scale * f.pullLeft / f.pullScale
                    val ty = f.top - f.scale * f.pullTop / f.pullScale
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    scaleX = s
                    scaleY = s
                    translationX = tx
                    translationY = ty
                    // Pinched and turned, going back into its card: turned about the box's centre.
                    val turn = if (dismissPose.hostTurns) dismissPose.turn else 0f
                    rotationZ = turn
                    if (turn != 0f) {
                        val r = Math.toRadians(turn.toDouble())
                        val cos = kotlin.math.cos(r).toFloat()
                        val sin = kotlin.math.sin(r).toFloat()
                        val c = f.box.center
                        val dx = tx - c.x
                        val dy = ty - c.y
                        translationX = c.x + dx * cos - dy * sin
                        translationY = c.y + dx * sin + dy * cos
                    }
                    // The visible part, on the screen: the thumbnail's rect growing to the screen.
                    val box = f.box
                    // In the layer's own (unscaled) space.
                    val clipRect = androidx.compose.ui.geometry.Rect((box.left - tx) / s, (box.top - ty) / s, (box.right - tx) / s, (box.bottom - ty) / s)
                    // The thumbnail's own corners (the list's arch), kept in proportion as it grows
                    // (an arch the whole way, a big one), squared off only near the end.
                    // Top half of the arch via hardware Outline.setRoundRect (bottom corners pushed
                    // below clipRect.bottom; paired with the second hardware clip below when
                    // top != bottom, avoiding Outline.setPath stencil masks & path-atlas stalls).
                    val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                    val (rt, rb) = clampedArchRadii(clipRect, (topR + f.pullCorner * p) / s, (bottomR + f.pullCorner * p) / s)
                    clip = true
                    shape = if (kotlin.math.abs(rt - rb) < 0.5f) {
                        UniformRoundRectShape(clipRect.left, clipRect.top, clipRect.right, clipRect.bottom, rt)
                    } else {
                        UniformRoundRectShape(clipRect.left, clipRect.top, clipRect.right, clipRect.bottom + rt, rt)
                    }
                }
                .graphicsLayer {
                    val p = viewerOpen.value
                    if (p >= 1f || origin == null || size.width <= 0f || size.height <= 0f) {
                        clip = false
                        return@graphicsLayer
                    }
                    val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                    val s = f.scale / f.pullScale
                    val tx = f.left - f.scale * f.pullLeft / f.pullScale
                    val ty = f.top - f.scale * f.pullTop / f.pullScale
                    val box = f.box
                    val clipRect = androidx.compose.ui.geometry.Rect((box.left - tx) / s, (box.top - ty) / s, (box.right - tx) / s, (box.bottom - ty) / s)
                    val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                    val (rt, rb) = clampedArchRadii(clipRect, (topR + f.pullCorner * p) / s, (bottomR + f.pullCorner * p) / s)
                    if (kotlin.math.abs(rt - rb) < 0.5f) {
                        clip = false
                    } else {
                        clip = true
                        shape = UniformRoundRectShape(clipRect.left, clipRect.top - rb, clipRect.right, clipRect.bottom, rb)
                    }
                }
                .predictiveBackReveal(viewerBack)
                // The mini player stays under it now: no touch reaches it through the viewer.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        ) {
            // A new request (a download's notification tapped while the viewer was already up)
            // builds it afresh: kept, its pager stayed on the item it had, and the video playing
            // before went on playing (reported).
            androidx.compose.runtime.key(request) {
            com.comfort.app.ui.viewer.MediaViewerHost(
                request, viewModel,
                requestDelete = viewerDelete,
                requestDeleteFromPhone = viewerDeleteFromPhone,
                // Its back arrow: the viewer slides out, as a page does from its back button
                // (viewerBack's onBack closes it, and the music a video paused plays on).
                onClose = { viewerBack.animateBack() },
                // Pulled down and away: it's already off the screen.
                onDismissed = {
                    mediaViewer = null; com.comfort.app.ui.viewer.ViewerOrigin.closed()
                    com.comfort.app.music.MusicPlayer.resumeAfterInterruption()
                },
                dismissPose = dismissPose,
                onDismissInto = dismissInto,
                pictureCorners = { w, h ->
                    val o = origin
                    val lk = look
                    val p = viewerOpen.value
                    if (o == null || lk == null || !viewerGrowing || p >= 1f) null else {
                        val f = viewerFrame(o, w, h, p, dismissPose, viewerDensity, pictureStart?.takeIf { cardIsThisPicture() })
                        val (topR, bottomR) = viewerArchRadii(lk, o, f.box.width, p)
                        val topU = (topR + f.pullCorner * p) / f.scale
                        val bottomU = (bottomR + f.pullCorner * p) / f.scale
                        if (topU < 0.5f && bottomU < 0.5f) null else {
                            // Only needed when the outer clip box extends past the picture's fitted
                            // rect (letterboxed/pillarboxed media); when clipRect lies completely
                            // inside contentRect, the outer clip already clips the exact corners.
                            val s = f.scale / f.pullScale
                            val tx = f.left - f.scale * f.pullLeft / f.pullScale
                            val ty = f.top - f.scale * f.pullTop / f.pullScale
                            val c = dismissPose.contentRect(w, h)
                            val clipL = (f.box.left - tx) / s
                            val clipT = (f.box.top - ty) / s
                            val clipR = (f.box.right - tx) / s
                            val clipB = (f.box.bottom - ty) / s
                            val escapes = clipL < c.left - 0.5f || clipR > c.right + 0.5f || clipT < c.top - 0.5f || clipB > c.bottom + 0.5f
                            if (!escapes) null else {
                                pictureCornersBuf[0] = topU
                                pictureCornersBuf[1] = bottomU
                                pictureCornersBuf
                            }
                        }
                    }
                },
                // Re-download: the viewer closes and the link's configure sheet opens.
                onRedownload = { url ->
                    mediaViewer = null; com.comfort.app.ui.viewer.ViewerOrigin.closed()
                    router.open(url)
                },
            )
            }
        }
        // Over it as it starts to grow: the thumbnail itself, the same picture framed the same
        // way, in the same growing outline, fading out over the first part of the growth. The
        // viewer's own first frame (a video's first picture) differs from the thumbnail: grown
        // without it, the tile's picture changed at the tap.
        val thumbPicture = look?.picture
        val thumbSrc = look?.pictureSrc
        if (origin != null && thumbPicture != null && thumbSrc != null) {
            val img = remember(thumbPicture) { thumbPicture.asImageBitmap() }
            val copyNavPillHole = remember { androidx.compose.ui.graphics.Path() }
            val copyFadeEnd = if (cardIsThisPicture()) VIEWER_COPY_FADE_MATCH else VIEWER_COPY_FADE
            androidx.compose.foundation.Canvas(
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (!viewerGrowing) return@drawWithContent
                        val p = viewerOpen.value
                        val a = (1f - p / copyFadeEnd).coerceIn(0f, 1f)
                        if (a <= 0f) return@drawWithContent
                        val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                        val copyBounds = if (!dismissPose.hostTurns || dismissPose.turn == 0f) f.box else null
                        withoutNavPill(look, p, true, navFloor, copyNavPillHole, copyBounds) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .graphicsLayer {
                        val p = viewerOpen.value
                        val a = if (viewerGrowing) (1f - p / copyFadeEnd).coerceIn(0f, 1f) else 0f
                        if (a <= 0f || size.width <= 0f || size.height <= 0f) {
                            clip = false
                            return@graphicsLayer
                        }
                        val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                        val box = f.box
                        val turn = if (dismissPose.hostTurns) dismissPose.turn else 0f
                        rotationZ = turn
                        if (turn != 0f) {
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(
                                box.center.x / size.width,
                                box.center.y / size.height,
                            )
                        }
                        val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                        val (rt, rb) = clampedArchRadii(box, topR + f.pullCorner * p, bottomR + f.pullCorner * p)
                        clip = true
                        shape = if (kotlin.math.abs(rt - rb) < 0.5f) {
                            UniformRoundRectShape(box.left, box.top, box.right, box.bottom, rt)
                        } else {
                            UniformRoundRectShape(box.left, box.top, box.right, box.bottom + rt, rt)
                        }
                    }
                    .graphicsLayer {
                        val p = viewerOpen.value
                        val a = if (viewerGrowing) (1f - p / copyFadeEnd).coerceIn(0f, 1f) else 0f
                        if (a <= 0f || size.width <= 0f || size.height <= 0f) {
                            clip = false
                            return@graphicsLayer
                        }
                        val f = viewerFrame(origin, size.width, size.height, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                        val box = f.box
                        val (topR, bottomR) = viewerArchRadii(look, origin, box.width, p)
                        val (rt, rb) = clampedArchRadii(box, topR + f.pullCorner * p, bottomR + f.pullCorner * p)
                        if (kotlin.math.abs(rt - rb) < 0.5f) {
                            clip = false
                        } else {
                            clip = true
                            shape = UniformRoundRectShape(box.left, box.top - rb, box.right, box.bottom, rb)
                        }
                    },
            ) {
                if (!viewerGrowing) return@Canvas
                val p = viewerOpen.value
                val a = (1f - p / copyFadeEnd).coerceIn(0f, 1f)
                if (a <= 0f) return@Canvas
                val w = size.width
                val h = size.height
                val f = viewerFrame(origin, w, h, p, dismissPose, density, pictureStart?.takeIf { cardIsThisPicture() })
                val box = f.box
                // Over the viewer's own picture all the way (the viewer starts where the card had
                // its picture: viewerFrame), so the two are one over the other as it fades.
                val pic = dismissPose.contentRect(w, h)
                val picL = f.left + f.scale * pic.left
                val picT = f.top + f.scale * pic.top
                val picW = f.scale * pic.width
                val picH = f.scale * pic.height
                if (cardIsThisPicture()) {
                    drawImage(
                        img,
                        dstOffset = androidx.compose.ui.unit.IntOffset(kotlin.math.round(picL).toInt(), kotlin.math.round(picT).toInt()),
                        dstSize = androidx.compose.ui.unit.IntSize(kotlin.math.round(picW).toInt().coerceAtLeast(1), kotlin.math.round(picH).toInt().coerceAtLeast(1)),
                        alpha = a * viewerCut.value,
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
                    )
                } else {
                    // Another shape than the card's picture (see cardIsThisPicture): the card's
                    // picture filling the outline, crossfading with the viewer's (cropped to
                    // the outline too). As the card crops it (thumbSrc, its parallax with it):
                    // cropped about the centre instead, it ended a little off the card's and
                    // snapped to it (told so). The same part, widened or narrowed to the
                    // outline's shape about its centre while the two differ.
                    val k = maxOf(box.width / thumbSrc.width(), box.height / thumbSrc.height())
                    val sw = (box.width / k).coerceIn(1f, img.width.toFloat())
                    val sh = (box.height / k).coerceIn(1f, img.height.toFloat())
                    val sx = (thumbSrc.centerX() - sw / 2f).coerceIn(0f, img.width - sw)
                    val sy = (thumbSrc.centerY() - sh / 2f).coerceIn(0f, img.height - sh)
                    drawImage(
                        img,
                        srcOffset = androidx.compose.ui.unit.IntOffset(kotlin.math.round(sx).toInt(), kotlin.math.round(sy).toInt()),
                        srcSize = androidx.compose.ui.unit.IntSize(sw.toInt(), sh.toInt()),
                        dstOffset = androidx.compose.ui.unit.IntOffset(kotlin.math.round(box.left).toInt(), kotlin.math.round(box.top).toInt()),
                        dstSize = androidx.compose.ui.unit.IntSize(kotlin.math.round(box.width).toInt().coerceAtLeast(1), kotlin.math.round(box.height).toInt().coerceAtLeast(1)),
                        alpha = a * viewerCut.value,
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
                    )
                }
            }
        }
    }
    // Over the viewer while it shrinks back, and after it until a swipe begun on it settles: a
    // sideways swipe turns the page (viewerSwipeCatcher); a tap does nothing.
    if (viewerSwipeCatcher) {
        Box(Modifier.fillMaxSize().pageSwipeArea(pageSwipe).pageSwipeEdges(pageSwipe, zone = 10_000.dp))
    }
    // The music player's full screen, over everything. Pre-composed once a song is loaded (after
    // a short idle delay so cold startup on Home stays fast) and kept warm while hidden — opening
    // then skips the ~100ms composition/lyrics/SmallBlur stall and slides up smoothly from rest.
    var playerPrewarmed by remember { mutableStateOf(false) }
    // Pre-warm NowPlayingScreen once a song is loaded, or once the app is idle after launch,
    // waiting until no tab switch or Library scroll is in flight so it never stalls Library.
    LaunchedEffect(music.song != null) {
        if (music.song != null && !playerPrewarmed) {
            kotlinx.coroutines.delay(350)
            awaitIdleForPrewarm()
            playerPrewarmed = true
        }
    }
    LaunchedEffect(Unit) {
        if (!playerPrewarmed) {
            kotlinx.coroutines.delay(1_300)
            awaitIdleForPrewarm()
            playerPrewarmed = true
        }
    }
    val playerOpenProgress = remember { androidx.compose.animation.core.Animatable(0f) }
    var playerClosingWithFlight by remember { mutableStateOf(false) }
    val playerTargetOpen = showNowPlaying && music.song != null
    LaunchedEffect(playerTargetOpen) {
        if (playerTargetOpen) {
            playerClosingWithFlight = false
            playerPrewarmed = true
            when (playerOpenMode) {
                PlayerOpenMode.COVER_FLIGHT -> {
                    try {
                        // Hold cleanly at p = 0 (cover sitting pixel-matched over the tapped card)
                        // until sheetCover is measured and two consecutive frames land on time
                        // (capped at 150 ms) so cold first-song setup never eats the lift-off frames.
                        var last = androidx.compose.runtime.withFrameNanos { it }
                        val holdUntil = last + 150_000_000L
                        var onTime = 0
                        while ((com.comfort.app.ui.music.CoverFlight.sheetCover == null || onTime < 2) && last < holdUntil) {
                            val now = androidx.compose.runtime.withFrameNanos { it }
                            onTime = if (now - last < 20_000_000L) onTime + 1 else 0
                            last = now
                        }
                        if (com.comfort.app.ui.music.CoverFlight.sheetCover != null && com.comfort.app.ui.music.CoverFlight.openingFlight != null) {
                            // FastOutSlowInEasing (matching the Media Viewer's growth curve): an even
                            // start lets the eye clearly see the cover lift out of the Library card
                            // before gliding smoothly into Now Playing's cover position.
                            playerOpenProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.tween(
                                    durationMillis = 440,
                                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                                ),
                            ) {
                                com.comfort.app.ui.music.CoverFlight.openingProgress = value
                            }
                        } else {
                            // Graceful fallback if destination cover wasn't measured yet.
                            com.comfort.app.ui.music.CoverFlight.finishOpen()
                            if (mediaViewer == null) com.comfort.app.ui.viewer.ViewerOrigin.closed()
                            playerOpenMode = PlayerOpenMode.FIRST_FALLBACK
                            playerOpenProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.tween(
                                    durationMillis = if (playerReducedMotion) 180 else 340,
                                    easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f),
                                ),
                            )
                        }
                    } finally {
                        com.comfort.app.ui.music.CoverFlight.finishOpen()
                        if (mediaViewer == null) com.comfort.app.ui.viewer.ViewerOrigin.closed()
                    }
                }
                PlayerOpenMode.FIRST_FALLBACK -> {
                    com.comfort.app.ui.music.CoverFlight.finishOpen()
                    androidx.compose.runtime.withFrameNanos { it }
                    playerOpenProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = androidx.compose.animation.core.tween(
                            durationMillis = if (playerReducedMotion) 180 else 340,
                            easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f),
                        ),
                    )
                }
                PlayerOpenMode.SLIDE_UP -> {
                    // Existing MiniPlayer slide-up path, preserved as-is.
                    var last = androidx.compose.runtime.withFrameNanos { it }
                    val holdUntil = last + 250_000_000L
                    var onTime = 0
                    while (onTime < 2 && last < holdUntil) {
                        val now = androidx.compose.runtime.withFrameNanos { it }
                        onTime = if (now - last < 20_000_000L) onTime + 1 else 0
                        last = now
                    }
                    playerOpenProgress.animateTo(
                        1f,
                        androidx.compose.animation.core.tween(
                            durationMillis = 400,
                            easing = androidx.compose.animation.core.CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f),
                        ),
                    )
                }
            }
        } else if (playerOpenProgress.value > 0f) {
            com.comfort.app.ui.music.CoverFlight.finishOpen()
            if (mediaViewer == null) com.comfort.app.ui.viewer.ViewerOrigin.closed()
            val withFlight = com.comfort.app.ui.music.CoverFlight.flight != null
            playerClosingWithFlight = withFlight
            playerOpenProgress.animateTo(
                0f,
                if (withFlight) androidx.compose.animation.core.tween(160)
                else androidx.compose.animation.core.tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            )
            playerClosingWithFlight = false
            playerDragged = false
        }
    }
    val playerActive by remember {
        derivedStateOf { (showNowPlaying && music.song != null) || playerOpenProgress.value > 0f }
    }
    val settledNow by remember {
        derivedStateOf { (showNowPlaying && music.song != null) && playerOpenProgress.value >= 1f }
    }
    SideEffect { playerSettled = settledNow }
    if (playerPrewarmed || (music.song != null && playerActive)) {
        val isCoverFlightOpen = playerOpenMode == PlayerOpenMode.COVER_FLIGHT && playerTargetOpen && !settledNow
        val controlsRisePx = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    if (!playerActive) {
                        layout(0, 0) {}
                    } else {
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    }
                }
                .graphicsLayer {
                    val p = playerOpenProgress.value
                    when {
                        playerClosingWithFlight -> {
                            alpha = p
                            translationY = 0f
                        }
                        playerOpenMode == PlayerOpenMode.COVER_FLIGHT && playerTargetOpen -> {
                            alpha = 1f
                            translationY = 0f
                        }
                        playerOpenMode == PlayerOpenMode.FIRST_FALLBACK && playerTargetOpen -> {
                            alpha = p
                            translationY = if (playerReducedMotion) 0f else (1f - p) * 36.dp.toPx()
                        }
                        else -> {
                            alpha = 1f
                            translationY = (1f - p) * size.height
                        }
                    }
                },
        ) {
            com.comfort.app.ui.music.NowPlayingScreen(
                onClose = {
                    com.comfort.app.ui.music.CoverFlight.finishOpen()
                    if (mediaViewer == null) com.comfort.app.ui.viewer.ViewerOrigin.closed()
                    // The mini player comes back where it will be seen: the cover shrinks into it.
                    if (com.comfort.app.ui.music.CoverFlight.miniPlayerNext) com.comfort.app.ui.music.CoverFlight.start(music.song)
                    showNowPlaying = false
                },
                showing = playerTargetOpen,
                active = playerActive,
                settled = settledNow,
                onDragged = { playerDragged = it },
                openInPlace = playerOpenMode != PlayerOpenMode.SLIDE_UP && playerTargetOpen,
                backdropAlpha = {
                    if (isCoverFlightOpen) com.comfort.app.ui.music.openBackdropAlpha(playerOpenProgress.value) else 1f
                },
                controlsAlpha = {
                    if (isCoverFlightOpen) com.comfort.app.ui.music.openControlsAlpha(playerOpenProgress.value) else 1f
                },
                controlsOffsetY = {
                    if (isCoverFlightOpen && !playerReducedMotion) {
                        (1f - com.comfort.app.ui.music.openControlsAlpha(playerOpenProgress.value)) * controlsRisePx
                    } else 0f
                },
            )
        }
    }
    // Its cover on the way into the mini player, over the fading player.
    com.comfort.app.ui.music.CoverFlightOverlay()
    }
    }
}

private enum class PlayerOpenMode { COVER_FLIGHT, FIRST_FALLBACK, SLIDE_UP }

/** A page's background, painted only while [needed] says something else is under it. Read in the
 * draw phase, so the modifier chain stays the same (nothing recomposes) as it turns on and off. */
private fun Modifier.pageBackground(color: Color, needed: () -> Boolean): Modifier =
    drawBehind { if (needed()) drawRect(color) }

/** "yt-dlp", "yt-dlp and gallery-dl", "yt-dlp, gallery-dl and Instaloader", in the phone's
 * language where Android can say it (8.0+). */
internal fun joinNames(names: List<String>): String =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.icu.text.ListFormatter.getInstance().format(names)
    else names.joinToString(", ")

/**
 * Growing out of (or shrinking into) a card partly behind the nav pill: drawn without the pill's
 * shape, only where the pill is (the card still shows beside its ends), the cut-out sliding down
 * off the screen as the viewer's background comes in.
 */
private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.withoutNavPill(
    look: com.comfort.app.ui.viewer.ViewerOrigin.Look?,
    p: Float,
    growing: Boolean,
    floor: NavFloor,
    hole: androidx.compose.ui.graphics.Path,
    layerBounds: androidx.compose.ui.geometry.Rect? = null,
    draw: () -> Unit,
) {
    val pill = com.comfort.app.ui.viewer.ViewerOrigin.navPill
    if (pill == null || look == null || look.visibleBottom.isInfinite() || !growing || p >= 1f || pill.top >= size.height) {
        draw()
        return
    }
    // Held on the pill until the viewer's background comes in over it (the last third), then
    // sliding away with it: moving from the start, it slid off the pill early and the picture
    // cut across the pill's top, the Home button gone under it (recorded).
    val dy = (size.height - pill.top) * (1f - viewerChromeHidden(p))
    // Match the pill's exact ContinuousCapsuleShape contour (inset 1px into its solid interior
    // so ClipOp.Difference never leaves a dark crescent or anti-aliasing seam along the curve).
    com.comfort.app.theme.ContinuousCapsuleShape.writeToPath(
        pill.translate(0f, dy),
        hole,
        insetPx = NAV_PILL_CUTOUT_INSET_PX,
    )
    // Under the pill the page fades into its colour (the soft floor behind the pill): the picture
    // too, as the card it goes into is, or the part below the pill showed bright until the card
    // took over, then went dark at once (recorded). Gone as the viewer's background comes in.
    val floorTop = size.height - floor.height
    val fade = viewerChromeHidden(p)
    if (floor.height <= 0f || fade <= 0f || (layerBounds != null && layerBounds.bottom <= floorTop)) {
        clipPath(hole, androidx.compose.ui.graphics.ClipOp.Difference) { draw() }
        return
    }
    val saveRect = if (layerBounds != null) {
        androidx.compose.ui.geometry.Rect(
            (layerBounds.left - 4f).coerceIn(0f, size.width),
            (layerBounds.top - 4f).coerceIn(0f, size.height),
            (layerBounds.right + 4f).coerceIn(0f, size.width),
            (layerBounds.bottom + 4f).coerceIn(0f, size.height),
        )
    } else {
        androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height)
    }
    if (saveRect.width <= 0f || saveRect.height <= 0f) {
        clipPath(hole, androidx.compose.ui.graphics.ClipOp.Difference) { draw() }
        return
    }
    drawContext.canvas.saveLayer(saveRect, androidx.compose.ui.graphics.Paint())
    clipPath(hole, androidx.compose.ui.graphics.ClipOp.Difference) { draw() }
    drawRect(
        androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color.Transparent, floor.color.copy(alpha = floor.color.alpha * fade)),
            startY = floorTop, endY = size.height,
        ),
        topLeft = androidx.compose.ui.geometry.Offset(saveRect.left, floorTop),
        size = androidx.compose.ui.geometry.Size(saveRect.width, floor.height),
        blendMode = androidx.compose.ui.graphics.BlendMode.SrcAtop,
    )
    drawContext.canvas.restore()
}

/** The soft floor behind the nav pill: its height on the screen and the colour it fades into. */
internal class NavFloor(val height: Float, val color: Color)

/** Tiny inward inset on the nav-pill cutout so anti-aliased edges blend onto solid pill pixels. */
private const val NAV_PILL_CUTOUT_INSET_PX = 1f

/** How long the viewer takes to grow out of its thumbnail, and to shrink back into it. */
private const val VIEWER_GROW_MS = 450
private const val VIEWER_SHRINK_MS = 420
/** A page swiped to as the viewer shrank back: how quickly it fades out. */
private const val VIEWER_CUT_MS = 120
/** Shrinking back, how far from the card the videos stop (ViewerOrigin.stopVideos): their last
 * frame held while it fades into the card's picture. */
private const val VIEWER_STOP_VIDEOS_AT = 0.3f
/** Pulled down and let go: quicker, as in Samsung's Gallery (it's partly there already). */
private const val VIEWER_DRAG_SHRINK_MS = 300

/**
 * Growing (or shrinking) between its card and the screen, how far the background and the bars
 * are gone: all the way at first, only the picture growing into its place (as in Samsung's
 * Gallery), coming in over the last third.
 */
private fun viewerChromeHidden(p: Float): Float {
    val k = ((p - 0.65f) / 0.35f).coerceIn(0f, 1f)
    return 1f - k * k * (3f - 2f * k)
}

/**
 * Where the full-screen viewer is drawn at [p] (0 the thumbnail, 1 the screen), on the screen:
 * its scale and top left, and the visible box; at 1, where it was pulled down to ([pose]).
 */
private class ViewerFrame(
    val scale: Float, val left: Float, val top: Float, val box: androidx.compose.ui.geometry.Rect,
    val pullScale: Float, val pullLeft: Float, val pullTop: Float, val pullCorner: Float,
)

private fun viewerFrame(
    origin: androidx.compose.ui.geometry.Rect,
    w: Float,
    h: Float,
    p: Float,
    pose: com.comfort.app.ui.viewer.ViewerDismissPose,
    density: Float,
    /** The card's whole picture on the screen, when the card gave its picture (see pictureStart). */
    start: androidx.compose.ui.geometry.Rect? = null,
): ViewerFrame {
    val k = pose.scale(density)
    val pl = pose.left(w, density)
    val pt = pose.top(h, density)
    // At 1: the part of it showing, on the screen (pulled down, the picture alone).
    val vis = pose.visibleRect(w, h, density)
    // At 0: the picture itself (its fitted box in the viewer) covering the thumbnail, centred on
    // it. Covering with the whole screen instead, a wide video (fitted to the screen's width) came
    // down narrower than the tile and a third of its height, and landed in it as a flat strip.
    val c = pose.contentRect(w, h)
    // With the card's picture: the viewer's exactly over it (its crop and parallax).
    val s0 = if (start != null) start.width / c.width else maxOf(origin.width / c.width, origin.height / c.height)
    val at = start?.center ?: origin.center
    val q = 1f - p
    return ViewerFrame(
        scale = s0 + (k - s0) * p,
        left = (at.x - s0 * c.center.x) * q + pl * p,
        top = (at.y - s0 * c.center.y) * q + pt * p,
        box = androidx.compose.ui.geometry.Rect(
            origin.left * q + (pl + k * vis.left) * p, origin.top * q + (pt + k * vis.top) * p,
            origin.right * q + (pl + k * vis.right) * p, origin.bottom * q + (pt + k * vis.bottom) * p,
        ),
        pullScale = k, pullLeft = pl, pullTop = pt, pullCorner = pose.cornerPx(density),
    )
}

/** How far into the growth the thumbnail's own picture is gone (shrinking: where it comes back).
 * Kept crisp so the viewer and the thumbnail copy don't double-draw for most of the zoom; even
 * shorter when the card already holds the exact same picture as the viewer. */
private const val VIEWER_COPY_FADE = 0.28f
private const val VIEWER_COPY_FADE_MATCH = 0.16f

/** How far into the lift-off the List card's uneven arch relaxes into equal rounded corners, so
 * the remaining ~72% of opening and closing runs on a single fast hardware RoundRect clip. */
private const val VIEWER_ARCH_RELAX_AT = 0.28f

/**
 * The growing outline's top and bottom corner radii, on the screen, for a box [boxWidth] wide at
 * [p] (0 the thumbnail, 1 the whole screen): starts as the exact arch on the list card, relaxes
 * smoothly into uniform rounded corners over the first [VIEWER_ARCH_RELAX_AT] of lift-off, and
 * flattens evenly to square as it reaches the screen's edges.
 */
internal fun viewerArchRadii(
    look: com.comfort.app.ui.viewer.ViewerOrigin.Look,
    origin: androidx.compose.ui.geometry.Rect,
    boxWidth: Float,
    p: Float,
): Pair<Float, Float> {
    val t = p.coerceIn(0f, 1f)
    val keep = 1f - t
    val perPx = boxWidth / origin.width * keep
    val u = (t / VIEWER_ARCH_RELAX_AT).coerceIn(0f, 1f)
    val relax = u * u * (3f - 2f * u)
    val effectiveTop = look.bottomRadius + (look.topRadius - look.bottomRadius) * (1f - relax)
    return effectiveTop * perPx to look.bottomRadius * perPx
}

/** Clamps asymmetric top/bottom arch radii to match Skia's RoundRect scaling for [rect], so
 * decomposing an arch into two overlapping uniform-radius hardware `Outline.setRoundRect` clips
 * is geometrically identical to `RoundRect(rect, top, top, bottom, bottom)`. */
internal fun clampedArchRadii(
    rect: androidx.compose.ui.geometry.Rect,
    topRadius: Float,
    bottomRadius: Float,
): Pair<Float, Float> {
    val halfW = (rect.width / 2f).coerceAtLeast(0f)
    val h = rect.height.coerceAtLeast(0f)
    var rt = topRadius.coerceIn(0f, halfW)
    var rb = bottomRadius.coerceIn(0f, halfW)
    val sum = rt + rb
    if (sum > h && sum > 0f) {
        val k = h / sum
        rt *= k
        rb *= k
    }
    return rt to rb
}

/** Uniform-radius RoundRect shape hitting Android's hardware `Outline.setRoundRect` fast-path
 * instead of `Outline.setPath` stencil masks and per-frame GPU path-atlas tessellation. */
internal data class UniformRoundRectShape(
    private val left: Float,
    private val top: Float,
    private val right: Float,
    private val bottom: Float,
    private val radius: Float,
) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ) = androidx.compose.ui.graphics.Outline.Rounded(
        androidx.compose.ui.geometry.RoundRect(
            left, top, right, bottom,
            androidx.compose.ui.geometry.CornerRadius(radius),
        ),
    )
}

/** Non-inline host isolating [DownloadEventSnackbars] flow collection from [MainScreen]'s root
 * scope, and deduplicating queue status transitions so 150ms progress ticks don't recompose it. */
@Composable
private fun DownloadEventSnackbarsHost(
    viewModel: DownloadsViewModel,
    holdWhile: () -> Boolean,
) {
    val eventHistory by viewModel.historyFlow.collectAsStateWithLifecycle()
    val eventQueue by remember(viewModel) {
        viewModel.queueShownFlow.distinctUntilChangedBy { rows ->
            rows.map { Triple(it.id, it.status, it.errorMessage) }
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    DownloadEventSnackbars(historyItems = eventHistory, queueItems = eventQueue, holdWhile = holdWhile)
}

