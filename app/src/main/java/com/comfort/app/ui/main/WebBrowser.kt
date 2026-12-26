package com.comfort.app.ui.main

// Browser chrome, Start Page, and pulsing media FAB layout adapted from KesTrel
// (https://github.com/littlefisheats/KesTrel, MIT License) to Comfort's Material 3 theme.

import com.comfort.app.theme.AppBottomSheet
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.comfort.app.R
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import com.comfort.app.ui.icons.automirrored.outlined.HelpOutline
import com.comfort.app.ui.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import com.comfort.app.ui.icons.rounded.*
import androidx.compose.material3.*
import com.comfort.app.data.BrowserStore
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import coil.compose.SubcomposeAsyncImage
import kotlinx.coroutines.launch

/** The browser's one main action, shown as the bottom bar's button ("Extract cookies"); gets the
 * URL of the page on screen. */
// [onClick] gets the page and the user agent the browser is using (desktop mode's or WebView's own).
data class BrowserAction(val label: String, val icon: ImageVector, val onClick: (url: String, userAgent: String) -> Unit)

/**
 * Comfort's in-app browser, full screen. Used to sign in to a site (CookieLoginDialog) and meant to
 * be where a page's media gets found later.
 *
 * - Top: close, and a pill address bar — lock + site at rest, the full URL selected once tapped
 *   (typed words search), reload/stop. A real-progress bar under it.
 * - Bottom: back, forward, share, a ⋮ menu (find in page, desktop site, copy link, open in another
 *   browser), and [primaryAction] as the bar's button — in a bar of its own, so it never covers the
 *   one button a login page needs. Hidden while the keyboard is up.
 * - Pinch zoom, full-screen video, a page of its own when a page can't load, and app links
 *   (mailto:, tel:, intent://) handled: an intent:// link loads its web fallback when it has one.
 * - System back: leaves full screen, closes find, walks the page history, then closes.
 */
/** Request passed to [LocalWebBrowserHost] so [MainScreen] can host the browser in-window
 * with full predictive back revealing the screen underneath. */
class WebBrowserRequest(
    val startUrl: String = "",
    val startDesktop: Boolean = false,
    val primaryAction: BrowserAction? = null,
    val onDismissed: () -> Unit = {},
)

internal interface WebBrowserHost {
    fun open(request: WebBrowserRequest)
    fun close(request: WebBrowserRequest)
}

internal val LocalWebBrowserHost = compositionLocalOf<WebBrowserHost?> { null }

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun WebBrowser(
    startUrl: String,
    onDismiss: () -> Unit,
    primaryAction: BrowserAction? = null,
    // Instagram's mobile site sends intent:// redirects to its app and goes blank; its desktop
    // site doesn't, so signing in starts in desktop mode.
    startDesktop: Boolean = false,
) {
    val host = LocalWebBrowserHost.current
    if (host != null) {
        val currentDismiss by rememberUpdatedState(onDismiss)
        val currentAction by rememberUpdatedState(primaryAction)
        DisposableEffect(host, startUrl, startDesktop) {
            val req = WebBrowserRequest(
                startUrl = startUrl,
                startDesktop = startDesktop,
                primaryAction = currentAction,
                onDismissed = { currentDismiss() },
            )
            host.open(req)
            onDispose { host.close(req) }
        }
        return
    }
    WebBrowserContent(
        startUrl = startUrl,
        onDismiss = onDismiss,
        primaryAction = primaryAction,
        startDesktop = startDesktop,
        inDialog = true,
    )
}

@Composable
internal fun WebBrowserContent(
    startUrl: String,
    onDismiss: () -> Unit,
    primaryAction: BrowserAction? = null,
    startDesktop: Boolean = false,
    inDialog: Boolean = false,
) {
    // Opened while typing somewhere else (Home's link field): the keyboard goes with that field.
    val appFocus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        appFocus.clearFocus(force = true)
        keyboard?.hide()
    }
    val body: @Composable () -> Unit = {
        // A sign-in (or other job with its own button) is one page; browsing has tabs.
        if (primaryAction != null) {
            BrowserTabPage(
                startUrl = startUrl,
                onDismiss = onDismiss,
                primaryAction = primaryAction,
                startDesktop = startDesktop,
                inDialog = inDialog,
            )
        } else {
            BrowserTabsHost(startUrl = startUrl, startDesktop = startDesktop, inDialog = inDialog, onDismiss = onDismiss)
        }
    }
    if (inDialog) {
        Dialog(
            onDismissRequest = onDismiss,
            // Without this the platform's dialog width leaves margins around the page, and
            // decorFitsSystemWindows = false lets the header extend seamlessly under the status bar.
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            body()
        }
    } else {
        body()
    }
}

/**
 * One page of the browser: a tab of [BrowserTabsHost], or the whole browser for a sign-in.
 * [active] is false while another tab is on screen (or the tab switcher is): it keeps its page
 * but takes no back gestures and pauses. [tab] and [tabs] are null for a sign-in, which has no
 * tabs, bookmarks or start page shortcuts.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserTabPage(
    startUrl: String,
    onDismiss: () -> Unit,
    primaryAction: BrowserAction? = null,
    startDesktop: Boolean = false,
    inDialog: Boolean = false,
    active: Boolean = true,
    tab: BrowserTabState? = null,
    tabs: BrowserTabsControl? = null,
) {
    val context = LocalContext.current
    val private = tab?.private == true
    val browsing = tabs != null
    val scope = rememberCoroutineScope()
    // Set from inside the Dialog: the dialog is its own window, and the focus manager read out
    // here (the app's window) can't clear the address bar's focus.
    var focusManager by remember { mutableStateOf<androidx.compose.ui.focus.FocusManager?>(null) }
    // What's actually loaded; the address field keeps an in-progress edit separately, so the
    // page's own callbacks don't overwrite what's being typed.
    var searchEngine by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.getBrowserSearchEngine(context)) }
    var startMode by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.getBrowserStartMode(context)) }
    var fabMode by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.getBrowserFabMode(context)) }
    var mediaSnifferOn by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isBrowserMediaSniffer(context)) }
    var blockPopups by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isBrowserBlockPopups(context)) }
    var blockThirdPartyCookies by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isBrowserBlockThirdPartyCookies(context)) }
    var forceDark by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isBrowserForceDark(context)) }
    var textZoom by remember { mutableIntStateOf(com.comfort.app.data.GalleryDlPreferences.getBrowserTextZoom(context)) }
    var desktopSize by remember { mutableIntStateOf(com.comfort.app.data.GalleryDlPreferences.getBrowserDesktopSize(context)) }
    // The desktop-width script as added to the WebView: swapped for a new one when the size changes.
    var desktopScript by remember { mutableStateOf<androidx.webkit.ScriptHandler?>(null) }
    var adBlockOn by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isBrowserAdblock(context)) }
    var settingsOpen by remember { mutableStateOf(false) }
    var bookmarksOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    val bookmarks by BrowserStore.bookmarks.collectAsState()
    val shortcuts by BrowserStore.shortcuts.collectAsState()

    val initialUrl = remember(startUrl, startMode, searchEngine) {
        if (startUrl.isNotBlank()) startUrl
        else if (startMode == com.comfort.app.data.GalleryDlPreferences.BrowserStartMode.SEARCH_ENGINE) searchEngine.homeUrl
        else ""
    }
    var isHome by remember { mutableStateOf(initialUrl.isBlank()) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var pageTitle by remember { mutableStateOf("") }
    var addressField by remember { mutableStateOf(TextFieldValue(initialUrl)) }
    var editingAddress by remember { mutableStateOf(false) }
    var showHowToSheet by remember { mutableStateOf(false) }

    LaunchedEffect(currentUrl) {
        if (!editingAddress) {
            addressField = TextFieldValue(currentUrl)
        }
    }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(initialUrl.isNotBlank()) }
    val progressState = remember { mutableFloatStateOf(0f) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var desktopMode by remember {
        mutableStateOf(startDesktop || com.comfort.app.data.GalleryDlPreferences.isBrowserDesktopDefault(context))
    }
    var longPressHit by remember { mutableStateOf<BrowserLongPressHit?>(null) }
    val hitNonce = remember { java.util.UUID.randomUUID().toString().replace("-", "") }
    val hitScript = remember(hitNonce) { buildLongPressHitScript(hitNonce) }
    val hitBridge = remember(hitNonce) {
        BrowserHitBridge(hitNonce) { hit ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                longPressHit = hit
            }
        }
    }
    // Defer WebView instantiation by 1 frame when entering a webpage so Compose draws the
    // AddressBar header and loading indicator immediately instead of blocking frame 1 on WebView(ctx).
    var webViewReady by remember(isHome) { mutableStateOf(false) }
    LaunchedEffect(isHome) {
        if (!isHome) {
            kotlinx.coroutines.yield()
            webViewReady = true
        }
    }
    // The ⋮ menu's Clear browsing data, asked first.
    var confirmClear by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var findOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findActive by remember { mutableIntStateOf(0) }
    var findTotal by remember { mutableIntStateOf(0) }
    var fullScreenView by remember { mutableStateOf<View?>(null) }
    var fullScreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    // The media this page loads (MediaSniffer), listed from the ⋮ menu.
    // The tab's cookies for the sniffer, which asks on WebView's own threads: fetched here, on the
    // main thread (WebView's profiles are only to be asked there: asked on another, it quietly
    // gave none), again as the tab turns private and as the private profile is attached or wiped.
    val tabCookies = remember { java.util.concurrent.atomic.AtomicReference<CookieManager?>(null) }
    val profileChanges by PrivateBrowsing.changes.collectAsState()
    LaunchedEffect(private, profileChanges) { tabCookies.set(PrivateBrowsing.cookies(private)) }
    val sniffer = remember {
        com.comfort.app.util.MediaSniffer(
            com.comfort.app.util.MseRecorder(java.io.File(context.cacheDir, "browser-recording")),
            cookieStore = { tabCookies.get() },
        )
    }
    val caughtMedia by sniffer.items.collectAsState()
    val pieceBuilt by sniffer.pieceBuilt.collectAsState()
    val drmProtected by sniffer.protected.collectAsState()
    val playerPoster by sniffer.playerPoster.collectAsState()
    val pagePicture by sniffer.pagePicture.collectAsState()
    val recording by sniffer.recorder.state.collectAsState()
    var savingRecording by remember { mutableStateOf(false) }
    val rankedMedia = remember(caughtMedia, currentUrl) { com.comfort.app.util.MediaSniffer.ranked(caughtMedia, currentUrl) }
    val browserHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var hadDetectedMedia by remember(currentUrl) { mutableStateOf(false) }
    LaunchedEffect(rankedMedia.isNotEmpty(), currentUrl) {
        if (rankedMedia.isNotEmpty() && !hadDetectedMedia) {
            hadDetectedMedia = true
            browserHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
        } else if (rankedMedia.isEmpty()) {
            hadDetectedMedia = false
        }
    }
    var mediaSheetOpen by remember { mutableStateOf(false) }
    // What's been queued from this browser, so a row keeps its check after the sheet closes.
    var queuedMedia by remember { mutableStateOf(setOf<String>()) }
    // "Block ads" (Settings › Browser): read once per browser, the list loaded (or fetched) as it opens.
    val adGate = remember {
        AdGate(adBlockOn).apply {
            allowed = com.comfort.app.data.GalleryDlPreferences.adblockAllowedSites(context)
            pageHost = if (initialUrl.isNotBlank()) runCatching { Uri.parse(normalizeBrowserAddress(initialUrl, searchEngine)).host }.getOrNull() else null
        }
    }
    var adShieldRevision by remember { mutableIntStateOf(0) }
    LaunchedEffect(adBlockOn) { if (adBlockOn) runCatching { com.comfort.app.data.AdBlockList.ensure(context) } }

    fun navigateTo(input: String) {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return
        val target = normalizeBrowserAddress(trimmed, searchEngine)
        isHome = false
        isLoading = true
        progressState.floatValue = 0f
        loadError = null
        currentUrl = target
        webView?.loadUrl(target)
        focusManager?.clearFocus()
    }

    fun applyDesktopMode(view: WebView, desktop: Boolean) {
        // null puts WebView's own (mobile) User-Agent back.
        // Desktop Chrome at the phone's own Chrome version (Cookies & Login signs in with it).
        view.settings.userAgentString = if (desktop) com.comfort.app.data.GalleryDlPreferences.browserDesktopUserAgent(view.context) else null
        // The rest of what the page is told it is, to match: Windows desktop Chrome, or the phone.
        com.comfort.app.util.DesktopIdentity.apply(view.settings, desktop)
        view.settings.loadWithOverviewMode = desktop
        view.settings.useWideViewPort = true
        // Chrome's desktop site makes a page's small text bigger to read on a phone; WebView does
        // too when asked (only with the page zoomed out to fit, as desktop mode is).
        @Suppress("DEPRECATION")
        view.settings.layoutAlgorithm = if (desktop) android.webkit.WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING else android.webkit.WebSettings.LayoutAlgorithm.NORMAL
    }

    fun exitFullScreen() {
        (fullScreenView?.parent as? ViewGroup)?.removeView(fullScreenView)
        fullScreenCallback?.onCustomViewHidden()
        fullScreenView = null
        fullScreenCallback = null
    }

    fun closeFind() {
        findOpen = false
        findQuery = ""
        findActive = 0
        findTotal = 0
        webView?.clearMatches()
    }

    fun goHome() {
        closeFind()
        exitFullScreen()
        webView?.apply {
            stopLoading()
            (parent as? ViewGroup)?.removeView(this)
            destroy()
        }
        webView = null
        isHome = true
        isLoading = false
        loadError = null
        canGoBack = false
        canGoForward = false
        currentUrl = ""
        pageTitle = ""
        sniffer.reset()
        adGate.newPage(null)
    }

    // Onto Home's saved links, to download later.
    fun saveForLater(link: String, title: String) {
        val added = com.comfort.app.data.SavedLinks.add(context, link, title)
        Toast.makeText(context, context.getString(if (added) R.string.saved_for_later else R.string.already_saved_for_later), Toast.LENGTH_SHORT).show()
    }

    fun toggleAdShieldHere() {
        val host = adGate.pageHost ?: return
        val blocking = !adGate.pageAllowed()
        com.comfort.app.data.GalleryDlPreferences.setAdblockAllowed(context, host, allowed = blocking)
        adGate.allowed = com.comfort.app.data.GalleryDlPreferences.adblockAllowedSites(context)
        adShieldRevision++
        webView?.reload()
    }

    // Only with the app in front: kept with it in the background, the background downloads'
    // pages had theirs ignored (ServiceWorkerRequests.browserOnScreen) with no tab being shown.
    val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val activeInFront = active && lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    DisposableEffect(activeInFront, private) {
        // Requests from the page's service workers don't reach the WebView's own client. One
        // client for all pages, so it's the tab on screen that has it.
        val handle: (WebResourceRequest) -> android.webkit.WebResourceResponse? = handle@{ request ->
            adGate.block(request)?.let { return@handle it }
            if (mediaSnifferOn) sniffer.onRequest(request.url.toString(), request.requestHeaders.orEmpty())
            null
        }
        if (!active) {
            onDispose { }
        } else if (private) {
            // Its own profile: its client is the tab's alone.
            val serviceWorkers = PrivateBrowsing.serviceWorkers()
            runCatching {
                serviceWorkers?.setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                    override fun shouldInterceptRequest(request: WebResourceRequest) = handle(request)
                })
            }
            onDispose { runCatching { serviceWorkers?.setServiceWorkerClient(null) } }
        } else {
            // Shared with the Instagram extractor's (ServiceWorkerRequests).
            com.comfort.app.util.ServiceWorkerRequests.setHandler(handle)
            onDispose { com.comfort.app.util.ServiceWorkerRequests.clearHandler(handle) }
        }
    }
    // A tab behind another stops its videos and timers, and picks up again when it's back.
    LaunchedEffect(active, webView) {
        webView?.let { if (active) it.onResume() else it.onPause() }
        if (!active) menuOpen = false
    }
    LaunchedEffect(currentUrl, pageTitle, isHome) {
        tab?.url = if (isHome) "" else currentUrl
        tab?.title = if (isHome) "" else pageTitle
    }
    // What the tab switcher shows for this tab: the page as it was last on screen.
    DisposableEffect(tab, webView) {
        tab?.capture = { webView?.let { captureThumbnail(it) } }
        onDispose { tab?.capture = null }
    }
    DisposableEffect(Unit) {
        onDispose {
            sniffer.recorder.cancel()
            sniffer.close()
            exitFullScreen()
            webView?.apply {
                stopLoading()
                (parent as? ViewGroup)?.removeView(this)
                destroy()
            }
            webView = null
        }
    }

    val content: @Composable () -> Unit = {
        // Resize for the keyboard rather than pan, and match the status/nav bar appearance to
        // Comfort's active theme so the Dialog doesn't draw a dark system scrim over the header.
        val isLightSurface = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        if (inDialog) {
            val dialogView = androidx.compose.ui.platform.LocalView.current
            val dialogWindow = (dialogView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            LaunchedEffect(dialogWindow, isLightSurface) {
                dialogWindow?.let { win ->
                    @Suppress("DEPRECATION")
                    win.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    @Suppress("DEPRECATION")
                    win.statusBarColor = android.graphics.Color.TRANSPARENT
                    @Suppress("DEPRECATION")
                    win.navigationBarColor = android.graphics.Color.TRANSPARENT
                    androidx.core.view.WindowCompat.setDecorFitsSystemWindows(win, false)
                    androidx.core.view.WindowCompat.getInsetsController(win, dialogView).apply {
                        isAppearanceLightStatusBars = isLightSurface
                        isAppearanceLightNavigationBars = isLightSurface
                    }
                }
            }
        }
        val dialogFocusManager = LocalFocusManager.current
        SideEffect { focusManager = dialogFocusManager }

        fun applyLiveWebSettings(view: WebView) {
            view.settings.textZoom = textZoom
            view.settings.javaScriptCanOpenWindowsAutomatically = !blockPopups
            view.settings.setSupportMultipleWindows(false)
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, !blockThirdPartyCookies)
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.ALGORITHMIC_DARKENING)) {
                runCatching {
                    androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(
                        view.settings, forceDark && !isLightSurface,
                    )
                }
            }
        }

        fun reloadBrowserSettings() {
            searchEngine = com.comfort.app.data.GalleryDlPreferences.getBrowserSearchEngine(context)
            startMode = com.comfort.app.data.GalleryDlPreferences.getBrowserStartMode(context)
            fabMode = com.comfort.app.data.GalleryDlPreferences.getBrowserFabMode(context)
            mediaSnifferOn = com.comfort.app.data.GalleryDlPreferences.isBrowserMediaSniffer(context)
            blockPopups = com.comfort.app.data.GalleryDlPreferences.isBrowserBlockPopups(context)
            blockThirdPartyCookies = com.comfort.app.data.GalleryDlPreferences.isBrowserBlockThirdPartyCookies(context)
            forceDark = com.comfort.app.data.GalleryDlPreferences.isBrowserForceDark(context)
            textZoom = com.comfort.app.data.GalleryDlPreferences.getBrowserTextZoom(context)
            val newDesktopSize = com.comfort.app.data.GalleryDlPreferences.getBrowserDesktopSize(context)
            if (newDesktopSize != desktopSize) {
                desktopSize = newDesktopSize
                // The open page, too, if it's a desktop one: the script only runs as a page starts.
                webView?.let { view ->
                    desktopScript?.remove()
                    desktopScript = runCatching {
                        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(view, desktopViewportScript(desktopSize), setOf("*"))
                    }.getOrNull()
                    if (desktopMode) view.reload()
                }
            }
            adBlockOn = com.comfort.app.data.GalleryDlPreferences.isBrowserAdblock(context)
            adGate.on = adBlockOn
            adGate.allowed = com.comfort.app.data.GalleryDlPreferences.adblockAllowedSites(context)
            adShieldRevision++
            webView?.let { applyLiveWebSettings(it) }
        }

        // Predictive back from an active webpage back to the Start Page (when opened to Start Page
        // and WebView history is at the root).
        val pageBack = rememberBackRevealState(
            enabled = active && !isHome && !canGoBack && startUrl.isBlank() && !settingsOpen && fullScreenView == null && !findOpen,
        ) {
            goHome()
        }

        // In-page back actions (fullscreen video, find bar, WebView history) take priority over pageBack.
        BackHandler(enabled = active && !settingsOpen && (fullScreenView != null || findOpen || canGoBack)) {
            when {
                fullScreenView != null -> exitFullScreen()
                findOpen -> closeFind()
                canGoBack -> webView?.goBack()
            }
        }

        // Predictive back from in-browser Settings back to the browser.
        val settingsBack = rememberBackRevealState(enabled = active && settingsOpen) {
            settingsOpen = false
            reloadBrowserSettings()
        }

        val adBlockingHere = remember(adBlockOn, currentUrl, adShieldRevision) {
            adBlockOn && !adGate.pageAllowed()
        }
        val isBookmarked = remember(browsing, isHome, bookmarks, currentUrl) {
            if (browsing && !isHome) {
                val curKey = BrowserStore.key(currentUrl)
                bookmarks.any { BrowserStore.key(it.url) == curKey }
            } else null
        }
        val canAddShortcut = remember(browsing, isHome, shortcuts, currentUrl) {
            if (browsing && !isHome && BrowserStore.recordable(currentUrl)) {
                val curKey = BrowserStore.key(currentUrl)
                shortcuts.none { BrowserStore.key(it.url) == curKey }
            } else false
        }
        val overflowMenu: @Composable () -> Unit = {
            BrowserOverflowMenu(
                expanded = menuOpen,
                isHome = isHome,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                desktopMode = desktopMode,
                adGateOn = adBlockOn,
                adBlockingHere = adBlockingHere,
                blockedCountFlow = adGate.blockedCount,
                showMediaMenuItem = fabMode == com.comfort.app.data.GalleryDlPreferences.BrowserFabMode.OFF && primaryAction == null,
                showExtractCookies = primaryAction == null && !private,
                detectedMediaCount = rankedMedia.size,
                onDismiss = { menuOpen = false },
                onBack = { webView?.goBack() },
                onForward = { webView?.goForward() },
                onShare = { sharePage(context, currentUrl, pageTitle) },
                onFind = { findOpen = true },
                onOpenMediaSheet = { mediaSheetOpen = true },
                onExtractCookies = {
                    val page = currentUrl
                    val userAgent = webView?.settings?.userAgentString.orEmpty()
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { CookieManager.getInstance().flush() }
                        val cookieHeader = runCatching { CookieManager.getInstance().getCookie(page) }.getOrNull()
                        val merged = com.comfort.app.data.CookieStore.saveFromBrowser(context, page, cookieHeader, userAgent)
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            Toast.makeText(
                                context,
                                context.getString(if (merged != null) R.string.cookies_saved_and_applied else R.string.no_cookies_saved_yet),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                onToggleDesktop = {
                    desktopMode = !desktopMode
                    webView?.let { applyDesktopMode(it, desktopMode); it.reload() }
                },
                onToggleAdblock = { toggleAdShieldHere() },
                onCopyLink = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                        ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.link), com.comfort.app.data.LinkCleaner.cleanIfOn(context, currentUrl)))
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(context, context.getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenExternal = { openExternally(context, currentUrl) },
                onOpenSettings = { settingsBack.animateEnter { settingsOpen = true } },
                onClearData = { confirmClear = true },
                onCloseBrowser = { exitFullScreen(); onDismiss() },
                bookmarked = isBookmarked,
                onToggleBookmark = {
                    val added = BrowserStore.toggleBookmark(context, currentUrl, pageTitle)
                    Toast.makeText(context, context.getString(if (added) R.string.browser_bookmark_added else R.string.browser_bookmark_removed), Toast.LENGTH_SHORT).show()
                },
                onAddToStartPage = if (canAddShortcut) {
                    {
                        val added = BrowserStore.addShortcut(context, currentUrl, pageTitle)
                        Toast.makeText(context, context.getString(if (added) R.string.browser_shortcut_added else R.string.browser_start_page_full), Toast.LENGTH_SHORT).show()
                    }
                } else null,
                onNewTab = tabs?.let { t -> { t.onNewTab("", private) } },
                onNewPrivateTab = tabs?.takeIf { it.privateAvailable && !private }?.let { t -> { t.onNewTab("", true) } },
                onBookmarks = if (browsing) ({ bookmarksOpen = true }) else null,
                onHistory = if (browsing) ({ historyOpen = true }) else null,
                onSaveForLater = if (browsing && !isHome && BrowserStore.recordable(currentUrl)) ({ saveForLater(currentUrl, pageTitle) }) else null,
            )
        }

        // Compose BrowserStartPage only when on home or actively revealing it during a predictive back gesture.
        val showStartPage by remember(startUrl) {
            derivedStateOf { isHome || (startUrl.isBlank() && pageBack.revealing) }
        }

        Surface(modifier = Modifier.fillMaxSize(), shape = RectangleShape, color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxSize().predictiveBackBehind(settingsBack, active = settingsOpen)) {
                    // Start Page: kept underneath when startUrl is blank so swiping back from a
                    // webpage peels it away to reveal the Start Page.
                    if (showStartPage) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .predictiveBackBehind(pageBack, active = !isHome),
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 0.dp,
                                modifier = Modifier.fillMaxWidth().zIndex(1f),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)) {
                                    // Clean, uncluttered KesTrel-style New-Tab Top Bar (Shield left, Close + Menu right)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp)
                                            .padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(20.dp))
                                                .clickable { settingsBack.animateEnter { settingsOpen = true } }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Shield,
                                                contentDescription = stringResource(R.string.browser_settings),
                                                tint = if (adBlockOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            // This tab private or not, lit up while it is.
                                            tabs?.takeIf { it.privateAvailable }?.let { t ->
                                                IconToggleButton(
                                                    checked = private,
                                                    onCheckedChange = { focusManager?.clearFocus(); t.onTogglePrivate() },
                                                    colors = IconButtonDefaults.iconToggleButtonColors(
                                                        checkedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                        checkedContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    ),
                                                ) {
                                                    Icon(Icons.Outlined.Incognito, contentDescription = stringResource(R.string.browser_private_tab))
                                                }
                                            }
                                            IconButton(onClick = onDismiss) {
                                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close_browser))
                                            }
                                            tabs?.let { t -> TabCountButton(count = t.tabCount, private = private, onClick = { focusManager?.clearFocus(); t.onOpenSwitcher() }) }
                                            Box {
                                                IconButton(onClick = { menuOpen = true }, colors = menuButtonColors(menuOpen)) {
                                                    Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more_options))
                                                }
                                                if (isHome) overflowMenu()
                                            }
                                        }
                                    }
                                }
                            }
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                BrowserStartPage(
                                    browsing = browsing,
                                    private = private,
                                    shortcuts = shortcuts,
                                    onOpenBookmarks = { bookmarksOpen = true },
                                    onOpenHistory = { historyOpen = true },
                                    onOpenInNewTab = tabs?.let { t -> { url: String -> t.onNewTab(url, private) } },
                                    onSearchOrUrl = { target ->
                                        if (startUrl.isBlank()) pageBack.animateEnter { navigateTo(target) }
                                        else navigateTo(target)
                                    },
                                    onPasteAndGo = {
                                        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                            ?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                        if (clip.isNotBlank()) {
                                            if (startUrl.isBlank()) pageBack.animateEnter { navigateTo(clip) }
                                            else navigateTo(clip)
                                        } else {
                                            Toast.makeText(context, context.getString(R.string.nothing_to_paste), Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onOpenHowTo = { showHowToSheet = true },
                                )
                            }
                        }
                    }

                    if (!isHome) {
                        Surface(
                            modifier = Modifier
                                .fillMaxSize()
                                .predictiveBackReveal(pageBack),
                            shape = RectangleShape,
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                if (fullScreenView == null) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        tonalElevation = 0.dp,
                                        modifier = Modifier.fillMaxWidth().zIndex(1f),
                                    ) {
                                        Column(modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)) {
                                            if (findOpen) {
                                                FindInPageBar(
                                                    query = findQuery,
                                                    active = findActive,
                                                    total = findTotal,
                                                    onQueryChange = { q ->
                                                        findQuery = q
                                                        if (q.isEmpty()) {
                                                            webView?.clearMatches()
                                                            findActive = 0
                                                            findTotal = 0
                                                        } else {
                                                            webView?.findAllAsync(q)
                                                        }
                                                    },
                                                    onNext = { webView?.findNext(true) },
                                                    onPrevious = { webView?.findNext(false) },
                                                    onClose = { closeFind() },
                                                )
                                            } else {
                                                AddressBar(
                                                    currentUrl = currentUrl,
                                                    addressField = addressField,
                                                    editing = editingAddress,
                                                    isLoading = isLoading,
                                                    showHome = primaryAction == null,
                                                    adGateOn = adBlockOn,
                                                    adBlockingHere = adBlockingHere,
                                                    blockedCountFlow = adGate.blockedCount,
                                                    menuOpen = menuOpen,
                                                    onAddressChange = { addressField = it },
                                                    onEditingChange = { focused ->
                                                        if (focused && !editingAddress) {
                                                            addressField = TextFieldValue(currentUrl, selection = TextRange(0, currentUrl.length))
                                                        } else if (!focused) {
                                                            addressField = TextFieldValue(currentUrl)
                                                        }
                                                        editingAddress = focused
                                                    },
                                                    onGo = { navigateTo(addressField.text) },
                                                    onReloadOrStop = { if (isLoading) webView?.stopLoading() else { loadError = null; webView?.reload() } },
                                                    onHome = { if (startUrl.isBlank()) pageBack.animateBack() else goHome() },
                                                    onClose = onDismiss,
                                                    onToggleAdShield = { toggleAdShieldHere() },
                                                    onOpenMenu = { menuOpen = true },
                                                    menuContent = overflowMenu,
                                                    private = private,
                                                    tabCount = tabs?.tabCount,
                                                    onOpenTabs = { focusManager?.clearFocus(); tabs?.onOpenSwitcher?.invoke() },
                                                )
                                                BrowserProgressBar(isLoading = isLoading, progressState = progressState)
                                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                            }
                                        }
                                    }
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                                    if (webViewReady) {
                        AndroidView(
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    // Its own cookies, storage and cache, first: a WebView can only be
                                    // moved to another profile before it's used for anything.
                                    if (private) PrivateBrowsing.attach(this)
                                    // Not naming the app to every site (X-Requested-With).
                                    com.comfort.app.util.DesktopIdentity.hideAppName(settings)
                                    // MATCH_PARENT, not AndroidView's WRAP_CONTENT: with wrap-content the
                                    // page can't resolve CSS viewport units (100vh = 0), and Instagram's
                                    // login sheet, sized calc(100vh - padding), collapsed to nothing.
                                    layoutParams = android.view.ViewGroup.LayoutParams(
                                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    applyDesktopMode(this, desktopMode)
                                    applyLiveWebSettings(this)
                                    addJavascriptInterface(sniffer, com.comfort.app.util.MediaSniffer.JS_NAME)
                                    addJavascriptInterface(hitBridge, "ComfortHit")
                                    // In every frame (embedded players are iframes) and before the page's
                                    // own code, so its fetch/XHR and MediaSource are wrapped first.
                                    // Otherwise it's run after each load (onPageFinished), main frame only.
                                    if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                        if (mediaSnifferOn) {
                                            runCatching {
                                                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                                                    this, com.comfort.app.util.MediaSniffer.PAGE_SCRIPT, setOf("*"),
                                                )
                                            }
                                        }
                                        runCatching {
                                            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(this, hitScript, setOf("*"))
                                        }
                                        // Desktop site, as Chrome's: the page laid out at a desktop's width.
                                        // Only the User-Agent changed, a site's mobile viewport (width=device-
                                        // width, no zooming out) still sized its desktop layout to the phone,
                                        // and Instagram's sign-up ran off both sides (reported).
                                        desktopScript = runCatching {
                                            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(this, desktopViewportScript(desktopSize), setOf("*"))
                                        }.getOrNull()
                                    }
                                    setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
                                        findTotal = numberOfMatches
                                        findActive = if (numberOfMatches == 0) 0 else activeMatchOrdinal + 1
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                                            progressState.floatValue = newProgress / 100f
                                        }

                                        override fun onReceivedTitle(view: WebView, title: String?) {
                                            pageTitle = title.orEmpty()
                                            if (!private) BrowserStore.updateTitle(context, view.url ?: currentUrl, pageTitle)
                                        }

                                        override fun onReceivedIcon(view: WebView, icon: android.graphics.Bitmap?) {
                                            if (!private && icon != null) BrowserStore.saveIcon(context, view.url ?: currentUrl, icon)
                                        }

                                        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                                            if (fullScreenView != null) {
                                                callback.onCustomViewHidden()
                                                return
                                            }
                                            fullScreenView = view
                                            fullScreenCallback = callback
                                        }

                                        override fun onHideCustomView() {
                                            (fullScreenView?.parent as? ViewGroup)?.removeView(fullScreenView)
                                            fullScreenView = null
                                            fullScreenCallback = null
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                            if (blockPopups && !request.hasGesture() && com.comfort.app.data.AdBlockList.isBlocked(request.url.host)) {
                                                return true
                                            }
                                            return handleNonWebLink(view.context, view, request)
                                        }

                                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                                            // An ad or tracker, with "Block ads" on, is answered empty;
                                            // anything else is only noted and goes ahead untouched.
                                            adGate.block(request)?.let { return it }
                                            if (mediaSnifferOn) sniffer.onRequest(request.url.toString(), request.requestHeaders.orEmpty())
                                            return null
                                        }

                                        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                            isLoading = true
                                            loadError = null
                                            sniffer.reset()
                                            adGate.newPage(url)
                                            if (url != null) currentUrl = url
                                            canGoBack = view.canGoBack()
                                            canGoForward = view.canGoForward()
                                        }

                                        override fun onPageFinished(view: WebView, url: String?) {
                                            isLoading = false
                                            if (mediaSnifferOn) view.evaluateJavascript(com.comfort.app.util.MediaSniffer.PAGE_SCRIPT, null)
                                            view.evaluateJavascript(hitScript, null)
                                            if (url != null) currentUrl = url
                                            canGoBack = view.canGoBack()
                                            canGoForward = view.canGoForward()
                                        }

                                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                            // Single-page sites change the address without a page load.
                                            if (url != null) currentUrl = url
                                            // A private tab keeps no history. The title comes after (onReceivedTitle).
                                            if (!private && !isReload && url != null) BrowserStore.recordVisit(context, url, "")
                                            url?.let { u -> runCatching { Uri.parse(u).host }.getOrNull()?.let { adGate.pageHost = it } }
                                            canGoBack = view.canGoBack()
                                            canGoForward = view.canGoForward()
                                        }

                                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                            if (request.isForMainFrame) loadError = error.description?.toString()?.ifBlank { null } ?: context.getString(R.string.the_page_didn_t_load)
                                        }
                                    }
                                    loadUrl(normalizeBrowserAddress(currentUrl, searchEngine))
                                    webView = this
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                        }

                        if (browsing && editingAddress && fullScreenView == null) {
                            BrowserSuggestions(
                                query = addressField.text.takeIf { it != currentUrl }.orEmpty(),
                                onPick = { navigateTo(it) },
                                modifier = Modifier.align(Alignment.TopCenter).zIndex(2f),
                            )
                        }
                        loadError?.let { message ->
                            PageError(
                                message = message,
                                onRetry = {
                                    loadError = null
                                    webView?.reload()
                                },
                            )
                        }

                        // Floating media / primary action button in thumb zone (KesTrel style)
                        if (fullScreenView == null && !WindowInsets.isImeVisible && !recording.recording && !savingRecording) {
                            if (primaryAction != null) {
                                MovableFab(
                                    onClick = { primaryAction.onClick(currentUrl, webView?.settings?.userAgentString.orEmpty()) },
                                ) {
                                    Surface(
                                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                                        color = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                        shadowElevation = 6.dp,
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .heightIn(min = 56.dp)
                                                .padding(horizontal = 16.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(primaryAction.icon, contentDescription = null)
                                            Spacer(Modifier.width(12.dp))
                                            Text(
                                                text = primaryAction.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                                            )
                                        }
                                    }
                                }
                            } else {
                                val showFab = when (fabMode) {
                                    com.comfort.app.data.GalleryDlPreferences.BrowserFabMode.ALWAYS -> true
                                    com.comfort.app.data.GalleryDlPreferences.BrowserFabMode.WHEN_FOUND -> rankedMedia.isNotEmpty()
                                    com.comfort.app.data.GalleryDlPreferences.BrowserFabMode.OFF -> false
                                }
                                if (showFab) {
                                    MovableFab(onClick = { mediaSheetOpen = true }) {
                                        SnifferFloatingActionButton(
                                            detectedCount = rankedMedia.size,
                                            active = active,
                                        )
                                    }
                                }
                            }
                        }

                        fullScreenView?.let { view ->
                            key(view) {
                                AndroidView(
                                    factory = { view },
                                    modifier = Modifier.fillMaxSize().background(Color.Black),
                                )
                            }
                        }
                    }

                    if (mediaSheetOpen) {
                    CaughtMediaSheet(
                        shown = rankedMedia,
                        queued = queuedMedia,
                        pieceBuilt = pieceBuilt,
                        drmProtected = drmProtected,
                        streamPicture = playerPoster ?: pagePicture,
                        frameOf = sniffer::frameOf,
                        onRecord = {
                            mediaSheetOpen = false
                            sniffer.recorder.start()
                            // Again from the start, so the first pieces (the initialization) are caught.
                            webView?.reload()
                            Toast.makeText(context, context.getString(R.string.recording_play_the_video_to_the), Toast.LENGTH_LONG).show()
                        },
                        onQueue = { item, quality ->
                            queuedMedia = queuedMedia + item.url
                            val userAgent = webView?.settings?.userAgentString.orEmpty()
                            val page = currentUrl
                            val title = pageTitle
                            scope.launch {
                                queueCaught(context, item, page, title, userAgent, PrivateBrowsing.cookies(private), quality)
                                android.widget.Toast.makeText(context, context.getString(R.string.added_to_queue), android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDismiss = { mediaSheetOpen = false },
                    )
                }

                if (recording.recording || savingRecording) {
                    RecordingBar(
                        bytes = recording.bytes,
                        ended = recording.ended,
                        saving = savingRecording,
                        onStop = {
                            savingRecording = true
                            val title = pageTitle
                            val page = currentUrl
                            scope.launch {
                                val saved = sniffer.recorder.finish(context, title, page)
                                savingRecording = false
                                Toast.makeText(
                                    context,
                                    if (saved != null) context.getString(R.string.recording_saved_to_your_library) else context.getString(R.string.couldn_t_save_the_recording),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        onCancel = { sniffer.recorder.cancel() },
                    )
                }
                            }
                        }
                    }
                }
                if (settingsOpen) {
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .predictiveBackReveal(settingsBack),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        BrowserSettingsScreen(
                            onBack = { settingsBack.animateBack() },
                        )
                    }
                }
            }
        }
    }

    content()
    if (showHowToSheet) {
        BrowserHowToSheet(onDismiss = { showHowToSheet = false })
    }
    longPressHit?.let { hit ->
        BrowserLongPressSheet(
            hit = hit,
            pageUrl = currentUrl,
            userAgent = webView?.settings?.userAgentString.orEmpty(),
            private = private,
            onOpenLink = { link ->
                longPressHit = null
                navigateTo(link)
            },
            onDownloadMedia = { mediaUrl, isVideo ->
                longPressHit = null
                val userAgent = webView?.settings?.userAgentString.orEmpty()
                val page = currentUrl
                val title = hit.label.ifBlank { pageTitle }
                val kind = if (isVideo) com.comfort.app.util.MediaSniffer.Kind.VIDEO else com.comfort.app.util.MediaSniffer.Kind.IMAGE
                val caught = com.comfort.app.util.MediaSniffer.Caught(url = mediaUrl, kind = kind)
                scope.launch {
                    queueCaught(context, caught, page, title, userAgent, PrivateBrowsing.cookies(private))
                    Toast.makeText(context, context.getString(R.string.added_to_queue), Toast.LENGTH_SHORT).show()
                }
            },
            onDownloadLink = { link ->
                longPressHit = null
                scope.launch {
                    com.comfort.app.data.DownloadDispatcher.enqueueDownload(
                        context,
                        url = link,
                        title = hit.label.ifBlank { link },
                    )
                    Toast.makeText(context, context.getString(R.string.added_to_queue), Toast.LENGTH_SHORT).show()
                }
            },
            onViewPageMedia = {
                longPressHit = null
                mediaSheetOpen = true
            },
            onCopy = { link ->
                longPressHit = null
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                    ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.link), com.comfort.app.data.LinkCleaner.cleanIfOn(context, link)))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, context.getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
                }
            },
            onShare = { link ->
                longPressHit = null
                sharePage(context, link, hit.label)
            },
            onOpenExternal = { link ->
                longPressHit = null
                openExternally(context, link)
            },
            onDismiss = { longPressHit = null },
            onOpenInNewTab = tabs?.let { t -> { link: String -> longPressHit = null; t.onNewTab(link, private) } },
            onOpenInPrivateTab = tabs?.takeIf { it.privateAvailable && !private }?.let { t -> { link: String -> longPressHit = null; t.onNewTab(link, true) } },
            onSaveForLater = if (browsing) ({ link: String -> longPressHit = null; saveForLater(link, hit.label) }) else null,
        )
    }
    if (bookmarksOpen) {
        BookmarksSheet(
            onOpen = { url -> bookmarksOpen = false; navigateTo(url) },
            onOpenInNewTab = tabs?.let { t -> { url: String -> bookmarksOpen = false; t.onNewTab(url, private) } },
            onDismiss = { bookmarksOpen = false },
        )
    }
    if (historyOpen) {
        HistorySheet(
            onOpen = { url -> historyOpen = false; navigateTo(url) },
            onOpenInNewTab = tabs?.let { t -> { url: String -> historyOpen = false; t.onNewTab(url, private) } },
            onDismiss = { historyOpen = false },
        )
    }
    if (confirmClear) {
        ConfirmDeleteSheet(
            title = stringResource(R.string.clear_browsing_data_title),
            message = stringResource(R.string.clear_browsing_data_message),
            confirmLabel = stringResource(R.string.clear_browsing_data_confirm),
            onConfirm = {
                confirmClear = false
                clearBrowsingData(context, webView)
                webView?.reload()
                Toast.makeText(context, context.getString(R.string.browsing_data_cleared), Toast.LENGTH_SHORT).show()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/**
 * The media worth downloading from the page, best first (MediaSniffer.ranked): a preview (the
 * picture itself for an image), what it is and how big, and a download button; the first row is
 * marked as the best match. A queued row shows a check instead. Empty, it says what usually helps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CaughtMediaSheet(
    shown: List<com.comfort.app.util.MediaSniffer.Caught>,
    queued: Set<String>,
    pieceBuilt: Boolean,
    drmProtected: Boolean,
    streamPicture: String?,
    frameOf: suspend (com.comfort.app.util.MediaSniffer.Caught) -> android.graphics.Bitmap?,
    onRecord: () -> Unit,
    // The quality picked for an HLS stream, or null for what Settings' video quality gives.
    onQueue: (com.comfort.app.util.MediaSniffer.Caught, com.comfort.app.util.MediaSniffer.HlsVariant?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val settingsCap = remember { com.comfort.app.data.GalleryDlPreferences.getVideoQuality(context).resolutionCap() }
    // Per stream, while the sheet is open.
    val pickedQuality = remember { androidx.compose.runtime.mutableStateMapOf<String, com.comfort.app.util.MediaSniffer.HlsVariant>() }
    AppBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSturdySheetState()) {
        SheetHeader(
            icon = Icons.Outlined.PermMedia,
            title = stringResource(R.string.media_on_this_page),
            subtitle = when (shown.size) {
                0 -> stringResource(R.string.nothing_found_yet)
                else -> pluralStringResource(R.plurals.media_found_best_first, shown.size, shown.size)
            },
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
        )
        if (shown.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Outlined.PlayCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(48.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.play_the_video_or_scroll_to),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            // The order changes live (a video starts playing, a size comes in). A lazy list keeps
            // its first row in view when one is inserted above it, which scrolled a new best match
            // out of sight above the top; at the top, it stays at the top.
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            LaunchedEffect(shown.firstOrNull()?.url) {
                if (listState.firstVisibleItemIndex <= 1) listState.scrollToItem(0)
            }
            androidx.compose.foundation.lazy.LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                items(shown.size, key = { shown[it].url }) { i ->
                    val item = shown[i]
                    val isQueued = item.url in queued
                    val uri = Uri.parse(item.url)
                    // An HLS stream's qualities: the one it will download at (picked, or Settings').
                    val variants = item.variants.takeIf { it.size >= 2 }
                    val picked = pickedQuality[item.url]
                    val shownVariant = variants?.let { picked ?: com.comfort.app.util.MediaSniffer.defaultVariant(it, settingsCap) }
                    val size = shownVariant?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width to it.height }
                        ?: com.comfort.app.util.MediaSniffer.sizeOf(item)
                    val estimate = shownVariant?.estimatedBytes(item.durationSec)
                    ListItem(
                        overlineContent = if (i == 0 && shown.size > 1) {
                            { Text(stringResource(R.string.best_match), fontFamily = com.comfort.app.theme.HeaderFontFamily, color = MaterialTheme.colorScheme.primary) }
                        } else null,
                        headlineContent = {
                            Text(
                                listOfNotNull(
                                    when (item.kind) {
                                        com.comfort.app.util.MediaSniffer.Kind.STREAM -> stringResource(R.string.video_stream)
                                        com.comfort.app.util.MediaSniffer.Kind.AUDIO -> stringResource(R.string.audio)
                                        com.comfort.app.util.MediaSniffer.Kind.IMAGE -> stringResource(R.string.picture)
                                        else -> stringResource(R.string.video)
                                    },
                                    size?.let { (w, h) -> qualityLabel(item.kind, w, h) },
                                    item.bytes.takeIf { it > 0 }?.let { com.comfort.app.ui.main.formatFileSize(it) }
                                        ?: estimate?.let { "~" + com.comfort.app.ui.main.formatFileSize(it) },
                                ).joinToString(" · "),
                                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                            )
                        },
                        supportingContent = {
                            Column {
                                Text(
                                    listOfNotNull(uri.lastPathSegment, uri.host?.removePrefix("www.")).joinToString(" · "),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                if (variants != null && shownVariant != null && !isQueued) {
                                    StreamQualityPicker(
                                        variants = variants,
                                        shown = shownVariant,
                                        durationSec = item.durationSec,
                                        onPick = { pickedQuality[item.url] = it },
                                    )
                                }
                            }
                        },
                        leadingContent = { MediaThumb(item, streamPicture, frameOf) },
                        // The sheet's own color behind every row, not ListItem's surface white.
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        trailingContent = {
                            if (isQueued) {
                                Icon(
                                    Icons.Outlined.CheckCircle,
                                    contentDescription = stringResource(R.string.added_to_queue),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(40.dp).padding(8.dp),
                                )
                            } else {
                                FilledTonalIconButton(onClick = {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                                    onQueue(item, picked)
                                }) {
                                    Icon(Icons.Outlined.Download, contentDescription = stringResource(R.string.search_download))
                                }
                            }
                        },
                        modifier = Modifier
                            .semantics {
                                if (isQueued) {
                                    stateDescription = context.getString(R.string.added_to_queue)
                                }
                            }
                            .clickable(
                                enabled = !isQueued,
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.search_download),
                            ) {
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                                onQueue(item, picked)
                            },
                    )
                }
            }
        }
        // A player that builds its video from pieces (a blob: source) can have nothing above to
        // download; recording it while it plays is the way left.
        if (pieceBuilt) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        if (drmProtected) stringResource(R.string.this_video_is_protected) else stringResource(R.string.not_the_video_you_want),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (drmProtected) {
                            stringResource(R.string.the_site_uses_copy_protection_drm)
                        } else {
                            stringResource(R.string.this_player_builds_its_video_from)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!drmProtected) {
                        Spacer(Modifier.height(12.dp))
                        FilledTonalButton(onClick = onRecord) {
                            Icon(Icons.Outlined.FiberManualRecord, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.record_while_it_plays))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Shown while a recording runs: how much has been caught, and Stop and save / Cancel. Once the
 * page's player says its stream is complete, the bar says so. */
@Composable
private fun RecordingBar(bytes: Long, ended: Boolean, saving: Boolean, onStop: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.FiberManualRecord,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                when {
                    saving -> stringResource(R.string.saving_the_recording)
                    ended -> stringResource(R.string.recorded_to_the_end_x, com.comfort.app.ui.main.formatFileSize(bytes))
                    bytes > 0 -> stringResource(R.string.recording_x, com.comfort.app.ui.main.formatFileSize(bytes))
                    else -> stringResource(R.string.recording_play_the_video)
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            if (!saving) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                Button(onClick = onStop, enabled = bytes > 0) { Text(stringResource(R.string.stop_and_save)) }
            }
        }
    }
}

/** An HLS stream's quality, under its row: the one it will download at, and a menu of the others
 * with their estimated sizes. */
@Composable
private fun StreamQualityPicker(
    variants: List<com.comfort.app.util.MediaSniffer.HlsVariant>,
    shown: com.comfort.app.util.MediaSniffer.HlsVariant,
    durationSec: Double?,
    onPick: (com.comfort.app.util.MediaSniffer.HlsVariant) -> Unit,
) {
    fun label(v: com.comfort.app.util.MediaSniffer.HlsVariant): String = listOfNotNull(
        if (v.width > 0 && v.height > 0) qualityLabel(com.comfort.app.util.MediaSniffer.Kind.VIDEO, v.width, v.height)
        else v.bandwidth.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
        v.estimatedBytes(durationSec)?.let { "~" + com.comfort.app.ui.main.formatFileSize(it) },
    ).joinToString(" · ")
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 6.dp)) {
        Surface(
            onClick = { open = true },
            shape = com.comfort.app.theme.ContinuousCapsuleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    stringResource(R.string.quality) + ": " + label(shown),
                    style = MaterialTheme.typography.labelLarge,
                )
                Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            variants.forEach { v ->
                DropdownMenuItem(
                    text = { Text(label(v)) },
                    trailingIcon = if (v == shown) { { Icon(Icons.Outlined.Check, contentDescription = null) } } else null,
                    onClick = { open = false; onPick(v) },
                )
            }
        }
    }
}

/** "1080p", "4K" for video (from its shorter side, so portrait clips read right); "1200×800" for
 * pictures. */
private fun qualityLabel(kind: com.comfort.app.util.MediaSniffer.Kind, w: Int, h: Int): String {
    if (kind == com.comfort.app.util.MediaSniffer.Kind.IMAGE) return "${w}×${h}"
    val short = minOf(w, h)
    return when {
        short >= 2160 -> "4K"
        short >= 1440 -> "1440p"
        else -> "${short}p"
    }
}

/** 56 dp rounded: the kind's icon on a tonal tile, covered by a preview once there is one — the
 * picture itself for an image, a frame of the file for a video (MediaSniffer.frameOf, else its
 * player's poster), the player's poster or the page's own picture for a stream. */
@Composable
private fun MediaThumb(
    item: com.comfort.app.util.MediaSniffer.Caught,
    streamPicture: String?,
    frameOf: suspend (com.comfort.app.util.MediaSniffer.Caught) -> android.graphics.Bitmap?,
) {
    val shape = RoundedCornerShape(12.dp)
    // (tried, frame): the poster stands in only once the frame has failed, so it can't flash in
    // before the real frame.
    val frameState by produceState<Pair<Boolean, android.graphics.Bitmap?>>(false to null, item.url) {
        value = true to if (item.kind == com.comfort.app.util.MediaSniffer.Kind.VIDEO) frameOf(item) else null
    }
    val (frameTried, frame) = frameState
    val picture = when (item.kind) {
        com.comfort.app.util.MediaSniffer.Kind.IMAGE -> item.url
        com.comfort.app.util.MediaSniffer.Kind.VIDEO -> item.poster.takeIf { frameTried && frame == null }
        com.comfort.app.util.MediaSniffer.Kind.STREAM -> item.poster ?: streamPicture
        else -> null
    }
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        // Under the preview, so the tile isn't blank while it loads or if it can't be shown.
        Icon(
            when (item.kind) {
                com.comfort.app.util.MediaSniffer.Kind.AUDIO -> Icons.Outlined.MusicNote
                com.comfort.app.util.MediaSniffer.Kind.STREAM -> Icons.Outlined.Stream
                com.comfort.app.util.MediaSniffer.Kind.IMAGE -> Icons.Outlined.Image
                else -> Icons.Outlined.Movie
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        val bitmap = frame
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (picture != null) {
            coil.compose.AsyncImage(
                model = picture,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Queues a caught file as an ordinary download, for yt-dlp alone: it takes a plain file, an HLS
 * playlist or a DASH manifest alike and merges streams with ffmpeg. It gets what the browser had:
 * the page as Referer (or the Referer the page itself sent), the browser's User-Agent, and — when
 * the browser holds cookies for the page's or the file's site — those cookies, for this download
 * alone (BrowserCookies; not added to the cookie list in Settings).
 */
private suspend fun queueCaught(
    context: Context,
    item: com.comfort.app.util.MediaSniffer.Caught,
    pageUrl: String,
    pageTitle: String,
    userAgent: String,
    // Its tab's cookies (PrivateBrowsing.cookies, fetched on the main thread): a private tab's own,
    // not the normal tabs' (another account's, or none for a site signed into only there).
    cookieManager: CookieManager?,
    // An HLS stream's quality picked in the sheet; null leaves it to Settings' video quality.
    quality: com.comfort.app.util.MediaSniffer.HlsVariant? = null,
) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    // The browser's cookies for the page's site and the file's, for this download alone
    // (BrowserCookies): merged into the cookie list in Settings before, they showed up there
    // without being added and went with every later download from those sites.
    runCatching {
        val cookies = linkedMapOf<String, String>()
        for (link in listOf(pageUrl, item.url)) {
            if (link.isBlank()) continue
            val host = Uri.parse(link).host ?: continue
            cookieManager?.getCookie(link)?.takeIf { it.isNotBlank() }?.let { cookies[host] = it }
        }
        com.comfort.app.data.BrowserCookies.save(context, item.url, cookies)
    }
    val referer = item.headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value ?: pageUrl
    // A bare file has no poster or title of its own ("Unknown - 14498465_1440_2560_30fps"): the
    // page's site and title stand in. yt-dlp's --parse-metadata sets them before the name is
    // worked out; the "#" keeps a one-word value from being read as a field name, and ":" / "%"
    // are escaped for its FROM:TO and template syntax.
    fun literal(value: String) = "#" + value.replace("\\", "/").replace("%", "%%").replace(":", "\\:")
    val site = runCatching { java.net.URI(pageUrl).host }.getOrNull()?.removePrefix("www.").orEmpty()
    val extra = buildString {
        append("--referer ").append(shellQuote(referer))
        if (userAgent.isNotBlank()) append(" --user-agent ").append(shellQuote(userAgent))
        val skippedHeaderKeys = setOf("referer", "user-agent", "cookie", "host", "content-length", "accept-encoding", "connection", "range")
        for ((key, value) in item.headers) {
            if (key.lowercase() !in skippedHeaderKeys && value.isNotBlank()) {
                append(" --add-header ").append(shellQuote("$key:$value"))
            }
        }
        // A plain file (not a stream) yt-dlp can't take is downloaded directly instead, with these
        // same headers and the saved cookies (yt_dlp_wrapper.py's _direct_download).
        if (item.kind != com.comfort.app.util.MediaSniffer.Kind.STREAM) append(" --comfort-direct-fallback")
        // A video whose sound the player took from a separate file: merged in once it's saved.
        item.pairedAudio?.let { append(" --comfort-merge-audio ").append(shellQuote(it)) }
        // That quality, by its height (yt-dlp reads the same RESOLUTION from the master), with the
        // stream's own audio when it's separate; anything else if no format matches after all.
        quality?.height?.takeIf { it > 0 }?.let { h ->
            append(" -f ").append(shellQuote("bv*[height=$h]+ba/b[height=$h]/bv*+ba/b"))
        }
        if (site.isNotBlank()) append(" --parse-metadata ").append(shellQuote(literal(site) + ":#(?P<uploader>.+)"))
        if (pageTitle.isNotBlank()) append(" --parse-metadata ").append(shellQuote(literal(pageTitle.trim()) + ":#(?P<title>.+)"))
    }
    com.comfort.app.data.DownloadDispatcher.enqueueDownload(
        context,
        url = item.url,
        title = pageTitle.ifBlank { Uri.parse(item.url).lastPathSegment ?: item.url },
        extraCommands = extra,
        engineOverride = com.comfort.app.data.DownloadEngine.YT_DLP,
    )
}

/** Single-quoted for the shell-style split the yt-dlp wrapper does (shlex). */
private fun shellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"

@Composable
private fun BrowserProgressBar(isLoading: Boolean, progressState: MutableFloatState) {
    Box(modifier = Modifier.fillMaxWidth().height(2.dp)) {
        if (isLoading) {
            val progress = progressState.floatValue
            if (progress < 1f) {
                if (progress > 0f) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Transparent,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Transparent,
                    )
                }
            }
        }
    }
}

@Composable
private fun AdShieldBadge(
    blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    modifier: Modifier = Modifier,
) {
    val blockedCount by blockedCountFlow.collectAsState()
    if (blockedCount > 0) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            shape = CircleShape,
            modifier = modifier.padding(start = 12.dp),
        ) {
            Text(
                text = blockedCount.coerceAtMost(99).toString(),
                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 8.sp,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.padding(horizontal = 3.dp),
            )
        }
    }
}

@Composable
private fun AdBlockMenuBlockedText(blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>) {
    val blockedCount by blockedCountFlow.collectAsState()
    Text(
        stringResource(R.string.blocked_on_this_page, blockedCount),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AddressBar(
    currentUrl: String,
    addressField: TextFieldValue,
    editing: Boolean,
    isLoading: Boolean,
    showHome: Boolean,
    adGateOn: Boolean,
    adBlockingHere: Boolean,
    blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    menuOpen: Boolean,
    onAddressChange: (TextFieldValue) -> Unit,
    onEditingChange: (Boolean) -> Unit,
    onGo: () -> Unit,
    onReloadOrStop: () -> Unit,
    onHome: () -> Unit,
    onClose: () -> Unit,
    onToggleAdShield: () -> Unit,
    onOpenMenu: () -> Unit,
    menuContent: @Composable () -> Unit,
    private: Boolean = false,
    tabCount: Int? = null,
    onOpenTabs: () -> Unit = {},
) {
    val secure = currentUrl.startsWith("https://")
    val host = remember(currentUrl) {
        runCatching { java.net.URI(currentUrl).host }.getOrNull()?.removePrefix("www.") ?: currentUrl
    }
    // The tap that focuses the field also sends a cursor update for the text it tapped — the site
    // name shown at rest — which overwrote the full URL just put there, all selected. That one
    // update is dropped.
    var justFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showHome) {
            IconButton(onClick = onHome) {
                Icon(Icons.Rounded.Home, contentDescription = stringResource(R.string.nav_home), modifier = Modifier.size(22.dp))
            }
        } else {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close_browser), modifier = Modifier.size(22.dp))
            }
        }
        Surface(
            modifier = Modifier.weight(1f).height(40.dp),
            shape = RoundedCornerShape(22.dp),
            color = if (private) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    when {
                        editing -> Icons.Rounded.Search
                        private -> Icons.Outlined.Incognito
                        secure -> Icons.Rounded.Lock
                        else -> Icons.Rounded.Public
                    },
                    contentDescription = when {
                        editing -> null
                        private -> stringResource(R.string.browser_private_tab)
                        secure -> stringResource(R.string.secure_connection)
                        else -> null
                    },
                    tint = if (!editing && secure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(
                        // At rest just the site; once focused the full URL, all selected.
                        value = if (editing) addressField else TextFieldValue(host),
                        onValueChange = { value ->
                            val staleTap = justFocused && value.text == host && value.text != addressField.text
                            justFocused = false
                            if (editing && !staleTap) onAddressChange(value)
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onGo() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged {
                                if (it.isFocused && !editing) justFocused = true
                                onEditingChange(it.isFocused)
                            }
                            .clearFocusOnKeyboardDismiss(),
                    )
                    if (editing && addressField.text.isEmpty()) {
                        Text(
                            stringResource(R.string.search_or_type_a_link),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (editing) {
                    if (addressField.text.isNotEmpty()) {
                        IconButton(onClick = { onAddressChange(TextFieldValue("")) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear_address), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                } else {
                    IconButton(onClick = onReloadOrStop, modifier = Modifier.size(34.dp)) {
                        Icon(
                            if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                            contentDescription = if (isLoading) stringResource(R.string.stop_loading) else stringResource(R.string.reload),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (adGateOn) {
            IconButton(onClick = onToggleAdShield) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = stringResource(R.string.block_ads_on_this_site),
                        tint = if (adBlockingHere) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    if (adBlockingHere) {
                        AdShieldBadge(blockedCountFlow = blockedCountFlow, modifier = Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        }
        if (tabCount != null) TabCountButton(count = tabCount, private = private, onClick = onOpenTabs)
        Box {
            IconButton(onClick = onOpenMenu, colors = menuButtonColors(menuOpen)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more_options))
            }
            menuContent()
        }
    }
}

@Composable
private fun BrowserOverflowMenu(
    expanded: Boolean,
    isHome: Boolean,
    canGoBack: Boolean,
    canGoForward: Boolean,
    desktopMode: Boolean,
    adGateOn: Boolean,
    adBlockingHere: Boolean,
    blockedCountFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    showMediaMenuItem: Boolean,
    showExtractCookies: Boolean,
    detectedMediaCount: Int,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onShare: () -> Unit,
    onFind: () -> Unit,
    onOpenMediaSheet: () -> Unit,
    onExtractCookies: () -> Unit,
    onToggleDesktop: () -> Unit,
    onToggleAdblock: () -> Unit,
    onCopyLink: () -> Unit,
    onOpenExternal: () -> Unit,
    onOpenSettings: () -> Unit,
    onClearData: () -> Unit,
    onCloseBrowser: () -> Unit,
    // Browsing only (not a sign-in): null hides each.
    bookmarked: Boolean? = null,
    onToggleBookmark: () -> Unit = {},
    onAddToStartPage: (() -> Unit)? = null,
    onNewTab: (() -> Unit)? = null,
    onNewPrivateTab: (() -> Unit)? = null,
    onBookmarks: (() -> Unit)? = null,
    onHistory: (() -> Unit)? = null,
    onSaveForLater: (() -> Unit)? = null,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onNewTab != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_new_tab)) },
                leadingIcon = { Icon(Icons.Outlined.Tab, contentDescription = null) },
                onClick = { onDismiss(); onNewTab() },
            )
        }
        if (onNewPrivateTab != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_new_private_tab)) },
                leadingIcon = { Icon(Icons.Outlined.Incognito, contentDescription = null) },
                onClick = { onDismiss(); onNewPrivateTab() },
            )
        }
        if (onBookmarks != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_bookmarks)) },
                leadingIcon = { Icon(Icons.Outlined.Bookmarks, contentDescription = null) },
                onClick = { onDismiss(); onBookmarks() },
            )
        }
        if (onHistory != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_history)) },
                leadingIcon = { Icon(Icons.Outlined.History, contentDescription = null) },
                onClick = { onDismiss(); onHistory() },
            )
        }
        if (onNewTab != null || onBookmarks != null) HorizontalDivider()
        if (!isHome) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                IconButton(onClick = { onDismiss(); onBack() }, enabled = canGoBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
                IconButton(onClick = { onDismiss(); onForward() }, enabled = canGoForward) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = stringResource(R.string.forward))
                }
                IconButton(onClick = { onDismiss(); onShare() }) {
                    Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share_page))
                }
                IconButton(onClick = { onDismiss(); onFind() }) {
                    Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.find_in_page))
                }
                if (bookmarked != null) {
                    IconButton(onClick = { onDismiss(); onToggleBookmark() }) {
                        Icon(
                            if (bookmarked) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = stringResource(if (bookmarked) R.string.browser_remove_bookmark else R.string.browser_add_bookmark),
                            tint = if (bookmarked) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                        )
                    }
                }
            }
            HorizontalDivider()
            if (showMediaMenuItem) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (detectedMediaCount > 0) {
                                pluralStringResource(R.plurals.media_on_page_found, detectedMediaCount, detectedMediaCount)
                            } else {
                                stringResource(R.string.media_on_this_page)
                            },
                        )
                    },
                    leadingIcon = { Icon(Icons.Outlined.VideoLibrary, contentDescription = null) },
                    onClick = { onDismiss(); onOpenMediaSheet() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.desktop_site)) },
                leadingIcon = { Icon(Icons.Outlined.DesktopWindows, contentDescription = null) },
                trailingIcon = { Checkbox(checked = desktopMode, onCheckedChange = null) },
                modifier = Modifier.semantics {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(desktopMode)
                },
                onClick = { onDismiss(); onToggleDesktop() },
            )
            if (adGateOn) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(stringResource(R.string.block_ads_on_this_site))
                            if (adBlockingHere) {
                                AdBlockMenuBlockedText(blockedCountFlow = blockedCountFlow)
                            }
                        }
                    },
                    leadingIcon = { Icon(Icons.Rounded.Shield, contentDescription = null, tint = if (adBlockingHere) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingIcon = { Checkbox(checked = adBlockingHere, onCheckedChange = null) },
                    modifier = Modifier.semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(adBlockingHere)
                    },
                    onClick = { onDismiss(); onToggleAdblock() },
                )
            }
            if (showExtractCookies) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.extract_cookies)) },
                    leadingIcon = { Icon(Icons.Outlined.Cookie, contentDescription = null) },
                    onClick = { onDismiss(); onExtractCookies() },
                )
            }
            if (onSaveForLater != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.save_for_later)) },
                    leadingIcon = { Icon(Icons.Outlined.SaveClock, contentDescription = null) },
                    onClick = { onDismiss(); onSaveForLater() },
                )
            }
            if (onAddToStartPage != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browser_add_to_start_page)) },
                    leadingIcon = { Icon(Icons.Outlined.AddLink, contentDescription = null) },
                    onClick = { onDismiss(); onAddToStartPage() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.copy_link)) },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                onClick = { onDismiss(); onCopyLink() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.open_in_another_browser)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
                onClick = { onDismiss(); onOpenExternal() },
            )
            HorizontalDivider()
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.browser_settings)) },
            leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
            onClick = { onDismiss(); onOpenSettings() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.clear_browsing_data)) },
            leadingIcon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
            onClick = { onDismiss(); onClearData() },
        )
        if (!isHome) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.close_browser)) },
                leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) },
                onClick = { onDismiss(); onCloseBrowser() },
            )
        }
    }
}

internal data class BrowserQuickSite(
    val name: String,
    val url: String,
    val faviconDomain: String,
    val badgeText: String,
    val accentHex: Long,
)

internal val BROWSER_QUICK_SITES = listOf(
    BrowserQuickSite("Google", "https://www.google.com", "google.com", "G", 0xFF4285F4),
    BrowserQuickSite("YouTube", "https://m.youtube.com", "youtube.com", "YT", 0xFFFF0000),
    BrowserQuickSite("X", "https://x.com", "x.com", "X", 0xFF111317),
    BrowserQuickSite("Instagram", "https://www.instagram.com", "instagram.com", "IG", 0xFFE1306C),
    BrowserQuickSite("TikTok", "https://www.tiktok.com", "tiktok.com", "TT", 0xFF111317),
    BrowserQuickSite("Reddit", "https://www.reddit.com", "reddit.com", "R", 0xFFFF4500),
    BrowserQuickSite("Pixiv", "https://www.pixiv.net", "pixiv.net", "P", 0xFF0096FA),
    BrowserQuickSite("Vimeo", "https://vimeo.com", "vimeo.com", "V", 0xFF1AB7EA),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowserStartPage(
    browsing: Boolean,
    private: Boolean,
    shortcuts: List<BrowserStore.Shortcut>,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenInNewTab: ((String) -> Unit)?,
    onSearchOrUrl: (String) -> Unit,
    onPasteAndGo: () -> Unit,
    onOpenHowTo: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var searchQuery by remember { mutableStateOf("") }
    val history by BrowserStore.history.collectAsState()
    val mostVisited = remember(history, shortcuts) { if (browsing && !private) BrowserStore.mostVisited(limit = 4) else emptyList() }
    // A tile held down: its sheet (open in a new tab, edit, remove). Most visited ones can only be removed.
    var heldShortcut by remember { mutableStateOf<BrowserStore.Shortcut?>(null) }
    var heldVisit by remember { mutableStateOf<BrowserStore.Visit?>(null) }
    var editing by remember { mutableStateOf<BrowserStore.Shortcut?>(null) }
    var adding by remember { mutableStateOf(false) }
    val appIconBitmap = remember(context) {
        runCatching {
            context.packageManager.getApplicationIcon(context.packageName).toBitmap(144, 144).asImageBitmap()
        }.getOrNull()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Spacer(Modifier.height(28.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (appIconBitmap != null) {
                    Image(
                        bitmap = appIconBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.TravelExplore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Text(
                    text = "Comfort",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        // Prominent pill Search / Type URL bar with inline Paste button
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(28.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                shadowElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .height(54.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(start = 18.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = stringResource(R.string.search_or_type_a_link),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    focusManager.clearFocus()
                                    onSearchOrUrl(searchQuery)
                                    searchQuery = ""
                                },
                            ),
                            modifier = Modifier.fillMaxWidth().clearFocusOnKeyboardDismiss(),
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.clear_address),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        IconButton(onClick = onPasteAndGo) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = stringResource(R.string.paste_copied_link),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            // Bookmarks and pages from history that match what's typed.
            if (browsing && searchQuery.isNotBlank()) {
                BrowserSuggestions(
                    query = searchQuery,
                    onPick = { url -> focusManager.clearFocus(); onSearchOrUrl(url); searchQuery = "" },
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(28.dp))
        }

        if (private) {
            item {
                PrivateTabNote(modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp))
                Spacer(Modifier.height(24.dp))
            }
        }

        // The shortcuts, 4 a row: tap to open, hold to edit or remove; the last tile adds one.
        item {
            val tiles: List<BrowserStore.Shortcut?> = remember(shortcuts, browsing) {
                if (!browsing) BROWSER_QUICK_SITES.map { BrowserStore.Shortcut(it.url, it.name) }
                else shortcuts + if (shortcuts.size < BrowserStore.SHORTCUTS_MAX) listOf(null) else emptyList()
            }
            Column(
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                tiles.chunked(4).forEach { rowTiles ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        rowTiles.forEach { shortcut ->
                            if (shortcut == null) {
                                AddShortcutTile(onClick = { adding = true }, modifier = Modifier.weight(1f))
                            } else {
                                ShortcutTile(
                                    url = shortcut.url,
                                    title = shortcut.title,
                                    onClick = { onSearchOrUrl(shortcut.url) },
                                    onLongClick = if (browsing) ({ heldShortcut = shortcut }) else null,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        repeat(4 - rowTiles.size) { Spacer(modifier = Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        if (mostVisited.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.browser_most_visited),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(start = 8.dp, bottom = 12.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    mostVisited.forEach { visit ->
                        ShortcutTile(
                            url = visit.url,
                            title = visit.title.ifBlank { BrowserStore.hostOf(visit.url) },
                            onClick = { onSearchOrUrl(visit.url) },
                            onLongClick = { heldVisit = visit },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(4 - mostVisited.size) { Spacer(modifier = Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        if (browsing) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                ) {
                    StartPagePill(icon = Icons.Outlined.Bookmarks, label = stringResource(R.string.browser_bookmarks), onClick = onOpenBookmarks)
                    StartPagePill(icon = Icons.Outlined.History, label = stringResource(R.string.browser_history), onClick = onOpenHistory)
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        // Subtle "How to download" pill
        item {
            Surface(
                onClick = onOpenHowTo,
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.height(40.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = "How to download",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
    heldShortcut?.let { held ->
        ShortcutActionsSheet(
            title = held.title,
            url = held.url,
            onOpenInNewTab = onOpenInNewTab?.let { open -> { heldShortcut = null; open(held.url) } },
            onEdit = { heldShortcut = null; editing = held },
            onRemove = { heldShortcut = null; BrowserStore.removeShortcut(context, held.url) },
            onDismiss = { heldShortcut = null },
        )
    }
    heldVisit?.let { held ->
        ShortcutActionsSheet(
            title = held.title.ifBlank { BrowserStore.hostOf(held.url) },
            url = held.url,
            onOpenInNewTab = onOpenInNewTab?.let { open -> { heldVisit = null; open(held.url) } },
            onEdit = null,
            onRemove = { heldVisit = null; BrowserStore.removeVisit(context, held.url) },
            removeLabel = stringResource(R.string.browser_remove_from_history),
            onDismiss = { heldVisit = null },
        )
    }
    if (adding || editing != null) {
        val old = editing
        ShortcutEditDialog(
            initialTitle = old?.title.orEmpty(),
            initialUrl = old?.url.orEmpty(),
            adding = old == null,
            onSave = { title, url ->
                if (old == null) BrowserStore.addShortcut(context, url, title)
                else BrowserStore.editShortcut(context, old.url, url, title)
                adding = false; editing = null
            },
            onDismiss = { adding = false; editing = null },
        )
    }
}

@Composable
internal fun FallbackBrandCircle(accent: Color, label: String) {
    Box(
        modifier = Modifier.size(34.dp).clip(CircleShape).background(accent),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontFamily = com.comfort.app.theme.HeaderFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = Color.White,
        )
    }
}

/** The Download button, draggable anywhere over the page so it can be moved off what it covers:
 * let go and it slides to the nearer side, at that height; the place is kept for next time. A
 * tap (no drag) opens the media sheet. Handling tap + drag in one pointerInput avoids gesture
 * competition with a clickable child Surface. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.MovableFab(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val currentOnClick by rememberUpdatedState(onClick)
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.matchParentSize().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        val defaultSize = with(androidx.compose.ui.platform.LocalDensity.current) { 68.dp.toPx() }
        var fabWidth by remember { mutableFloatStateOf(defaultSize) }
        var fabHeight by remember { mutableFloatStateOf(defaultSize) }
        val maxX = (constraints.maxWidth - fabWidth).coerceAtLeast(0f)
        val maxY = (constraints.maxHeight - fabHeight).coerceAtLeast(0f)
        var onLeft by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isBrowserFabOnLeft(context)) }
        var yFraction by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.getBrowserFabY(context)) }
        var x by remember { mutableStateOf(if (onLeft) 0f else maxX) }
        var y by remember { mutableStateOf(yFraction * maxY) }
        var dragging by remember { mutableStateOf(false) }
        val dragScale by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (dragging) 1.08f else 1f,
            animationSpec = tween(120),
            label = "fab_drag_scale",
        )
        val scope = rememberCoroutineScope()
        val fabHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
        var slide by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
        // A new size (rotation, the keyboard, or pill measurement): the same side and the same share of the height.
        LaunchedEffect(maxX, maxY) {
            if (!dragging) {
                slide?.cancel()
                x = if (onLeft) 0f else maxX
                y = yFraction * maxY
            }
        }
        Box(
            Modifier
                .offset { androidx.compose.ui.unit.IntOffset(x.toInt(), y.toInt()) }
                .onSizeChanged { size ->
                    if (size.width > 0) fabWidth = size.width.toFloat()
                    if (size.height > 0) fabHeight = size.height.toFloat()
                }
                .scale(dragScale)
                .pointerInput(maxX, maxY, fabWidth) {
                    fun settle() {
                        dragging = false
                        onLeft = x + fabWidth / 2f < (maxX + fabWidth) / 2f
                        yFraction = if (maxY > 0f) y / maxY else 1f
                        com.comfort.app.data.GalleryDlPreferences.setBrowserFabPlace(context, onLeft, yFraction)
                        val from = x
                        slide = scope.launch {
                            androidx.compose.animation.core.animate(
                                from, if (onLeft) 0f else maxX,
                                animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 500f),
                            ) { value, _ -> x = value }
                            fabHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureEnd)
                        }
                    }
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: continue
                            val pointerId = down.id
                            var moved = false
                            var totalDx = 0f
                            var totalDy = 0f
                            val slop = viewConfiguration.touchSlop
                            down.consume()
                            var completed = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    completed = true
                                    if (moved) {
                                        settle()
                                    } else {
                                        currentOnClick()
                                    }
                                    break
                                }
                                val dx = change.position.x - change.previousPosition.x
                                val dy = change.position.y - change.previousPosition.y
                                totalDx += dx
                                totalDy += dy
                                if (!moved && kotlin.math.hypot(totalDx.toDouble(), totalDy.toDouble()) > slop) {
                                    moved = true
                                    slide?.cancel()
                                    dragging = true
                                    fabHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                }
                                if (moved) {
                                    change.consume()
                                    x = (x + dx).coerceIn(0f, maxX)
                                    y = (y + dy).coerceIn(0f, maxY)
                                }
                            }
                            if (!completed && moved) settle()
                        }
                    }
                },
        ) { content() }
    }
}

@Composable
private fun SnifferPulseRing(color: Color) {
    val pulseTransition = rememberInfiniteTransition(label = "sniffer_pulse")
    val pulseScale = pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.26f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_scale",
    )
    val pulseAlpha = pulseTransition.animateFloat(
        initialValue = 0.38f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_alpha",
    )
    Box(
        modifier = Modifier
            .size(56.dp)
            .graphicsLayer {
                val s = pulseScale.value
                scaleX = s
                scaleY = s
                alpha = pulseAlpha.value
            }
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
private fun SnifferFloatingActionButton(
    detectedCount: Int,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val hasStreams = detectedCount > 0
    val contentDesc = if (hasStreams) {
        pluralStringResource(R.plurals.media_on_page_found, detectedCount, detectedCount)
    } else {
        stringResource(R.string.media_on_this_page)
    }

    Box(
        modifier = modifier.size(68.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (hasStreams && active) {
            SnifferPulseRing(color = MaterialTheme.colorScheme.primary)
        }

        Surface(
            shape = CircleShape,
            color = if (hasStreams) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = if (hasStreams) 8.dp else 4.dp,
            border = if (hasStreams) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = contentDesc,
                    tint = if (hasStreams) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        if (hasStreams) {
            Surface(
                color = MaterialTheme.colorScheme.onSurface,
                shape = CircleShape,
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.surface),
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp),
            ) {
                Text(
                    text = detectedCount.coerceAtMost(99).toString(),
                    fontFamily = com.comfort.app.theme.HeaderFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserHowToSheet(onDismiss: () -> Unit) {
    AppBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "How to download",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            HowToStepRow("1", "Search or browse any site, or paste a link in the bar above.")
            HowToStepRow("2", "Start playing the video or open the media so Comfort can detect it.")
            HowToStepRow("3", "Tap the pulsing Download button at the bottom right to queue it.")
        }
    }
}

@Composable
private fun HowToStepRow(number: String, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number,
                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
        )
    }
}

@Composable
private fun FindInPageBar(
    query: String,
    active: Int,
    total: Int,
    onQueryChange: (String) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onClose: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.close_find))
        }
        Surface(
            modifier = Modifier.weight(1f).height(48.dp),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(start = 16.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onNext() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                    if (query.isEmpty()) {
                        Text(stringResource(R.string.find_in_page), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (query.isNotEmpty()) {
                    val matchesDescription = if (total == 0) stringResource(R.string.no_matches_found) else stringResource(R.string.x_of_x_matches, active, total)
                    Text(
                        "$active/$total",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            contentDescription = matchesDescription
                        },
                    )
                }
            }
        }
        IconButton(onClick = onPrevious, enabled = total > 0) {
            Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = stringResource(R.string.previous_match))
        }
        IconButton(onClick = onNext, enabled = total > 0) {
            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = stringResource(R.string.next_match))
        }
    }
}

@Composable
private fun PageError(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Outlined.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.couldn_t_open_this_page), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = onRetry) {
            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.search_retry))
        }
    }
}

/** Links that aren't web pages. An intent:// link loads its web fallback when it has one (the
 * page's own "open in the app" redirect otherwise blanks the browser), unless an iframe sent it
 * without a tap; mailto:, tel:, market: and
 * the like open in their app, but only from a tap — a page can't send you off to an app by itself.
 * Web links stay in the browser. */
private fun handleNonWebLink(context: Context, view: WebView, request: WebResourceRequest): Boolean {
    val uri = request.url
    return when (uri.scheme?.lowercase()) {
        "http", "https", "about", "data", "blob", "javascript" -> false
        "intent" -> {
            // The page itself, or a tap: an iframe's own intent:// (this is called for frames too)
            // loaded its fallback over the whole page — an ad sending the browser elsewhere.
            if (!request.isForMainFrame && !request.hasGesture()) return true
            val fallback = runCatching { Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME) }
                .getOrNull()?.getStringExtra("browser_fallback_url")
            if (fallback != null && (fallback.startsWith("https://") || fallback.startsWith("http://"))) view.loadUrl(fallback)
            true
        }
        else -> {
            if (request.hasGesture()) {
                com.comfort.app.util.ExternalLinks.open(context, uri)
            }
            true
        }
    }
}

private fun sharePage(context: Context, url: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, com.comfort.app.data.LinkCleaner.cleanIfOn(context, url))
        if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
    }
    runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun openExternally(context: Context, url: String) {
    com.comfort.app.util.ExternalLinks.open(context, url)
}

/** Whatever's typed in the address bar as a URL to load: a bare domain gets "https://", anything
 * else (no dot, a space, ...) is a search. */
private fun normalizeBrowserAddress(
    input: String,
    searchEngine: com.comfort.app.data.GalleryDlPreferences.BrowserSearchEngine = com.comfort.app.data.GalleryDlPreferences.BrowserSearchEngine.GOOGLE,
): String {
    val trimmed = input.trim()
    return when {
        trimmed.isBlank() -> searchEngine.homeUrl
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
        !trimmed.contains(' ') && trimmed.contains('.') && !trimmed.contains("://") -> "https://$trimmed"
        else -> searchEngine.searchUrl(trimmed)
    }
}

/** The in-app browser's own data: its back and forward history, cache, sites' stored data, form
 * entries and saved HTTP logins, and its sign-ins (the WebView's cookies). The cookies saved for
 * downloads (Settings › Cookies & Login, a file of their own) aren't touched. */
internal fun clearBrowsingData(context: Context, webView: WebView?) {
    // The browser's own history list too (bookmarks and start page stay).
    BrowserStore.clearHistory(context)
    webView?.clearHistory()
    webView?.clearCache(true)
    webView?.clearFormData()
    runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
    runCatching {
        android.webkit.WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
    }
    runCatching {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}

/** Run before every page: with the desktop User-Agent on (no "Android"/"Mobile" in it), a page's
 * viewport tag becomes a desktop's width, as Chrome's Desktop site does; loadWithOverviewMode then
 * fits it to the screen. A mobile User-Agent leaves pages alone.
 *
 * 800 wide, not 1024: fitted to a phone, 1024 showed pages at 40 %, too small to read (reported,
 * on Instagram); 800 is about half size and still a desktop's layout (Instagram's goes to its
 * phone one under 768). A wider screen (the phone sideways, a tablet) gets its own width.
 * Settings › Browser › Desktop site size changes the 800 ([sizePercent], see
 * GalleryDlPreferences.browserDesktopWidth): narrower shows pages bigger. */
private fun desktopViewportScript(sizePercent: Int): String = DESKTOP_VIEWPORT_SCRIPT
    .replace("DESKTOP_WIDTH", com.comfort.app.data.GalleryDlPreferences.browserDesktopWidth(sizePercent).toString())

private const val DESKTOP_VIEWPORT_SCRIPT = """
(function () {
  if (/Android|Mobile/i.test(navigator.userAgent)) return;
  var WIDTH = 'width=' + Math.max(DESKTOP_WIDTH, Math.round(screen.width || 0));
  function fix(m) {
    if (m && m.tagName === 'META' && (m.getAttribute('name') || '').toLowerCase() === 'viewport' &&
        m.getAttribute('content') !== WIDTH) m.setAttribute('content', WIDTH);
  }
  new MutationObserver(function (records) {
    records.forEach(function (r) {
      if (r.type === 'attributes') fix(r.target);
      r.addedNodes && r.addedNodes.forEach(fix);
    });
  }).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['content', 'name'] });
  document.querySelectorAll('meta').forEach(fix);
})();
"""

/** "Block ads" for one browser: which page is open, the sites it's off for, and how many requests
 * this page has had refused. Asked from WebView's request threads, so its fields are volatile. */
private class AdGate(@Volatile var on: Boolean) {
    @Volatile private var cachedPageAllowed: Boolean = false
    @Volatile var pageHost: String? = null
        set(value) {
            field = value
            recomputeAllowed()
        }
    @Volatile var allowed: Set<String> = emptySet()
        set(value) {
            field = value
            recomputeAllowed()
        }
    val blocked = java.util.concurrent.atomic.AtomicInteger()
    val blockedCount = kotlinx.coroutines.flow.MutableStateFlow(0)

    private fun recomputeAllowed() {
        val host = pageHost?.lowercase()?.removePrefix("www.")
        val allowSet = allowed
        cachedPageAllowed = host != null && allowSet.any { host == it || host.endsWith(".$it") }
    }

    fun newPage(url: String?) {
        blocked.set(0)
        blockedCount.value = 0
        pageHost = url?.let { runCatching { Uri.parse(it).host }.getOrNull() }
    }

    /** Whether the open page's site (or a site it's under) is one the blocker is off for. */
    fun pageAllowed(): Boolean = cachedPageAllowed

    /** An empty answer for an ad or tracker request; null lets it through. The page itself is
     * never blocked: a link the user opened loads, whatever its domain. */
    fun block(request: WebResourceRequest): android.webkit.WebResourceResponse? {
        if (!on || request.isForMainFrame || cachedPageAllowed) return null
        if (!com.comfort.app.data.AdBlockList.isBlocked(request.url.host)) return null
        blockedCount.value = blocked.incrementAndGet()
        return android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 200, "OK", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)),
        )
    }
}

private data class BrowserLongPressHit(
    val mediaKind: String, // "image", "video", or ""
    val mediaSrc: String,
    val poster: String,
    val linkHref: String,
    val label: String,
)

private class BrowserHitBridge(
    private val nonce: String,
    private val onHitCallback: (BrowserLongPressHit) -> Unit,
) {
    @android.webkit.JavascriptInterface
    fun onHit(json: String) {
        if (json.length > 16_384) return
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return
        if (o.optString("n") != nonce) return
        val mediaKind = o.optString("mediaKind").takeIf { it == "image" || it == "video" }.orEmpty()
        val mediaSrc = o.optString("mediaSrc").trim().take(2048)
        val poster = o.optString("poster").trim().take(2048)
        val linkHref = o.optString("linkHref").trim().take(2048)
        val label = o.optString("label").trim().take(120)
        if (mediaSrc.isEmpty() && poster.isEmpty() && linkHref.isEmpty()) return
        onHitCallback(BrowserLongPressHit(mediaKind, mediaSrc, poster, linkHref, label))
    }
}

// Long-press hit-test script (adapted from Maglev's mediaHitScript, GPL-3.0):
// Detects images, videos (including behind transparent overlays via elementsFromPoint), and links.
// Calls preventDefault() on contextmenu ONLY when media or a link is hit so plain text selection stays intact.
private fun buildLongPressHitScript(nonce: String): String = """
(function () {
  try {
    if (window.__comfortHit) return;
    Object.defineProperty(window, '__comfortHit', { value: 1, enumerable: false });
    var N = "$nonce";
    var lastAt = 0, timer = 0, sx = 0, sy = 0;
    var LAZY = ['data-src', 'data-original', 'data-lazy-src', 'data-lazy', 'data-url'];
    function s(v) { return typeof v === 'string' ? v.trim() : ''; }
    function abs(u) { try { return new URL(u, document.baseURI).href; } catch (e) { return s(u); } }
    function largest(set) {
      var best = '', bv = -1;
      s(set).split(',').forEach(function (part) {
        var a = part.trim().split(/\s+/);
        if (!a[0]) return;
        var d = a[1] || '', v = parseFloat(d) || 1;
        if (d.charAt(d.length - 1) === 'x') v = v * 1000;
        if (v >= bv) { bv = v; best = a[0]; }
      });
      return best;
    }
    function imgSrc(img) {
      var u = largest(img.getAttribute('srcset')) || s(img.currentSrc) || s(img.getAttribute('src'));
      if (!u || /^data:/i.test(u)) {
        for (var i = 0; i < LAZY.length; i++) { var l = s(img.getAttribute(LAZY[i])); if (l) { u = l; break; } }
      }
      if (!u) {
        var pic = img.parentNode;
        if (pic && pic.tagName === 'PICTURE') {
          var srcs = pic.querySelectorAll('source[srcset]');
          for (var j = 0; j < srcs.length && !u; j++) u = largest(srcs[j].getAttribute('srcset'));
        }
      }
      return u ? abs(u) : '';
    }
    function vidSrc(v) {
      var u = s(v.currentSrc) || s(v.getAttribute('src'));
      if (!u) { var src = v.querySelector('source[src]'); if (src) u = s(src.getAttribute('src')); }
      return u ? abs(u) : '';
    }
    function mediaOf(el) {
      if (!el || el.nodeType !== 1) return null;
      var m = el.closest ? el.closest('img,video,picture,source') : null;
      if (!m) return null;
      if (m.tagName === 'PICTURE') m = m.querySelector('img') || m;
      else if (m.tagName === 'SOURCE') m = m.closest('video') || (m.parentNode && m.parentNode.querySelector('img')) || m;
      return m && (m.tagName === 'IMG' || m.tagName === 'VIDEO') ? m : null;
    }
    function hitFor(t, x, y) {
      try {
        var m = mediaOf(t);
        if (!m && document.elementsFromPoint && typeof x === 'number') {
          var stack = document.elementsFromPoint(x, y) || [];
          for (var i = 0; i < stack.length && i < 8; i++) { m = mediaOf(stack[i]); if (m) break; }
        }
        var link = (t && t.closest ? t.closest('a[href]') : null) || (m && m.closest ? m.closest('a[href]') : null);
        var href = link ? abs(s(link.getAttribute('href'))) : '';
        if (!/^https?:/i.test(href)) href = '';
        var mediaKind = '', mediaSrc = '', poster = '', label = '';
        if (m) {
          if (m.tagName === 'VIDEO') {
            mediaKind = 'video';
            mediaSrc = vidSrc(m);
            var p = s(m.getAttribute('poster'));
            if (p) poster = abs(p);
            label = s(m.getAttribute('aria-label')) || s(m.title);
          } else {
            mediaKind = 'image';
            mediaSrc = imgSrc(m);
            label = s(m.getAttribute('alt')) || s(m.title);
          }
        }
        if (!label && link) label = s(link.innerText || link.textContent || link.title).replace(/\s+/g, ' ');
        if (!mediaSrc && !poster && !href) return null;
        return { n: N, mediaKind: mediaKind, mediaSrc: mediaSrc, poster: poster, linkHref: href, label: label.slice(0, 120) };
      } catch (e) { return null; }
    }
    function send(o) {
      var now = Date.now();
      if (now - lastAt < 800) return;
      lastAt = now;
      try { if (window.ComfortHit && window.ComfortHit.onHit) window.ComfortHit.onHit(JSON.stringify(o)); } catch (e) {}
    }
    function clearT() { if (timer) { clearTimeout(timer); timer = 0; } }
    document.addEventListener('contextmenu', function (e) {
      try {
        var o = hitFor(e.target, e.clientX, e.clientY);
        if (!o) return;
        e.preventDefault();
        send(o);
      } catch (x) {}
    }, true);
    document.addEventListener('touchstart', function (e) {
      try {
        clearT();
        if (!e.touches || e.touches.length !== 1) return;
        var t = e.touches[0];
        sx = t.clientX; sy = t.clientY;
        var o = hitFor(e.target, sx, sy);
        if (!o) return;
        timer = setTimeout(function () { timer = 0; send(o); }, 550);
      } catch (x) {}
    }, { capture: true, passive: true });
    document.addEventListener('touchmove', function (e) {
      try {
        var t = e.touches && e.touches[0];
        if (t && (Math.abs(t.clientX - sx) > 10 || Math.abs(t.clientY - sy) > 10)) clearT();
      } catch (x) {}
    }, { capture: true, passive: true });
    document.addEventListener('touchend', clearT, { capture: true, passive: true });
    document.addEventListener('touchcancel', clearT, { capture: true, passive: true });
  } catch (e) {}
})();
""".trimIndent()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserLongPressSheet(
    hit: BrowserLongPressHit,
    pageUrl: String,
    userAgent: String,
    private: Boolean,
    onOpenLink: (String) -> Unit,
    onDownloadMedia: (url: String, isVideo: Boolean) -> Unit,
    onDownloadLink: (String) -> Unit,
    onViewPageMedia: () -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onOpenExternal: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenInNewTab: ((String) -> Unit)? = null,
    onOpenInPrivateTab: ((String) -> Unit)? = null,
    onSaveForLater: ((String) -> Unit)? = null,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(hit) {
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
    }
    val hasHttpMedia = hit.mediaSrc.startsWith("http://") || hit.mediaSrc.startsWith("https://")
    val isVideo = hit.mediaKind == "video"
    val previewImage = when {
        hit.mediaKind == "image" && hasHttpMedia -> hit.mediaSrc
        hit.poster.startsWith("http") -> hit.poster
        else -> null
    }
    // Fetched as the page fetched it: many image hosts refuse the image loader's own OkHttp user
    // agent (Wikimedia answers 403), or want the page as Referer, or the site's cookies.
    val context = androidx.compose.ui.platform.LocalContext.current
    val previewRequest = remember(previewImage, pageUrl, userAgent) {
        previewImage?.let { url ->
            coil.request.ImageRequest.Builder(context)
                .data(url)
                .apply {
                    if (userAgent.isNotBlank()) addHeader("User-Agent", userAgent)
                    if (pageUrl.startsWith("http")) addHeader("Referer", pageUrl)
                    runCatching { PrivateBrowsing.cookies(private)?.getCookie(url) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }?.let { addHeader("Cookie", it) }
                }
                .crossfade(true)
                .build()
        }
    }
    val primaryUrl = hit.linkHref.ifBlank { hit.mediaSrc.ifBlank { hit.poster } }
    val host = remember(primaryUrl) {
        runCatching { java.net.URI(primaryUrl).host }.getOrNull()?.removePrefix("www.").orEmpty()
    }
    val headerTitle = hit.label.ifBlank {
        when {
            isVideo -> stringResource(R.string.video)
            hit.mediaKind == "image" -> stringResource(R.string.picture)
            else -> host.ifBlank { stringResource(R.string.link) }
        }
    }

    AppBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            // Header with thumbnail or link badge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val badge: @Composable () -> Unit = {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when {
                                isVideo -> Icons.Outlined.Movie
                                hit.mediaKind == "image" -> Icons.Outlined.Image
                                else -> Icons.Rounded.Link
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                if (previewRequest != null) {
                    // The icon until the picture arrives, and in its place if it can't be fetched,
                    // never an empty square.
                    SubcomposeAsyncImage(
                        model = previewRequest,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        loading = { badge() },
                        error = { badge() },
                    )
                } else {
                    badge()
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headerTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (primaryUrl.isNotBlank()) {
                        Text(
                            text = primaryUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            if (hasHttpMedia) {
                LongPressActionRow(
                    icon = Icons.Outlined.Download,
                    label = stringResource(if (isVideo) R.string.browser_download_video else R.string.browser_download_image),
                    accent = true,
                    onClick = { onDownloadMedia(hit.mediaSrc, isVideo) },
                )
            } else if (isVideo) {
                LongPressActionRow(
                    icon = Icons.Outlined.VideoLibrary,
                    label = stringResource(R.string.media_on_this_page),
                    accent = true,
                    onClick = onViewPageMedia,
                )
            }

            if (hit.linkHref.isNotBlank()) {
                LongPressActionRow(
                    icon = Icons.AutoMirrored.Outlined.OpenInNew,
                    label = stringResource(R.string.open_link),
                    onClick = { onOpenLink(hit.linkHref) },
                )
                if (onOpenInNewTab != null) {
                    LongPressActionRow(
                        icon = Icons.Outlined.Tab,
                        label = stringResource(R.string.browser_open_in_new_tab),
                        onClick = { onOpenInNewTab(hit.linkHref) },
                    )
                }
                if (onOpenInPrivateTab != null) {
                    LongPressActionRow(
                        icon = Icons.Outlined.Incognito,
                        label = stringResource(R.string.browser_open_in_private_tab),
                        onClick = { onOpenInPrivateTab(hit.linkHref) },
                    )
                }
                LongPressActionRow(
                    icon = Icons.Outlined.Download,
                    label = stringResource(R.string.browser_download_link),
                    accent = !hasHttpMedia && !isVideo,
                    onClick = { onDownloadLink(hit.linkHref) },
                )
                if (onSaveForLater != null && hit.linkHref.startsWith("http")) {
                    LongPressActionRow(
                        icon = Icons.Outlined.SaveClock,
                        label = stringResource(R.string.save_for_later),
                        onClick = { onSaveForLater(hit.linkHref) },
                    )
                }
            }

            if (hasHttpMedia) {
                LongPressActionRow(
                    icon = Icons.Outlined.ContentCopy,
                    label = stringResource(if (isVideo) R.string.browser_copy_video_link else R.string.browser_copy_image_link),
                    onClick = { onCopy(hit.mediaSrc) },
                )
            }

            if (hit.linkHref.isNotBlank() && hit.linkHref != hit.mediaSrc) {
                LongPressActionRow(
                    icon = Icons.Outlined.ContentCopy,
                    label = stringResource(R.string.copy_link),
                    onClick = { onCopy(hit.linkHref) },
                )
            }

            if (primaryUrl.startsWith("http")) {
                LongPressActionRow(
                    icon = Icons.Outlined.Share,
                    label = stringResource(R.string.share_page),
                    onClick = { onShare(primaryUrl) },
                )
                LongPressActionRow(
                    icon = Icons.Outlined.Public,
                    label = stringResource(R.string.open_in_another_browser),
                    onClick = { onOpenExternal(primaryUrl) },
                )
            }
        }
    }
}

@Composable
private fun LongPressActionRow(
    icon: ImageVector,
    label: String,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = tint,
        )
    }
}
