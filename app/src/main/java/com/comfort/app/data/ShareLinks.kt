package com.comfort.app.data

import android.content.Context
import kotlinx.coroutines.launch

/** Reddit's share links (reddit.com/r/<sub>/s/<code>) for "Prevent duplicate downloads": the code
 * is new on every share and says nothing about the post, which is only known by following the
 * link. Which post a share link leads to is noted when the app follows it anyway (its preview's
 * listing, GalleryDlListing) or, for one queued without a preview, in the background just after
 * ([learnLater]); kept link → the post's UrlKey. The duplicate check only reads what's noted
 * ([known]): it never goes online, so it never waits. */
object ShareLinks {
    private val REDDIT_SHARE = Regex("""^https?://([\w-]+\.)?reddit\.com/(r|u|user)/[^/]+/s/\w+""", RegexOption.IGNORE_CASE)

    /** A LIKE pattern for every saved Reddit share link (DownloadDao.findActiveOrFinishedLike). */
    const val LIKE_PATTERN = "%reddit.com/%/s/%"

    /** The UrlKey every Reddit post's starts with. */
    const val REDDIT_POST = "reddit.com/comments/"

    private const val PREFS = "share_link_posts"

    /** Kept links at most; past that they're dropped and noted again as they're followed. */
    private const val MAX_KEPT = 500

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    fun isShareLink(url: String): Boolean = REDDIT_SHARE.containsMatchIn(url.trim())

    /** The UrlKey of the post share link [url] leads to, if the app has seen where it goes. */
    fun known(context: Context, url: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(UrlKey.of(url), null)

    /** Notes that share link [shareUrl] leads to [target] (when that's a Reddit post). */
    fun remember(context: Context, shareUrl: String, target: String) {
        if (!isShareLink(shareUrl)) return
        val post = UrlKey.of(target).takeIf { it.startsWith(REDDIT_POST) } ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (prefs.all.size >= MAX_KEPT) clear()
            putString(UrlKey.of(shareUrl), post)
        }.apply()
    }

    /** Where share link [url] leads, looked up online now if the app hasn't seen it yet (headers
     * only, at most [timeoutMs]): for the checks that need the answer before going on — Home's
     * "Redownload?" button, and the duplicate check when a share link is downloaded. Null when
     * [url] isn't a share link or the lookup failed or ran out of time. */
    suspend fun learnNow(context: Context, url: String, timeoutMs: Long = 4_000): String? {
        if (!isShareLink(url)) return null
        known(context, url)?.let { return it }
        val app = context.applicationContext
        val target = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            runCatching { com.comfort.app.util.EngineProbe.resolveRedirect(app, url.trim()) }.getOrNull()
        } ?: return null
        remember(app, url, target)
        return known(app, url)
    }

    /** For a share link queued without a preview: where it goes is looked up in the background
     * (headers only), so later checks of that post know it. Nothing waits for it. */
    fun learnLater(context: Context, url: String) {
        if (!isShareLink(url) || known(context, url) != null) return
        val app = context.applicationContext
        scope.launch {
            runCatching { com.comfort.app.util.EngineProbe.resolveRedirect(app, url.trim()) }
                .getOrNull()?.let { remember(app, url, it) }
        }
    }
}
