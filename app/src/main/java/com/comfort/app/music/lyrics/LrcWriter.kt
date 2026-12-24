// Adapted from Mixify (https://github.com/MixifyTeam/Mixify, GPL-3.0), as Comfort is: its LrcWriter.
package com.comfort.app.music.lyrics

/**
 * [this] as LRC text: standard `[mm:ss.xx]` line-synced format by default (`enhanced = false`)
 * so exported and embedded LRC stays compatible with external music players without raw
 * `<mm:ss.xx>` word/syllable stamps or `<R>` duet markers. Background vocals are folded into
 * their line. Pass `enhanced = true` to emit word-timed A2 LRC (`<mm:ss.xx>` stamps and `<R>`
 * alignment markers, read back by `LrcLib.parseLrc`). Returns plain lines when nothing is timed.
 */
fun List<LyricLine>.toLrcText(enhanced: Boolean = false): String {
    if (isEmpty()) return ""
    if (none { it.timeMs > 0L }) return joinToString("\n") { it.flattened() }
    val useEnhanced = enhanced && any { it.isWordSynced || it.background?.isWordSynced == true }
    return sortedBy { it.timeMs }.joinToString("\n") { line ->
        stamp(line.timeMs) + if (useEnhanced) line.enhancedBody() else line.flattened()
    }
}

/** [this]'s words as plain text, one line each. */
fun List<LyricLine>.toPlainText(): String = filterNot { it.isGap }.joinToString("\n") { it.flattened() }

private fun LyricLine.flattened(): String = background?.let { (text + " " + it.text).trim() } ?: text

private const val ALIGNMENT_MARKER = "<R>"

private fun LyricLine.enhancedBody(): String {
    val runs = timedRuns()
    if (runs.isEmpty()) return flattened()
    val out = StringBuilder()
    if (alignment == LyricAlignment.End) out.append(ALIGNMENT_MARKER)
    var previous = timeMs
    runs.forEachIndexed { index, word ->
        if (word.syllables.isEmpty()) {
            val start = maxOf(word.startMs, previous)
            out.append(wordStamp(start)).append(word.text)
            previous = start
        } else {
            word.syllables.forEach { syllable ->
                val start = maxOf(syllable.startMs, previous)
                out.append(wordStamp(start)).append(word.text, syllable.startChar, syllable.endChar)
                previous = start
            }
        }
        if (index != runs.lastIndex) out.append(' ')
    }
    if (runs.any { it.syllables.isNotEmpty() }) out.append(' ')
    out.append(wordStamp(maxOf(runs.maxOf { it.endMs }, previous)))
    return out.toString()
}

private fun LyricLine.timedRuns(): List<LyricWord> {
    if (words.isEmpty()) return emptyList()
    val answer = background?.let { bg ->
        bg.words.ifEmpty { if (bg.text.isBlank()) emptyList() else listOf(LyricWord(bg.timeMs, bg.endMs, bg.text)) }
    }.orEmpty()
    return words + answer
}

private fun stamp(timeMs: Long): String = "[" + clock(timeMs) + "]"

private fun wordStamp(timeMs: Long): String = "<" + clock(timeMs) + ">"

private fun clock(timeMs: Long): String {
    val total = timeMs.coerceAtLeast(0L)
    val minutes = (total / 60_000).toString().padStart(2, '0')
    val seconds = (total % 60_000 / 1_000).toString().padStart(2, '0')
    val centiseconds = (total % 1_000 / 10).toString().padStart(2, '0')
    return "$minutes:$seconds.$centiseconds"
}
