package com.comfort.app.ui.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.SubcomposeAsyncImage
import com.comfort.app.R
import com.comfort.app.data.BrowserStore
import com.comfort.app.ui.icons.outlined.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One tab. [url] and [title] follow its page (blank on the start page); [thumbnail] is the page
 * as it last was on screen, for the tab switcher. [private] can be switched on its start page,
 * where it has no page yet (a page's profile is fixed once it's made). */
@Stable
internal class BrowserTabState(
    val id: Long,
    private: Boolean,
    val startUrl: String,
    val startDesktop: Boolean = false,
) {
    var private by mutableStateOf(private)
    var url by mutableStateOf(startUrl)
    var title by mutableStateOf("")
    var thumbnail by mutableStateOf<ImageBitmap?>(null)
    /** Set by the tab's page while it has one. */
    var capture: (() -> ImageBitmap?)? = null
}

/** What a tab's page can do with the other tabs. */
@Immutable
internal data class BrowserTabsControl(
    val tabCount: Int,
    val privateAvailable: Boolean,
    val onOpenSwitcher: () -> Unit,
    val onNewTab: (url: String, private: Boolean) -> Unit,
    /** The tab on screen, private or not; only from its start page. */
    val onTogglePrivate: () -> Unit,
)

/**
 * Private tabs share one WebView profile of their own (cookies, site storage, cache), kept apart
 * from the normal tabs' and deleted when the last private tab closes. Needs a WebView with
 * profiles (MULTI_PROFILE, WebView 110+); without it there are no private tabs, rather than
 * ones that would share the normal tabs' cookies.
 */
internal object PrivateBrowsing {
    private const val PROFILE = "comfort_private"

    /** Counts the private profile being attached to a tab or deleted: for what holds its cookies
     * (WebBrowser's) to fetch them again. */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun available(): Boolean =
        runCatching { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

    private fun profile(): androidx.webkit.Profile? =
        if (!available()) null
        else runCatching { androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(PROFILE) }.getOrNull()

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var wipeGeneration = 0

    fun attach(view: WebView): Boolean {
        // Cancel any delayed wipeSoon() retries from a previous private tab so they cannot wipe
        // this newly attached private tab's cookies or storage mid-session.
        wipeGeneration++
        mainHandler.removeCallbacksAndMessages(null)
        if (profile() == null) return false
        return runCatching { androidx.webkit.WebViewCompat.setProfile(view, PROFILE) }
            .onSuccess { changes.value++ }
            .onFailure { android.util.Log.w("PrivateBrowsing", "couldn't give the tab its own profile", it) }
            .isSuccess
    }

    /** The cookies of a tab that's [private] or not: the private tabs' own, or the normal tabs'.
     * Null for a private tab without its profile (none open, or not attached yet). On the main
     * thread only (WebView's profiles are); the CookieManager it gives can be used from any.
     * Never creates the profile: called late, after the last private tab closed, it brought back
     * the one just wiped. */
    @androidx.annotation.MainThread
    fun cookies(private: Boolean): android.webkit.CookieManager? =
        if (!private) android.webkit.CookieManager.getInstance()
        else if (!available()) null
        else runCatching { androidx.webkit.ProfileStore.getInstance().getProfile(PROFILE)?.cookieManager }.getOrNull()

    fun serviceWorkers(): android.webkit.ServiceWorkerController? =
        if (!available()) null
        else runCatching { androidx.webkit.ProfileStore.getInstance().getProfile(PROFILE)?.serviceWorkerController }.getOrNull()

    /** Clears cookies and site storage for the private profile (if it exists) without creating it
     * or disturbing normal tabs' browsing data. */
    fun clearData() {
        if (!available()) return
        runCatching {
            androidx.webkit.ProfileStore.getInstance().getProfile(PROFILE)?.let { p ->
                p.cookieManager.removeAllCookies(null)
                p.cookieManager.flush()
                p.webStorage.deleteAllData()
            }
        }
    }

    /** Everything the private tabs kept, gone: their profile is deleted once their pages are (a
     * moment after they close; a profile still in use can't be). Until it can be, its cookies and
     * storage are cleared. */
    fun wipeSoon() {
        if (!available()) return
        val gen = ++wipeGeneration
        mainHandler.removeCallbacksAndMessages(null)
        fun attempt(left: Int) {
            if (gen != wipeGeneration) return
            val store = runCatching { androidx.webkit.ProfileStore.getInstance() }.getOrNull() ?: return
            if (store.getProfile(PROFILE) == null) return
            val deleted = runCatching { store.deleteProfile(PROFILE) }.getOrDefault(false)
            if (deleted) { changes.value++; return }
            runCatching {
                store.getProfile(PROFILE)?.let { p ->
                    p.cookieManager.removeAllCookies(null)
                    p.webStorage.deleteAllData()
                }
            }
            if (left > 0 && gen == wipeGeneration) mainHandler.postDelayed({ attempt(left - 1) }, 1_000)
        }
        mainHandler.postDelayed({ attempt(5) }, 300)
    }
}

/** The page on screen, small, for the tab switcher. */
internal fun captureThumbnail(view: WebView): ImageBitmap? = runCatching {
    val w = view.width
    val h = view.height
    if (w <= 0 || h <= 0) return null
    val scale = 0.35f
    val bitmap = android.graphics.Bitmap.createBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.RGB_565)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.scale(scale, scale)
    canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
    view.draw(canvas)
    bitmap.asImageBitmap()
}.getOrNull()

/**
 * The browser with tabs. Every tab keeps its page (a tab behind is paused, not reloaded); the one
 * on screen is drawn over the others. Closing the last tab leaves a new one on the start page.
 */
@Composable
internal fun BrowserTabsHost(
    startUrl: String,
    startDesktop: Boolean,
    inDialog: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val privateAvailable = remember { PrivateBrowsing.available() }
    var nextId by remember { mutableLongStateOf(1L) }
    val tabs = remember { mutableStateListOf(BrowserTabState(0L, private = false, startUrl = startUrl, startDesktop = startDesktop)) }
    var activeId by remember { mutableLongStateOf(0L) }
    var switcherOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { BrowserStore.load(context) } }
    DisposableEffect(Unit) {
        // Left over from a browser that didn't close properly.
        PrivateBrowsing.wipeSoon()
        onDispose {
            if (com.comfort.app.data.GalleryDlPreferences.isBrowserClearOnExit(context)) clearBrowsingData(context, null)
            PrivateBrowsing.wipeSoon()
        }
    }

    fun captureActive() {
        tabs.firstOrNull { it.id == activeId }?.takeIf { !it.private }?.let { t ->
            t.capture?.invoke()?.let { t.thumbnail = it }
        }
    }

    fun newTab(url: String, private: Boolean) {
        captureActive()
        val tab = BrowserTabState(nextId++, private = private && privateAvailable, startUrl = url)
        tabs.add(tab)
        activeId = tab.id
        switcherOpen = false
    }

    fun closeTab(id: Long) {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return
        val wasPrivate = tabs[index].private
        tabs.removeAt(index)
        if (tabs.isEmpty()) tabs.add(BrowserTabState(nextId++, private = false, startUrl = ""))
        if (activeId == id) activeId = (tabs.getOrNull(index - 1) ?: tabs.first()).id
        if (wasPrivate && tabs.none { it.private }) PrivateBrowsing.wipeSoon()
    }

    fun togglePrivate() {
        val tab = tabs.firstOrNull { it.id == activeId } ?: return
        val was = tab.private
        tab.private = !was && privateAvailable
        if (was && tabs.none { it.private }) PrivateBrowsing.wipeSoon()
    }

    BackHandler(enabled = switcherOpen) { switcherOpen = false }

    val onOpenSwitcher = remember { { captureActive(); switcherOpen = true } }
    val onNewTabCb = remember { { url: String, priv: Boolean -> newTab(url, priv) } }
    val onTogglePrivateCb = remember { { togglePrivate() } }
    val tabCount = tabs.size
    val control = remember(tabCount, privateAvailable) {
        BrowserTabsControl(
            tabCount = tabCount,
            privateAvailable = privateAvailable,
            onOpenSwitcher = onOpenSwitcher,
            onNewTab = onNewTabCb,
            onTogglePrivate = onTogglePrivateCb,
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        tabs.forEach { tab ->
            key(tab.id) {
                val onScreen = tab.id == activeId
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (onScreen) 1f else 0f)
                        .graphicsLayer { alpha = if (onScreen) 1f else 0f },
                ) {
                    BrowserTabPage(
                        startUrl = tab.startUrl,
                        onDismiss = onDismiss,
                        startDesktop = tab.startDesktop,
                        inDialog = inDialog,
                        active = onScreen && !switcherOpen,
                        tab = tab,
                        tabs = control,
                    )
                }
            }
        }
        if (switcherOpen) {
            TabSwitcher(
                tabs = tabs,
                activeId = activeId,
                privateAvailable = privateAvailable,
                onSelect = { activeId = it; switcherOpen = false },
                onClose = ::closeTab,
                onCloseAll = {
                    val hadPrivate = tabs.any { it.private }
                    tabs.clear()
                    val fresh = BrowserTabState(nextId++, private = false, startUrl = "")
                    tabs.add(fresh)
                    activeId = fresh.id
                    switcherOpen = false
                    if (hadPrivate) PrivateBrowsing.wipeSoon()
                },
                onNewTab = { private -> newTab("", private) },
                onDismiss = { switcherOpen = false },
                modifier = Modifier.zIndex(2f),
            )
        }
    }
}

/** The tabs as cards, two a row: tap one to go to it, × to close it. */
@Composable
private fun TabSwitcher(
    tabs: List<BrowserTabState>,
    activeId: Long,
    privateAvailable: Boolean,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onCloseAll: () -> Unit,
    onNewTab: (private: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
                Text(
                    text = pluralStringResource(R.plurals.browser_tabs_open, tabs.size, tabs.size),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = com.comfort.app.theme.HeaderFontFamily,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                val tabsHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                TextButton(onClick = {
                    tabsHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                    onCloseAll()
                },
                    shape = com.comfort.app.theme.ContinuousCapsuleShape) { Text(stringResource(R.string.browser_close_all_tabs)) }
            }
            val cardHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(tabs, key = { it.id }) { tab ->
                    TabCard(
                        tab = tab,
                        current = tab.id == activeId,
                        onClick = { onSelect(tab.id) },
                        onClose = {
                            cardHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                            onClose(tab.id)
                        },
                        // The others slide into the closed one's place.
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(onClick = { onNewTab(false) }, modifier = Modifier.weight(1f), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.browser_new_tab), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (privateAvailable) {
                    OutlinedButton(onClick = { onNewTab(true) }, modifier = Modifier.weight(1f), shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                        Icon(Icons.Outlined.Incognito, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.browser_private_tab), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun TabCard(tab: BrowserTabState, current: Boolean, onClick: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    // × shrinks and fades the card away, then it's closed.
    var closing by remember { mutableStateOf(false) }
    var closed by remember { mutableStateOf(false) }
    val finishClose = {
        if (!closed) {
            closed = true
            onClose()
        }
    }
    DisposableEffect(Unit) {
        onDispose { if (closing && !closed) finishClose() }
    }
    val shown by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (closing) 0f else 1f,
        animationSpec = androidx.compose.animation.core.tween(200),
        label = "tabClose",
        finishedListener = { if (closing) finishClose() },
    )
    val headerColor = if (tab.private) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val onHeader = if (tab.private) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface
    val onStartPage = tab.url.isBlank()
    Surface(
        onClick = onClick,
        enabled = !closing,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(if (current) 2.dp else 1.dp, if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(0.72f)
            .graphicsLayer {
                alpha = shown
                scaleX = 0.8f + 0.2f * shown
                scaleY = 0.8f + 0.2f * shown
            },
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().background(headerColor).padding(start = 10.dp, end = 2.dp).height(40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    tab.private -> Icon(Icons.Outlined.Incognito, contentDescription = stringResource(R.string.browser_private_tab), tint = onHeader, modifier = Modifier.size(16.dp))
                    onStartPage -> Icon(Icons.Outlined.Tab, contentDescription = null, tint = onHeader, modifier = Modifier.size(16.dp))
                    else -> SiteIcon(url = tab.url, title = tab.title, size = 16.dp)
                }
                Text(
                    text = when {
                        onStartPage -> stringResource(R.string.browser_new_tab)
                        else -> tab.title.ifBlank { BrowserStore.hostOf(tab.url) }
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = onHeader,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { closing = true }, enabled = !closing, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.browser_close_tab), tint = onHeader, modifier = Modifier.size(18.dp))
                }
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val thumb = tab.thumbnail
                if (thumb != null && !onStartPage) {
                    Image(bitmap = thumb, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                } else if (onStartPage) {
                    Icon(Icons.Outlined.TravelExplore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                } else {
                    SiteIcon(url = tab.url, title = tab.title, size = 36.dp)
                }
            }
        }
    }
}

/** The number of tabs in a rounded square, as other browsers show it; tap for the tab switcher. */
@Composable
internal fun TabCountButton(count: Int, private: Boolean, onClick: () -> Unit) {
    val description = pluralStringResource(R.plurals.browser_tabs_open, count, count)
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = description }) {
        val tint = if (private) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface
        val shape = RoundedCornerShape(6.dp)
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(shape)
                .background(if (private) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent)
                .border(1.6.dp, tint, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (count > 99) "99+" else count.toString(),
                fontFamily = com.comfort.app.theme.HeaderFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = if (count > 9) 9.sp else 12.sp,
                color = tint,
            )
        }
    }
}
