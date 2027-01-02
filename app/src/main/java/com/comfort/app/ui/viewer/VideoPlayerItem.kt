@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
/*
 * Ported from Photon Gallery (https://github.com/Bn5prS/Photon_Gallery), GPL-3.0, like Comfort.
 * Adapted for Comfort: package, imports and the pieces Photon's app provides that Comfort doesn't
 * (see the notes where they were changed).
 */
package com.comfort.app.ui.viewer

import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import com.comfort.app.ui.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalIconButton
import androidx.lifecycle.repeatOnLifecycle
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.vectorResource
import com.comfort.app.R
import androidx.compose.ui.graphics.vector.ImageVector


@Composable
fun VideoPlayerItem(
    uri: Uri,
    isCurrentPage: Boolean,
    showControls: Boolean,
    modifier: Modifier = Modifier,
    controlsBottomPadding: androidx.compose.ui.unit.Dp = 64.dp,
    // Comfort: the sound setting lives with the viewer (shared by every video in it), and the
    // viewer hears whether this video plays (it keeps the controls up while paused).
    muted: Boolean = true,
    onMutedChange: (Boolean) -> Unit = {},
    onPlayingChange: (Boolean) -> Unit = {},
    // Comfort: Play or Pause pressed (the viewer keeps its controls up after).
    onPlayPausePressed: () -> Unit = {},
    // Comfort: the audio and subtitle tracks of the video on screen, for the viewer's ⋮ menu.
    onTracksChange: (VideoTracks?) -> Unit = {},
    /** Pre-measured aspect ratio from the neighbor thumbnail so the player surface attaches on frame 0. */
    initialAspectRatio: Float? = null,
    /** The video's width / height, once known. */
    onAspectRatio: (Float) -> Unit = {},
    /** The controls' fade with the viewer's growth (and pull), read as they're drawn. */
    controlsAlpha: () -> Float = { 1f },
    /** Comfort: on the video itself, not its controls (the viewer's zoom). */
    videoModifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
    /** Comfort: subtitles shown this much later (negative: earlier); see rememberShiftedCues. */
    subtitleOffsetMs: Long = 0L,
    // Comfort: the subtitle timing steps, shown in the controls card over its seek bar while the
    // timing is adjusted (MediaViewerScreen).
    timingControls: (@Composable () -> Unit)? = null,
    /** Comfort: the sides' skip and hold (VideoSideControls), from the viewer's zoom. */
    sideControls: VideoSideControls? = null,
) {
    VideoPlayerItemWithResolvedUri(
        uri = uri,
        isCurrentPage = isCurrentPage,
        showControls = showControls,
        muted = muted,
        onMutedChange = onMutedChange,
        onPlayingChange = onPlayingChange,
        onPlayPausePressed = onPlayPausePressed,
        onTracksChange = onTracksChange,
        initialAspectRatio = initialAspectRatio,
        onAspectRatio = onAspectRatio,
        controlsAlpha = controlsAlpha,
        controlsBottomPadding = controlsBottomPadding,
        modifier = modifier,
        videoModifier = videoModifier,
        onTap = onTap,
        subtitleOffsetMs = subtitleOffsetMs,
        timingControls = timingControls,
        sideControls = sideControls,
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoPlayerItemWithResolvedUri(
    uri: Uri,
    isCurrentPage: Boolean,
    showControls: Boolean,
    modifier: Modifier = Modifier,
    controlsBottomPadding: androidx.compose.ui.unit.Dp = 64.dp,
    muted: Boolean = true,
    onMutedChange: (Boolean) -> Unit = {},
    onPlayingChange: (Boolean) -> Unit = {},
    onPlayPausePressed: () -> Unit = {},
    onTracksChange: (VideoTracks?) -> Unit = {},
    initialAspectRatio: Float? = null,
    /** The video's width / height, once known. */
    onAspectRatio: (Float) -> Unit = {},
    /** The controls' fade with the viewer's growth (and pull), read as they're drawn. */
    controlsAlpha: () -> Float = { 1f },
    videoModifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
    subtitleOffsetMs: Long = 0L,
    // Comfort: the subtitle timing steps, shown in the controls card over its seek bar while the
    // timing is adjusted (MediaViewerScreen).
    timingControls: (@Composable () -> Unit)? = null,
    sideControls: VideoSideControls? = null,
) {
    // Only allocate a hardware ExoPlayer & MediaCodec when this page is actually current; offscreen
    // pager neighbors render their cached first frame so swiping between videos never opens 3 codecs.
    if (!isCurrentPage) {
        val context = LocalContext.current
        LaunchedEffect(Unit) { sideControls?.unlockSpeed() }
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Transparent),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().then(videoModifier),
                contentAlignment = Alignment.Center,
            ) {
                coil.compose.AsyncImage(
                    model = remember(uri) {
                        coil.request.ImageRequest.Builder(context).data(uri).size(720)
                            .setParameter(com.comfort.app.util.AppImageLoader.PARAM_VIDEO_FRAME, true, memoryCacheKey = "frame")
                            .placeholderMemoryCacheKey(viewerOpeningKey(uri.toString()))
                            .crossfade(false)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    onSuccess = { state ->
                        val sz = state.painter.intrinsicSize
                        if (sz.width > 0f && sz.height > 0f && sz.width.isFinite() && sz.height.isFinite()) {
                            onAspectRatio(sz.width / sz.height)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // Keep the bottom progress bar already present on incoming videos so it's there
            // throughout the swipe without disappearing or sliding up after landing.
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility)
                    .padding(bottom = controlsBottomPadding, start = 16.dp, end = 16.dp)
                    .graphicsLayer { alpha = controlsAlpha() },
            ) {
                Surface(
                    shape = ShapeLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                    tonalElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    com.comfort.app.ui.MediaLtr {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = formatTime(0L),
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            PositionSlider(
                                position = { 0L },
                                onValueChange = {},
                                onValueChangeFinished = {},
                                valueRange = 0f..1f,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp),
                            )
                            Text(
                                text = formatTime(0L),
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            IconButton(
                                onClick = { onMutedChange(!muted) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = if (muted) ImageVector.vectorResource(R.drawable.ic_ms_volume_off) else ImageVector.vectorResource(R.drawable.ic_ms_volume_up),
                                    contentDescription = if (muted) stringResource(R.string.unmute) else stringResource(R.string.mute),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }
    ActiveVideoPlayerItem(
        uri = uri,
        isCurrentPage = true,
        showControls = showControls,
        modifier = modifier,
        controlsBottomPadding = controlsBottomPadding,
        muted = muted,
        onMutedChange = onMutedChange,
        onPlayingChange = onPlayingChange,
        onPlayPausePressed = onPlayPausePressed,
        onTracksChange = onTracksChange,
        initialAspectRatio = initialAspectRatio,
        onAspectRatio = onAspectRatio,
        controlsAlpha = controlsAlpha,
        videoModifier = videoModifier,
        onTap = onTap,
        subtitleOffsetMs = subtitleOffsetMs,
        timingControls = timingControls,
        sideControls = sideControls,
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun ActiveVideoPlayerItem(
    uri: Uri,
    isCurrentPage: Boolean,
    showControls: Boolean,
    modifier: Modifier = Modifier,
    controlsBottomPadding: androidx.compose.ui.unit.Dp = 64.dp,
    muted: Boolean = true,
    onMutedChange: (Boolean) -> Unit = {},
    onPlayingChange: (Boolean) -> Unit = {},
    onPlayPausePressed: () -> Unit = {},
    onTracksChange: (VideoTracks?) -> Unit = {},
    initialAspectRatio: Float? = null,
    onAspectRatio: (Float) -> Unit = {},
    controlsAlpha: () -> Float = { 1f },
    videoModifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
    subtitleOffsetMs: Long = 0L,
    timingControls: (@Composable () -> Unit)? = null,
    sideControls: VideoSideControls? = null,
) {
    val context = LocalContext.current
    val exoPlayer = remember(uri) {
        val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(context)
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val builder = ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)

        builder.build().apply {
            // Audio focus is managed explicitly below only when unmuted and playing; disable
            // ExoPlayer's automatic focus handling, set initial volume, and disable the audio
            // track when starting muted *before* prepare() so a muted video never leaks a blip
            // or opens an Android AudioTrack that could duck/stutter music in another app.
            setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ false,
            )
            volume = if (muted) 0f else 1f
            // Lands on the frame asked for, not the nearest keyframe before it.
            setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            // Subtitles start off: a downloaded video's are shown when picked in the ⋮ menu (an
            // embedded track is flagged "default", which would otherwise show it right away).
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, muted)
                .build()
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            // Only on its own page: the viewer builds the pages either side ahead, and one built
            // playing would be heard for a moment before it's paused.
            playWhenReady = isCurrentPage
        }
    }

    // Comfort: subtitles shifted in time are drawn from a second, silent player (see
    // rememberShiftedCues) over the video, in place of the player view's own.
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    val shiftedCues = rememberShiftedCues(context, exoPlayer, uri, subtitleOffsetMs)
    LaunchedEffect(playerViewRef, shiftedCues != null) {
        playerViewRef?.subtitleView?.visibility = if (shiftedCues != null) android.view.View.INVISIBLE else android.view.View.VISIBLE
    }

    var isPlaying by remember { mutableStateOf(true) }
    var playWhenReady by remember(uri) { mutableStateOf(isCurrentPage) }
    var playbackState by remember(uri) { androidx.compose.runtime.mutableIntStateOf(exoPlayer.playbackState) }
    var currentPosition by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var videoDuration by remember { mutableStateOf(0L) }
    var dragPosition by remember { mutableStateOf<Long?>(null) }
    var videoAspectRatio by remember(uri) {
        val vs = exoPlayer.videoSize
        val initialRatio = if (vs.width > 0 && vs.height > 0) {
            val par = if (vs.pixelWidthHeightRatio > 0f) vs.pixelWidthHeightRatio else 1f
            val isRotated = vs.unappliedRotationDegrees == 90 || vs.unappliedRotationDegrees == 270
            val rawW = if (isRotated) vs.height else vs.width
            val rawH = if (isRotated) vs.width else vs.height
            (rawW.toFloat() * par) / rawH.toFloat()
        } else null
        mutableStateOf(initialRatio ?: initialAspectRatio?.takeIf { it > 0f })
    }

    LaunchedEffect(uri) {
        if (videoAspectRatio != null) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val widthStr = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                val heightStr = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                val rotationStr = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                val w = widthStr?.toFloatOrNull() ?: 0f
                val h = heightStr?.toFloatOrNull() ?: 0f
                val rot = rotationStr?.toIntOrNull() ?: 0
                if (w > 0f && h > 0f) {
                    val ratio = if (rot == 90 || rot == 270) h / w else w / h
                    if (ratio > 0f && videoAspectRatio == null) {
                        withContext(Dispatchers.Main) {
                            videoAspectRatio = ratio
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    // Comfort: from the viewer (muted to start, Photon's "Autoplay with sound" default).
    val isMuted = muted

    // Comfort: the video's thumbnail until its first frame is up (~0.5 s to start a player), not
    // an empty page.
    var firstFrameShown by remember(uri) { mutableStateOf(false) }
    // Live scrubbing's seeks: one at a time, each to the exact frame under the finger; the next
    // goes out once the last one's frame is up, to wherever the finger is by then. (Keyframe seeks
    // were quick but only changed the picture every few seconds of video.)
    val scrubSeek = remember(uri) { ScrubSeek() }
    val untitledTrack = androidx.compose.ui.res.stringResource(R.string.track_n)
    var tracks by remember(uri) { mutableStateOf<VideoTracks?>(null) }

    DisposableEffect(exoPlayer) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onRenderedFirstFrame() { firstFrameShown = true }
            override fun onTracksChanged(newTracks: androidx.media3.common.Tracks) {
                tracks = VideoTracks.from(exoPlayer, newTracks) { n -> untitledTrack.format(n) }
            }
            override fun onTrackSelectionParametersChanged(parameters: androidx.media3.common.TrackSelectionParameters) {
                tracks = VideoTracks.from(exoPlayer, exoPlayer.currentTracks) { n -> untitledTrack.format(n) }
            }
            override fun onIsPlayingChanged(isPlayingState: Boolean) {
                isPlaying = isPlayingState
            }
            override fun onPlayWhenReadyChanged(playWhenReadyState: Boolean, reason: Int) {
                playWhenReady = playWhenReadyState
            }
            override fun onPlaybackStateChanged(state: Int) {
                playbackState = state
                if (state == androidx.media3.common.Player.STATE_READY) {
                    if (scrubSeek.busy) {
                        scrubSeek.busy = false
                        val wanted = scrubSeek.wanted
                        if (wanted != null && wanted != scrubSeek.sought) scrubSeek.go(exoPlayer, wanted)
                    }
                    videoDuration = exoPlayer.duration.coerceAtLeast(0L)
                }
            }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val par = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
                    val isRotated = videoSize.unappliedRotationDegrees == 90 || videoSize.unappliedRotationDegrees == 270
                    val rawW = if (isRotated) videoSize.height else videoSize.width
                    val rawH = if (isRotated) videoSize.width else videoSize.height
                    val computedRatio = (rawW.toFloat() * par) / rawH.toFloat()
                    if (computedRatio > 0f) {
                        videoAspectRatio = computedRatio
                    }
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            // stop() tears down the hardware MediaCodec asynchronously on ExoPlayer's playback
            // thread (< 1 ms on UI thread); briefly deferring release() avoids a synchronous
            // main-thread decoder-teardown stall during horizontal swipe transitions.
            exoPlayer.stop()
            exoPlayer.clearVideoSurface()
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { exoPlayer.release() }
            }, 120L)
        }
    }
    // Closing: stopped ahead of the release (see ViewerOrigin.stopVideos).
    LaunchedEffect(exoPlayer) {
        androidx.compose.runtime.snapshotFlow { ViewerOrigin.stopVideos }.first { it }
        exoPlayer.stop()
    }

    // The viewer's ⋮ › Settings: loop and speed, followed at once.
    val loop by VideoSettings.loop.collectAsState()
    val speed by VideoSettings.speed.collectAsState()
    LaunchedEffect(exoPlayer, loop) {
        exoPlayer.repeatMode = if (loop) androidx.media3.common.Player.REPEAT_MODE_ONE else androidx.media3.common.Player.REPEAT_MODE_OFF
    }
    LaunchedEffect(exoPlayer, speed) {
        sideControls?.speedLocked = false
        exoPlayer.setPlaybackSpeed(speed)
    }
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            sideControls?.unlockSpeed()
        }
    }
    // The sides (VideoSideControls): skip back or forward within the video, and play at the hold
    // speed while a side is held, back to the set speed on release.
    val holdSpeed by VideoSettings.holdSpeed.collectAsState()
    androidx.compose.runtime.DisposableEffect(exoPlayer, sideControls) {
        sideControls?.seekBy = { ms ->
            val duration = exoPlayer.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
            exoPlayer.seekTo((exoPlayer.currentPosition + ms).coerceIn(0L, duration))
        }
        sideControls?.hold = { on ->
            exoPlayer.setPlaybackSpeed(if (on) VideoSettings.holdSpeed.value else VideoSettings.speed.value)
            if (on && !exoPlayer.isPlaying) exoPlayer.play()
        }
        onDispose {
            sideControls?.seekBy = {}
            sideControls?.hold = {}
        }
    }

    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            exoPlayer.pause()
        } else {
            if (exoPlayer.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                exoPlayer.seekTo(0)
            }
            exoPlayer.play()
        }
    }

    // Comfort: the video pauses when the app goes to the background (Home, Recents, the screen
    // off) and goes on when it comes back, if it was playing then.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    val currentPage by androidx.compose.runtime.rememberUpdatedState(isCurrentPage)
    DisposableEffect(lifecycleOwner, exoPlayer) {
        var resumeOnStart = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    resumeOnStart = exoPlayer.playWhenReady
                    exoPlayer.pause()
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    if (resumeOnStart && currentPage) exoPlayer.play()
                    resumeOnStart = false
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Where a scrub let go: the bar stays there until the player has caught up with it (its own
    // position read back the old place for a moment, and the handle jumped back, then forward).
    var seekTarget by remember(uri) { mutableStateOf<Long?>(null) }
    // Live scrubbing (the seek bar below): whether to play on once let go.
    var scrubResume by remember(uri) { mutableStateOf(false) }
    // Read every frame, not every 100 ms: the bar stepped (a few pixels at a time on a short
    // video, twice as far at 2×). The player estimates its position between its own updates from
    // the playback speed, so a read per frame moves the bar smoothly at any speed.
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            androidx.compose.runtime.withFrameMillis { }
            val pos = exoPlayer.currentPosition
            val target = seekTarget
            if (target == null || kotlin.math.abs(pos - target) < 400) {
                seekTarget = null
                currentPosition = pos
            }
        }
    }

    LaunchedEffect(isPlaying, isCurrentPage) {
        if (isCurrentPage) onPlayingChange(isPlaying)
    }

    // Only the page on screen tells the viewer its tracks.
    LaunchedEffect(tracks, isCurrentPage) {
        if (isCurrentPage) onTracksChange(tracks)
    }

    LaunchedEffect(exoPlayer, isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
        val audioDisabled = androidx.media3.common.C.TRACK_TYPE_AUDIO in exoPlayer.trackSelectionParameters.disabledTrackTypes
        if (audioDisabled != isMuted) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, isMuted)
                .build()
        }
    }
    // A video playing with sound takes transient audio focus (AUDIOFOCUS_GAIN_TRANSIENT) instead of
    // ExoPlayer's permanent AUDIOFOCUS_GAIN, so music from another app (Spotify, YouTube Music,
    // etc.) pauses temporarily and resumes automatically as soon as the video is muted, paused,
    // finished, swiped away, or dismissed. Keep focus across live-scrubbing pauses so music doesn't
    // blip back on while dragging the seek bar.
    val activelyPlaying = (playWhenReady && playbackState != androidx.media3.common.Player.STATE_ENDED) ||
        (dragPosition != null && scrubResume)
    val wantsAudioFocus = !isMuted && isCurrentPage && !ViewerOrigin.stopVideos && activelyPlaying
    DisposableEffect(exoPlayer, wantsAudioFocus) {
        if (!wantsAudioFocus) return@DisposableEffect onDispose {}
        val audioManager = context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
        if (audioManager == null) return@DisposableEffect onDispose {}
        val focusListener = android.media.AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                android.media.AudioManager.AUDIOFOCUS_LOSS,
                android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> exoPlayer.pause()
            }
        }
        val focusRequest = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
                .also { audioManager.requestAudioFocus(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusListener,
                android.media.AudioManager.STREAM_MUSIC,
                android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            )
            null
        }
        onDispose {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest)
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusListener)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // Comfort: transparent, so the viewer's backdrop shows (black with the controls hidden).
            .background(Color.Transparent)
            // Comfort: none without an onTap: the viewer's zoom takes the taps then (a clickable
            // here took them first).
            .then(if (onTap == null) Modifier else Modifier.clickable(
                onClick = { onTap() },
                indication = null,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            ))
    ) {
        Box(
            modifier = Modifier.fillMaxSize().then(videoModifier),
            contentAlignment = Alignment.Center
        ) {
            // Comfort: the largest box of the video's shape that fits (the Box above centres it).
            // fillMaxSize() first made it width-first only: on a wide screen (landscape, a
            // tablet) a 4:3 or 16:9 video ran off the top and bottom, looking zoomed in.
            LaunchedEffect(videoAspectRatio) { videoAspectRatio?.takeIf { it > 0f }?.let(onAspectRatio) }
            val playerModifier = if (videoAspectRatio != null && videoAspectRatio!! > 0f) {
                Modifier.aspectRatio(videoAspectRatio!!)
            } else {
                Modifier.fillMaxSize()
            }
            // Comfort: the player's surface only once the video's shape is known (or after a
            // moment): a surface laid out full-screen first flashed black over the whole page.
            var surfaceReady by remember(uri) { mutableStateOf(videoAspectRatio != null) }
            LaunchedEffect(uri, videoAspectRatio) {
                if (videoAspectRatio == null) delay(400)
                surfaceReady = true
            }
            // Comfort: the video's own first frame until the player's is up, beneath the player
            // (a TextureView: see viewer_player_view.xml), which covers it once it draws. Not the
            // Library's thumbnail: for a download with an embedded cover that's the site's
            // thumbnail, which flashed up before the video (reported). The frame is where playback
            // starts, so the video takes over from it without a change. Full size and fitted, as
            // the video is: the same place, whatever the player's box.
            var frameGone by remember(uri) { mutableStateOf(false) }
            LaunchedEffect(firstFrameShown) {
                // A moment after the first frame, so it's surely on screen over this one.
                if (firstFrameShown) { delay(300); frameGone = true }
            }
            if (!frameGone) {
                coil.compose.AsyncImage(
                    model = remember(uri) {
                        coil.request.ImageRequest.Builder(context).data(uri).size(720)
                            .setParameter(com.comfort.app.util.AppImageLoader.PARAM_VIDEO_FRAME, true, memoryCacheKey = "frame")
                            // The same frame the viewer showed while opening (MediaViewerHost), at
                            // once: decoded again, the page was black for a few frames meanwhile.
                            .placeholderMemoryCacheKey(viewerOpeningKey(uri.toString()))
                            .crossfade(false)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    onSuccess = { state ->
                        if (videoAspectRatio == null) {
                            val sz = state.painter.intrinsicSize
                            if (sz.width > 0f && sz.height > 0f && sz.width.isFinite() && sz.height.isFinite()) {
                                videoAspectRatio = sz.width / sz.height
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (surfaceReady) AndroidView(
                factory = { ctx ->
                    // Comfort: the one built ahead (PlayerViewPool), when there is one.
                    PlayerViewPool.take(ctx).apply {
                        // Comfort: the built-in controller off before the player is attached:
                        // attaching it first showed the controller, and turning it off after
                        // only faded it out, so it flashed on every video swiped to.
                        useController = false
                        controllerAutoShow = false
                        player = exoPlayer
                        playerViewRef = this
                        // Comfort: no black shutter over the thumbnail shown until the first frame.
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                        try {
                            val method = javaClass.getMethod("setEnableComposeSurfaceSyncWorkaround", Boolean::class.javaPrimitiveType)
                            method.invoke(this, true)
                        } catch (_: Throwable) {}
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                update = { playerView ->
                    playerView.player = exoPlayer
                },
                onRelease = { playerView ->
                    playerView.player = null
                    if (playerViewRef === playerView) playerViewRef = null
                },
                modifier = playerModifier
            )
            if (shiftedCues != null) AndroidView(
                factory = { ctx ->
                    androidx.media3.ui.SubtitleView(ctx).apply {
                        setUserDefaultStyle()
                        setUserDefaultTextSize()
                    }
                },
                update = { it.setCues(shiftedCues) },
                modifier = playerModifier,
            )
        }

        if (sideControls != null && isCurrentPage) SideFeedback(sideControls, holdSpeed)

        // Center Play/Pause button
        AnimatedVisibility(
            visible = showControls && isCurrentPage,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.Center).graphicsLayer { alpha = controlsAlpha() }
        ) {
            val playHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            FilledTonalIconButton(
                onClick = {
                    playHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                    onPlayPausePressed()
                    if (isPlaying) {
                        exoPlayer.pause()
                    } else {
                        if (exoPlayer.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                            exoPlayer.seekTo(0)
                        }
                        exoPlayer.play()
                    }
                },
                modifier = Modifier
                    .size(56.dp)
                    .background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f), CircleShape)
            ) {
                Icon(
                    // Comfort: the filled symbols; the outlined ones Photon ships read as "00" at this size.
                    imageVector = if (isPlaying) androidx.compose.material.icons.Icons.Rounded.Pause else androidx.compose.material.icons.Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) stringResource(R.string.widget_music_pause) else stringResource(R.string.widget_music_play),
                    tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(28.dp)
                )
            }
        }

        // Bottom Controls Overlay — stays in place across video swipes (no slide-up) and fades
        // cleanly when toggling controls.
        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // Comfort: measured from the top of the navigation bar, like the toolbar under it
                // (navigationBarsPadding there too). Photon's fixed 76dp from the screen's edge
                // only cleared a gesture bar: over a taller 3-button bar the card sat on the toolbar.
                // The bar's height whether it shows or not: it hides and shows with the controls,
                // and padded by what showed, the card jumped and re-laid out every step of the
                // bar's animation as it slid (2026-12-09).
                .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBarsIgnoringVisibility)
                .padding(bottom = controlsBottomPadding, start = 16.dp, end = 16.dp)
                .graphicsLayer { alpha = controlsAlpha() }
        ) {
            Surface(
                shape = ShapeLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                tonalElevation = 3.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = false) {} // Consume clicks so they don't toggle controller
            ) {
                Column {
                if (timingControls != null) {
                    Box(Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp)) { timingControls() }
                }
                // Comfort: time, seek bar, time and mute stay in this order in a right-to-left
                // language (see MediaLtr).
                com.comfort.app.ui.MediaLtr {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Comfort: the position is read only inside these two (a lambda, not a value):
                    // read here, the whole card was rebuilt, measured and drawn on every frame of
                    // playback (most of a frame on a slow phone), for a clock that changes once a
                    // second and a bar that moves a pixel.
                    val shownPosition = { dragPosition ?: currentPosition }
                    var showRemaining by remember { mutableStateOf(false) }
                    val controlsHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                    PositionText(
                        position = shownPosition,
                        duration = videoDuration,
                        showRemaining = showRemaining,
                        onToggle = {
                            controlsHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                            showRemaining = !showRemaining
                        },
                    )
                    PositionSlider(
                        position = shownPosition,
                        // Live scrubbing: paused while dragged, the picture follows the finger
                        // frame by frame (ScrubSeek: one exact seek at a time, as fast as the
                        // video decodes); let go, it lands there and plays on if it was playing.
                        onValueChange = {
                            if (dragPosition == null) {
                                controlsHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                scrubResume = exoPlayer.playWhenReady
                                exoPlayer.pause()
                            }
                            dragPosition = it.toLong()
                            scrubSeek.wanted = it.toLong()
                            if (scrubSeek.free()) scrubSeek.go(exoPlayer, it.toLong())
                        },
                        onValueChangeFinished = {
                            controlsHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureEnd)
                            scrubSeek.wanted = null
                            scrubSeek.busy = false
                            dragPosition?.let {
                                seekTarget = it
                                exoPlayer.seekTo(it)
                                currentPosition = it
                            }
                            dragPosition = null
                            if (scrubResume) exoPlayer.play()
                            scrubResume = false
                        },
                        valueRange = 0f..videoDuration.toFloat().coerceAtLeast(1f),
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                    )

                    Text(
                        text = formatTime(videoDuration),
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    
                    // Audio mute/unmute
                    IconButton(
                        onClick = {
                            controlsHaptics.performHapticFeedback(
                                if (isMuted) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn
                                else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff,
                            )
                            onMutedChange(!isMuted)
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = if (isMuted) ImageVector.vectorResource(R.drawable.ic_ms_volume_off) else ImageVector.vectorResource(R.drawable.ic_ms_volume_up),
                            contentDescription = if (isMuted) stringResource(R.string.unmute) else stringResource(R.string.mute),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                }
                }
            }
        }
    }
}

/** The time played — or time remaining (`-MM:SS`) when toggled by tapping. Rebuilt only when the
 * displayed second changes. */
@Composable
private fun PositionText(
    position: () -> Long,
    duration: Long,
    showRemaining: Boolean,
    onToggle: () -> Unit,
) {
    val label by remember(position, duration, showRemaining) {
        androidx.compose.runtime.derivedStateOf {
            val pos = position().coerceAtLeast(0L)
            if (showRemaining && duration > 0L) {
                val remainingSeconds = ((duration - pos).coerceAtLeast(0L)) / 1000L
                "-${formatTime(remainingSeconds * 1000L)}"
            } else {
                formatTime((pos / 1000L) * 1000L)
            }
        }
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

/** The seek bar. As the video plays nothing here is rebuilt: the position goes into the slider's
 * own state, which places the thumb and draws the track from it, and only when the thumb would
 * move a whole pixel (once per frame on a short video, far less often on a long one). On its own
 * drawing layer, so a moving thumb redraws the bar, not the controls card around it. Fed a new
 * value every frame, the slider was rebuilt, laid out and the whole card redrawn 60 times a
 * second, most of a slow phone's frame (traced on an A03 Core, 2026-12-09). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PositionSlider(
    position: () -> Long,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
) {
    // Read untracked: read here as the slider is built, every position change would rebuild it.
    val state = remember(valueRange) {
        val start = androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { position().toFloat() }
        SliderState(value = start, valueRange = valueRange)
    }
    state.onValueChange = onValueChange
    state.onValueChangeFinished = onValueChangeFinished
    var widthPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(state) {
        val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1f)
        // The thumb's pixel (the position itself until the bar's width is known); a scrub's value
        // comes through here too, as position() is then where the finger is.
        androidx.compose.runtime.snapshotFlow {
            val p = position().toFloat()
            if (widthPx > 0) ((p - valueRange.start) / span * widthPx).toInt() else p.toInt()
        }.collect { state.value = position().toFloat() }
    }
    Slider(
        state = state,
        colors = SliderDefaults.colors(
            thumbColor = MaterialTheme.colorScheme.primary,
            activeTrackColor = MaterialTheme.colorScheme.primary,
            inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent
        ),
        modifier = modifier
            .onSizeChanged { widthPx = it.width }
            .graphicsLayer { },
    )
}

private fun formatTime(ms: Long): String {
    val totalSeconds = (ms / 1000).toInt()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format("%02d:%02d", minutes, seconds)
}

/** The memory-cache key of the picture MediaViewerHost shows while the viewer opens on [file]; the
 * page then uses it until its own is ready, so nothing blank shows in between. */
internal fun viewerOpeningKey(file: String) = "viewer-opening:$file"

/**
 * Comfort: the subtitles of [main]'s video shown [offsetMs] later (negative: earlier), or null
 * when there's no shift. Media3 can't move a subtitle track in time, so a second player, silent and
 * with only the subtitles selected, plays the same file [offsetMs] behind (or ahead of) the video,
 * kept there as it plays, pauses, seeks or changes speed, and its subtitles are shown instead. It
 * works either way and changes as you go, without reloading the video; it only runs while the
 * subtitles are shifted.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun rememberShiftedCues(context: android.content.Context, main: ExoPlayer, uri: Uri, offsetMs: Long): List<androidx.media3.common.text.Cue>? {
    if (offsetMs == 0L) return null
    var cues by remember(uri) { mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList()) }
    val shadow = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ false,
            )
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                .build()
            // Exactly where asked: a seek to the nearest key point landed seconds off, and the
            // loop below kept seeking.
            setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, shadow) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { cues = cueGroup.cues }
        }
        val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                shadow.playWhenReady = false
            }
        }
        shadow.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            shadow.removeListener(listener)
            shadow.release()
        }
    }
    LaunchedEffect(shadow) {
        androidx.compose.runtime.snapshotFlow { ViewerOrigin.stopVideos }.first { it }
        shadow.stop()
    }
    LaunchedEffect(lifecycleOwner, shadow, offsetMs) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                // The subtitle track the video has (on or off, which language), and nothing else.
                val selectedText = main.currentTracks.groups.firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.isSelected }
                val wanted = main.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                    .setPreferredTextLanguage(selectedText?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).language } })
                    .build()
                if (shadow.trackSelectionParameters != wanted) shadow.trackSelectionParameters = wanted
                val target = (main.currentPosition - offsetMs).coerceAtLeast(0L)
                if (kotlin.math.abs(shadow.currentPosition - target) > SHIFT_TOLERANCE_MS) shadow.seekTo(target)
                if (shadow.playWhenReady != main.isPlaying) shadow.playWhenReady = main.isPlaying
                val speed = main.playbackParameters.speed
                if (shadow.playbackParameters.speed != speed) shadow.setPlaybackSpeed(speed)
                delay(200)
            }
        }
    }
    return cues
}

/** How far the shifted subtitles' player may drift from where it should be before it's moved. */
private const val SHIFT_TOLERANCE_MS = 200L

/** Live scrubbing's seeks, one in flight at a time (see VideoPlayerItem's seek bar). */
private class ScrubSeek {
    var busy = false
    var sought = -1L
    var wanted: Long? = null
    private var sentAt = 0L

    /** Not waiting on a seek, or the last one's gone quiet (a seek that never reports back
     * mustn't stop the picture following the finger). */
    fun free(): Boolean = !busy || android.os.SystemClock.uptimeMillis() - sentAt > 300

    fun go(player: androidx.media3.common.Player, positionMs: Long) {
        busy = true
        sought = positionMs
        sentAt = android.os.SystemClock.uptimeMillis()
        player.seekTo(positionMs)
    }
}
