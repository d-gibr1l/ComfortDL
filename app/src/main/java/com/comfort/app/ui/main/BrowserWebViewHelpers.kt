package com.comfort.app.ui.main

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.comfort.app.R
import com.comfort.app.data.AdBlockList
import com.comfort.app.data.BrowserFabMode
import com.comfort.app.data.BrowserSearchEngine
import com.comfort.app.data.BrowserStore
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.LinkCleaner
import com.comfort.app.theme.ContinuousCapsuleShape
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.outlined.Incognito
import com.comfort.app.ui.icons.rounded.Shield
import com.comfort.app.util.DesktopIdentity
import com.comfort.app.util.ExternalLinks
import com.comfort.app.util.MediaSniffer
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/** Applies Comfort's standard hardened WebView defaults shared by both main browser tabs and popups. */
internal fun configureBrowserWebViewDefaults(view: WebView) {
    // Not naming the app to every site (X-Requested-With).
    DesktopIdentity.hideAppName(view.settings)
    // MATCH_PARENT, not AndroidView's WRAP_CONTENT: with wrap-content the
    // page can't resolve CSS viewport units (100vh = 0), and Instagram's
    // login sheet, sized calc(100vh - padding), collapsed to nothing.
    view.layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )
    view.setBackgroundColor(Color.TRANSPARENT)
    view.settings.javaScriptEnabled = true
    view.settings.domStorageEnabled = true
    view.settings.allowFileAccess = false
    view.settings.allowContentAccess = false
    @Suppress("DEPRECATION")
    view.settings.allowFileAccessFromFileURLs = false
    @Suppress("DEPRECATION")
    view.settings.allowUniversalAccessFromFileURLs = false
    view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    view.settings.builtInZoomControls = true
    view.settings.displayZoomControls = false
}

/** Links that aren't web pages. An intent:// link loads its web fallback when it has one (the
 * page's own "open in the app" redirect otherwise blanks the browser), unless an iframe sent it
 * without a tap; mailto:, tel:, market: and
 * the like open in their app, but only from a tap — a page can't send you off to an app by itself.
 * Web links stay in the browser. */
internal fun handleNonWebLink(context: Context, view: WebView, request: WebResourceRequest): Boolean {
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
                ExternalLinks.open(context, uri)
            }
            true
        }
    }
}

internal fun sharePage(context: Context, url: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, LinkCleaner.cleanIfOn(context, url))
        if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
    }
    runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

internal fun openExternally(context: Context, url: String) {
    ExternalLinks.open(context, url)
}

/** Whatever's typed in the address bar as a URL to load: a bare domain gets "https://", anything
 * else (no dot, a space, ...) is a search. */
internal fun normalizeBrowserAddress(
    input: String,
    searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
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
internal fun attachMediaSniffer(
    view: WebView,
    sniffer: MediaSniffer,
): ScriptHandler? {
    view.addJavascriptInterface(sniffer, MediaSniffer.JS_NAME)
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        return null
    }
    return runCatching {
        WebViewCompat.addDocumentStartJavaScript(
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
    runCatching { WebStorage.getInstance().deleteAllData() }
    runCatching {
        WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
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
internal fun desktopViewportScript(sizePercent: Int): String = DESKTOP_VIEWPORT_SCRIPT
    .replace("DESKTOP_WIDTH", GalleryDlPreferences.browserDesktopWidth(sizePercent).toString())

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
internal class AdGate(@Volatile var on: Boolean) {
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
    val blocked = AtomicInteger()
    val blockedCount = MutableStateFlow(0)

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
    fun block(request: WebResourceRequest): WebResourceResponse? {
        if (!on || request.isForMainFrame || cachedPageAllowed) return null
        if (!AdBlockList.isBlocked(request.url.host)) return null
        blockedCount.value = blocked.incrementAndGet()
        return WebResourceResponse(
            "text/plain", "utf-8", 200, "OK", emptyMap(), ByteArrayInputStream(ByteArray(0)),
        )
    }
}

@Composable
internal fun BrowserStartPageTopBar(
    adBlockOn: Boolean,
    private: Boolean,
    menuOpen: Boolean,
    isHome: Boolean,
    tabs: BrowserTabsControl?,
    onOpenSettings: () -> Unit,
    onTogglePrivate: () -> Unit,
    onDismiss: () -> Unit,
    onOpenSwitcher: () -> Unit,
    onOpenMenu: () -> Unit,
    overflowMenu: @Composable () -> Unit,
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
                        .clickable(onClick = onOpenSettings)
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
                    tabs?.takeIf { it.privateAvailable }?.let {
                        IconToggleButton(
                            checked = private,
                            onCheckedChange = { onTogglePrivate() },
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
                    tabs?.let { t ->
                        TabCountButton(count = t.tabCount, private = private, onClick = onOpenSwitcher)
                    }
                    Box {
                        IconButton(onClick = onOpenMenu, colors = menuButtonColors(menuOpen)) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more_options))
                        }
                        if (isHome) overflowMenu()
                    }
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.BrowserFloatingActionOverlay(
    primaryAction: BrowserAction?,
    fabMode: BrowserFabMode,
    detectedCount: Int,
    active: Boolean,
    onPrimaryAction: () -> Unit,
    onOpenMediaSheet: () -> Unit,
) {
    if (primaryAction != null) {
        MovableFab(onClick = onPrimaryAction) {
            Surface(
                shape = ContinuousCapsuleShape,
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
                        fontFamily = HeaderFontFamily,
                    )
                }
            }
        }
    } else {
        val showFab = when (fabMode) {
            BrowserFabMode.ALWAYS -> true
            BrowserFabMode.WHEN_FOUND -> detectedCount > 0
            BrowserFabMode.OFF -> false
        }
        if (showFab) {
            MovableFab(onClick = onOpenMediaSheet) {
                SnifferFloatingActionButton(
                    detectedCount = detectedCount,
                    active = active,
                )
            }
        }
    }
}
