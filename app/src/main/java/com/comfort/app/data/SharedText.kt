package com.comfort.app.data

/** The links in text shared to the app, without the ones apps add to their shares to advertise
 * themselves. TikTok Lite's shares read "https://vm.tiktok.com/<code>/ This post is shared via
 * TikTok Lite. Download TikTok Lite to enjoy more posts: https://www.tiktok.com/tiktoklite", and
 * the second link became a second download, of TikTok's ad page, which failed. */
object SharedText {
    /** An app's own advert or store page: never the post being shared. */
    private val PROMO = listOf(
        // TikTok's "download the app" pages (TikTok Lite's share text links one).
        Regex("""^https?://(www\.)?tiktok\.com/(tiktoklite|download)([/?#].*)?$""", RegexOption.IGNORE_CASE),
        // App stores.
        Regex("""^https?://(play\.google\.com|apps\.apple\.com|itunes\.apple\.com)(/.*)?$""", RegexOption.IGNORE_CASE),
    )

    fun isAppPromo(url: String): Boolean = PROMO.any { it.matches(url.trim()) }

    /** [urls] without app adverts — unless that's all there is: a store link shared on its own
     * was meant, and is left for the app to say it has nothing to download there. */
    fun withoutAppPromos(urls: List<String>): List<String> =
        urls.filterNot(::isAppPromo).ifEmpty { urls }
}
