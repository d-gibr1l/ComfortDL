package com.comfort.app.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.comfort.app.R
import com.comfort.app.music.MusicPlayer
import com.comfort.app.music.Song
import com.comfort.app.ui.icons.automirrored.rounded.QueueMusic
import com.comfort.app.ui.icons.outlined.AvTimer
import com.comfort.app.ui.icons.outlined.Bedtime
import com.comfort.app.ui.icons.outlined.Lyrics
import com.comfort.app.ui.icons.outlined.MusicNote
import com.comfort.app.ui.icons.outlined.Speed
import com.comfort.app.ui.icons.rounded.Pause
import com.comfort.app.ui.icons.rounded.SkipNext
import com.comfort.app.ui.icons.rounded.SkipPrevious

@Composable
internal fun LyricsPreviewHost(
    lyrics: com.comfort.app.music.Lyrics,
    live: Boolean,
    positionState: MutableLongState,
    lyricsOffset: Long,
    heldPositionRef: LongArray,
    onClick: () -> Unit,
    compact: Boolean,
    reachBelow: Dp,
    gapAbove: Dp,
    trackKey: String?,
    modifier: Modifier = Modifier,
) {
    val pos = if (live) {
        (positionState.longValue - lyricsOffset).also { heldPositionRef[0] = it }
    } else {
        heldPositionRef[0]
    }
    LyricsPreview(
        lyrics = lyrics,
        positionMs = pos,
        onClick = onClick,
        compact = compact,
        reachBelow = reachBelow,
        gapAbove = gapAbove,
        trackKey = trackKey,
        modifier = modifier,
    )
}

@Composable
internal fun LyricsViewHost(
    lyrics: com.comfort.app.music.Lyrics,
    positionState: MutableLongState,
    lyricsOffset: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    anchorFollowsHeight: Boolean = false,
) {
    LyricsView(
        lyrics = lyrics,
        positionMs = positionState.longValue - lyricsOffset,
        onSeek = onSeek,
        modifier = modifier,
        anchorFollowsHeight = anchorFollowsHeight,
    )
}

/** Into (or out of) full-screen lyrics: Material Symbols' expand / collapse content, at the
 * lyrics' bottom right. [progress] (read as it draws): how far into full screen the switch is;
 * the expand arrows turn into the collapse ones over it (one icon changing, not two swapped). */
@Composable
internal fun LyricsFullButton(
    full: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    progress: () -> Float = { if (full) 1f else 0f },
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    IconButton(
        onClick = {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
            onClick()
        },
        modifier = modifier.size(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            val tint = Ink.copy(alpha = 0.85f)
            // A quarter turn as one set of arrows gives way to the other.
            Icon(
                androidx.compose.ui.res.painterResource(R.drawable.ic_ms_expand_content),
                contentDescription = if (full) null else stringResource(R.string.lyrics_full_screen),
                tint = tint,
                modifier = Modifier.graphicsLayer {
                    val p = progress()
                    alpha = (1f - p * 2f).coerceIn(0f, 1f)
                    rotationZ = 90f * p
                },
            )
            Icon(
                androidx.compose.ui.res.painterResource(R.drawable.ic_ms_collapse_content),
                contentDescription = if (full) stringResource(R.string.lyrics_full_screen_exit) else null,
                tint = tint,
                modifier = Modifier.graphicsLayer {
                    val p = progress()
                    alpha = (p * 2f - 1f).coerceIn(0f, 1f)
                    rotationZ = -90f * (1f - p)
                },
            )
        }
    }
}

/** A song's cover for Coil (its Library thumbnail shown at once), or a music note without one.
 * When [fixedSizePx] is set, Coil decodes at a fixed size independent of layout constraints so
 * resizing the cover (e.g. when synced lyrics expand/collapse) never invalidates the cache or
 * triggers an async reload flicker, and preloaded neighbor covers hit the cache on frame 0. */
@Composable
internal fun CoverImage(
    song: Song?,
    blurred: Boolean,
    modifier: Modifier = Modifier,
    priorId: String? = null,
    fixedSizePx: Int? = null,
    onLoaded: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var failed by remember(song?.id, song?.cover) { mutableStateOf(false) }
    val request = remember(song?.id, song?.cover, blurred, fixedSizePx, priorId) {
        coil.request.ImageRequest.Builder(context).data(song?.cover)
            .apply {
                if (blurred) {
                    size(48)
                    precision(coil.size.Precision.INEXACT)
                    allowHardware(false)
                    transformations(SmallBlur)
                    // Its own key, so the next song's backdrop can show this one while it loads
                    // and melt smoothly from the old song's color mood into the new one.
                    song?.id?.let { memoryCacheKey("backdrop:$it") }
                    priorId?.let {
                        placeholderMemoryCacheKey("backdrop:$it")
                        crossfade(350)
                    }
                } else {
                    if (fixedSizePx != null) {
                        size(fixedSizePx)
                        precision(coil.size.Precision.INEXACT)
                        song?.id?.let { memoryCacheKey("cover:$it:$fixedSizePx") }
                    }
                    song?.placeholderKey?.takeIf { it.isNotEmpty() }?.let { placeholderMemoryCacheKey(it) }
                }
            }
            .build()
    }
    if (song?.cover != null && !failed) {
        AsyncImage(
            model = request,
            contentDescription = if (blurred) null else song.title,
            contentScale = ContentScale.Crop,
            onSuccess = { onLoaded?.invoke() },
            onError = { failed = true; onLoaded?.invoke() },
            modifier = modifier,
        )
    } else if (!blurred) {
        LaunchedEffect(song?.id, failed) { onLoaded?.invoke() }
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = Ink.copy(alpha = 0.5f), modifier = Modifier.size(96.dp))
        }
    }
}

/** Light status and navigation bar icons while this dark screen is up, the theme's after. */
@Composable
internal fun LightSystemBars(dark: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, dark) {
        val window = (view.context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val wasLightStatus = controller?.isAppearanceLightStatusBars
        val wasLightNav = controller?.isAppearanceLightNavigationBars
        // Dark icons on the white player.
        controller?.isAppearanceLightStatusBars = dark
        controller?.isAppearanceLightNavigationBars = dark
        onDispose {
            wasLightStatus?.let { controller.isAppearanceLightStatusBars = it }
            wasLightNav?.let { controller.isAppearanceLightNavigationBars = it }
        }
    }
}

internal fun formatTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

internal val SEEK_THUMB_WIDTH = 6.dp
internal val SEEK_THUMB_HEIGHT = 32.dp

/** The song's ⋯ menu, as Auxio's: a sheet from the bottom with the song at its top (cover, "Song",
 * title, artist and album), then the player's settings, song properties and share. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongMenu(
    song: Song?,
    lyricLine: Boolean,
    onLyricLineChange: (Boolean) -> Unit,
    // The song's lyrics timing, or null without timed lyrics (no Lyrics timing then).
    lyricsOffset: Long? = null,
    onLyricsTiming: () -> Unit = {},
) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var propertiesOpen by remember { mutableStateOf(false) }
    var sleepOpen by remember { mutableStateOf(false) }
    var speedOpen by remember { mutableStateOf(false) }
    var lyricsSourceOpen by remember { mutableStateOf(false) }
    var addToPlaylistOpen by remember { mutableStateOf(false) }
    var playlistsOpen by remember { mutableStateOf(false) }
    val hasFile = song != null && song.uri != android.net.Uri.EMPTY
    // Over the artwork's dark backdrop: a light fill while the menu is open, the dots stay white.
    IconButton(onClick = { open = true }, colors = com.comfort.app.ui.main.menuButtonColors(open, Ink.copy(alpha = 0.2f))) {
        Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more_options), tint = Ink)
    }
    if (open && song != null) {
        // An option opens its own sheet over this one; Back (or a tap outside, or a pull down)
        // from it comes back here, as a sub-page does. Closing this one too sent Back straight
        // out of the menu (reported).
        fun pick(action: () -> Unit) { action() }
        InWindowSheet(onDismiss = { open = false }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp))) {
                        CoverImage(song, blurred = false, modifier = Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.size(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.song),
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                        Text(
                            song.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        song.subtitle?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                androidx.compose.material3.HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                val isPrivateSong = com.comfort.app.data.PrivateVault.isPrivateUri(context, song.uri)
                SongMenuOption(Icons.Outlined.Settings, stringResource(R.string.nav_settings)) { pick { settingsOpen = true } }
                if (!isPrivateSong) {
                    SongMenuOption(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.add_to_playlist)) { pick { addToPlaylistOpen = true } }
                }
                SongMenuOption(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.playlists_title)) { pick { playlistsOpen = true } }
                SongMenuOption(Icons.Outlined.Bedtime, stringResource(R.string.sleep_timer), value = sleepTimerLabel()) { pick { sleepOpen = true } }
                val speed by com.comfort.app.music.MusicSettings.speed.value.collectAsState()
                val pitch by com.comfort.app.music.MusicSettings.pitch.value.collectAsState()
                SongMenuOption(
                    Icons.Outlined.Speed,
                    stringResource(R.string.speed_and_pitch),
                    value = if (speed == 1f && pitch == 1f) null else "${formatFactor(speed)} · ${formatFactor(pitch)}",
                ) { pick { speedOpen = true } }
                SongMenuOption(Icons.Outlined.Info, stringResource(R.string.song_properties), enabled = hasFile) { pick { propertiesOpen = true } }
                if (!isPrivateSong) {
                    val lyricsShown by com.comfort.app.music.lyrics.OnlineLyrics.shown.collectAsState()
                    SongMenuOption(
                        Icons.Outlined.Lyrics, stringResource(R.string.lyrics_source),
                        value = lyricsShown?.takeIf { it.songId == song.id && it.lyrics != null }?.let { it.source?.label ?: stringResource(R.string.lyrics_source_in_song) },
                    ) { pick { lyricsSourceOpen = true } }
                }
                if (lyricsOffset != null) SongMenuOption(
                    Icons.Outlined.AvTimer, stringResource(R.string.lyrics_timing),
                    value = lyricsOffset.takeIf { it != 0L }?.let { com.comfort.app.ui.viewer.subtitleOffsetLabel(it) },
                ) { pick { open = false; onLyricsTiming() } }
                SongMenuOption(Icons.Rounded.Share, stringResource(R.string.share), enabled = hasFile) {
                    pick {
                        // Leaves the app for the share sheet: the menu's done.
                        open = false
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                            .setType("audio/*")
                            .putExtra(android.content.Intent.EXTRA_STREAM, song.uri)
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { context.startActivity(android.content.Intent.createChooser(send, song.title)) }
                    }
                }
            }
        }
    }
    if (settingsOpen) MusicSettingsSheet(lyricLine, onLyricLineChange, onDismiss = { settingsOpen = false })
    if (sleepOpen) SleepTimerSheet(onDismiss = { sleepOpen = false })
    if (speedOpen) SpeedPitchSheet(onDismiss = { speedOpen = false })
    if (propertiesOpen && song != null) SongPropertiesSheet(song, onDismiss = { propertiesOpen = false })
    if (lyricsSourceOpen && song != null) LyricsSourceSheet(song, onDismiss = { lyricsSourceOpen = false })
    if (addToPlaylistOpen && song != null) AddToPlaylistInWindowSheet(
        songIds = setOf(song.id),
        onDismiss = { addToPlaylistOpen = false },
    )
    if (playlistsOpen) PlaylistsBrowserInWindowSheet(
        onDismiss = { playlistsOpen = false },
    )
}

/** One of the song menu's options: an icon and its name, the whole row a tap target. */
@Composable
private fun SongMenuOption(icon: ImageVector, label: String, enabled: Boolean = true, value: String? = null, onClick: () -> Unit) {
    val alpha = if (enabled) 1f else 0.38f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha), modifier = Modifier.size(24.dp))
        Spacer(Modifier.size(20.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            modifier = Modifier.weight(1f),
        )
        value?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** What the sleep timer is set to, for the menu: the time left, "End of song", or null when off. */
@Composable
internal fun sleepTimerLabel(): String? {
    val at by com.comfort.app.music.MusicSettings.sleepAt.collectAsState()
    val endOfSong by com.comfort.app.music.MusicSettings.sleepAtEndOfSong.collectAsState()
    if (endOfSong) return stringResource(R.string.sleep_end_of_song)
    val until = at ?: return null
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(lifecycleOwner, until) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                now = android.os.SystemClock.elapsedRealtime()
                kotlinx.coroutines.delay(1000)
            }
        }
    }
    val left = ((until - now) / 1000).coerceAtLeast(0)
    return "%d:%02d".format(left / 60, left % 60)
}

/** The queue state of Now Playing: the song playing as a bar at the top (cover, title and artist,
 * play/pause, next, its progress along the bottom) — a tap or a swipe down on it closes the queue
 * — and the queue under it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QueueLayout(
    state: com.comfort.app.music.MusicState,
    position: () -> Long,
    onCloseQueue: () -> Unit,
    coverModifier: Modifier,
    titleModifier: Modifier,
    panelModifier: Modifier,
    // Landscape's right side, beside the player's cover: no status bar room, no small cover.
    inPanel: Boolean = false,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(if (inPanel) Modifier else Modifier.windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.only(WindowInsetsSides.Top))),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onCloseQueue)
                .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Swipe the song (cover and title) sideways to change it, as on the mini player.
            val skip = rememberSwipeSkipState()
            SongTransition(modifier = Modifier.weight(1f).swipeToSkip(skip), skip = skip, state = state) { shown ->
                val isCurrent = shown?.id == state.song?.id
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!inPanel) {
                        Box((if (isCurrent) coverModifier else Modifier).size(52.dp).clip(RoundedCornerShape(10.dp))) {
                            CoverImage(shown, blurred = false, modifier = Modifier.fillMaxSize())
                        }
                        Spacer(Modifier.size(12.dp))
                    }
                    Column(modifier = Modifier.weight(1f).then(if (isCurrent) titleModifier else Modifier)) {
                        Text(shown?.title.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        shown?.artist?.let { Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), color = Ink.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            // Previous, play, next in any language (see MediaLtr).
            com.comfort.app.ui.MediaLtr { Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.OutlinedIconButton(
                // As the player's own: restarts the song, or goes back one near its start.
                onClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); MusicPlayer.previous() },
                border = androidx.compose.foundation.BorderStroke(1.dp, Ink.copy(alpha = 0.5f)),
                colors = IconButtonDefaults.outlinedIconButtonColors(contentColor = Ink),
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(R.string.widget_music_previous))
            }
            Spacer(Modifier.size(6.dp))
            FilledIconButton(
                onClick = MusicPlayer::togglePlay,
                shape = RoundedCornerShape(12.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Ink, contentColor = Paper),
                modifier = Modifier.size(width = 48.dp, height = 44.dp),
            ) {
                Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = if (state.isPlaying) stringResource(R.string.widget_music_pause) else stringResource(R.string.widget_music_play))
            }
            Spacer(Modifier.size(6.dp))
            androidx.compose.material3.OutlinedIconButton(
                onClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); MusicPlayer.next() },
                enabled = state.hasNext,
                border = androidx.compose.foundation.BorderStroke(1.dp, Ink.copy(alpha = 0.5f)),
                colors = IconButtonDefaults.outlinedIconButtonColors(contentColor = Ink),
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.widget_music_next))
            }
            } }
        }
        com.comfort.app.ui.MediaLtr {
        androidx.compose.material3.LinearProgressIndicator(
            progress = { if (state.duration > 0) (position().toFloat() / state.duration).coerceIn(0f, 1f) else 0f },
            color = Ink,
            trackColor = Ink.copy(alpha = 0.25f),
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(3.dp),
        )
        }
        Spacer(Modifier.height(8.dp))
        // A pull down on the list once it's at its top closes the queue too, as one on the header
        // above does (the list took those drags for itself, so only the header did). Watched, not
        // taken: the list still stretches under the finger as it's pulled.
        val closeAfter = with(androidx.compose.ui.platform.LocalDensity.current) { 120.dp.toPx() }
        val pullToClose = remember(onCloseQueue) {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                var pulled = 0f
                override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput && available.y > 0f) pulled += available.y
                    return androidx.compose.ui.geometry.Offset.Zero
                }
                override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                    // Not when flung back up at the end of it.
                    if (pulled > closeAfter && available.y >= 0f) {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                        onCloseQueue()
                    }
                    pulled = 0f
                    return androidx.compose.ui.unit.Velocity.Zero
                }
            }
        }
        // See-through: the queue stays on the player's own dark, blurred-cover backdrop.
        androidx.compose.material3.Surface(
            shape = com.comfort.app.theme.SheetTopShape,
            color = Ink.copy(alpha = 0.06f),
            contentColor = Ink,
            modifier = panelModifier.fillMaxSize().nestedScroll(pullToClose),
        ) {
            QueuePanel(headerScrolls = inPanel)
        }
    }
}

/** A cover blurred for the player's backdrop: shrunk to 48 px and box-blurred there (three passes,
 * close to a Gaussian), then drawn scaled up, which smooths it further. Done once per cover, not
 * on every frame as a blur on the layer was. */
internal object SmallBlur : coil.transform.Transformation {
    override val cacheKey = "player-backdrop-blur-1"

    override suspend fun transform(input: android.graphics.Bitmap, size: coil.size.Size): android.graphics.Bitmap {
        val scale = 48f / maxOf(input.width, input.height)
        val w = (input.width * scale).toInt().coerceAtLeast(1)
        val h = (input.height * scale).toInt().coerceAtLeast(1)
        val soft = if (input.config == android.graphics.Bitmap.Config.ARGB_8888) {
            input
        } else {
            input.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        }
        val small = if (soft.width == w && soft.height == h) {
            soft
        } else {
            android.graphics.Bitmap.createScaledBitmap(soft, w, h, true)
        }
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== soft && small !== input) small.recycle()
        if (soft !== input) soft.recycle()
        val tmp = IntArray(w * h)
        repeat(3) {
            boxBlur(px, tmp, w, h, 3, horizontal = true)
            boxBlur(tmp, px, w, h, 3, horizontal = false)
        }
        return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
    }

    private fun boxBlur(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        for (line in 0 until lines) {
            for (i in 0 until len) {
                var a = 0; var rr = 0; var g = 0; var b = 0; var n = 0
                for (k in -r..r) {
                    val j = (i + k).coerceIn(0, len - 1)
                    val c = src[if (horizontal) line * w + j else j * w + line]
                    a += c ushr 24; rr += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
                }
                dst[if (horizontal) line * w + i else i * w + line] = ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
            }
        }
    }
}

/** [first] then [second], one under the other in the column; in landscape, side by side ([first]
 * as wide as it is, [second] the rest, centred on the height). */
@Composable
internal fun ColumnScope.PortraitOrSideBySide(
    landscape: Boolean,
    first: @Composable ColumnScope.() -> Unit,
    second: @Composable ColumnScope.() -> Unit,
) {
    if (!landscape) {
        first()
        second()
    } else {
        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) { first() }
            Column(
                Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { second() }
        }
    }
}

/** Whether the compact synced-lyrics bar under the cover should occupy space. Holds an already-open
 * bar steady while the next song's local/cached lyrics check is still running so switching between
 * songs with lyrics never collapses and re-expands the album cover above it. */
internal fun shouldShowLyricsPreviewBar(
    hasSyncedLyrics: Boolean,
    lyricsShown: Boolean,
    lyricLineEnabled: Boolean,
    linesHidden: Boolean,
    wasOpen: Boolean,
    lyricsLoading: Boolean,
    hasHeldLyrics: Boolean,
): Boolean {
    if (lyricsShown || !lyricLineEnabled || linesHidden) return false
    if (hasSyncedLyrics) return true
    return wasOpen && lyricsLoading && hasHeldLyrics
}
