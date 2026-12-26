package com.comfort.app.ui.music

import androidx.compose.animation.animateColorAsState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.music.Lyrics
import com.comfort.app.ui.main.pinchToZoomText
import com.comfort.app.ui.main.rememberTextZoom

/**
 * The song's lyrics, in place of the cover. Synced ones are Mixify's panel (LyricsPanel): they
 * follow the song, the line being sung lit word by word; a tap on a line plays from there.
 * Plain lyrics are just text to scroll through.
 */
@Composable
internal fun LyricsView(lyrics: Lyrics, positionMs: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier, anchorFollowsHeight: Boolean = false) {
    val lines = lyrics.lines
    val zoom = rememberTextZoom("music_player", "lyrics_zoom", min = 0.7f, max = 1.8f)
    if (lines.isNullOrEmpty()) {
        val base = MaterialTheme.typography.titleLarge.copy(fontFamily = com.comfort.app.theme.HeaderFontFamily)
        Box(modifier.pinchToZoomText(zoom).verticalScroll(rememberScrollState())) {
            Text(
                lyrics.plain.orEmpty(),
                style = base.copy(fontSize = base.fontSize * zoom.factor, lineHeight = base.lineHeight * zoom.factor),
                fontWeight = FontWeight.SemiBold,
                color = Ink.copy(alpha = 0.9f),
                modifier = Modifier.padding(vertical = 24.dp),
            )
        }
        return
    }
    // Synced: Mixify's lyrics panel (LyricsPanel.kt).
    val panelLines = remember(lyrics) { lyrics.panelLines() }
    val playing by com.comfort.app.music.MusicPlayer.state.let { flow ->
        androidx.compose.runtime.produceState(flow.value.isPlaying, flow) {
            flow.map { it.isPlaying }.distinctUntilChanged().collect { value = it }
        }
    }
    LyricsPanel(panelLines, rememberSongKey(lyrics), positionMs, playing, zoom.factor, onSeek, modifier.pinchToZoomText(zoom), anchorThird = true, anchorFollowsHeight = anchorFollowsHeight)
}


/**
 * The lyrics under the cover: the same view as the full lyrics (LyricsPanel), smaller and in a
 * window about two lines high, so they move the same way: the line being sung at the top, its
 * words swept and lifting, held words swelling, breaks counted out by dots, the answering vocal
 * under its line, and the same handover from line to line. Nothing to scroll; a tap opens the
 * full lyrics.
 */
@Composable
/** [compact]: smaller lines, for the room under the cover in landscape. */
internal fun LyricsPreview(
    lyrics: Lyrics,
    positionMs: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    gapAbove: Dp = 0.dp,
    reachBelow: Dp = 0.dp,
    trackKey: Any? = null,
) {
    // [gapAbove]: the room between the cover and these lines. The lines reach up past it, so their
    // top fade (and their top edge) sit behind the cover, which is drawn over them: nothing of
    // theirs cuts a line under the cover, and a line done with its course goes out of sight at
    // the cover's own edge (see liftFinished).
    val reachAbove = gapAbove + PREVIEW_FADE_ROOM
    if (lyrics.lines.isNullOrEmpty()) return
    val panelLines = remember(lyrics) { lyrics.panelLines() }
    val playing by com.comfort.app.music.MusicPlayer.state.let { flow ->
        androidx.compose.runtime.produceState(flow.value.isPlaying, flow) {
            flow.map { it.isPlaying }.distinctUntilChanged().collect { value = it }
        }
    }
    val size = if (compact) 18.sp else 22.sp
    val leading = if (compact) 24.sp else 28.sp
    // The sung line on two lines and the start of the next one; the cover above takes what's
    // left, so this stays the same height whatever the lines hold. Each row carries 20 dp of room
    // for its glow.
    val height = with(LocalDensity.current) { (leading * 3).toDp() } + 20.dp
    LyricsPanel(
        lines = panelLines,
        trackKey = trackKey ?: rememberSongKey(lyrics),
        positionMs = positionMs,
        isPlaying = playing,
        zoom = 1f,
        onSeekToLine = {},
        // Reaching a fade's height up over the gap below the cover, laid out at its own height: a
        // line (or a break's dots) leaving the top slides up and fades there, as in the full
        // lyrics, rather than being cut off at the edge. The cover is drawn over it, so what
        // reaches up behind the cover is hidden. [reachBelow]: the same down over the room above
        // the title, so the lines to come fade away there instead of stopping at a hard edge.
        modifier = modifier.height(height).layout { measurable, constraints ->
            val up = reachAbove.roundToPx()
            val down = reachBelow.roundToPx()
            val placeable = measurable.measure(constraints.copy(minHeight = constraints.minHeight + up + down, maxHeight = constraints.maxHeight + up + down))
            layout(placeable.width, placeable.height - up - down) { placeable.place(0, -up) }
        },
        textSize = size,
        lineHeight = leading,
        // Portrait: 8 dp lower, so a sung line's answering voice rests fully in view just under
        // the cover (it sat half behind the cover's edge).
        topPadding = 10.dp + reachAbove + (if (gapAbove > 0.dp) 8.dp else 0.dp),
        bottomFade = 28.dp + reachBelow,        // A sung line's lead goes on up behind the cover (clear of it even shrunk while paused);
        // its answering voice stays under the cover until it closes.
        liftFinished = if (gapAbove > 0.dp) 32.dp else 0.dp,
        onTap = onClick,
    )
}

/** How far the lyrics under the cover reach up into the gap below it, for lines leaving the top. */
private val PREVIEW_FADE_ROOM = 28.dp

/**
 * What the lyrics view keeps its place and clock by: the song playing, not its lyrics. A song's
 * lyrics are often replaced while it plays (the online lookup finishing, a better source found),
 * and keyed on them the view started over each time: it jumped straight to the line being sung
 * instead of moving there (seen the first time a song played, not once its lyrics were found).
 */
@Composable
private fun rememberSongKey(lyrics: Lyrics): Any {
    val songId by com.comfort.app.music.MusicPlayer.state.let { flow ->
        androidx.compose.runtime.produceState(flow.value.song?.id, flow) {
            flow.map { it.song?.id }.distinctUntilChanged().collect { value = it }
        }
    }
    return songId ?: lyrics
}
