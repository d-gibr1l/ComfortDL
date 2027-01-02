package com.comfort.app

import com.comfort.app.theme.SheetDragController
import com.comfort.app.theme.fillBelow
import com.comfort.app.theme.shouldDismissSheet
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.comfort.app.viewmodel.startedMessage
import com.comfort.app.viewmodel.addedMessage
import com.comfort.app.data.EnqueueResult
import com.comfort.app.viewmodel.rememberSheetViewModelStoreOwner
import com.comfort.app.viewmodel.LinkRouterViewModel
import com.comfort.app.viewmodel.LinkRoute
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Patterns
import android.view.WindowManager
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlin.math.roundToInt
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.ShareMode
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.theme.GalleryDLTheme
import com.comfort.app.theme.ThemePreferences
import com.comfort.app.ui.main.DownloadPreviewSheet
import com.comfort.app.ui.main.SharePickerScreen
import com.comfort.app.ui.main.groupedChipShape
import com.comfort.app.util.ListingResult
import com.comfort.app.util.isMixedPhotoVideo
import com.comfort.app.util.shouldUsePreviewSheet
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import com.comfort.app.ui.icons.outlined.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

/** Closing is quicker than opening, and speeds up as it goes: Back is a clear "away", and a slow
 * or slowing exit felt like it hung on (the opening is every sheet's bounce, sheetOpenSpec). */
private const val SHEET_EXIT_MS = com.comfort.app.theme.SHEET_SOFT_EXIT_MS
private val SHEET_EXIT = com.comfort.app.theme.sheetSoftHideSpec<IntOffset>()
/** How far a share sheet follows a back gesture down before it's let go (predictive back). */
private val SHEET_BACK_TRAVEL = 56.dp

/** Back on a share sheet: on Android 13 and later the sheet follows the gesture down a little,
 * and let go it slides away ([onBack]); a gesture taken back puts it back. Its offset in pixels. */
@Composable
private fun rememberSheetBackOffset(enabled: Boolean, onBack: () -> Unit): androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D> {
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    val travel = with(androidx.compose.ui.platform.LocalDensity.current) { SHEET_BACK_TRAVEL.toPx() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.activity.compose.PredictiveBackHandler(enabled) { events ->
        try {
            events.collect { offset.snapTo(it.progress * travel) }
            onBack()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            scope.launch { offset.animateTo(0f, tween(150)) }
            throw e
        }
    }
    return offset
}

/** Handles a shared link as a translucent floating sheet instead of a normal Activity: to the
 * user it never looks like they left Twitter/Reddit/the browser they shared from — technically
 * this is still an Activity, but its window is fully transparent (see Theme.GalleryDL.Transparent)
 * so the calling app stays visible behind the bottom sheet.
 *
 * The dim-behind scrim is done at the native Android window level (FLAG_DIM_BEHIND + dimAmount)
 * rather than by drawing a semi-transparent Box in Compose — this is the same mechanism a normal
 * Android Dialog uses for its own scrim, so it's guaranteed to composite correctly regardless of
 * Compose internals. (Note: `adb shell screencap` renders this whole effect as solid black even
 * when it's genuinely working — verify visually on-device, not from an adb screenshot.) */
class ShareActivity : ComponentActivity() {
    // Own mutableStateOf, not a local val inside onCreate — onNewIntent (see its own override
    // below, and the manifest's launchMode="singleTask" that makes it actually fire) needs a way
    // to feed a fresh share into this same already-running instance so its Compose tree reacts to
    // it, rather than the new Intent just sitting unread against whatever was parsed the first
    // time onCreate ran.
    private var sharedUrls by mutableStateOf<List<String>>(emptyList())
    private var shareSeq by androidx.compose.runtime.mutableIntStateOf(0)

    /** while(find()), not a single if — used to stop at the first match, so sharing a block of
     * text with two separate links (e.g. a text message with two TikTok URLs) silently discarded
     * the second one. Every match is collected the same way, in the order they appear in the
     * text. Shared by onCreate and onNewIntent (below) — a second share arriving while this
     * Activity is already open needs the exact same parse, not a copy that's quietly drifted. */
    private fun parseUrls(intent: Intent): List<String> {
        val sharedText = when {
            intent.action == Intent.ACTION_SEND && intent.type == "text/plain" -> intent.getStringExtra(Intent.EXTRA_TEXT)
            // Direct link taps (twitter.com, instagram.com, pixiv.net — see the manifest's
            // ACTION_VIEW intent-filter) arrive with the URL as the intent's data, not an extra.
            intent.action == Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        val urls = mutableListOf<String>()
        if (sharedText != null) {
            val matcher = Patterns.WEB_URL.matcher(sharedText)
            while (matcher.find()) {
                val candidate = sharedText.substring(matcher.start(), matcher.end())
                if (isSafeExternalShareUrl(candidate)) urls.add(candidate)
            }
        }
        // Not the app's own advert that some shares carry (TikTok Lite's "Download TikTok Lite").
        return com.comfort.app.data.SharedText.withoutAppPromos(urls)
    }

    // The app's own language before Android 13 (see AppLanguage).
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.comfort.app.util.AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Without this the window still defaults to decorFitsSystemWindows=true, meaning the
        // system reserves its own space for the nav bar regardless of this Activity's transparent
        // theme — the sheet's dim scrim only happened to reach the real nav bar by that automatic
        // reservation, not by this window actually drawing there. SharePickerScreen's own Scaffold
        // (inside the sheet below) already computes its bottom content padding from real
        // WindowInsets via its own default contentWindowInsets — it just had nothing to measure
        // while this window wasn't edge-to-edge, so its Download button sat right instead of
        // properly inset purely by luck. Nothing else needs to change for that button to stay
        // reachable once this is on; Scaffold's default already reserves the right space now that
        // there's a real inset for it to see.
        // The app's theme, not the phone's: a light app on a phone in dark mode got light (white)
        // bar icons from the default auto style.
        val barStyle = if (com.comfort.app.theme.ThemePreferences.isDark(this)) {
            androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)

        com.comfort.app.util.AppImageLoader.install(applicationContext)

        sharedUrls = parseUrls(intent)
        if (sharedUrls.isEmpty()) {
            finish()
            return
        }

        // Compose's root view sets its own opaque window background by default, which silently
        // overrides the theme's windowIsTranslucent/windowBackground=transparent — without this,
        // the sheet renders correctly but everything behind it is solid black instead of the
        // calling app showing through.
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.4f)

        setContent {
            val context = LocalContext.current
            // Android 7-9: a share can start a download without the main screen ever opening, so
            // the storage permission saving needs is asked for here too (see
            // MediaStoreHelper.needsLegacyStoragePermission).
            val storagePermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
            ) {}
            androidx.compose.runtime.LaunchedEffect(Unit) {
                if (com.comfort.app.util.MediaStoreHelper.needsLegacyStoragePermission(context)) {
                    storagePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
            // Reads the same named theme/dynamic-color/pure-black selections MainActivity's own
            // GalleryDLTheme call does — this used to build its own plain MaterialTheme here with
            // only the hardcoded default light/dark ColorScheme, silently ignoring whichever named
            // theme (Expressive Purple, ...), dynamic color, or pure-black setting the user had
            // actually picked in Settings. Reproduced live: the share sheet's colors didn't match
            // the rest of the app at all once a non-default theme was selected.
            val themeMode = remember { ThemePreferences.getThemeMode(context) }
            val lightTheme = remember { ThemePreferences.getLightTheme(context) }
            val darkTheme = remember { ThemePreferences.getDarkTheme(context) }
            val pureBlack = remember { ThemePreferences.isPureBlack(context) }

            GalleryDLTheme(themeMode = themeMode, lightTheme = lightTheme, darkTheme = darkTheme, pureBlack = pureBlack) {
                val urls = sharedUrls
                val seq = shareSeq
                Box(Modifier.fillMaxSize()) {
                    // Keyed on both the share sequence and URLs so sharing the exact same link
                    // twice while the previous share is closing still starts completely fresh.
                    key(seq, urls) {
                        val routerOwner = rememberSheetViewModelStoreOwner()
                        val router: LinkRouterViewModel = viewModel(viewModelStoreOwner = routerOwner)
                        // Read once per share, not in every branch on every recomposition.
                        val shareMode = remember { GalleryDlPreferences.getShareMode(context) }
                        // Links from a blocked site (Settings › Sites) are dropped before anything
                        // asks or starts; if that's all of them, the share just says so and closes.
                        val openUrls = remember(urls) { urls.filter { com.comfort.app.data.VideoSiteRouter.blockedSite(context, it) == null } }
                        val blockedSite = remember(urls) { urls.firstNotNullOfOrNull { com.comfort.app.data.VideoSiteRouter.blockedSite(context, it) } }
                        when {
                            openUrls.isEmpty() -> LaunchedEffect(Unit) {
                                showShareToast(context.applicationContext, context.getString(R.string.site_x_is_blocked, blockedSite.orEmpty()))
                                finish()
                            }
                            // Multiple links: the picker/preview sheets below are built around
                            // reviewing/filtering exactly one link's own gallery, and stacking one
                            // per link would be terrible UX — so this bypasses them (and the
                            // Sharing mode setting, which only ever gated whether *one* link's
                            // sheet appears) and just enqueues every link found.
                            openUrls.size > 1 -> MultiLinkShare(
                                urls = openUrls,
                                router = router,
                                ask = shareMode != ShareMode.INSTANT,
                                onFinished = { finishAfterEnqueues(router) },
                            )
                            shareMode == ShareMode.INSTANT -> InstantShareHandler(
                                url = openUrls[0],
                                router = router,
                                onFinished = { finishAfterEnqueues(router) },
                            )
                            shareMode == ShareMode.ALWAYS_ASK -> AskShareModeHandler(
                                url = openUrls[0],
                                router = router,
                                onFinished = { finishAfterEnqueues(router) },
                            )
                            else -> ShareRouter(url = openUrls[0], router = router, onFinished = { finishAfterEnqueues(router) })
                        }
                    }
                }
            }
        }
    }

    /** Closes once [router]'s enqueues are in, so their "started" Toast is posted while this screen
     * is still up (see LinkRouterViewModel.awaitEnqueues): a DB insert, about 40 ms on the phone.
     *
     * Never more than [ENQUEUE_WAIT_MS], and the dim goes at once ([stepAside]): a Reddit share
     * link is looked up online before it's queued (the duplicate check), and this used to wait up
     * to 3 s for it, a dimmed screen over the app it was shared from with nothing on it and taking
     * no taps (reported; 4.9 s measured on the emulator). An enqueue that slow posts its Toast after
     * this screen has closed: one Toast from the background is allowed, it's a run of them that
     * Android drops. */
    private fun finishAfterEnqueues(router: LinkRouterViewModel) {
        val seq = shareSeq
        stepAside()
        lifecycleScope.launch {
            kotlinx.coroutines.withTimeoutOrNull(ENQUEUE_WAIT_MS) { router.awaitEnqueues() }
            // Not if another share came in meanwhile (onNewIntent): that one's screen is up now.
            if (shareSeq == seq) finish()
        }
    }

    /** Fires because the manifest declares this Activity launchMode="singleTask" — without both
     * of those, a second share while this Activity is already open (or hasn't finished yet)
     * always creates a brand new instance instead of reusing this one, so this override would
     * simply never run. Reproduced live without it (well, without singleTask — this override
     * didn't exist yet to matter): a run of Library > Duplicates confirmation-sheet testing left
     * an instance of this Activity open and never dismissed, its own translucent/dimmed window
     * quietly compositing on top of whatever the user did next in a *completely different app*
     * (Instagram, then even a different Android user profile/Secure Folder) until the process was
     * force-stopped — a real, visible bug, not just a theoretical one. singleTask makes that class
     * of stray instance impossible in the first place (there's only ever one), and this override
     * is what makes a *repeat* share actually go somewhere instead of silently doing nothing once
     * that one instance already exists: parses the new Intent the exact same way onCreate did for
     * the first one, and feeds it into the same already-composed Compose tree via [sharedUrls] —
     * see its own key(urls) wrapper further up for why that safely starts fresh rather than
     * resuming whatever the *previous* share's own screen was mid-way through. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val urls = parseUrls(intent)
        if (urls.isEmpty()) {
            // Only close if nothing else is in flight — a URL-less intent (e.g. sharing a photo
            // with no link right after a real share) used to call finish() unconditionally here,
            // which tears down this Activity's composition and cancels whatever coroutine a
            // still-in-progress previous share (ShareRouter/InstantShareHandler/MultiLinkHandler)
            // was mid-suspend in — including its own enqueueDownload() call, silently dropping
            // that earlier, valid download. Only finish when there's genuinely nothing to protect.
            if (sharedUrls.isEmpty()) finish()
            return
        }
        shareSeq++
        sharedUrls = urls
        stepBack()
    }

    /** No dim and nothing drawn while it closes: the screen still counts as on screen for the Toast.
     * (Taps can't reach the app below until it has closed: Android puts an input sink over an
     * activity whatever its window does, seen in the input log.) */
    private fun stepAside() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.attributes = window.attributes.apply { alpha = 0f }
    }

    /** A new share arrived while stepped aside: the window as it was ([onCreate]). */
    private fun stepBack() {
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.4f)
        window.attributes = window.attributes.apply { alpha = 1f }
    }

    companion object {
        private const val ENQUEUE_WAIT_MS = 500L
        private val IPV4_LITERAL = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
        private val IPV6_CHARS = Regex("""^[0-9a-fA-F:.]+$""")

        private fun isPublicIpv4(o1: Int, o2: Int, o3: Int, o4: Int): Boolean {
            if (o1 !in 0..255 || o2 !in 0..255 || o3 !in 0..255 || o4 !in 0..255) return false
            if (o1 == 0 || o1 == 10 || o1 == 127) return false
            if (o1 == 169 && o2 == 254) return false
            if (o1 == 172 && o2 in 16..31) return false
            if (o1 == 192 && o2 == 168) return false
            if (o1 == 100 && o2 in 64..127) return false
            if (o1 >= 224) return false
            return true
        }

        /** Rejects non-HTTP(S) schemes and localhost / LAN / link-local IP literals on external
         * Share/View intents so zero-permission apps cannot trigger local-network SSRF. */
        internal fun isSafeExternalShareUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val withScheme = if ("://" in trimmed) {
                if (!trimmed.startsWith("http://", ignoreCase = true) &&
                    !trimmed.startsWith("https://", ignoreCase = true)
                ) return false
                trimmed
            } else {
                "https://$trimmed"
            }
            val host = runCatching { java.net.URI(withScheme).host }.getOrNull()
                ?.lowercase()?.trimEnd('.')?.removePrefix("[")?.removeSuffix("]")
                ?: return false
            if (host.isBlank() || host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal")
            ) return false
            IPV4_LITERAL.matchEntire(host)?.let { m ->
                // Reject leading-zero octets (e.g. 012.0.0.1) which OS/curl parse as octal.
                for (i in 1..4) {
                    val seg = m.groupValues[i]
                    if (seg.length > 1 && seg.startsWith('0')) return false
                }
                val o1 = m.groupValues[1].toIntOrNull() ?: return false
                val o2 = m.groupValues[2].toIntOrNull() ?: return false
                val o3 = m.groupValues[3].toIntOrNull() ?: return false
                val o4 = m.groupValues[4].toIntOrNull() ?: return false
                return isPublicIpv4(o1, o2, o3, o4)
            }
            if (":" in host) {
                if (!IPV6_CHARS.matches(host)) return false
                val addr = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return false
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress || addr.isMulticastAddress
                ) return false
                val bytes = addr.address
                if (bytes.size == 4) {
                    return isPublicIpv4(
                        bytes[0].toInt() and 0xFF,
                        bytes[1].toInt() and 0xFF,
                        bytes[2].toInt() and 0xFF,
                        bytes[3].toInt() and 0xFF,
                    )
                }
                if (bytes.size == 16) {
                    val b0 = bytes[0].toInt() and 0xFF
                    // Reject ULA (fc00::/7) and IPv4-compatible / IPv4-mapped prefixes.
                    if ((b0 and 0xFE) == 0xFC) return false
                    val first10Zero = (0 until 10).all { bytes[it].toInt() == 0 }
                    val isMapped = first10Zero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
                    val isCompat = first10Zero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0
                    if (isMapped || isCompat) {
                        return isPublicIpv4(
                            bytes[12].toInt() and 0xFF,
                            bytes[13].toInt() and 0xFF,
                            bytes[14].toInt() and 0xFF,
                            bytes[15].toInt() and 0xFF,
                        )
                    }
                }
            }
            return true
        }
    }
}

/** Several links shared at once: asked first ("Download 3 links?", with their sites) unless the
 * Sharing mode is Instant — they used to download straight away whatever the mode, so a message
 * with a few links in it started them all without a word. The picker and preview sheets are for
 * one link, so the answer is all of them or none. */
@Composable
private fun MultiLinkShare(urls: List<String>, router: LinkRouterViewModel, ask: Boolean, onFinished: () -> Unit) {
    var confirmed by remember { mutableStateOf(!ask) }
    if (confirmed) {
        MultiLinkHandler(urls = urls, router = router, onFinished = onFinished)
    } else {
        val sites = remember(urls) {
            urls.joinToString("\n") { url ->
                runCatching { Uri.parse(if ("://" in url) url else "https://$url").host }.getOrNull()
                    ?.removePrefix("www.") ?: url
            }
        }
        ShareChoiceSheet(
            title = pluralStringResource(R.plurals.download_n_links, urls.size, urls.size),
            details = sites,
            start = ShareChoice(stringResource(R.string.action_cancel), Icons.Outlined.Close) { dismiss -> dismiss() },
            end = ShareChoice(stringResource(R.string.search_download), Icons.Outlined.Download) { confirmed = true },
            onDismiss = onFinished,
        )
    }
}

/** Enqueues every one of [urls] the same direct way Instant Share already handles a single link —
 * a duplicate here just folds into the summary Toast rather than getting its own Snackbar+action;
 * with several links at once there's no single obvious one to offer "Redownload" for, and the
 * Library > Duplicates entry each one still gets recorded into (see DownloadDispatcher.
 * enqueueDownload) is there for exactly this case. */
@Composable
private fun MultiLinkHandler(urls: List<String>, router: LinkRouterViewModel, onFinished: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(urls) {
        val app = context.applicationContext
        router.downloadAll(urls) { results ->
            showShareToast(app, addedMessage(app, results))
        }
        // Not after it: enqueueing outlives this screen (LinkRouterViewModel), the Toast follows.
        onFinished()
    }
}

/** No sheet, no frame ever drawn — enqueues in the background and closes immediately, always,
 * duplicate or not. Instant Share's whole premise is "no interaction at all," so unlike the
 * screens below (which have a real Download button that can just say "Redownload" up front) a
 * duplicate here has nowhere to surface a choice to — it silently folds into
 * DownloadDispatcher.enqueueDownload's own skip-and-record (see EnqueueResult.Duplicate; Library
 * > Duplicates is the audit trail), same as MultiLinkHandler already does for several links at
 * once. */
@Composable
private fun InstantShareHandler(url: String, router: LinkRouterViewModel, onFinished: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(url) {
        val app = context.applicationContext
        router.download(url) { result ->
            showShareToast(app, startedMessage(app, result))
        }
        onFinished()
    }
}

/** The "Always ask" Sharing mode: a tiny sheet offering "Configure"/"Instant" for this one share —
 * picking either one hands straight off to that mode's own handler, so each path is identical to
 * having that mode set, not a third, subtly-different behavior. Comfort has a single Sharesheet
 * entry; a second "Instant" one made Samsung's Sharesheet ask the same question in its own popup. */
@Composable
private fun AskShareModeHandler(url: String, router: LinkRouterViewModel, onFinished: () -> Unit) {
    var choice by remember { mutableStateOf<ShareMode?>(null) }
    when (choice) {
        ShareMode.INSTANT -> InstantShareHandler(url = url, router = router, onFinished = onFinished)
        ShareMode.CONFIGURE -> ShareRouter(url = url, router = router, onFinished = onFinished)
        ShareMode.ALWAYS_ASK, null -> ShareChoiceSheet(
            title = stringResource(R.string.download_this_how),
            start = ShareChoice(stringResource(R.string.configure), Icons.Outlined.Tune) { choice = ShareMode.CONFIGURE },
            end = ShareChoice(stringResource(R.string.instant), Icons.Outlined.Bolt) { choice = ShareMode.INSTANT },
            onDismiss = onFinished,
        )
    }
}

/** One of a [ShareChoiceSheet]'s two buttons; [onClick] gets the sheet's own dismiss (slides it
 * away, then onDismiss) for a choice that just closes it. */
private class ShareChoice(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val onClick: (dismiss: () -> Unit) -> Unit)

/** A question at the bottom of the screen with two answers side by side, [end] the highlighted
 * one: "Download this how?" (Configure | Instant), and several links' "Download N links?". */
@Composable
private fun ShareChoiceSheet(title: String, start: ShareChoice, end: ShareChoice, onDismiss: () -> Unit, details: String? = null) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    val backOffset = rememberSheetBackOffset(visible) { visible = false }
    val drag = remember { SheetDragController() }
    val dragScope = rememberCoroutineScope()
    val dragDismissed = remember { BooleanArray(1) }
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val exitOvershootPx = remember(density) { with(density) { 64.dp.toPx() } }
    LaunchedEffect(visible) {
        if (!visible && !dragDismissed[0]) {
            delay(SHEET_EXIT_MS.toLong())
            onDismiss()
        }
    }
    fun releaseSheet(velocityPx: Float) {
        if (drag.dismissing) return
        val h = sheetHeightPx.takeIf { it > 0f } ?: with(density) { 240.dp.toPx() }
        if (shouldDismissSheet(drag.offset, velocityPx, h, density.density)) {
            drag.animateDismiss(dragScope, h, velocityPx, exitOvershootPx) {
                dragDismissed[0] = true
                onDismiss()
            }
        } else {
            drag.animateToOpen(dragScope, velocityPx)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { visible = false }
        )
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(com.comfort.app.theme.sheetOpenSpec(), initialOffsetY = { it }),
            exit = if (dragDismissed[0]) ExitTransition.None else slideOutVertically(SHEET_EXIT, targetOffsetY = { it }),
            modifier = Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, (drag.offset + backOffset.value).roundToInt()) },
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { sheetHeightPx = it.height.toFloat() }
                    .fillBelow(MaterialTheme.colorScheme.surface)
                    .pointerInput(drag) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (drag.dismissing) event.changes.forEach { it.consume() }
                            }
                        }
                    }
                    .draggable(
                        orientation = Orientation.Vertical,
                        enabled = !drag.dismissing,
                        state = rememberDraggableState { drag.dragBy(it) },
                        onDragStarted = { drag.cancelAnimation() },
                        onDragStopped = { velocity -> releaseSheet(velocity) },
                    ),
                shape = com.comfort.app.theme.SheetTopShape,
                color = MaterialTheme.colorScheme.surface,
            ) {
                // Above the navigation bar: the window is edge to edge, and the buttons sat under
                // the bar's own buttons. The sheet's colour still runs down behind it.
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (details != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(details, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(16.dp))
                    // Same connected-group AssistChip pair as the Queue card's Pause/Cancel
                    // chips — two real, independent actions (not a mutually-exclusive selection),
                    // so AssistChip fits better than a Switch/FilterChip pairing would. A real M3
                    // Expressive ButtonGroup would additionally spring/morph shape on press, but
                    // its actual Kotlin API isn't reliably recoverable from this alpha's bytecode
                    // without a sources jar — not worth guessing blind at an unstable API's
                    // contract a second time (see groupedChipShape's own doc comment for the
                    // first attempt).
                    // Configure left, Instant right — same order as Home's Configure/Download pair
                    // (and Cancel left, Download right).
                    Row(modifier = Modifier.fillMaxWidth()) {
                        AssistChip(
                            onClick = { start.onClick { visible = false } },
                            modifier = Modifier.weight(1f).height(52.dp),
                            shape = groupedChipShape(0, 2, height = 52.dp),
                            border = AssistChipDefaults.assistChipBorder(enabled = true, borderColor = MaterialTheme.colorScheme.outline),
                            colors = AssistChipDefaults.assistChipColors(
                                labelColor = MaterialTheme.colorScheme.onSurface,
                                leadingIconContentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            leadingIcon = { Icon(start.icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text(start.label) } },
                        )
                        AssistChip(
                            onClick = { end.onClick { visible = false } },
                            modifier = Modifier.weight(1f).height(52.dp),
                            shape = groupedChipShape(1, 2, height = 52.dp),
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                leadingIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            border = null,
                            leadingIcon = { Icon(end.icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text(end.label) } },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

/** Runs the same listing pass SharePickerScreen itself would (see its own `preloadedResult` doc
 * comment) to decide, for *any* site — not a fixed host list — whether this share is a single
 * detected video, or a listing that contains multiple videos even mixed in with photos (an
 * Instagram carousel with two reels and a photo, say): either way DownloadPreviewSheet's
 * quality/trim/format/commands/filename controls are a much more useful landing spot than a
 * picker grid with nothing meaningful to pick between video items on. Downloading still proceeds
 * exactly like it already does for a single video — every item in the post, not just the videos,
 * still gets downloaded; this only changes which screen shows up, not what gets fetched. An
 * image-only listing, an unlistable link, or a genuine listing failure still falls through to the
 * existing SharePickerScreen item-picker unchanged, fed this same already-fetched result so it
 * isn't listed a second time. */
@Composable
private fun ShareRouter(url: String, router: LinkRouterViewModel, onFinished: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(url) { router.open(url) }
    val route by router.route.collectAsState()
    // Checked purely off the url — doesn't wait on the listing, so LoadingSheet's own "Download
    // now" button can already read "Redownload" the moment this screen opens.
    val isDuplicate by router.isDuplicate.collectAsState()

    // Same forceDuplicate reasoning for both buttons below: each already said "Redownload" when
    // this url is a duplicate, so tapping it is the confirmation.
    when (val current = route) {
        null, is LinkRoute.Listing -> LoadingSheet(
            onDismiss = onFinished,
            isDuplicate = isDuplicate,
            // Detection (the listing pass) can take a real few seconds on a slow/rate-limited
            // site — this lets an impatient share skip straight to a plain whole-URL download
            // instead of waiting it out, the same fire-and-forget shape Instant Share uses.
            onDownloadNow = {
                router.close()
                val app = context.applicationContext
                router.download(url, forceDuplicate = true) {
                    showShareToast(app, startedMessage(app, it))
                }
                onFinished()
            },
        )
        // The sheet's item checklist and edited title/artist go through too (found live,
        // 2026-09-24: these were once dropped here, so one picked carousel item saved all 13).
        is LinkRoute.Preview -> DownloadPreviewSheet(
            url = url,
            preloadedPreview = current.preloaded,
            onDismiss = onFinished,
            onDownload = { options ->
                val app = context.applicationContext
                router.download(url, options) {
                    showShareToast(app, addedMessage(app, it))
                }
                onFinished()
            },
            onSwitchToPhotoSheet = if (current.listing != null) ({ router.switchSheet() }) else null,
            onPreviewError = { err, timedOut -> router.fallbackToError(current.url, err, timedOut) },
        )
        is LinkRoute.Picker -> SharePickerSheet(
            url = url,
            preloadedResult = current.listing,
            router = router,
            onSwitchToVideoSheet = if (current.listing.isMixedPhotoVideo()) ({ router.switchSheet() }) else null,
            onFinished = onFinished,
        )
        // Neither engine knows the site: the in-app browser, to find the media on the page.
        is LinkRoute.Browse -> com.comfort.app.ui.main.WebBrowser(startUrl = url, onDismiss = onFinished)
        // A blocked site: said so, and the share closes.
        is LinkRoute.Blocked -> LaunchedEffect(current) {
            showShareToast(context.applicationContext, context.getString(R.string.site_x_is_blocked, current.site))
            onFinished()
        }
    }
}

/** The translucent bottom-sheet shell shared by every state this Activity can show (loading,
 * SharePickerScreen's picker) — pulled out so the brief "detecting whether this is a single
 * video" window before ShareRouter picks a real screen doesn't flash a bare spinner floating with
 * no sheet/scrim at all, which reads as broken rather than "still loading." */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingSheet(onDismiss: () -> Unit, isDuplicate: Boolean, onDownloadNow: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    val backOffset = rememberSheetBackOffset(visible) { visible = false }
    val drag = remember { SheetDragController() }
    val dragScope = rememberCoroutineScope()
    val dragDismissed = remember { BooleanArray(1) }
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val exitOvershootPx = remember(density) { with(density) { 64.dp.toPx() } }
    LaunchedEffect(visible) {
        if (!visible && !dragDismissed[0]) {
            delay(SHEET_EXIT_MS.toLong())
            onDismiss()
        }
    }
    fun releaseSheet(velocityPx: Float) {
        if (drag.dismissing) return
        val h = sheetHeightPx.takeIf { it > 0f } ?: with(density) { 280.dp.toPx() }
        if (shouldDismissSheet(drag.offset, velocityPx, h, density.density)) {
            drag.animateDismiss(dragScope, h, velocityPx, exitOvershootPx) {
                dragDismissed[0] = true
                onDismiss()
            }
        } else {
            drag.animateToOpen(dragScope, velocityPx)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { visible = false }
        )
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(com.comfort.app.theme.sheetOpenSpec(), initialOffsetY = { it }),
            exit = if (dragDismissed[0]) ExitTransition.None else slideOutVertically(SHEET_EXIT, targetOffsetY = { it }),
            modifier = Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, (drag.offset + backOffset.value).roundToInt()) },
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { sheetHeightPx = it.height.toFloat() }
                    .fillBelow(MaterialTheme.colorScheme.surface)
                    .pointerInput(drag) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (drag.dismissing) event.changes.forEach { it.consume() }
                            }
                        }
                    }
                    .draggable(
                        orientation = Orientation.Vertical,
                        enabled = !drag.dismissing,
                        state = rememberDraggableState { drag.dragBy(it) },
                        onDragStarted = { drag.cancelAnimation() },
                        onDragStopped = { velocity -> releaseSheet(velocity) },
                    ),
                shape = com.comfort.app.theme.SheetTopShape,
                color = MaterialTheme.colorScheme.surface,
            ) {
                // Its 280dp above the navigation bar: the window is edge to edge, and the Download
                // button sat under the bar's own buttons. The sheet's colour runs down behind it.
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().height(280.dp)) {
                    // Same wavy indicator + copy as SharePickerScreen's own LOADING state (see its
                    // ListingState.LOADING branch) — this sheet covers the exact same listing
                    // fetch, just before ShareRouter knows which real screen to hand off to, so it
                    // should read as a continuation of that same "looking at what's there" moment,
                    // not a different, unlabeled spinner.
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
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
                    // Detection can take a real few seconds on a slow/rate-limited site — this
                    // skips straight to a plain whole-URL download instead of waiting it out.
                    Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        // The preview sheet's Download button: 56 dp, fully rounded ends.
                        Button(
                            onClick = onDownloadNow,
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Icon(Icons.Outlined.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (isDuplicate) stringResource(R.string.redownload) else stringResource(R.string.download_action))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SharePickerSheet(
    url: String,
    preloadedResult: ListingResult? = null,
    router: LinkRouterViewModel,
    onSwitchToVideoSheet: (() -> Unit)? = null,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { visible = true }
    val backOffset = rememberSheetBackOffset(visible) { visible = false }

    val dragDismissed = remember { BooleanArray(1) }
    // Waits for the exit animation to actually play before finishing the Activity, instead of
    // cutting the sheet away mid-slide (skipped when already glided off-screen by drag).
    LaunchedEffect(visible) {
        if (!visible && !dragDismissed[0]) {
            delay(SHEET_EXIT_MS.toLong())
            onFinished()
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Invisible tap-to-dismiss catcher over the dimmed (window-level) area above the sheet.
        // No .background() here — drawing anything here is exactly what broke transparency.
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                ) { visible = false }
        )

        var sheetHeight by remember { mutableStateOf(280.dp) }
        val animatedHeight by animateDpAsState(targetValue = sheetHeight, label = "sheetHeight")
        var sheetHeightPx by remember { mutableFloatStateOf(0f) }

        val drag = remember { SheetDragController() }
        val dragScope = rememberCoroutineScope()
        val density = LocalDensity.current
        val exitOvershootPx = remember(density) { with(density) { 64.dp.toPx() } }
        fun releaseSheet(velocityPx: Float) {
            if (drag.dismissing) return
            val h = sheetHeightPx.takeIf { it > 0f } ?: with(density) { sheetHeight.toPx() }
            if (shouldDismissSheet(drag.offset, velocityPx, h, density.density)) {
                drag.animateDismiss(dragScope, h, velocityPx, exitOvershootPx) {
                    dragDismissed[0] = true
                    onFinished()
                }
            } else {
                drag.animateToOpen(dragScope, velocityPx)
            }
        }
        val pullDown = remember(density) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y >= 0f || drag.offset <= 0f) return Offset.Zero
                    val used = maxOf(available.y, -drag.offset)
                    drag.dragBy(used)
                    return Offset(0f, used)
                }
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                    drag.dragBy(available.y)
                    return Offset(0f, available.y)
                }
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (drag.offset <= 0f) return Velocity.Zero
                    releaseSheet(available.y)
                    return available
                }
                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    if (drag.offset > 0f && !drag.isAnimating) {
                        releaseSheet(0f)
                    }
                    return Velocity.Zero
                }
            }
        }
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(com.comfort.app.theme.sheetOpenSpec(), initialOffsetY = { it }),
            exit = if (dragDismissed[0]) ExitTransition.None else slideOutVertically(SHEET_EXIT, targetOffsetY = { it }),
            modifier = Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, (drag.offset + backOffset.value).roundToInt()) },
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(animatedHeight)
                    .onSizeChanged { sheetHeightPx = it.height.toFloat() }
                    .fillBelow(MaterialTheme.colorScheme.surface)
                    .pointerInput(drag) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (drag.dismissing) event.changes.forEach { it.consume() }
                            }
                        }
                    }
                    .draggable(
                        orientation = Orientation.Vertical,
                        enabled = !drag.dismissing,
                        state = rememberDraggableState { drag.dragBy(it) },
                        onDragStarted = { drag.cancelAnimation() },
                        onDragStopped = { velocity -> releaseSheet(velocity) },
                    )
                    .nestedScroll(pullDown),
                shape = com.comfort.app.theme.SheetTopShape,
                color = MaterialTheme.colorScheme.surface,
            ) {
                SharePickerScreen(
                    // Above the navigation bar (the window is edge to edge); in the app, the
                    // picker's ModalBottomSheet already keeps it clear.
                    modifier = Modifier.navigationBarsPadding(),
                    url = url,
                    onDismiss = { visible = false },
                    onDownload = { downloadUrl, opts ->
                        val app = context.applicationContext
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
                            showShareToast(app, startedMessage(app, it))
                        }
                        visible = false
                    },
                    onHeightChange = { sheetHeight = it },
                    preloadedResult = preloadedResult,
                    onRetry = { router.open(url) },
                    onSwitchToVideoSheet = onSwitchToVideoSheet,
                )
            }
        }
    }
}

// The last share's Toast, replaced by the next one rather than queued behind it.
private var lastShareToast: Toast? = null

/** A share's "started" Toast. It replaces the one still up instead of queueing behind it: a queued
 * Toast is checked again when its turn comes, by when this share screen has closed, and Android
 * drops a background app's Toasts past its quota (seen live: shares a second or two apart lost
 * every third one, "blocked and discarded"). Shown now, it's shown while the screen is up. */
private fun showShareToast(context: android.content.Context, message: String) {
    lastShareToast?.cancel()
    lastShareToast = Toast.makeText(context, message, Toast.LENGTH_SHORT).also { it.show() }
}
