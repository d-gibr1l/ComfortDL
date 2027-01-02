package com.comfort.app.ui.main

import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.comfort.app.R
import com.comfort.app.data.AdBlockList
import com.comfort.app.theme.ContinuousCapsuleShape
import com.comfort.app.ui.icons.outlined.CloudOff
import com.comfort.app.ui.icons.outlined.Incognito
import com.comfort.app.ui.icons.rounded.Public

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
): Boolean = blockPopups && !hasGesture && AdBlockList.isBlocked(host)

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
internal class BrowserPopupState(val id: Long, val webView: WebView) {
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
internal fun BrowserPopupLayer(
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

@Composable
internal fun PageError(message: String, onRetry: () -> Unit) {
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
        FilledTonalButton(onClick = onRetry, shape = ContinuousCapsuleShape) {
            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.search_retry))
        }
    }
}
