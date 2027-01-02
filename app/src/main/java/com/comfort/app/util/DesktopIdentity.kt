package com.comfort.app.util

import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * What a WebView says it is besides its User-Agent: the client hint headers (Sec-CH-UA,
 * Sec-CH-UA-Platform, Sec-CH-UA-Mobile...) and a page's navigator.userAgentData. Setting only the
 * User-Agent to desktop Chrome on Windows (GalleryDlPreferences.browserDesktopUserAgent) left these
 * saying "Android WebView", Android, mobile: a Windows browser that calls itself Android, easy for a
 * site to notice (instagram_extractor_detection_review.md, finding 1).
 *
 * [desktop] makes them match the desktop User-Agent: Google Chrome and Chromium at the phone's own
 * Chrome version, Windows, 64-bit x86, not mobile. Off puts back what the WebView said by itself.
 * Not covered (only a script on the page could change them, which can itself be noticed):
 * navigator.platform, touch points and the screen's size.
 */
object DesktopIdentity {

    @Volatile private var serviceWorkersDone = false

    /**
     * Stops a WebView sending "X-Requested-With: com.comfort.app" with every request on WebView
     * versions that expose [WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST] (and its service
     * workers too). No-op on newer WebViews where Google removed the allow-list API.
     */
    @android.annotation.SuppressLint("RestrictedApi")
    fun hideAppName(settings: WebSettings) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) return
        runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet()) }
        if (!serviceWorkersDone) {
            serviceWorkersDone = runCatching {
                androidx.webkit.ServiceWorkerControllerCompat.getInstance().serviceWorkerWebSettings
                    .setRequestedWithHeaderOriginAllowList(emptySet())
            }.isSuccess
        }
    }

    // What a WebView says by itself, from the first one seen (they all say the same).
    @Volatile private var phone: UserAgentMetadata? = null

    fun apply(settings: WebSettings, desktop: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        runCatching {
            val current = WebSettingsCompat.getUserAgentMetadata(settings)
            val own = phone ?: current.takeIf { !it.platform.equals("Windows", ignoreCase = true) }?.also { phone = it } ?: current
            WebSettingsCompat.setUserAgentMetadata(settings, if (desktop) windowsChrome(own) else own)
        }
    }

    internal fun windowsChrome(own: UserAgentMetadata): UserAgentMetadata {
        // The WebView's brands are Chromium, "Android WebView" and a made-up one (sites mustn't
        // rely on the list's order or names, so Chrome adds one); desktop Chrome says "Google Chrome"
        // where WebView says "Android WebView".
        val brands = own.brandVersionList.map { brand ->
            if (brand.brand.contains("WebView", ignoreCase = true)) {
                UserAgentMetadata.BrandVersion.Builder(brand).setBrand("Google Chrome").build()
            } else brand
        }
        return UserAgentMetadata.Builder(own)
            .setBrandVersionList(brands)
            .setPlatform("Windows")
            // Windows 11 (Chrome reports 13 and up for it).
            .setPlatformVersion("15.0.0")
            .setArchitecture("x86")
            .setBitness(64)
            .setWow64(false)
            .setModel("")
            .setMobile(false)
            .build()
    }
}
