package com.comfort.app.music.lyrics

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The lyrics found online for each song, kept on the phone (Settings › Lyrics › Keep lyrics found
 * online), so a song played again shows its lyrics at once, even after the app restarts, without
 * asking the sources again. One small file per song: each source asked, whether it had lyrics, and
 * its lines (words, syllables, background vocals and duet sides kept). A source that had nothing is
 * asked again after [MISS_DAYS].
 */
internal object LyricsCache {
    private var dir: File? = null

    fun init(context: Context) {
        if (dir == null) dir = File(context.applicationContext.filesDir, "lyrics_cache")
    }

    /** What was kept for [songId]: each source's answer and the lines of those that had some. */
    fun read(songId: String): Pair<Map<LyricsSource, Boolean>, Map<LyricsSource, List<LyricLine>>>? {
        val file = fileFor(songId) ?: return null
        if (!file.isFile) return null
        return runCatching {
            val root = JSONObject(file.readText())
            val fresh = System.currentTimeMillis() - root.optLong("saved") < MISS_DAYS * 86_400_000L
            val asked = HashMap<LyricsSource, Boolean>()
            val lines = HashMap<LyricsSource, List<LyricLine>>()
            val sources = root.getJSONObject("sources")
            for (name in sources.keys()) {
                val source = LyricsSource.entries.firstOrNull { it.name == name } ?: continue
                val entry = sources.getJSONObject(name)
                if (entry.has("lines")) {
                    asked[source] = true
                    lines[source] = linesOf(entry.getJSONArray("lines"))
                } else if (fresh) {
                    asked[source] = false
                }
            }
            asked to lines
        }.getOrNull()
    }

    /** Keeps [songId]'s answers: [asked] each source asked (true: had lyrics) and [lines] theirs. */
    fun write(songId: String, asked: Map<LyricsSource, Boolean>, lines: Map<LyricsSource, List<LyricLine>>) {
        val file = fileFor(songId) ?: return
        runCatching {
            val sources = JSONObject()
            asked.forEach { (source, found) ->
                val entry = JSONObject()
                if (found) entry.put("lines", JSONArray().apply { lines[source]?.forEach { put(lineJson(it)) } })
                sources.put(source.name, entry)
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JSONObject().put("saved", System.currentTimeMillis()).put("sources", sources).toString())
            tmp.renameTo(file)
        }.onFailure { android.util.Log.w("LyricsCache", "couldn't keep lyrics", it) }
    }

    /** Forgets every song's kept lyrics; how many there were. */
    fun clear(): Int {
        val files = dir?.listFiles().orEmpty()
        files.forEach { it.delete() }
        return files.size
    }

    /** How many songs have lyrics kept. */
    fun count(): Int = dir?.listFiles()?.count { it.name.endsWith(".json") } ?: 0

    private fun fileFor(songId: String): File? {
        val d = dir ?: return null
        val hash = java.security.MessageDigest.getInstance("SHA-1").digest(songId.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(d, "$hash.json")
    }

    private fun lineJson(line: LyricLine): JSONObject = JSONObject().apply {
        put("t", line.timeMs)
        put("x", line.text)
        line.sungUntilMs?.let { put("u", it) }
        if (line.alignment != LyricAlignment.Start) put("a", line.alignment.name)
        if (line.words.isNotEmpty()) put("w", JSONArray().apply { line.words.forEach { put(wordJson(it)) } })
        line.background?.let { put("b", lineJson(it)) }
    }

    private fun wordJson(word: LyricWord): JSONObject = JSONObject().apply {
        put("s", word.startMs)
        put("e", word.endMs)
        put("x", word.text)
        if (word.syllables.isNotEmpty()) {
            put("y", JSONArray().apply {
                word.syllables.forEach { put(JSONArray().put(it.startMs).put(it.endMs).put(it.startChar).put(it.endChar)) }
            })
        }
    }

    private fun linesOf(array: JSONArray): List<LyricLine> = (0 until array.length()).map { lineOf(array.getJSONObject(it)) }

    private fun lineOf(o: JSONObject): LyricLine = LyricLine(
        timeMs = o.getLong("t"),
        text = o.getString("x"),
        words = o.optJSONArray("w")?.let { a -> (0 until a.length()).map { wordOf(a.getJSONObject(it)) } } ?: emptyList(),
        sungUntilMs = if (o.has("u")) o.getLong("u") else null,
        background = o.optJSONObject("b")?.let { lineOf(it) },
        alignment = if (o.optString("a") == LyricAlignment.End.name) LyricAlignment.End else LyricAlignment.Start,
    )

    private fun wordOf(o: JSONObject): LyricWord = LyricWord(
        startMs = o.getLong("s"),
        endMs = o.getLong("e"),
        text = o.getString("x"),
        syllables = o.optJSONArray("y")?.let { a ->
            (0 until a.length()).map { i ->
                val s = a.getJSONArray(i)
                LyricSyllable(s.getLong(0), s.getLong(1), s.getInt(2), s.getInt(3))
            }
        } ?: emptyList(),
    )

    /** How long a source's "nothing for this song" is believed before it's asked again. */
    private const val MISS_DAYS = 7
}
