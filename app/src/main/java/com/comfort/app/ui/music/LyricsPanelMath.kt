package com.comfort.app.ui.music

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import com.comfort.app.music.Lyrics
import com.comfort.app.music.lyrics.LyricLine

/** Returns true if any character in [text] belongs to a BMP RTL script. */
internal fun isRtl(text: String): Boolean {
    var rtlCount = 0
    var ltrCount = 0
    for (ch in text) {
        val code = ch.code
        if (code in 0xFB1D..0xFB4F) return true
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtlCount++
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltrCount++
        }
    }
    return rtlCount > ltrCount
}

/** Whether this text should align to the right end of its box. */
internal fun alignsRight(text: String, alignEnd: Boolean, laneLocked: Boolean): Boolean =
    if (laneLocked) alignEnd else isRtl(text)

/** Per-voice text style with absolute physical alignment based on the voice's own text direction. */
internal fun voiceStyle(base: TextStyle, text: String, alignEnd: Boolean, laneLocked: Boolean): TextStyle = base.copy(
    textAlign = if (alignsRight(text, alignEnd, laneLocked)) TextAlign.Right else TextAlign.Left,
    textDirection = if (isRtl(text)) TextDirection.Rtl else TextDirection.Ltr,
)

/** The break between verses, counted out by three dots lighting in turn. */
internal const val GAP_DOTS = 3

/** How long before the dots clear they turn grey. */
private const val GAP_GREY_MS = 600f

/** How grey the dots are [elapsedMs] into a break [spanMs] long: 0, then up to 1 over the
 * [GAP_GREY_MS] before the next line starts. */
internal fun breathingGrey(elapsedMs: Long, spanMs: Long): Float {
    val from = spanMs - GAP_GREY_MS
    return smoothStep((elapsedMs - from) / GAP_GREY_MS)
}

/** How long before the next line the dots' breathing and floating ease to a stop. */
private const val GAP_SETTLE_MS = 700f

/** How much the dots still breathe and float [elapsedMs] into a break [spanMs] long: 1, then
 * down to 0 over the [GAP_SETTLE_MS] before the next line starts, so they rest still and level as
 * it comes in. */
internal fun breathingCalm(elapsedMs: Long, spanMs: Long): Float {
    val from = spanMs - GAP_SETTLE_MS
    return 1f - smoothStep((elapsedMs - from) / GAP_SETTLE_MS)
}

/**
 * The breathing dots: how far dot [dot] (0, 1, 2) has filled [elapsedMs] into a break [spanMs]
 * long (each over its own third of it, left to right, staying lit), and 1: they don't fade out at
 * the end, they move up and away with the list as the next line comes in (the row closing).
 */
internal fun breathingDot(dot: Int, elapsedMs: Long, spanMs: Long): Pair<Float, Float> {
    if (spanMs <= 0L) return 1f to 1f
    // All full by the time they settle (breathingCalm), not the last one still swelling up into
    // the next line; in a short break, by three quarters of it.
    val fillSpan = maxOf(spanMs - GAP_SETTLE_MS, spanMs * 0.75f)
    val through = (elapsedMs / fillSpan).coerceIn(0f, 1f)
    return (through * GAP_DOTS - dot).coerceIn(0f, 1f) to 1f
}

internal fun smoothStep(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** How long the panel takes to settle on a new line, and how far ahead it starts. */
private const val SCROLL_LEAD_MIN_MS = 350L
private const val SCROLL_LEAD_MAX_MS = 500L

/** How the rows fan out as the panel moves between lines. */
internal const val STAGGER_STEPS = 3
internal const val STAGGER_FRACTION = 0.06f

/** One handover: how far the panel is going, and how long it is taking. */
internal class ScrollRun(val id: Int, val delta: Float, val durationMs: Int) {
    /** The last row to arrive does so this long after the panel sets off. */
    val spanMs: Float get() = durationMs * (1f + STAGGER_FRACTION * STAGGER_STEPS)
}

/** Last index in time-sorted [lines] whose [LyricLine.timeMs] <= [positionMs], or -1. */
internal fun lastLineAtOrBefore(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty() || lines[0].timeMs > positionMs) return -1
    var lo = 0
    var hi = lines.lastIndex
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (lines[mid].timeMs <= positionMs) lo = mid else hi = mid - 1
    }
    return lo
}

/** How long before a line lands the panel starts moving to it (and how long the move takes). */
internal fun scrollLead(lines: List<LyricLine>, positionMs: Long): Long {
    val current = lastLineAtOrBefore(lines, positionMs)
    if (current < 0) return SCROLL_LEAD_MIN_MS
    val next = lines.getOrNull(current + 1) ?: return SCROLL_LEAD_MIN_MS
    val gap = next.timeMs - lines[current].endMs
    return gap.coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)
}

/** Keep every unfinished vocal visible, including overlaps spanning more than two rows (Mixify's LyricFocus). */
internal fun activeLyricRows(
    lines: List<LyricLine>,
    positionMs: Long,
    maxLineSpanMs: Long = Long.MAX_VALUE,
): List<Int> {
    val latest = lastLineAtOrBefore(lines, positionMs)
    if (latest < 0) return emptyList()
    val cutoff = if (maxLineSpanMs == Long.MAX_VALUE) Long.MIN_VALUE else positionMs - maxLineSpanMs
    var overlapCount = 0
    for (index in latest - 1 downTo 0) {
        val line = lines[index]
        if (line.timeMs < cutoff) break
        if (!line.isGap &&
            (line.hasKnownEnd || line.background?.hasKnownEnd == true) &&
            positionMs < line.endMs
        ) {
            overlapCount++
        }
    }
    if (overlapCount == 0) return listOf(latest)
    val result = ArrayList<Int>(overlapCount + 1)
    for (index in latest - 1 downTo 0) {
        val line = lines[index]
        if (line.timeMs < cutoff) break
        if (!line.isGap &&
            (line.hasKnownEnd || line.background?.hasKnownEnd == true) &&
            positionMs < line.endMs
        ) {
            result.add(index)
        }
    }
    result.reverse()
    result.add(latest)
    return result
}

/**
 * How far past the top of the uppermost line being sung the panel scrolls, so the others being
 * sung with it ([rows], activeLyricRows, in order) are in view in [roomPx], by the rows'
 * [heights]: 0 when they fit. A long line whose last words run into the next line's time kept
 * the panel on its top, and in the lines under the cover (about three rows) the next line was
 * sung out of sight below. Scrolled just so far, the long line's last rows (being sung) stay in
 * view above it; never past the last line's top. 0 when a row isn't laid out yet.
 */
internal fun anchorShift(rows: List<Int>, heights: Map<Int, Int>, roomPx: Int): Int {
    if (rows.size < 2) return 0
    var total = 0
    for (i in rows.first()..rows.last()) total += heights[i] ?: return 0
    val lastHeight = heights[rows.last()] ?: return 0
    return (total - roomPx).coerceIn(0, total - lastHeight)
}

/** Where in [line]'s text the singing is at [positionMs]: the end of the word being sung (by
 * time through the line, without word timings). Null before it starts or without an end. */
internal fun sungCharOffset(line: LyricLine, positionMs: Long): Int? {
    if (line.text.isEmpty()) return null
    return if (line.isWordSynced) {
        val word = line.words.indexOfLast { it.startMs <= positionMs }
        if (word < 0) null else line.wordSpans[word].last
    } else if (line.hasKnownEnd && line.endMs > line.timeMs && positionMs >= line.timeMs) {
        (((positionMs - line.timeMs).toFloat() / (line.endMs - line.timeMs)).coerceIn(0f, 1f) * (line.text.length - 1)).toInt()
    } else null
}

/** How far to scroll past a line's top: [needed] (anchorShift) taken up to the top of one of its
 * rows after the first ([rowTops], in order), the first at or past it, but never past the row
 * being sung ([sungRow], 0 for the first): whole rows go up, and none still being sung. */
internal fun shiftToRow(needed: Int, rowTops: List<Int>, sungRow: Int): Int {
    if (needed <= 0 || sungRow <= 0 || rowTops.isEmpty()) return 0
    val allowed = rowTops.take(sungRow)
    return allowed.firstOrNull { it >= needed } ?: allowed.last()
}

/** [Lyrics] as Mixify's lines: the source's own where it has them (word timings, background
 * vocals, duet sides, breaks), else the LRC lines, a blank one or the intro being a break. */
internal fun Lyrics.panelLines(): List<LyricLine> {
    rich?.takeIf { r -> r.any { it.timeMs > 0 } }?.let { return it.sortedBy { line -> line.timeMs } }
    val synced = lines ?: return emptyList()
    val out = ArrayList<LyricLine>(synced.size + 1)
    if ((synced.firstOrNull()?.timeMs ?: 0L) >= com.comfort.app.music.lyrics.MIN_GAP_MS) out += LyricLine(0L, "")
    synced.forEach { line ->
        val text = line.text.trim().takeUnless { it == "♪" || it == "♫" }.orEmpty()
        out += LyricLine(line.timeMs, text)
    }
    return out
}
