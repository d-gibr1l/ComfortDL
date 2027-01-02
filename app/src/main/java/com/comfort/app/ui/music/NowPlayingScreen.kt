package com.comfort.app.ui.music

import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import com.comfort.app.ui.icons.outlined.MusicNote
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import com.comfort.app.ui.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import com.comfort.app.ui.icons.rounded.SkipNext
import com.comfort.app.ui.icons.rounded.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import com.comfort.app.ui.icons.outlined.Lyrics
import com.comfort.app.ui.icons.outlined.AvTimer
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import com.comfort.app.ui.icons.outlined.Bedtime
import com.comfort.app.ui.icons.outlined.Speed
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import kotlin.math.roundToInt
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.comfort.app.music.MusicPlayer
import com.comfort.app.music.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import androidx.compose.animation.togetherWith
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.MoreVert
import com.comfort.app.ui.icons.automirrored.rounded.QueueMusic
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.repeatOnLifecycle

/**
 * The music player's full screen: the song's cover blurred behind, the cover, title and
 * artist · album, a seek bar, and shuffle / previous / play-pause / next / repeat. Opened from the
 * mini player, by tapping a song, or from the music notification; collapsed by the arrow or Back
 * (the music goes on — [MusicPlayer] plays in the background).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
fun NowPlayingScreen(
    onClose: () -> Unit,
    // Whether it's (being) shown: false while it slides out after closing.
    showing: Boolean = true,
    // Whether it's on screen (open or animating in/out); false while pre-warmed & hidden.
    active: Boolean = true,
    // Whether the open/close slide has finished: pauses 100ms position polling and wave ticks
    // during the 400ms slide so the player translates as one static cached layer with zero jank.
    settled: Boolean = true,
    // Whether it's being dragged away from its place (what's under it then shows).
    onDragged: (Boolean) -> Unit = {},
    // True when opening in place (cover flight / fade-rise at wrapper translationY = 0) so
    // CoverFlight.sheetCover can be recorded on frame 0 without leaking a bottom-slide offset.
    openInPlace: Boolean = false,
    // Separate backdrop & controls reveal lambdas read in graphicsLayer during cover-flight/morph.
    backdropAlpha: () -> Float = { 1f },
    controlsAlpha: () -> Float = { 1f },
    controlsOffsetY: () -> Float = { 0f },
    canMorphToMini: () -> Boolean = { false },
    onSheetDragStart: () -> Unit = {},
    onSheetDragDelta: (Float) -> Unit = {},
    onSheetDragEnd: (velocityY: Float) -> Unit = {},
    onSheetDragCancel: () -> Unit = {},
    onMorphSuppressedChange: (Boolean) -> Unit = {},
) {
    // Music settings › Cover background off, in light mode: a white player (PlayerInk).
    val coverBackdropOn by com.comfort.app.music.MusicSettings.coverBackground.value.collectAsState()
    val playerLight = !coverBackdropOn && MaterialTheme.colorScheme.background.luminance() > 0.5f
    androidx.compose.runtime.CompositionLocalProvider(LocalPlayerLight provides playerLight) {
        NowPlayingContent(
            onClose = onClose,
            showing = showing,
            active = active,
            settled = settled,
            onDragged = onDragged,
            openInPlace = openInPlace,
            backdropAlpha = backdropAlpha,
            controlsAlpha = controlsAlpha,
            controlsOffsetY = controlsOffsetY,
            canMorphToMini = canMorphToMini,
            onSheetDragStart = onSheetDragStart,
            onSheetDragDelta = onSheetDragDelta,
            onSheetDragEnd = onSheetDragEnd,
            onSheetDragCancel = onSheetDragCancel,
            onMorphSuppressedChange = onMorphSuppressedChange,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
private fun NowPlayingContent(
    onClose: () -> Unit,
    showing: Boolean,
    active: Boolean,
    settled: Boolean,
    onDragged: (Boolean) -> Unit,
    openInPlace: Boolean,
    backdropAlpha: () -> Float,
    controlsAlpha: () -> Float,
    controlsOffsetY: () -> Float,
    canMorphToMini: () -> Boolean,
    onSheetDragStart: () -> Unit,
    onSheetDragDelta: (Float) -> Unit,
    onSheetDragEnd: (velocityY: Float) -> Unit,
    onSheetDragCancel: () -> Unit,
    onMorphSuppressedChange: (Boolean) -> Unit,
) {
    val state by MusicPlayer.state.collectAsState()
    val shownState = rememberReturnMusicState(state, enabled = active)
    val song = state.song
    val shownSong = shownState.song
    // Back closes it as the chevron does (closeToMini, below).
    val closeToMiniRef = remember { arrayOfNulls<() -> Unit>(1) }
    BackHandler(enabled = active, onBack = { (closeToMiniRef[0] ?: onClose)() })
    // Declared after the player's own, so it runs first while the queue is open.
    // Gated on `settled` (not `active`) so opening doesn't trigger a WindowManager insets
    // relayout on frame 0 while the sheet is still at the bottom of the screen.
    if (settled) LightSystemBars(dark = LocalPlayerLight.current)

    // The song's lyrics (from its own tags), and whether they're shown in place of the cover.
    val context = androidx.compose.ui.platform.LocalContext.current
    // Its own (from its tags), unless a web source's are better or one is picked in the
    // Lyrics source sheet (OnlineLyrics): looked up once the song's length is known.
    var ownLyricsEntry by remember { mutableStateOf<Pair<String, com.comfort.app.music.Lyrics?>?>(null) }
    val ownLyrics = ownLyricsEntry?.takeIf { it.first == song?.id }?.second
    val onlineLyricsEnabled by com.comfort.app.music.MusicSettings.onlineLyrics.value.collectAsState()
    val lyricsProvider by com.comfort.app.music.MusicSettings.lyricsProvider.value.collectAsState()
    // Song id whose fast local + disk-cached lyrics check has finished, so an open lyrics bar stays
    // steady during song switches instead of collapsing & re-expanding the cover above it.
    var lyricsCheckedId by remember { mutableStateOf<String?>(null) }
    // Defer lyrics I/O and OnlineLyrics lookup until the opening animation settles so synced lyric
    // lines never pop in mid-flight and shift the cover's destination rectangle.
    LaunchedEffect(song?.uri, onlineLyricsEnabled, lyricsProvider, settled) {
        val current = song ?: return@LaunchedEffect
        if (!settled) return@LaunchedEffect
        val isPrivateSong = com.comfort.app.data.PrivateVault.isPrivateUri(context, current.uri)
        val lookUp = onlineLyricsEnabled && !isPrivateSong
        val effectiveProvider = if (isPrivateSong) com.comfort.app.music.MusicSettings.LYRICS_IN_SONG else lyricsProvider
        val own = com.comfort.app.music.Lyrics.load(context, current.uri)
        ownLyricsEntry = current.id to own
        com.comfort.app.music.lyrics.OnlineLyrics.warmCached(current, own, lookUp, effectiveProvider)
        lyricsCheckedId = current.id
        if (!lookUp) return@LaunchedEffect
        val length = MusicPlayer.state.first { it.duration > 0 }.duration
        com.comfort.app.music.lyrics.OnlineLyrics.settle(current, own, length, lookUp, effectiveProvider)
    }
    val pickedLyrics by com.comfort.app.music.lyrics.OnlineLyrics.shown.collectAsState()
    val isCurrentPrivate = remember(song?.uri) {
        song?.uri?.let { com.comfort.app.data.PrivateVault.isPrivateUri(context, it) } == true
    }
    val peekedLyrics = remember(song?.id, lyricsProvider, settled, onlineLyricsEnabled, isCurrentPrivate) {
        if (!settled || !onlineLyricsEnabled || isCurrentPrivate) null
        else song?.id?.let { com.comfort.app.music.lyrics.OnlineLyrics.peek(it, lyricsProvider) }
    }
    val lyrics = pickedLyrics?.takeIf {
        it.songId == song?.id && (it.source == null || (onlineLyricsEnabled && !isCurrentPrivate))
    }?.lyrics ?: ownLyrics ?: peekedLyrics
    var showLyrics by remember { mutableStateOf(false) }
    // The two lyric lines under the cover, on or off (the top bar's lyrics button), kept.
    val playerPrefs = androidx.compose.ui.platform.LocalContext.current.let { remember { it.getSharedPreferences("music_player", android.content.Context.MODE_PRIVATE) } }
    var lyricLine by remember { mutableStateOf(playerPrefs.getBoolean(KEY_LYRIC_LINE, true)) }
    // The lines hidden from the top bar's lyrics button, with Lyric lines on in Music settings
    // (that setting is whether the button works the lines at all); kept for next time.
    var linesHidden by remember { mutableStateOf(playerPrefs.getBoolean(KEY_LYRIC_LINE_HIDDEN, false)) }
    val lyricsShown = showLyrics && lyrics != null
    // This song's lyrics timing (LyricsOffsets): shown that much later (or earlier) than timed.
    // The lyrics read the position less it; their taps seek to the line plus it.
    val lyricsOffset = song?.let { com.comfort.app.music.lyrics.LyricsOffsets.get(context, it.id) } ?: 0L
    // Adjusting it (⋮ › Lyrics timing): the full lyrics, with the timing steps in place of the
    // playback buttons.
    var lyricsTiming by remember { mutableStateOf(false) }
    // The timing as it was when that began: Cancel puts it back.
    var timingStart by remember { mutableLongStateOf(0L) }
    val cancelTiming = {
        song?.let { com.comfort.app.music.lyrics.LyricsOffsets.set(context, it.id, timingStart) }
        lyricsTiming = false
    }
    if (!lyricsShown || !lyrics.synced) lyricsTiming = false
    // Full-screen lyrics (the expand button at the lyrics' bottom right): the lyrics alone over
    // the backdrop, everything else and the system bars hidden. Only while the lyrics are up.
    var lyricsFull by remember { mutableStateOf(false) }
    if (!lyricsShown || lyricsTiming) lyricsFull = false

    val positionState = remember { mutableLongStateOf(MusicPlayer.position()) }
    var positionPlayId by remember { mutableIntStateOf(state.playId) }
    // What the bar shows: glides to [positionState] as the player opens or the app comes back, instead
    // of jumping there. Kept as State<Long> and read only inside leaf composables so 100 ms ticks
    // never recompose NowPlayingContent, CoverCarousel, or PlaybackButtons.
    val shownPositionState = rememberGlidingPosition { positionState.longValue }
    val dragPositionState = remember { mutableStateOf<Float?>(null) }
    // Synced lyrics move on line by line (the full view, or the two lines under the cover), so
    // the position is read more often for them.
    val followLyrics = lyrics?.synced == true
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, active, settled, state.isPlaying, state.playId, song?.id, followLyrics, state.seekId) {
        if (!active) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            positionState.longValue = MusicPlayer.position()
            positionPlayId = state.playId
            if (!settled) return@repeatOnLifecycle
            while (state.isPlaying) {
                delay(if (followLyrics) 100 else 250)
                positionState.longValue = MusicPlayer.position()
            }
        }
    }
    // The cover eases back a little while paused, as in most music players. Hold at 1f only during
    // a first-song opening flight before it has settled — never while dragging down or closing a paused player.
    var hasSettledThisOpen by remember { mutableStateOf(false) }
    LaunchedEffect(active, settled) {
        if (!active) hasSettledThisOpen = false
        else if (settled) hasSettledThisOpen = true
    }
    val holdFullScaleForOpen = showing && !settled && !hasSettledThisOpen && openInPlace && !CoverFlight.morphing
    val coverScale by animateFloatAsState(
        if (shownState.isPlaying || holdFullScaleForOpen) 1f else 0.9f,
        label = "coverScale",
    )

    var heldPreviewLyrics by remember { mutableStateOf<com.comfort.app.music.Lyrics?>(null) }
    var heldPreviewSongId by remember { mutableStateOf<String?>(null) }
    val heldPreviewPositionMs = remember { longArrayOf(0L) }
    var wasLyricsBarOpen by remember { mutableStateOf(false) }
    // Hold off swapping LyricsPanel or resizing the lyrics bar until the 240ms cover nudge &
    // crossfade finishes, so songs with lyrics animate at the same locked frame rate as songs
    // without lyrics (and rapid swipes never rebuild LyricsPanel for skipped tracks).
    var settledLyricsSongId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(song?.id, settled, lyricsShown) {
        val id = song?.id ?: return@LaunchedEffect
        if (!settled) return@LaunchedEffect
        if (settledLyricsSongId != null && settledLyricsSongId != id && !lyricsShown) {
            delay(260)
        }
        settledLyricsSongId = id
    }
    val lyricsTransitioning = settled && song != null && settledLyricsSongId != null && settledLyricsSongId != song.id
    val syncedLyrics = if (lyricsTransitioning) null else lyrics?.takeIf { it.synced }
    if (syncedLyrics != null && song != null) {
        heldPreviewLyrics = syncedLyrics
        heldPreviewSongId = song.id
    }
    val lyricsLoading = settled && song != null && (lyricsTransitioning || lyricsCheckedId != song.id)
    val lyricsBarVisible = shouldShowLyricsPreviewBar(
        hasSyncedLyrics = syncedLyrics != null,
        lyricsShown = lyricsShown,
        lyricLineEnabled = lyricLine,
        linesHidden = linesHidden,
        wasOpen = wasLyricsBarOpen,
        lyricsLoading = lyricsLoading,
        hasHeldLyrics = heldPreviewLyrics != null,
    )
    LaunchedEffect(lyricsBarVisible) { wasLyricsBarOpen = lyricsBarVisible }
    val lyricTextAlpha by animateFloatAsState(
        targetValue = if (syncedLyrics != null) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(120),
        label = "lyricTextAlpha",
    )

    // Swipe down: the screen follows and, far enough, closes to the mini player. Swipe up: the queue.
    var showQueue by remember { mutableStateOf(false) }
    val dragY = remember { androidx.compose.animation.core.Animatable(0f) }
    // Shown again before its slide out had finished (a song tapped right after a swipe down): the
    // same screen comes back, still pushed down off the bottom by that swipe — open, but out of
    // sight, the mini player hidden under it. Back where it belongs as it reopens.
    // As it closes, the cover's own way down (see closeToMini): it eases into the mini player's
    // over the same time the player takes to go all the way down.
    var coverClosing by remember { mutableStateOf<androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>?>(null) }
    LaunchedEffect(showing, active) {
        if (showing) coverClosing = null
        if (showing && dragY.value != 0f) dragY.snapTo(0f)
        if (!active) {
            coverClosing = null
            showQueue = false
            showLyrics = false
            lyricsTiming = false
            wasLyricsBarOpen = false
            heldPreviewLyrics = null
            heldPreviewSongId = null
            settledLyricsSongId = null
            lyricsCheckedId = null
            if (dragY.value != 0f) dragY.snapTo(0f)
        }
    }
    // Dragged down, the cover comes away from the player towards the mini player (CoverFlight).
    androidx.compose.runtime.SideEffect { CoverFlight.song = song }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { dragY.value > 0f && !showQueue }.collect { down ->
            CoverFlight.drag = if (down) ({ coverClosing?.value ?: dragY.value }) else null
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { CoverFlight.drag = null } }
    val latestOnDragged by androidx.compose.runtime.rememberUpdatedState(onDragged)
    LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { dragY.value != 0f }.collect { latestOnDragged(it) } }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val closeAfter = with(density) { 120.dp.toPx() }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val queueAfter = with(density) { 60.dp.toPx() }
    // Closed (chevron, Back, or let go far enough down): the player goes all the way down off the
    // screen, its cover settling on the mini player's on the way (CoverFlight); without the mini
    // player to go to, it just closes (sliding out).
    val rootView = androidx.compose.ui.platform.LocalView.current.rootView
    val screenHeight = rootView.height.toFloat().takeIf { it > 0f } ?: with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val closeToMini: () -> Unit = {
        if (!showQueue && !lyricsShown && canMorphToMini()) {
            onClose()
        } else {
            val landing = CoverFlight.landingDrag()
            if (landing == null || showQueue) onClose()
            else scope.launch {
                // The cover eases into the mini player's cover, slowing as it arrives; the player goes
                // all the way down in the same time.
                val start = dragY.value.coerceAtLeast(0f)
                val left = ((landing - start) / landing).coerceIn(0f, 1f)
                val spec = androidx.compose.animation.core.tween<Float>(
                    (450 * left).toInt().coerceAtLeast(240),
                    easing = if (start > 0f) androidx.compose.animation.core.LinearOutSlowInEasing else androidx.compose.animation.core.FastOutSlowInEasing,
                )
                val cover = androidx.compose.animation.core.Animatable(start.coerceAtMost(landing))
                coverClosing = cover
                val coverDone = launch { cover.animateTo(landing, spec) }
                dragY.animateTo(screenHeight, spec)
                coverDone.join()
                onClose()
            }
        }
    }
    closeToMiniRef[0] = closeToMini
    androidx.compose.runtime.SideEffect {
        onMorphSuppressedChange(showQueue || lyricsShown)
    }
    val latestCanMorphToMini by androidx.compose.runtime.rememberUpdatedState(canMorphToMini)
    val latestOnSheetDragStart by androidx.compose.runtime.rememberUpdatedState(onSheetDragStart)
    val latestOnSheetDragDelta by androidx.compose.runtime.rememberUpdatedState(onSheetDragDelta)
    val latestOnSheetDragEnd by androidx.compose.runtime.rememberUpdatedState(onSheetDragEnd)
    val latestOnSheetDragCancel by androidx.compose.runtime.rememberUpdatedState(onSheetDragCancel)
    val latestShowQueue by androidx.compose.runtime.rememberUpdatedState(showQueue)
    val latestLyricsShown by androidx.compose.runtime.rememberUpdatedState(lyricsShown)

    // Landscape: the cover on the left, the controls (or the queue, in their place) on the right.
    val landscapeLayout = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // Back: the queue first, then the full lyrics, then the player (the last one declared runs first).
    BackHandler(enabled = active && lyricsShown) { showLyrics = false }
    BackHandler(enabled = active && lyricsTiming) { cancelTiming() }
    BackHandler(enabled = active && showQueue) { showQueue = false }
    BackHandler(enabled = active && lyricsFull) { lyricsFull = false }
    // The system bars hidden while full screen. A swipe from the edge brings them back as the
    // ordinary see-through bars (BEHAVIOR_DEFAULT: the "transient" bars of the swipe behaviour
    // came over a 40% black band Android draws and no app can change), and they go again after
    // [BARS_REHIDE_MS] without a touch.
    val window = androidx.activity.compose.LocalActivity.current?.window
    val hostView = androidx.compose.ui.platform.LocalView.current
    val barsController = remember(window, hostView) { window?.let { androidx.core.view.WindowCompat.getInsetsController(it, hostView) } }
    androidx.compose.runtime.DisposableEffect(active && lyricsFull) {
        // Taken now: read again in onDispose it's already the new value (false), and the bars
        // stayed hidden after leaving full screen.
        val hid = active && lyricsFull
        if (hid) {
            barsController?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            barsController?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if (hid) barsController?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    // Touches in full screen, to hold back hiding the bars a swipe brought back while in use.
    var fullTouches by remember { mutableIntStateOf(0) }
    val barsShown = WindowInsets.statusBars.getTop(LocalDensity.current) > 0 ||
        WindowInsets.navigationBars.getBottom(LocalDensity.current) > 0
    LaunchedEffect(active && lyricsFull, barsShown, fullTouches) {
        if (active && lyricsFull && barsShown) {
            delay(BARS_REHIDE_MS)
            barsController?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
    val fullFade by androidx.compose.animation.core.animateFloatAsState(
        if (lyricsFull) 1f else 0f,
        androidx.compose.animation.core.tween(380, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "lyricsFull",
    )
    // The player's own layout (title, bar, buttons) going out under full-screen lyrics and coming
    // back: its own softer curve, slow at both ends. On the lyrics' curve (quick off the mark) the
    // controls all but blinked out in the first frames.
    val controlsFade by androidx.compose.animation.core.animateFloatAsState(
        if (lyricsFull) 1f else 0f,
        androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.CubicBezierEasing(0.45f, 0f, 0.55f, 1f)),
        label = "controlsFade",
    )
    // Where the full lyrics sit in the player (in the window): full-screen lyrics grow out of
    // there, and go back into it on the way out.
    var lyricsInPlace by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    // Full-screen lyrics up, or on their way in or out: they stand in for the full lyrics.
    val fullUp = lyricsFull || fullFade > 0f

    // While switching to a new track (before its duration & fresh position arrive), return 0 so the
    // seek bar and elapsed timestamp never flash the previous song's timestamp on the new song.
    val displayPositionProvider: () -> Long = remember(positionPlayId, state.playId, state.duration) {
        {
            if (positionPlayId == state.playId && state.duration > 0L) shownPositionState.value else 0L
        }
    }
    val seekBarPositionProvider: () -> Long = remember(displayPositionProvider, state.duration) {
        {
            dragPositionState.value?.let { (it * state.duration).toLong() } ?: displayPositionProvider()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val down = if (showQueue) 0f else dragY.value.coerceAtLeast(0f)
                translationY = down
            }
            // Takes every touch: nothing under this screen reacts.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .pointerInput(Unit) {
                val tracker = VelocityTracker()
                var morphDragging = false
                var seeded = false
                var dragStartTimeMs = 0L
                var lastEventTimeMs = 0L
                var totalDragY = 0f
                detectVerticalDragGestures(
                    onDragStart = {
                        tracker.resetTracking()
                        morphDragging = false
                        seeded = false
                        dragStartTimeMs = 0L
                        lastEventTimeMs = 0L
                        totalDragY = 0f
                    },
                    onDragEnd = {
                        if (morphDragging) {
                            morphDragging = false
                            val tracked = tracker.calculateVelocity().y
                            val elapsedMs = (lastEventTimeMs - dragStartTimeMs).coerceAtLeast(1L)
                            val vy = if (tracked != 0f) tracked else if (seeded) totalDragY * 1000f / elapsedMs else 0f
                            latestOnSheetDragEnd(vy)
                            return@detectVerticalDragGestures
                        }
                        scope.launch {
                            val y = dragY.value
                            if (latestShowQueue) {
                                // As far as closing the player: a pull past the list's top that
                                // the list passes up shouldn't close it by accident.
                                if (y > closeAfter) {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                                    showQueue = false
                                }
                                dragY.snapTo(0f)
                                return@launch
                            }
                            if (y > closeAfter || y < -queueAfter) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                            if (y > closeAfter) {
                                if (CoverFlight.landingDrag() != null) {
                                    closeToMini()
                                    return@launch
                                }
                                dragY.animateTo(size.height.toFloat(), androidx.compose.animation.core.tween(180))
                                onClose()
                                return@launch
                            }
                            if (y < -queueAfter) showQueue = true
                            dragY.animateTo(0f, androidx.compose.animation.core.spring(stiffness = 600f))
                        }
                    },
                    onDragCancel = {
                        if (morphDragging) {
                            morphDragging = false
                            latestOnSheetDragCancel()
                            return@detectVerticalDragGestures
                        }
                        scope.launch { dragY.animateTo(0f) }
                    },
                ) { change, amount ->
                    change.consume()
                    if (!seeded) {
                        seeded = true
                        dragStartTimeMs = change.previousUptimeMillis
                        tracker.addPosition(change.previousUptimeMillis, change.previousPosition)
                    }
                    tracker.addPointerInputChange(change)
                    totalDragY += amount
                    lastEventTimeMs = change.uptimeMillis
                    if (!latestShowQueue && !latestLyricsShown && latestCanMorphToMini() && (morphDragging || amount > 0f)) {
                        if (!morphDragging) {
                            morphDragging = true
                            latestOnSheetDragStart()
                        }
                        latestOnSheetDragDelta(amount)
                    } else {
                        scope.launch { dragY.snapTo(dragY.value + amount) }
                    }
                }
            },
    ) { PlayerSheetHost {
        // Blurred once, small (SmallBlur), not by a blur on the layer: that ran again on every frame
        // drawn, the whole screen each time (~20 ms a frame on a Galaxy A22).
        // Cut to the screen: scaled up, it showed past its top while the player was dragged down
        // (the blur on the layer cut it before).
        // Music settings › Player background: off, a plain dark backdrop instead of the cover's.
        val coverBackdrop by com.comfort.app.music.MusicSettings.coverBackground.value.collectAsState()
        // The song before's backdrop stays up while the next one loads (black showed in between).
        val seenBackdrop = remember { arrayOfNulls<String>(1) }
        val priorBackdrop = remember(shownSong?.id) { seenBackdrop[0].also { seenBackdrop[0] = shownSong?.id } }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = backdropAlpha() }.background(Paper)) {
            if (coverBackdrop) CoverImage(shownSong, blurred = true, modifier = Modifier.fillMaxSize().clipToBounds().scale(1.2f), priorId = priorBackdrop)
            if (coverBackdrop) Box(Modifier.fillMaxSize().background(BackdropGradientBrush))
        }

        // Auxio's queue: the player morphs into a bar at the top (its cover and title carried
        // across), and the queue comes up under it. The same in reverse to close it.
        // Fading out under full-screen lyrics; at 0 its layer isn't drawn at all.
        androidx.compose.animation.SharedTransitionLayout(Modifier.graphicsLayer { alpha = 1f - controlsFade }) {
            val shared = this
            androidx.compose.animation.AnimatedContent(
                // In landscape the whole screen stays; only its right side turns into the queue.
                targetState = showQueue && !landscapeLayout,
                transitionSpec = {
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60)) togetherWith
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
                },
                label = "queueMorph",
            ) { queue ->
                val anim = this
                with(shared) {
                    if (!queue) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.only(WindowInsetsSides.Top))
                        // Its sides too: 3-button navigation sits on the side in landscape, and the
                        // lyrics button went under it. And the camera's cutout, on a side in
                        // landscape: the cover sat under the camera.
                        .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility.union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Auxio's top bar: close, "Now playing" over where in the queue, and the queue.
                    // Landscape with the queue open: gone, the cover and queue moved up into its room.
                    androidx.compose.animation.AnimatedVisibility(visible = !(landscapeLayout && showQueue)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                alpha = controlsAlpha()
                                translationY = controlsOffsetY() * 0.4f
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = closeToMini, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.close_player), tint = Ink, modifier = Modifier.size(30.dp))
                        }
                        if (landscapeLayout) Spacer(Modifier.weight(1f)) else Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.now_playing), style = MaterialTheme.typography.titleSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), fontWeight = FontWeight.SemiBold, color = Ink)
                            Text(
                                if (state.count > 1) stringResource(R.string.song_x_of_x, state.index + 1, state.count) else stringResource(R.string.your_library),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                                color = Ink.copy(alpha = 0.7f),
                            )
                        }
                        // Synced lyrics: turns the lyric lines under the cover on and off (a tap on
                        // them opens the full lyrics). Plain ones have no lines there: it opens them.
                        // The queue's button that sat beside it went: the Queue pill at the bottom
                        // (or a swipe up) opens it.
                        val shownLyrics = lyrics
                        if (shownLyrics != null) {
                            // With Lyric lines on in Music settings (and synced lyrics), it shows and hides
                            // the lines under the cover; otherwise it opens and closes the full lyrics.
                            // A tap on the lines opens the full lyrics either way.
                            val worksLines = shownLyrics.synced && lyricLine && !lyricsShown
                            val lit = if (worksLines) !linesHidden else lyricsShown
                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                                    if (worksLines) {
                                        linesHidden = !linesHidden
                                        playerPrefs.edit().putBoolean(KEY_LYRIC_LINE_HIDDEN, linesHidden).apply()
                                    } else {
                                        showLyrics = !lyricsShown
                                    }
                                },
                                modifier = Modifier.size(48.dp),
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = if (lit) Ink.copy(alpha = 0.2f) else Color.Transparent,
                                ),
                            ) {
                                Icon(
                                    Icons.Outlined.Lyrics,
                                    contentDescription = androidx.compose.ui.res.stringResource(
                                        when {
                                            worksLines && linesHidden -> com.comfort.app.R.string.lyrics_line_show
                                            worksLines -> com.comfort.app.R.string.lyrics_line_hide
                                            lyricsShown -> com.comfort.app.R.string.lyrics_hide
                                            else -> com.comfort.app.R.string.lyrics_show
                                        },
                                    ),
                                    tint = Ink,
                                )
                            }
                        } else {
                            // Keeps "Now playing" centred, opposite the close button.
                            Spacer(Modifier.size(48.dp))
                        }
                    }
                    }

                    // Landscape: the cover on the left, the title, bar and buttons on the right (one
                    // under the other, they didn't fit the height).
                    val landscape = landscapeLayout
                    // Spotify's lyric line under the cover, as two (the line and the next);
                    // a tap opens the full lyrics. Not while those are up.
                    val lyricLines: @Composable () -> Unit = {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = lyricsBarVisible,
                            // Unclipped: the lines reach up behind the cover, and a clip here cut
                            // a leaving line along a hard edge just under the cover.
                            enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(clip = false),
                            exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(clip = false),
                        ) {
                            // Keep the last synced LyricsPreview mounted throughout exit so
                            // shrinkVertically animates smoothly instead of collapsing to 0 dp in
                            // one frame and snapping the album cover above it.
                            val previewLyrics = syncedLyrics ?: heldPreviewLyrics
                            val previewTrackKey = if (syncedLyrics != null) song?.id else heldPreviewSongId
                            if (previewLyrics != null) {
                                LyricsPreviewHost(
                                    lyrics = previewLyrics,
                                    live = syncedLyrics != null,
                                    positionState = positionState,
                                    lyricsOffset = lyricsOffset,
                                    heldPositionRef = heldPreviewPositionMs,
                                    onClick = { showLyrics = true },
                                    compact = landscape,
                                    reachBelow = if (landscape) 0.dp else 20.dp,
                                    gapAbove = if (landscape) 0.dp else 16.dp,
                                    trackKey = previewTrackKey,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = if (landscape) 10.dp else 4.dp, bottom = if (landscape) 0.dp else 20.dp)
                                        .graphicsLayer { alpha = lyricTextAlpha },
                                )
                            }
                        }
                    }
                    PortraitOrSideBySide(landscape, first = {
                    // The cover, as big as fits (a tablet or landscape gets a square, not a stretch);
                    // swipe it sideways to change song.
                    val coverContent: @Composable () -> Unit = {
                        androidx.compose.animation.AnimatedContent(
                            targetState = lyricsShown,
                            transitionSpec = {
                                ((androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(250, delayMillis = 50)) +
                                    androidx.compose.animation.scaleIn(initialScale = 0.94f, animationSpec = androidx.compose.animation.core.tween(250, delayMillis = 50))) togetherWith
                                    (androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)) +
                                        androidx.compose.animation.scaleOut(targetScale = 0.94f, animationSpec = androidx.compose.animation.core.tween(150)))) using
                                    androidx.compose.animation.SizeTransform(clip = false)
                            },
                            contentAlignment = Alignment.Center,
                            label = "coverOrLyrics",
                        ) { showingLyrics ->
                        val shownLyrics = lyrics
                        if (showingLyrics && shownLyrics != null) {
                            Box(
                                Modifier
                                    .padding(horizontal = if (landscape) 0.dp else 24.dp)
                                    .widthIn(max = 560.dp)
                                    .fillMaxSize()
                                    .onGloballyPositioned {
                                        val bounds = it.boundsInRoot()
                                        if (bounds != lyricsInPlace) lyricsInPlace = bounds
                                    },
                            ) {
                                // Full-screen lyrics stand in for these from the first frame they
                                // grow out of here to the last they're back (one copy, not two).
                                if (!fullUp) LyricsViewHost(
                                    lyrics = shownLyrics,
                                    positionState = positionState,
                                    lyricsOffset = lyricsOffset,
                                    onSeek = { line ->
                                        val target = (line + lyricsOffset).coerceAtLeast(0L)
                                        MusicPlayer.seekTo(target)
                                        positionState.longValue = target
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                                // Into full-screen lyrics. Not while the timing's adjusted (its
                                // steps are in the controls, which full screen hides).
                                if (!lyricsTiming && !fullUp) LyricsFullButton(full = false, onClick = { lyricsFull = true }, modifier = Modifier.align(Alignment.BottomEnd))
                            }
                        } else {
                            var coverCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
                            fun recordSheetCover(coords: androidx.compose.ui.layout.LayoutCoordinates) {
                                if (!coords.isAttached || CoverFlight.morphing) return
                                val pushed = if (showQueue) 0f else dragY.value.coerceAtLeast(0f)
                                // Its corners, not boundsInWindow: that's cut to the window, and
                                // shrank to nothing as the player went off the bottom (the cover
                                // then jumped to the top-left as it closed).
                                val topLeft = coords.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
                                val bottomRight = coords.localToWindow(androidx.compose.ui.geometry.Offset(coords.size.width.toFloat(), coords.size.height.toFloat()))
                                val rect = androidx.compose.ui.geometry.Rect(topLeft, bottomRight).translate(0f, -pushed)
                                if (rect.isEmpty || rect.top < 0f || rect.bottom > screenHeight + 1f) return
                                CoverFlight.sheetCover = rect
                            }
                            LaunchedEffect(settled, openInPlace, active) {
                                if (settled || (active && openInPlace)) coverCoords?.let { recordSheetCover(it) }
                            }
                            androidx.compose.runtime.DisposableEffect(Unit) { onDispose { CoverFlight.sheetCover = null } }
                            CoverCarousel(
                                coverScale = coverScale,
                                settled = settled,
                                coverBackdrop = coverBackdrop,
                                horizontalPadding = if (landscape) 0.dp else 24.dp,
                                clipHorizontallyToBounds = landscape,
                                coverModifier = Modifier.sharedElement(rememberSharedContentState("cover"), anim),
                                onCoverPositioned = {
                                    coverCoords = it
                                    if (settled || (active && openInPlace)) recordSheetCover(it)
                                },
                                modifier = Modifier.fillMaxSize(),
                                displayState = shownState,
                            )
                        }
                        }
                    }
                    if (!landscape) {
                        Box(
                            // Drawn over the lyric lines below: lines leaving the top go behind the
                            // cover instead of showing through it. Full-width so neighboring album
                            // covers glide smoothly off the screen edges with unclipped drop shadows.
                            modifier = Modifier.weight(1f).fillMaxWidth().zIndex(1f).padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) { coverContent() }
                    } else {
                        // Landscape: the cover as tall as fits, with room under it for the lyric lines.
                        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxHeight().padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
                            val side = (maxHeight - LANDSCAPE_LYRICS_SPACE).coerceAtLeast(120.dp)
                            Column(Modifier.width(side)) {
                                Box(Modifier.size(side).zIndex(1f), contentAlignment = Alignment.Center) { coverContent() }
                                // Cut off along the cover's full-size bottom edge: lines leaving the top
                                // reach up behind the cover, and showed past its rounded corners, and
                                // more as the cover eased back while paused. Only the top: the lines'
                                // glow reaches out past the sides.
                                Box(
                                    Modifier.fillMaxWidth().height(LANDSCAPE_LYRICS_SPACE).drawWithContent {
                                        clipRect(left = -size.width, top = 0f, right = size.width * 2f, bottom = size.height * 3f) { this@drawWithContent.drawContent() }
                                    },
                                    contentAlignment = Alignment.TopCenter,
                                ) { lyricLines() }
                            }
                        }
                    }
                    }, second = {
                    val controls: @Composable () -> Unit = {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                            .graphicsLayer {
                                alpha = controlsAlpha()
                                translationY = controlsOffsetY()
                            }
                            .padding(horizontal = 24.dp),
                    ) {
                        if (!landscape) lyricLines()
                        // Landscape: what the top bar says in portrait, over the title.
                        if (landscape) {
                            Text(
                                stringResource(R.string.now_playing) + (if (state.count > 1) " · " + stringResource(R.string.song_x_of_x, state.index + 1, state.count) else ""),
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                                color = Ink.copy(alpha = 0.7f),
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        // Title and artist, left-aligned (Auxio's), with the song's menu.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SongTransition(modifier = Modifier.weight(1f).sharedBounds(rememberSharedContentState("title"), anim), state = shownState) { shown ->
                                Column {
                                    // Google Sans, as the lyric lines above: the system font's bold
                                    // looked light beside them.
                                    Text(
                                        shown?.title ?: "",
                                        style = MaterialTheme.typography.headlineMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                                        fontWeight = FontWeight.Bold,
                                        color = Ink,
                                        maxLines = 1,
                                        modifier = Modifier.fillMaxWidth().basicMarquee(),
                                    )
                                    shown?.artist?.takeIf { it.isNotBlank() }?.let {
                                        Text(it, style = MaterialTheme.typography.titleMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily), color = Ink.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            // While the timing's adjusted, Cancel and Done in the menu's place.
                            if (lyricsTiming && song != null) TimingSplitButton(onCancel = cancelTiming, onDone = { lyricsTiming = false })
                            else SongMenu(
                                song = song,
                                lyricLine = lyricLine,
                                onLyricLineChange = {
                                    lyricLine = it
                                    playerPrefs.edit().putBoolean(KEY_LYRIC_LINE, it).apply()
                                },
                                lyricsOffset = lyricsOffset.takeIf { lyrics?.synced == true },
                                onLyricsTiming = {
                                    timingStart = lyricsOffset
                                    showLyrics = true
                                    lyricsTiming = true
                                },
                            )
                        }

                        Spacer(Modifier.height(16.dp))
                        WavySeekBar(
                            position = seekBarPositionProvider,
                            duration = shownState.duration,
                            playing = active && settled && shownState.isPlaying && !lyricsFull,
                            onDrag = { dragPositionState.value = it },
                            onDragEnd = {
                                dragPositionState.value?.let { fraction ->
                                    val target = (fraction * state.duration).toLong()
                                    MusicPlayer.seekTo(target)
                                    positionState.longValue = target
                                }
                                dragPositionState.value = null
                            },
                            compact = landscape,
                        )

                        Spacer(Modifier.height(16.dp))
                        androidx.compose.animation.AnimatedContent(
                            targetState = lyricsTiming && song != null,
                            transitionSpec = {
                                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)) togetherWith
                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))
                            },
                            label = "controlsOrTiming",
                        ) { timing ->
                            val current = song
                            if (timing && current != null) LyricsTimingControls(
                                offsetMs = lyricsOffset,
                                onChange = { com.comfort.app.music.lyrics.LyricsOffsets.set(context, current.id, it) },
                            ) else PlaybackButtons(state, compact = landscape)
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    // Auxio's "Queue" handle along the bottom (a tap, or a swipe up anywhere, opens it).
                    // A pill with the queue's icon, plainer to see than a caption under a handle.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                alpha = controlsAlpha()
                                translationY = controlsOffsetY()
                            }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { showQueue = true }
                            .padding(top = 6.dp, bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(Ink.copy(alpha = 0.6f)))
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Ink.copy(alpha = 0.14f))
                                .clickable { showQueue = true }
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = Ink, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text(
                                stringResource(R.string.queue),
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                                color = Ink,
                            )
                        }
                    }
                    }
                    if (!landscape) controls() else {
                        // Landscape: the queue takes the controls' place; the cover stays.
                        androidx.compose.animation.AnimatedContent(
                            targetState = showQueue,
                            transitionSpec = {
                                (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60)) +
                                    androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(260)) { it / 6 }) togetherWith
                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
                            },
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                            label = "landscapeQueue",
                        ) { inQueue ->
                            if (inQueue) {
                                QueueLayout(
                                    state = shownState,
                                    position = displayPositionProvider,
                                    onCloseQueue = { showQueue = false },
                                    coverModifier = Modifier,
                                    titleModifier = Modifier,
                                    panelModifier = Modifier,
                                    inPanel = true,
                                )
                            } else {
                                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) { controls() }
                            }
                        }
                    }
                    })
                }
                    } else {
                        QueueLayout(
                            state = shownState,
                            position = displayPositionProvider,
                            onCloseQueue = { showQueue = false },
                            coverModifier = Modifier.sharedElement(rememberSharedContentState("cover"), anim),
                            titleModifier = Modifier.sharedBounds(rememberSharedContentState("title"), anim),
                            panelModifier = Modifier.animateEnterExit(
                                enter = androidx.compose.animation.slideInVertically { it / 2 },
                                exit = androidx.compose.animation.slideOutVertically { it / 2 },
                            ),
                        )
                    }
                }
            }
        }
        // Full-screen lyrics: the lyrics alone over the backdrop (the player's own layout fades
        // out beneath and stops drawing once it's gone), the collapse button where expand was.
        // They grow out of the full lyrics' place to the whole screen (and back on the way out):
        // the same size text, the sung line carried from its spot there to its spot here (a third
        // of the way down, following the height as it grows).
        val fullLyrics = lyrics
        if (fullUp && fullLyrics != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    // Every touch counted (not taken: the lyrics still scroll and seek).
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press) fullTouches++
                            }
                        }
                    }
                    // Takes the taps meant for the layout hidden under it.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                // Where this overlay sits, and where the lyrics' box rests in it: read as it draws.
                // Its place is known by then even in its first frame; read while laying out, it
                // was a frame late, and the first frame put the lyrics (and the button) a padding's
                // width off where they'd been, then back.
                val fullOrigin = remember { floatArrayOf(0f, 0f, 0f) }
                Box(
                    Modifier
                        .fillMaxSize()
                        .onPlaced { val at = it.positionInRoot(); fullOrigin[0] = at.x; fullOrigin[1] = at.y }
                        .layout { measurable, constraints ->
                            val width = constraints.maxWidth.coerceAtMost(560.dp.roundToPx())
                            val height = constraints.maxHeight
                            fullOrigin[2] = ((constraints.maxWidth - width) / 2).toFloat()
                            val from = lyricsInPlace
                            val p = fullFade
                            fun mix(a: Float, b: Int) = (a + (b - a) * p).roundToInt()
                            val w = if (from == null) width else mix(from.width, width)
                            val h = if (from == null) height else mix(from.height, height)
                            val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w.coerceAtLeast(0), h.coerceAtLeast(0)))
                            layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
                        }
                        .graphicsLayer {
                            val from = lyricsInPlace
                            val p = fullFade
                            val left = fullOrigin[2]
                            translationX = if (from == null) left else (from.left - fullOrigin[0]) * (1f - p) + left * p
                            translationY = if (from == null) 0f else (from.top - fullOrigin[1]) * (1f - p)
                        },
                ) {
                    LyricsViewHost(
                        lyrics = fullLyrics,
                        positionState = positionState,
                        lyricsOffset = lyricsOffset,
                        onSeek = { line ->
                            val target = (line + lyricsOffset).coerceAtLeast(0L)
                            MusicPlayer.seekTo(target)
                            positionState.longValue = target
                        },
                        modifier = Modifier.fillMaxSize(),
                        anchorFollowsHeight = true,
                    )
                    LyricsFullButton(full = true, onClick = { lyricsFull = false }, modifier = Modifier.align(Alignment.BottomEnd), progress = { fullFade })
                }
            }
        }
    } }
}

private val BackdropGradientBrush = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.45f),
    0.6f to Color.Black.copy(alpha = 0.6f),
    1f to Color.Black.copy(alpha = 0.85f),
)

/** How long bars swiped back into full-screen lyrics stay without a touch. */
private const val BARS_REHIDE_MS = 3_000L

/** In "music_player" (MusicService's prefs, as LyricsView's zoom): whether the lyric lines under the cover are shown. */
private const val KEY_LYRIC_LINE = "lyric_line"

/** In "music_player": the lyric lines hidden from the top bar's button (with Lyric lines on). */
private const val KEY_LYRIC_LINE_HIDDEN = "lyric_line_hidden"

/** Landscape: the room under the cover for the two lyric lines. */
private val LANDSCAPE_LYRICS_SPACE = 100.dp

