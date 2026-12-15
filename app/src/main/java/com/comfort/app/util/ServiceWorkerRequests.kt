package com.comfort.app.util

import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Requests from pages' service workers (the default WebView profile's). Android takes one
 * [ServiceWorkerClient] for the whole app, and whoever set one last had them all: the Instagram
 * extractor (BackgroundBrowserExtractor) took them from the in-app browser's tab, and cleared the
 * client when it was done, so the tab stopped seeing them (its video finder, its ad blocking); two
 * extractions at once took them from each other. Here one client hands each request to the tab's
 * [handler], which may answer it (block an ad), and to every [watch]er, which only look.
 * Install and change it on the main thread.
 */
object ServiceWorkerRequests {
    @Volatile private var handler: ((WebResourceRequest) -> WebResourceResponse?)? = null
    private val watchers = CopyOnWriteArraySet<(WebResourceRequest) -> Unit>()
    private var installed = false

    private fun install() {
        if (installed) return
        installed = runCatching {
            ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                    for (w in watchers) runCatching { w(request) }
                    return handler?.let { h -> runCatching { h(request) }.getOrNull() }
                }
            })
        }.isSuccess
    }

    /** The browser's tab on screen: sees each request and may answer it. Null lets it go. */
    fun setHandler(h: ((WebResourceRequest) -> WebResourceResponse?)?) {
        install()
        handler = h
    }

    /** Clears [h] only if it's still the handler (another tab may have taken over). */
    fun clearHandler(h: (WebResourceRequest) -> WebResourceResponse?) {
        if (handler === h) handler = null
    }

    /** Whether the browser's tab is on screen (the app in front; WebBrowser lets the handler go
     * otherwise): its service workers' requests come through here too, with nothing to tell them
     * from a background page's. */
    val browserOnScreen: Boolean get() = handler != null

    fun watch(w: (WebResourceRequest) -> Unit) {
        install()
        watchers += w
    }

    fun unwatch(w: (WebResourceRequest) -> Unit) {
        watchers -= w
    }
}
