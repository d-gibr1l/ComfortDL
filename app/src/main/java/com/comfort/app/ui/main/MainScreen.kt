@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.comfort.app.R
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.util.isMixedPhotoVideo
import com.comfort.app.viewmodel.DownloadsViewModel
import com.comfort.app.viewmodel.LinkRoute
import com.comfort.app.viewmodel.LinkRouterViewModel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// The Home wordmark's display face — a purchased/downloaded font, not one of Google Fonts'
// downloadable-at-runtime families, so it ships as a bundled resource like any other static asset.
internal val CrystalRadioKit = FontFamily(Font(R.font.crystal_radio_kit))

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
    val libraryState = remember { LibraryScreenState() }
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
        // Allow quick consecutive swipes (Home -> Library -> Settings) without waiting for settle.
        quickSwipes = true,
        onSettled = { selectedTab = tabOrder[it] },
    )
    val swipeLandingTab = pageSwipe.landing?.let { tabOrder.getOrNull(it) }
    // Intercept Back while a page swipe is dragging or settling: selectedTab only updates
    // once the spring lands, so swiping Home -> Library and pressing Back mid-settle saw
    // selectedTab == 0 (tabBack disabled) and quit the app. Glide cleanly back along the
    // same track instead of quitting or fighting the settle spring.
    androidx.activity.compose.BackHandler(enabled = !showQueueScreen && pageSwipe.isActive) {
        val landingTab = swipeLandingTab ?: selectedTab
        val backTabTarget = if (selectedTab == 1 && landingTab == 2) 1 else 0
        val backPos = tabOrder.indexOf(backTabTarget).coerceAtLeast(0)
        pageSwipe.redirectTo(backPos)
    }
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
    val playerSheetController = rememberPlayerSheetController()
    val playerVelocityThresholdPx = with(androidx.compose.ui.platform.LocalDensity.current) { 260.dp.toPx() }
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
                    playerSheetController.openMode = PlayerOpenMode.FIRST_FALLBACK
                    playerSheetController.targetOpen = true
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
                runCatching { coil.Coil.imageLoader(context).memoryCache?.clear() }
                runCatching { com.comfort.app.music.Lyrics.evictPrivate(context) }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.comfort.app.ui.comic.evictPrivateComicArchives(context) }
                    runCatching { java.io.File(context.cacheDir, "shared_images").deleteRecursively() }
                }
            }
        }
    }
    val activeComicRequest = com.comfort.app.ui.comic.ComicReaderRequest.request
    LaunchedEffect(activeComicRequest) {
        val uri = activeComicRequest?.uri ?: return@LaunchedEffect
        if (!com.comfort.app.data.PrivateVault.unlocked.value &&
            com.comfort.app.data.PrivateVault.isPrivateUri(context, uri)
        ) {
            com.comfort.app.ui.comic.ComicReaderRequest.request = null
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
                    playerSheetController.openMode = PlayerOpenMode.FIRST_FALLBACK
                    playerSheetController.targetOpen = true
                    showNowPlaying = true
                }
            } else {
                playerSheetController.targetOpen = false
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
                        playerSheetController.openMode = PlayerOpenMode.COVER_FLIGHT
                    } else {
                        com.comfort.app.ui.viewer.ViewerOrigin.closed()
                        playerOpenMode = PlayerOpenMode.FIRST_FALLBACK
                        playerSheetController.openMode = PlayerOpenMode.FIRST_FALLBACK
                    }
                    playerSheetController.targetOpen = true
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
                playerSheetController.openMode = PlayerOpenMode.FIRST_FALLBACK
                playerSheetController.targetOpen = true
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
    // Move the nav highlight as soon as a back button/gesture commits instead of waiting for the
    // 300ms page-exit animation to finish updating selectedTab.
    val backLandingTab = if (tabBack.committing) previousTab else null
    val displayedNavTab = navTab ?: backLandingTab ?: swipeLandingTab ?: selectedTab
    if (useNavRail) {
        SideNavRail(
            selectedTab = displayedNavTab,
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
        val homeInSwipe = pageSwipe.involves(0)
        val homeHiddenForTabSwitch = !homeInSwipe && (outgoingTab != null || backTab != null)
        Box(
            modifier = Modifier.fillMaxSize()
                .graphicsLayer {
                    alpha = if (homeHiddenForTabSwitch) 0f else 1f
                    translationX = if (homeInSwipe) (0 - pageSwipe.drawPosition(currentPos)) * size.width * pageSwipe.dir else 0f
                }
                .predictiveBackBehind(tabBack, active = !homeInSwipe && !homeHiddenForTabSwitch && selectedTab != 0)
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
            ) + pageSwipe.involvedPages.mapNotNull { tabOrder.getOrNull(it)?.takeIf { tab -> tab != 0 } }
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
                            translationX = if (inSwipe) (pos - pageSwipe.drawPosition(currentPos)) * size.width * pageSwipe.dir else 0f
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
                        libraryState = libraryState,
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

        if (!useNavRail) {
            MainFloatingNavBarChrome(
                // A tap's tab at once (navTab), a committed back immediately (backLandingTab),
                // and a swipe's as it's let go (swipeLandingTab).
                selectedTab = displayedNavTab,
                showQueueTab = queueInNav,
                activeDownloadsCount = activeDownloadsCount,
                hasEngineUpdate = anyUpdateAvailable,
                rootHeightPx = { rootHeightPx },
                sheetNavExitProgress = {
                    if (playerSheetController.activeMorph || (showNowPlaying && music.song != null)) {
                        com.comfort.app.ui.music.sheetNavExitProgress(playerSheetController.progress.value)
                    } else 0f
                },
                onSelect = onTabSelect,
            )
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
        val privateMoveProgress by com.comfort.app.data.PrivateMoves.progress.collectAsState()
        val moveFabClearance by androidx.compose.animation.core.animateDpAsState(FabInset.current, label = "privateMoveOverFab")
        PrivateMoveProgressBanner(
            progress = privateMoveProgress,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = CONTENT_MAX_WIDTH)
                .padding(bottom = navBarClearance() + moveFabClearance),
        )
        // If a queued download is waiting for aria2's libraries to finish installing first,
        // explain the brief pause with an in-progress snackbar on whichever tab the user is on.
        val aria2Install by com.comfort.app.util.Aria2Runtime.install.collectAsState()
        val aria2Waiting = aria2Install?.let { it.waitingForDownload && it.error == null } == true
        val aria2WaitingText = stringResource(R.string.aria2_installing_before_download)
        LaunchedEffect(aria2Waiting) {
            if (aria2Waiting) {
                appSnackbars.showEvent("aria2") {
                    appSnackbars.show(DownloadEventVisuals(isSuccess = true, message = aria2WaitingText, inProgress = true))
                }
            }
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
    MainViewerOverlay(
        mediaViewer = mediaViewer,
        viewModel = viewModel,
        viewerDelete = viewerDelete,
        viewerDeleteFromPhone = viewerDeleteFromPhone,
        pageSwipe = pageSwipe,
        showQueueScreen = showQueueScreen,
        selectedTab = selectedTab,
        onClearMediaViewer = { mediaViewer = null },
        onRedownload = { url -> router.open(url) },
    )
    MainNowPlayingOverlay(
        showNowPlaying = showNowPlaying,
        music = music,
        playerOpenMode = playerOpenMode,
        playerReducedMotion = playerReducedMotion,
        sheetController = playerSheetController,
        rootHeightPx = { rootHeightPx },
        velocityThresholdPx = playerVelocityThresholdPx,
        isMediaViewerOpen = { mediaViewer != null },
        awaitIdleForPrewarm = ::awaitIdleForPrewarm,
        onPlayerOpenModeChange = { playerOpenMode = it },
        onPlayerSettledChange = { playerSettled = it },
        onPlayerDraggedChange = { playerDragged = it },
        onDragTargetChange = { expand ->
            playerOpenMode = PlayerOpenMode.SLIDE_UP
            playerSheetController.openMode = PlayerOpenMode.SLIDE_UP
            playerSheetController.targetOpen = expand
            showNowPlaying = expand
        },
        onCloseNowPlaying = {
            playerSheetController.targetOpen = false
            showNowPlaying = false
        },
    )
    // Sibling of MainNowPlayingOverlay (zIndex 1f) and CoverFlightOverlay (zIndex 3f) so the fading
    // Mini Player title/buttons ride visibly above the morphing sheet backdrop while staying under
    // the single morphing album cover. Hidden when full-screen media viewer or browser covers tabs.
    MainMiniPlayerHost(
        showMiniPlayer = showMiniPlayer && mediaViewer == null && browserRequest == null,
        showNowPlaying = showNowPlaying,
        playerDragged = playerDragged,
        miniPlayerNext = miniPlayerNext,
        miniPlayerByPage = miniPlayerByPage,
        useNavRail = useNavRail,
        selectedTab = selectedTab,
        outgoingTab = outgoingTab,
        tabBack = tabBack,
        sheetController = playerSheetController,
        rootHeightPx = { rootHeightPx },
        reducedMotion = playerReducedMotion,
        velocityThresholdPx = playerVelocityThresholdPx,
        onOpen = {
            playerOpenMode = PlayerOpenMode.SLIDE_UP
            playerSheetController.openMode = PlayerOpenMode.SLIDE_UP
            playerSheetController.targetOpen = true
            showNowPlaying = true
        },
        onDragTargetChange = { expand ->
            playerOpenMode = PlayerOpenMode.SLIDE_UP
            playerSheetController.openMode = PlayerOpenMode.SLIDE_UP
            playerSheetController.targetOpen = expand
            showNowPlaying = expand
        },
    )
    // Drawn above both the morphing sheet (zIndex 1f) and the fading Mini Player (zIndex 2f).
    com.comfort.app.ui.music.CoverFlightOverlay(modifier = Modifier.zIndex(3f))
    }
    }
}

/** A page's background, painted only while [needed] says something else is under it. Read in the
 * draw phase, so the modifier chain stays the same (nothing recomposes) as it turns on and off. */
private fun Modifier.pageBackground(color: Color, needed: () -> Boolean): Modifier =
    drawBehind { if (needed()) drawRect(color) }

/** "yt-dlp", "yt-dlp and gallery-dl", "yt-dlp, gallery-dl and Instaloader", in the phone's
 * language where Android can say it (8.0+). */
internal fun joinNames(names: List<String>): String =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.icu.text.ListFormatter.getInstance().format(names)
    else names.joinToString(", ")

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

