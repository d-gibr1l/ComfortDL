package com.comfort.app.ui.main

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.comfort.app.R
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.ui.icons.automirrored.outlined.OpenInNew
import com.comfort.app.ui.icons.outlined.*
import com.comfort.app.ui.icons.rounded.*

/**
 * The media worth downloading from the page, best first (MediaSniffer.ranked): a preview (the
 * picture itself for an image), what it is and how big, and a download button; the first row is
 * marked as the best match. A queued row shows a check instead. Empty, it says what usually helps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CaughtMediaSheet(
    shown: List<com.comfort.app.util.MediaSniffer.Caught>,
    queued: Set<String>,
    pieceBuilt: Boolean,
    drmProtected: Boolean,
    streamPicture: String?,
    frameOf: suspend (com.comfort.app.util.MediaSniffer.Caught) -> android.graphics.Bitmap?,
    private: Boolean = false,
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
                        leadingContent = { MediaThumb(item, streamPicture, frameOf, private = private) },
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
                        FilledTonalButton(onClick = onRecord, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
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
    private: Boolean = false,
) {
    val context = LocalContext.current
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
            val thumbModel = remember(picture, private) {
                if (private) {
                    coil.request.ImageRequest.Builder(context)
                        .data(picture)
                        .diskCachePolicy(coil.request.CachePolicy.DISABLED)
                        .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                        .build()
                } else {
                    picture
                }
            }
            coil.compose.AsyncImage(
                model = thumbModel,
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
internal suspend fun queueCaught(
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
    // True when queued from a private browser tab: skips normal Settings cookies and scrubs
    // temporary private-tab cookies immediately when the download finishes or fails.
    privateSession: Boolean = false,
) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    // Clean URL identically to DownloadDispatcher.enqueueDownload so BrowserCookies' key matches
    // the stored DownloadEntity.url even when LinkCleaner strips tracking parameters.
    val cleanedUrl = com.comfort.app.data.LinkCleaner.cleanIfOn(context, item.url.trim())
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
        com.comfort.app.data.BrowserCookies.save(context, cleanedUrl, cookies, privateSession = privateSession)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserHowToSheet(onDismiss: () -> Unit) {
    AppBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = com.comfort.app.theme.SheetTopShape,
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

internal data class BrowserLongPressHit(
    val mediaKind: String, // "image", "video", or ""
    val mediaSrc: String,
    val poster: String,
    val linkHref: String,
    val label: String,
)

internal class BrowserHitBridge(
    private val nonce: String,
    private val onHitCallback: (BrowserLongPressHit) -> Unit,
) {
    @android.webkit.JavascriptInterface
    fun onHit(json: String) {
        if (json.length > 16_384) return
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return
        if (o.optString("n") != nonce) return
        fun safeHttpUrl(raw: String): String =
            raw.trim().take(2048).takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }.orEmpty()
        val mediaKind = o.optString("mediaKind").takeIf { it == "image" || it == "video" }.orEmpty()
        val mediaSrc = safeHttpUrl(o.optString("mediaSrc"))
        val poster = safeHttpUrl(o.optString("poster"))
        val linkHref = safeHttpUrl(o.optString("linkHref"))
        val label = o.optString("label").trim().take(120)
        if (mediaSrc.isEmpty() && poster.isEmpty() && linkHref.isEmpty()) return
        onHitCallback(BrowserLongPressHit(mediaKind, mediaSrc, poster, linkHref, label))
    }
}

// Long-press hit-test script (adapted from Maglev's mediaHitScript, GPL-3.0):
// Detects images, videos (including behind transparent overlays via elementsFromPoint), and links.
// Calls preventDefault() on contextmenu ONLY when media or a link is hit so plain text selection stays intact.
internal fun buildLongPressHitScript(nonce: String): String = """
(function () {
  try {
    if (window.__comfortHit) return;
    Object.defineProperty(window, '__comfortHit', { value: 1, enumerable: false });
    var N = "$nonce";
    var stringify = JSON.stringify;
    var hitBridgeObj = window.ComfortHit;
    var sendHitFn = (hitBridgeObj && typeof hitBridgeObj.onHit === 'function') ? hitBridgeObj.onHit.bind(hitBridgeObj) : null;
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
    function esc(v) {
      return '"' + String(v || '').replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/\n/g, '\\n').replace(/\r/g, '\\r').replace(/\t/g, '\\t') + '"';
    }
    function send(o) {
      var now = Date.now();
      if (now - lastAt < 800) return;
      lastAt = now;
      try {
        var fn = sendHitFn || (window.ComfortHit && typeof window.ComfortHit.onHit === 'function' ? window.ComfortHit.onHit.bind(window.ComfortHit) : null);
        if (fn) {
          var payload = '{"n":' + esc(o.n) + ',"mediaKind":' + esc(o.mediaKind) + ',"mediaSrc":' + esc(o.mediaSrc) + ',"poster":' + esc(o.poster) + ',"linkHref":' + esc(o.linkHref) + ',"label":' + esc(o.label) + '}';
          fn(payload);
        }
      } catch (e) {}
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
internal fun BrowserLongPressSheet(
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
    val previewRequest = remember(previewImage, pageUrl, userAgent, private) {
        previewImage?.takeIf { raw ->
            val parsed = runCatching { java.net.URL(raw) }.getOrNull() ?: return@takeIf false
            val host = parsed.host?.lowercase()?.trimEnd('.')?.removePrefix("[")?.removeSuffix("]") ?: return@takeIf false
            if (host.isBlank() || host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal")
            ) return@takeIf false
            if (host.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' }) {
                val addr = runCatching { java.net.InetAddress.getByName(host) }.getOrNull()
                if (addr != null && com.comfort.app.util.MediaSniffer.isNonPublicAddress(addr)) return@takeIf false
            }
            true
        }?.let { url ->
            val pageSite = com.comfort.app.util.MediaSniffer.registrableDomainOf(pageUrl)
            val imgSite = com.comfort.app.util.MediaSniffer.registrableDomainOf(url)
            val sameSite = pageSite != null && pageSite == imgSite
            coil.request.ImageRequest.Builder(context)
                .data(url)
                .apply {
                    if (userAgent.isNotBlank()) addHeader("User-Agent", userAgent)
                    if (pageUrl.startsWith("http")) addHeader("Referer", pageUrl)
                    if (sameSite) {
                        runCatching { PrivateBrowsing.cookies(private)?.getCookie(url) }.getOrNull()
                            ?.takeIf { it.isNotBlank() }?.let { addHeader("Cookie", it) }
                    }
                    if (private) {
                        diskCachePolicy(coil.request.CachePolicy.DISABLED)
                        memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                    }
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
        shape = com.comfort.app.theme.SheetTopShape,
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
