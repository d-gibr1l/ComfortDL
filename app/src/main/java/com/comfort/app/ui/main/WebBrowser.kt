package com.comfort.app.ui.main

// Browser chrome, Start Page, and pulsing media FAB layout adapted from KesTrel
// (https://github.com/littlefisheats/KesTrel, MIT License) to Comfort's Material 3 theme.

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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.comfort.app.R
import com.comfort.app.data.BrowserStore
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.ui.icons.rounded.*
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
    var snifferScript by remember { mutableStateOf<androidx.webkit.ScriptHandler?>(null) }
    var snifferAttachedView by remember { mutableStateOf<WebView?>(null) }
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
    val currentActive by rememberUpdatedState(active)
    val popupStack = remember { mutableStateListOf<BrowserPopupState>() }
    var nextPopupId by remember { mutableLongStateOf(1L) }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    // The media this page loads (MediaSniffer), listed from the ⋮ menu.
    // The tab's cookies for the sniffer, which asks on WebView's own threads: fetched here, on the
    // main thread (WebView's profiles are only to be asked there: asked on another, it quietly
    // gave none), again as the tab turns private and as the private profile is attached or wiped.
    val tabCookies = remember { java.util.concurrent.atomic.AtomicReference<CookieManager?>(null) }
    val profileChanges by PrivateBrowsing.changes.collectAsState()
    LaunchedEffect(private, profileChanges) { tabCookies.set(PrivateBrowsing.cookies(private)) }
    val sniffer: com.comfort.app.util.MediaSniffer = remember {
        com.comfort.app.util.MediaSniffer(
            com.comfort.app.util.MseRecorder(java.io.File(context.cacheDir, "browser-recording/${java.util.UUID.randomUUID()}")),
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

    fun closePopup(popup: BrowserPopupState, immediate: Boolean = false) {
        if (!popupStack.remove(popup)) return
        if (immediate) popup.destroy() else mainHandler.post { popup.destroy() }
    }

    fun closeAllPopups() {
        val open = popupStack.toList()
        popupStack.clear()
        open.forEach { it.destroy() }
    }

    fun goHome() {
        closeFind()
        exitFullScreen()
        closeAllPopups()
        webView?.apply {
            stopLoading()
            (parent as? ViewGroup)?.removeView(this)
            destroy()
        }
        webView = null
        desktopScript = null
        snifferScript = null
        snifferAttachedView = null
        tab?.thumbnail = null
        isHome = true
        isLoading = false
        loadError = null
        canGoBack = false
        canGoForward = false
        currentUrl = ""
        pageTitle = ""
        sniffer.recorder.cancel()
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
            if (mediaSnifferOn) {
                val skipBgInstagram = !private && com.comfort.app.util.ServiceWorkerRequests.hasWatchers && run {
                    val reqHost = request.url.host?.lowercase().orEmpty()
                    val isIgReq = reqHost == "instagram.com" || reqHost.endsWith(".instagram.com") ||
                        reqHost.endsWith(".cdninstagram.com") || reqHost.endsWith(".fbcdn.net")
                    val pageHost = adGate.pageHost?.lowercase().orEmpty()
                    val onIgPage = pageHost == "instagram.com" || pageHost.endsWith(".instagram.com") ||
                        pageHost == "facebook.com" || pageHost.endsWith(".facebook.com")
                    isIgReq && !onIgPage
                }
                if (!skipBgInstagram) sniffer.onRequest(request.url.toString(), request.requestHeaders.orEmpty())
            }
            null
        }
        if (!activeInFront) {
            onDispose { }
        } else if (private) {
            // Identity-checked dispatcher so switching between private tabs never clears the new tab's handler.
            com.comfort.app.util.PrivateServiceWorkerRequests.setHandler(PrivateBrowsing.serviceWorkers(), handle)
            onDispose { com.comfort.app.util.PrivateServiceWorkerRequests.clearHandler(handle) }
        } else {
            // Shared with the Instagram extractor's (ServiceWorkerRequests).
            com.comfort.app.util.ServiceWorkerRequests.setHandler(handle)
            onDispose { com.comfort.app.util.ServiceWorkerRequests.clearHandler(handle) }
        }
    }
    // A tab behind another (or when the app is backgrounded) stops its videos and timers, and picks up again when it's back.
    LaunchedEffect(activeInFront, webView, popupStack.size) {
        webView?.let { if (activeInFront) it.onResume() else it.onPause() }
        popupStack.forEach { popup -> if (activeInFront) popup.webView.onResume() else popup.webView.onPause() }
        if (!activeInFront) menuOpen = false
    }
    LaunchedEffect(currentUrl, pageTitle, isHome) {
        tab?.url = if (isHome) "" else currentUrl
        tab?.title = if (isHome) "" else pageTitle
    }
    // What the tab switcher shows for this tab: the page as it was last on screen (never for private tabs).
    DisposableEffect(tab, webView, private) {
        if (private) tab?.thumbnail = null
        tab?.capture = if (private) null else ({ webView?.let { captureThumbnail(it) } })
        onDispose { tab?.capture = null }
    }
    DisposableEffect(Unit) {
        onDispose {
            sniffer.recorder.cancel()
            sniffer.close()
            exitFullScreen()
            closeAllPopups()
            val clearOnExit = com.comfort.app.data.GalleryDlPreferences.isBrowserClearOnExit(context)
            webView?.apply {
                stopLoading()
                if (clearOnExit) {
                    clearHistory()
                    clearCache(true)
                    clearFormData()
                }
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
            view.settings.setSupportMultipleWindows(true)
            PrivateBrowsing.cookies(private)?.setAcceptThirdPartyCookies(view, !blockThirdPartyCookies)
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.ALGORITHMIC_DARKENING)) {
                runCatching {
                    androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(
                        view.settings, forceDark && !isLightSurface,
                    )
                }
            }
        }

        fun attachDownloadListener(view: WebView, pageUrlProvider: () -> String, pageTitleProvider: () -> String) {
            view.setDownloadListener { downloadUrl, userAgent, contentDisposition, mimetype, _ ->
                val parsed = runCatching { Uri.parse(downloadUrl) }.getOrNull()
                val scheme = parsed?.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return@setDownloadListener
                val guessed = runCatching { android.webkit.URLUtil.guessFileName(downloadUrl, contentDisposition, mimetype) }
                    .getOrNull()?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                val title = guessed ?: pageTitleProvider().ifBlank { parsed.lastPathSegment ?: downloadUrl }
                val kind = when {
                    mimetype?.startsWith("video/", ignoreCase = true) == true -> com.comfort.app.util.MediaSniffer.Kind.VIDEO
                    mimetype?.startsWith("audio/", ignoreCase = true) == true -> com.comfort.app.util.MediaSniffer.Kind.AUDIO
                    mimetype?.startsWith("image/", ignoreCase = true) == true -> com.comfort.app.util.MediaSniffer.Kind.IMAGE
                    else -> com.comfort.app.util.MediaSniffer.Kind.VIDEO
                }
                val caught = com.comfort.app.util.MediaSniffer.Caught(url = downloadUrl, kind = kind)
                val isPrivateTab = private
                val cm = PrivateBrowsing.cookies(isPrivateTab)
                val refPage = pageUrlProvider()
                scope.launch {
                    queueCaught(context, caught, refPage, title, userAgent.orEmpty(), cm, privateSession = isPrivateTab)
                    Toast.makeText(context, context.getString(R.string.added_to_queue), Toast.LENGTH_SHORT).show()
                }
            }
        }

        fun openPopup(originView: WebView, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
            val transport = resultMsg?.obj as? WebView.WebViewTransport
            if (!shouldAllowPopupWindow(currentActive, blockPopups, isUserGesture, popupStack.size, transport != null)) {
                return false
            }
            val popupView = WebView(originView.context)
            if (private && !PrivateBrowsing.attach(popupView)) {
                popupView.destroy()
                return false
            }
            val popupState = BrowserPopupState(nextPopupId++, popupView)
            popupView.apply {
                com.comfort.app.util.DesktopIdentity.hideAppName(settings)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                @Suppress("DEPRECATION")
                settings.allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                settings.allowUniversalAccessFromFileURLs = false
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                applyDesktopMode(this, desktopMode)
                applyLiveWebSettings(this)
                attachDownloadListener(this, { popupState.url.ifBlank { currentUrl } }, { popupState.title.ifBlank { pageTitle } })
                if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    runCatching {
                        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(this, desktopViewportScript(desktopSize), setOf("*"))
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView, newProgress: Int) {
                        popupState.progressState.floatValue = newProgress / 100f
                    }

                    override fun onReceivedTitle(view: WebView, title: String?) {
                        popupState.title = title.orEmpty()
                    }

                    override fun onCreateWindow(
                        view: WebView,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: android.os.Message?,
                    ): Boolean = openPopup(view, isUserGesture, resultMsg)

                    override fun onCloseWindow(window: WebView) {
                        closePopup(popupState)
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (shouldBlockPopupNavigation(blockPopups, request.hasGesture(), request.url.host)) {
                            if (popupState.url.isBlank()) closePopup(popupState)
                            return true
                        }
                        return handleNonWebLink(view.context, view, request)
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                        adGate.block(request)?.let { return it }
                        return null
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        popupState.isLoading = true
                        popupState.loadError = null
                        if (url != null) popupState.url = url
                        popupState.canGoBack = view.canGoBack()
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        popupState.isLoading = false
                        if (url != null) popupState.url = url
                        popupState.canGoBack = view.canGoBack()
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        if (url != null) popupState.url = url
                        popupState.canGoBack = view.canGoBack()
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) {
                            popupState.loadError = error.description?.toString()?.ifBlank { null }
                                ?: context.getString(R.string.the_page_didn_t_load)
                        }
                    }
                }
            }
            transport!!.webView = popupView
            resultMsg!!.sendToTarget()
            popupStack.add(popupState)
            return true
        }

        fun syncMediaSniffer(view: WebView, enabled: Boolean) {
            if (enabled && snifferAttachedView !== view) {
                snifferScript = attachMediaSniffer(view, sniffer)
                snifferAttachedView = view
            } else if (!enabled && snifferAttachedView === view) {
                view.removeJavascriptInterface(com.comfort.app.util.MediaSniffer.JS_NAME)
                snifferScript?.remove()
                snifferScript = null
                sniffer.reset(currentUrl)
                snifferAttachedView = null
            }
        }

        fun reloadBrowserSettings() {
            searchEngine = com.comfort.app.data.GalleryDlPreferences.getBrowserSearchEngine(context)
            startMode = com.comfort.app.data.GalleryDlPreferences.getBrowserStartMode(context)
            fabMode = com.comfort.app.data.GalleryDlPreferences.getBrowserFabMode(context)
            val newMediaSnifferOn = com.comfort.app.data.GalleryDlPreferences.isBrowserMediaSniffer(context)
            if (newMediaSnifferOn != mediaSnifferOn) {
                mediaSnifferOn = newMediaSnifferOn
                webView?.let { view ->
                    syncMediaSniffer(view, mediaSnifferOn)
                    if (!isHome) view.reload()
                }
            }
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
            popupStack.forEach { applyLiveWebSettings(it.webView) }
        }

        // Predictive back from an active webpage back to the Start Page (when opened to Start Page
        // and WebView history is at the root).
        val pageBack = rememberBackRevealState(
            enabled = active && !isHome && !canGoBack && startUrl.isBlank() && !settingsOpen && fullScreenView == null && !findOpen && popupStack.isEmpty(),
        ) {
            goHome()
        }

        // In-page back actions (fullscreen video, popup window, find bar, WebView history) take priority over pageBack.
        BackHandler(enabled = active && !settingsOpen && (fullScreenView != null || popupStack.isNotEmpty() || findOpen || canGoBack)) {
            when {
                fullScreenView != null -> exitFullScreen()
                popupStack.isNotEmpty() -> {
                    val top = popupStack.last()
                    if (top.webView.canGoBack()) top.webView.goBack() else closePopup(top)
                }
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
                            Box(modifier = Modifier.fillMaxSize()) {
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
                                    // moved to another profile before it's used for anything. Fail closed
                                    // so a private tab never silently loads on the normal profile.
                                    val isolated = !private || PrivateBrowsing.attach(this)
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
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    @Suppress("DEPRECATION")
                                    settings.allowFileAccessFromFileURLs = false
                                    @Suppress("DEPRECATION")
                                    settings.allowUniversalAccessFromFileURLs = false
                                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    applyDesktopMode(this, desktopMode)
                                    applyLiveWebSettings(this)
                                    attachDownloadListener(this, { currentUrl }, { pageTitle })
                                    syncMediaSniffer(this, mediaSnifferOn)
                                    addJavascriptInterface(hitBridge, "ComfortHit")
                                    // In every frame (embedded players are iframes) and before the page's
                                    // own code, so its fetch/XHR and MediaSource are wrapped first.
                                    // Otherwise it's run after each load (onPageFinished), main frame only.
                                    if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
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

                                        override fun onCreateWindow(
                                            view: WebView,
                                            isDialog: Boolean,
                                            isUserGesture: Boolean,
                                            resultMsg: android.os.Message?,
                                        ): Boolean = openPopup(view, isUserGesture, resultMsg)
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
                                            sniffer.reset(url)
                                            adGate.newPage(url)
                                            if (url != null) currentUrl = url
                                            canGoBack = view.canGoBack()
                                            canGoForward = view.canGoForward()
                                        }

                                        override fun onPageFinished(view: WebView, url: String?) {
                                            isLoading = false
                                            if (mediaSnifferOn) view.evaluateJavascript(sniffer.pageScript, null)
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
                                    if (isolated) {
                                        loadUrl(normalizeBrowserAddress(currentUrl, searchEngine))
                                    } else {
                                        isLoading = false
                                        loadError = context.getString(R.string.the_page_didn_t_load)
                                    }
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
                        private = private,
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
                            val isPrivateTab = private
                            scope.launch {
                                queueCaught(context, item, page, title, userAgent, PrivateBrowsing.cookies(isPrivateTab), quality, privateSession = isPrivateTab)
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
                            popupStack.forEachIndexed { index, popup ->
                                key(popup.id) {
                                    BrowserPopupLayer(
                                        popup = popup,
                                        private = private,
                                        visible = index == popupStack.lastIndex,
                                        zIndex = 3f + index,
                                        onClose = { closePopup(popup) },
                                        onBack = { popup.webView.goBack() },
                                        onReloadOrStop = {
                                            if (popup.isLoading) popup.webView.stopLoading()
                                            else {
                                                popup.loadError = null
                                                popup.webView.reload()
                                            }
                                        },
                                    )
                                }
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
                val isPrivateTab = private
                scope.launch {
                    queueCaught(context, caught, page, title, userAgent, PrivateBrowsing.cookies(isPrivateTab), privateSession = isPrivateTab)
                    Toast.makeText(context, context.getString(R.string.added_to_queue), Toast.LENGTH_SHORT).show()
                }
            },
            onDownloadLink = { link ->
                longPressHit = null
                val isPrivateTab = private
                val cm = if (isPrivateTab) PrivateBrowsing.cookies(true) else null
                scope.launch {
                    if (isPrivateTab) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                val cleaned = com.comfort.app.data.LinkCleaner.cleanIfOn(context, link.trim())
                                val host = Uri.parse(link).host
                                val cookies = if (host != null) {
                                    cm?.getCookie(link)?.takeIf { it.isNotBlank() }?.let { mapOf(host to it) }.orEmpty()
                                } else emptyMap()
                                com.comfort.app.data.BrowserCookies.save(context, cleaned, cookies, privateSession = true)
                            }
                        }
                    }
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
                clearBrowsingData(context, webView, private = private)
                webView?.reload()
                Toast.makeText(context, context.getString(R.string.browsing_data_cleared), Toast.LENGTH_SHORT).show()
            },
            onDismiss = { confirmClear = false },
        )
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
        FilledTonalButton(onClick = onRetry, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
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
            // Only the main frame can navigate the tab to an intent:// browser_fallback_url;
            // sandboxed or cross-origin iframes must never hijack top-level navigation.
            if (!request.isForMainFrame) return true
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

/** Attaches [MediaSniffer]'s JS bridge and document-start hook to [view]. Top-level helper with
 * a concrete parameter type so Android Lint's `[JavascriptInterface]` check resolves `MediaSniffer`
 * rather than Compose `remember<T>()`'s erased type variable. */
private fun attachMediaSniffer(
    view: WebView,
    sniffer: com.comfort.app.util.MediaSniffer,
): androidx.webkit.ScriptHandler? {
    view.addJavascriptInterface(sniffer, com.comfort.app.util.MediaSniffer.JS_NAME)
    if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
        return null
    }
    return runCatching {
        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
            view, sniffer.pageScript, setOf("*"),
        )
    }.getOrNull()
}

/** The in-app browser's own data: its back and forward history, cache, sites' stored data, form
 * entries and saved HTTP logins, and its sign-ins (the WebView's cookies). When [private] is true,
 * only the private tab's profile and WebView data are cleared so normal history and sign-ins stay
 * untouched. The cookies saved for downloads (Settings › Cookies & Login, a file of their own)
 * aren't touched. */
internal fun clearBrowsingData(context: Context, webView: WebView?, private: Boolean = false) {
    webView?.clearHistory()
    webView?.clearCache(true)
    webView?.clearFormData()
    if (private) {
        PrivateBrowsing.clearData()
        return
    }
    // The browser's own history list too (bookmarks and start page stay).
    BrowserStore.clearHistory(context)
    runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
    runCatching {
        android.webkit.WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
    }
    runCatching {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
    PrivateBrowsing.clearData()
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

internal const val MAX_BROWSER_POPUPS = 3

internal fun shouldAllowPopupWindow(
    active: Boolean,
    blockPopups: Boolean,
    isUserGesture: Boolean,
    currentPopupCount: Int,
    hasTransport: Boolean,
): Boolean {
    if (!active || !hasTransport || currentPopupCount >= MAX_BROWSER_POPUPS) return false
    if (blockPopups && !isUserGesture) return false
    return true
}

internal fun shouldBlockPopupNavigation(
    blockPopups: Boolean,
    hasGesture: Boolean,
    host: String?,
): Boolean = blockPopups && !hasGesture && com.comfort.app.data.AdBlockList.isBlocked(host)

internal fun popupHostLabel(url: String, title: String): String {
    val host = runCatching {
        val uri = java.net.URI(url)
        if (uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) {
            uri.host?.removePrefix("www.")?.takeIf { it.isNotBlank() }
        } else null
    }.getOrNull()
    return host ?: title.ifBlank { url }
}

@Stable
private class BrowserPopupState(val id: Long, val webView: WebView) {
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var isLoading by mutableStateOf(true)
    val progressState = mutableFloatStateOf(0f)
    var canGoBack by mutableStateOf(false)
    var loadError by mutableStateOf<String?>(null)
    private var destroyed = false

    fun destroy() {
        if (destroyed) return
        destroyed = true
        webView.stopLoading()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }
}

@Composable
private fun BrowserPopupLayer(
    popup: BrowserPopupState,
    private: Boolean,
    visible: Boolean,
    zIndex: Float,
    onClose: () -> Unit,
    onBack: () -> Unit,
    onReloadOrStop: () -> Unit,
) {
    val secure = popup.url.startsWith("https://")
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(zIndex)
            .graphicsLayer { alpha = if (visible) 1f else 0f },
        shape = RectangleShape,
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth().zIndex(1f),
            ) {
                Column(modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.close),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        if (popup.canGoBack) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .padding(end = 8.dp),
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
                                        private -> Icons.Outlined.Incognito
                                        secure -> Icons.Rounded.Lock
                                        else -> Icons.Rounded.Public
                                    },
                                    contentDescription = when {
                                        private -> stringResource(R.string.browser_private_tab)
                                        secure -> stringResource(R.string.secure_connection)
                                        else -> null
                                    },
                                    tint = if (secure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = popupHostLabel(popup.url, popup.title),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = onReloadOrStop, modifier = Modifier.size(34.dp)) {
                                    Icon(
                                        if (popup.isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                        contentDescription = if (popup.isLoading) stringResource(R.string.stop_loading) else stringResource(R.string.reload),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                    BrowserProgressBar(isLoading = popup.isLoading, progressState = popup.progressState)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                AndroidView(
                    factory = {
                        (popup.webView.parent as? ViewGroup)?.removeView(popup.webView)
                        popup.webView
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                popup.loadError?.let { message ->
                    PageError(
                        message = message,
                        onRetry = {
                            popup.loadError = null
                            popup.webView.reload()
                        },
                    )
                }
            }
        }
    }
}
