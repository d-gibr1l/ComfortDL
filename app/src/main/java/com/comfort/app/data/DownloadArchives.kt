package com.comfort.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Manages download archives across Comfort's engines (`yt-dlp`, `gallery-dl`, `Instaloader`):
 * - Lets power users import an existing desktop `yt-dlp` `archive.txt` (`<extractor> <id>`) or
 *   `gallery-dl` archive (`archive.sqlite3` or `<extractor>_<id>` text lines) into a persistent
 *   shared archive under `filesDir/archives/shared/`.
 * - Syncs shared archive entries into each download's per-job archive before an engine runs so
 *   already-archived items are skipped automatically on playlist/channel/gallery downloads.
 * - Inspects all saved archive entries (shared + per-download) grouped by site/extractor, and
 *   supports deleting individual entries, clearing a single site, clearing everything, or
 *   exporting back to a desktop-compatible `archive.txt`.
 */
object DownloadArchives {
    private const val ARCHIVES_DIR = "archives"
    private const val SHARED_DIR = "shared"
    private const val SHARED_YTDLP_FILE = "shared.ytdlp.txt"
    private const val SHARED_GALLERYDL_FILE = "shared.gallerydl.sqlite3"
    private const val MAX_IMPORT_BYTES = 16L * 1024L * 1024L // 16 MB safety cap

    enum class EngineKind { YT_DLP, GALLERY_DL, INSTALOADER }

    data class ArchiveEntry(
        val engine: EngineKind,
        val site: String,
        val itemId: String,
        val rawLine: String,
        val isShared: Boolean,
    )

    data class SiteSummary(
        val site: String,
        val totalEntries: Int,
        val engines: Set<EngineKind>,
    )

    data class ArchiveSnapshot(
        val sites: List<SiteSummary>,
        val entries: List<ArchiveEntry>,
        val totalEntries: Int,
        val sharedEntries: Int,
    )

    data class ImportResult(
        val addedYtDlp: Int,
        val addedGalleryDl: Int,
        val skippedDuplicates: Int,
    ) {
        val totalAdded: Int get() = addedYtDlp + addedGalleryDl
    }

    internal fun archivesDir(context: Context): File = File(context.filesDir, ARCHIVES_DIR)
    internal fun sharedDir(context: Context): File = File(archivesDir(context), SHARED_DIR)
    internal fun sharedYtDlpFile(context: Context): File = File(sharedDir(context), SHARED_YTDLP_FILE)
    internal fun sharedGalleryDlFile(context: Context): File = File(sharedDir(context), SHARED_GALLERYDL_FILE)

    /** Pure-Kotlin parser for a single text archive line. Returns null for blanks/comments. */
    internal fun parseTextLine(line: String): Pair<EngineKind, Pair<String, String>>? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        // yt-dlp format: "<extractor> <id>" (whitespace-separated, two tokens).
        val wsIdx = trimmed.indexOfFirst { it.isWhitespace() }
        if (wsIdx > 0) {
            val extractor = trimmed.substring(0, wsIdx).trim().lowercase()
            val id = trimmed.substring(wsIdx).trim()
            if (extractor.isNotEmpty() && id.isNotEmpty() && !id.any { it.isWhitespace() }) {
                return EngineKind.YT_DLP to (normalizeSiteKey(extractor) to id)
            }
        }
        // gallery-dl text format: "<extractor>_<rest>" (e.g., "twitter_12345_1", "reddit_abc_1").
        val usIdx = trimmed.indexOf('_')
        if (usIdx > 0 && usIdx < trimmed.lastIndex) {
            val extractor = trimmed.substring(0, usIdx).trim().lowercase()
            val id = trimmed.substring(usIdx + 1).trim()
            if (extractor.isNotEmpty() && id.isNotEmpty() && extractor.all { it.isLetterOrDigit() || it == '-' || it == '.' }) {
                return EngineKind.GALLERY_DL to (normalizeSiteKey(extractor) to id)
            }
        }
        return null
    }

    /** Parses a gallery-dl SQLite archive key into `(site, itemId)`. */
    internal fun parseGalleryDlKey(entry: String): Pair<String, String> {
        val trimmed = entry.trim()
        val usIdx = trimmed.indexOf('_')
        return if (usIdx > 0 && usIdx < trimmed.lastIndex) {
            normalizeSiteKey(trimmed.substring(0, usIdx)) to trimmed.substring(usIdx + 1)
        } else {
            "other" to trimmed
        }
    }

    internal fun normalizeSiteKey(raw: String): String {
        val lower = raw.trim().lowercase()
        return when {
            lower == "youtube" || lower.startsWith("youtube:") || lower == "youtubetab" -> "youtube"
            lower == "instagram" || lower.startsWith("instagram:") -> "instagram"
            lower == "twitter" || lower == "x" || lower.startsWith("twitter:") -> "twitter"
            lower == "reddit" || lower.startsWith("reddit:") -> "reddit"
            lower == "tiktok" || lower.startsWith("tiktok:") -> "tiktok"
            lower == "soundcloud" || lower.startsWith("soundcloud:") -> "soundcloud"
            lower == "twitch" || lower.startsWith("twitch:") -> "twitch"
            lower == "pixiv" || lower.startsWith("pixiv:") -> "pixiv"
            lower.contains(':') -> lower.substringBefore(':')
            lower.isEmpty() -> "other"
            else -> lower
        }
    }

    /** Reads a desktop archive file (either SQLite `archive.sqlite3` or text `archive.txt`) into
     * the shared archive folder. Deduplicates against existing shared entries. */
    fun importArchive(context: Context, input: InputStream): ImportResult {
        val bytes = readCapped(input)
        if (bytes.isEmpty()) return ImportResult(0, 0, 0)
        // SQLite 3 files always begin with the 16-byte ASCII header "SQLite format 3\u0000".
        if (isSqliteHeader(bytes)) {
            return importGalleryDlSqliteBytes(context, bytes)
        }
        return importTextArchive(context, bytes.toString(Charsets.UTF_8))
    }

    internal fun isSqliteHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        for (i in magic.indices) if (bytes[i] != magic[i]) return false
        return true
    }

    private fun readCapped(input: InputStream): ByteArray {
        val buf = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0L
        while (total < MAX_IMPORT_BYTES) {
            val n = input.read(chunk, 0, minOf(chunk.size.toLong(), MAX_IMPORT_BYTES - total).toInt())
            if (n <= 0) break
            buf.write(chunk, 0, n)
            total += n
        }
        if (total == MAX_IMPORT_BYTES && input.read() >= 0) {
            throw java.io.IOException("Archive exceeds ${MAX_IMPORT_BYTES / (1024 * 1024)} MB import limit")
        }
        return buf.toByteArray()
    }

    internal fun importTextInto(
        ytDlpFile: File,
        text: String,
        onGalleryDlEntries: (List<String>) -> Pair<Int, Int> = { 0 to 0 },
    ): ImportResult {
        val ytDlpNew = LinkedHashSet<String>()
        val galleryDlNew = LinkedHashSet<String>()
        var dupes = 0

        val existingYtDlp = if (ytDlpFile.isFile) {
            ytDlpFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        } else {
            mutableSetOf()
        }

        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            val parsed = parseTextLine(trimmed) ?: return@forEach
            when (parsed.first) {
                EngineKind.YT_DLP -> {
                    val wsIdx = trimmed.indexOfFirst { it.isWhitespace() }
                    val extractor = trimmed.substring(0, wsIdx).trim().lowercase()
                    val canonical = "$extractor ${parsed.second.second}"
                    if (canonical in existingYtDlp || !ytDlpNew.add(canonical)) {
                        dupes++
                    }
                }
                EngineKind.GALLERY_DL -> {
                    if (!galleryDlNew.add(trimmed)) dupes++
                }
                EngineKind.INSTALOADER -> Unit
            }
        }

        if (ytDlpNew.isNotEmpty()) {
            ytDlpFile.parentFile?.mkdirs()
            val all = ArrayList<String>(existingYtDlp.size + ytDlpNew.size).apply {
                addAll(existingYtDlp)
                addAll(ytDlpNew)
            }
            ytDlpFile.writeText(all.joinToString("\n", postfix = "\n"))
        }

        val (gAdded, gDupes) = if (galleryDlNew.isNotEmpty()) {
            onGalleryDlEntries(galleryDlNew.toList())
        } else {
            0 to 0
        }

        return ImportResult(
            addedYtDlp = ytDlpNew.size,
            addedGalleryDl = gAdded,
            skippedDuplicates = dupes + gDupes,
        )
    }

    fun importTextArchive(context: Context, text: String): ImportResult {
        return importTextInto(sharedYtDlpFile(context), text) { galleryEntries ->
            insertGalleryDlEntries(sharedGalleryDlFile(context), galleryEntries)
        }
    }

    private fun importGalleryDlSqliteBytes(context: Context, bytes: ByteArray): ImportResult {
        val tmp = File(context.cacheDir, "import_archive_${System.nanoTime()}.sqlite3")
        return try {
            tmp.writeBytes(bytes)
            val entries = readSqliteEntries(tmp)
            if (entries.isEmpty()) return ImportResult(0, 0, 0)
            val (added, dupes) = insertGalleryDlEntries(sharedGalleryDlFile(context), entries)
            ImportResult(addedYtDlp = 0, addedGalleryDl = added, skippedDuplicates = dupes)
        } finally {
            tmp.delete()
        }
    }

    private fun hiddenPrivateIds(context: Context): Set<String> {
        if (PrivateVault.unlocked.value) return emptySet()
        return runCatching {
            val out = HashSet<String>()
            AppDatabase.getDatabase(context).openHelper.readableDatabase
                .query("SELECT id FROM downloads WHERE isPrivate = 1").use { c ->
                    while (c.moveToNext()) {
                        c.getString(0)?.let(out::add)
                    }
                }
            out
        }.getOrDefault(emptySet())
    }

    /** Exports all saved `yt-dlp` archive entries (shared + per-download, deduplicated) as plain text. */
    fun exportYtDlpArchive(context: Context, output: OutputStream): Int {
        val hiddenPrivate = hiddenPrivateIds(context)
        val lines = LinkedHashSet<String>()
        val shared = sharedYtDlpFile(context)
        if (shared.isFile) {
            shared.readLines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { lines.add(it) }
        }
        archivesDir(context).listFiles()?.filter { it.isFile && it.name.endsWith(".ytdlp.txt") }?.forEach { file ->
            if (file.name.substringBefore('.') in hiddenPrivate) return@forEach
            file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { lines.add(it) }
        }
        val payload = if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n")
        output.write(payload.toByteArray(Charsets.UTF_8))
        output.flush()
        return lines.size
    }

    /** Loads a full snapshot of all saved archive entries (shared + per-download), grouped by site. */
    fun loadSnapshot(context: Context): ArchiveSnapshot {
        val seen = LinkedHashMap<String, ArchiveEntry>()
        var sharedCount = 0

        fun record(entry: ArchiveEntry) {
            val dedupeKey = "${entry.engine.name}|${entry.rawLine.lowercase()}"
            val existing = seen[dedupeKey]
            if (existing == null) {
                seen[dedupeKey] = entry
                if (entry.isShared) sharedCount++
            } else if (!existing.isShared && entry.isShared) {
                seen[dedupeKey] = entry
                sharedCount++
            }
        }

        val sharedYt = sharedYtDlpFile(context)
        if (sharedYt.isFile) {
            readYtDlpEntries(sharedYt, isShared = true).forEach(::record)
        }
        val sharedGdl = sharedGalleryDlFile(context)
        if (sharedGdl.isFile) {
            readSqliteEntries(sharedGdl).forEach { raw ->
                val (site, itemId) = parseGalleryDlKey(raw)
                record(ArchiveEntry(EngineKind.GALLERY_DL, site, itemId, raw, isShared = true))
            }
        }

        val hiddenPrivate = hiddenPrivateIds(context)
        archivesDir(context).listFiles()?.filter { it.isFile }?.forEach { file ->
            if (file.name.substringBefore('.') in hiddenPrivate) return@forEach
            when {
                file.name.endsWith(".ytdlp.txt") ->
                    readYtDlpEntries(file, isShared = false).forEach(::record)
                file.name.endsWith(".sqlite3") ->
                    readSqliteEntries(file).forEach { raw ->
                        val (site, itemId) = parseGalleryDlKey(raw)
                        record(ArchiveEntry(EngineKind.GALLERY_DL, site, itemId, raw, isShared = false))
                    }
                file.name.endsWith(".instaloader.txt") ->
                    file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { raw ->
                        record(ArchiveEntry(EngineKind.INSTALOADER, "instagram", raw, raw, isShared = false))
                    }
            }
        }

        val entries = seen.values.toList()
        val sites = entries
            .groupBy { it.site }
            .map { (site, list) ->
                SiteSummary(
                    site = site,
                    totalEntries = list.size,
                    engines = list.mapTo(HashSet()) { it.engine },
                )
            }
            .sortedWith(compareByDescending<SiteSummary> { it.totalEntries }.thenBy { it.site })

        return ArchiveSnapshot(
            sites = sites,
            entries = entries,
            totalEntries = entries.size,
            sharedEntries = sharedCount,
        )
    }

    /** Removes one specific archive entry from both the shared archive and all per-download archives. */
    fun removeEntry(context: Context, entry: ArchiveEntry) {
        when (entry.engine) {
            EngineKind.YT_DLP -> {
                val target = entry.rawLine.trim().lowercase()
                removeMatchingLines(sharedYtDlpFile(context)) { it.trim().lowercase() == target }
                archivesDir(context).listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".ytdlp.txt") }
                    ?.forEach { removeMatchingLines(it) { line -> line.trim().lowercase() == target } }
            }
            EngineKind.GALLERY_DL -> {
                removeSqliteEntry(sharedGalleryDlFile(context), entry.rawLine)
                archivesDir(context).listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".sqlite3") }
                    ?.forEach { removeSqliteEntry(it, entry.rawLine) }
            }
            EngineKind.INSTALOADER -> {
                val target = entry.rawLine.trim()
                archivesDir(context).listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".instaloader.txt") }
                    ?.forEach { removeMatchingLines(it) { line -> line.trim() == target } }
            }
        }
    }

    /** Clears every saved archive entry belonging to [site] across shared and per-download archives. */
    fun clearSite(context: Context, site: String) {
        val targetSite = normalizeSiteKey(site)
        // yt-dlp shared + per-download
        val ytPred: (String) -> Boolean = { line ->
            val parsed = parseTextLine(line)
            parsed != null && parsed.second.first == targetSite
        }
        removeMatchingLines(sharedYtDlpFile(context), ytPred)
        archivesDir(context).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".ytdlp.txt") }
            ?.forEach { removeMatchingLines(it, ytPred) }

        // gallery-dl shared + per-download
        removeSqliteSite(sharedGalleryDlFile(context), targetSite)
        archivesDir(context).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".sqlite3") }
            ?.forEach { removeSqliteSite(it, targetSite) }

        // Instaloader (Instagram only)
        if (targetSite == "instagram") {
            archivesDir(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".instaloader.txt") }
                ?.forEach { it.delete() }
        }
    }

    /** Clears all shared and per-download archive files. */
    fun clearAll(context: Context) {
        sharedYtDlpFile(context).delete()
        sharedGalleryDlFile(context).delete()
        archivesDir(context).listFiles()?.filter { it.isFile }?.forEach { it.delete() }
    }

    /** Seeds a per-download yt-dlp archive with any imported shared yt-dlp archive entries. */
    fun syncSharedIntoYtDlpArchive(context: Context, targetArchive: File) {
        val shared = sharedYtDlpFile(context)
        if (!shared.isFile || shared.length() == 0L) return
        mergeTextArchive(shared, targetArchive)
    }

    internal fun mergeTextArchive(shared: File, targetArchive: File) {
        val sharedLines = shared.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        if (sharedLines.isEmpty()) return
        targetArchive.parentFile?.mkdirs()
        if (!targetArchive.isFile || targetArchive.length() == 0L) {
            targetArchive.writeText(sharedLines.joinToString("\n", postfix = "\n"))
            return
        }
        val existing = targetArchive.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        val toAdd = sharedLines.filter { it !in existing }
        if (toAdd.isEmpty()) return
        targetArchive.appendText(toAdd.joinToString("\n", postfix = "\n"))
    }

    /** Seeds a per-download gallery-dl SQLite archive with any imported shared gallery-dl entries. */
    fun syncSharedIntoGalleryDlArchive(context: Context, targetArchive: File) {
        val shared = sharedGalleryDlFile(context)
        if (!shared.isFile || shared.length() == 0L) return
        val sharedEntries = readSqliteEntries(shared)
        if (sharedEntries.isEmpty()) return
        targetArchive.parentFile?.mkdirs()
        insertGalleryDlEntries(targetArchive, sharedEntries)
    }

    /** Seeds a per-download Instaloader archive with any `instagram <shortcode>` lines from the shared archive. */
    fun syncSharedIntoInstaloaderArchive(context: Context, targetArchive: File) {
        val shared = sharedYtDlpFile(context)
        if (!shared.isFile || shared.length() == 0L) return
        val igIds = readYtDlpEntries(shared, isShared = true)
            .filter { it.site == "instagram" }
            .map { it.itemId }
        if (igIds.isEmpty()) return
        targetArchive.parentFile?.mkdirs()
        val existing = if (targetArchive.isFile) {
            targetArchive.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        } else {
            mutableSetOf()
        }
        val toAdd = igIds.filter { it !in existing }
        if (toAdd.isEmpty()) return
        targetArchive.appendText(toAdd.joinToString("\n", postfix = "\n"))
    }

    private fun readYtDlpEntries(file: File, isShared: Boolean): List<ArchiveEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            file.readLines().mapNotNull { line ->
                val trimmed = line.trim()
                val parsed = parseTextLine(trimmed) ?: return@mapNotNull null
                if (parsed.first != EngineKind.YT_DLP) return@mapNotNull null
                ArchiveEntry(
                    engine = EngineKind.YT_DLP,
                    site = parsed.second.first,
                    itemId = parsed.second.second,
                    rawLine = trimmed,
                    isShared = isShared,
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun removeMatchingLines(file: File, predicate: (String) -> Boolean) {
        if (!file.isFile) return
        val lines = runCatching { file.readLines() }.getOrNull() ?: return
        val kept = lines.filter { it.isNotBlank() && !predicate(it) }
        if (kept.size == lines.size) return
        if (kept.isEmpty()) {
            file.delete()
        } else {
            file.writeText(kept.joinToString("\n", postfix = "\n"))
        }
    }

    private fun readSqliteEntries(file: File): List<String> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        return runCatching {
            val out = mutableListOf<String>()
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT entry FROM archive", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val value = cursor.getString(0)?.trim()
                        if (!value.isNullOrEmpty()) out.add(value)
                    }
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun insertGalleryDlEntries(file: File, entries: List<String>): Pair<Int, Int> {
        if (entries.isEmpty()) return 0 to 0
        file.parentFile?.mkdirs()
        var added = 0
        var dupes = 0
        runCatching {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS archive (entry TEXT PRIMARY KEY)")
                db.beginTransaction()
                try {
                    val stmt = db.compileStatement("INSERT OR IGNORE INTO archive (entry) VALUES (?)")
                    for (entry in entries) {
                        val trimmed = entry.trim()
                        if (trimmed.isEmpty()) continue
                        stmt.clearBindings()
                        stmt.bindString(1, trimmed)
                        val rowId = stmt.executeInsert()
                        if (rowId != -1L) added++ else dupes++
                    }
                    stmt.close()
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
        return added to dupes
    }

    private fun removeSqliteEntry(file: File, rawEntry: String) {
        if (!file.isFile || file.length() == 0L) return
        runCatching {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.delete("archive", "entry = ?", arrayOf(rawEntry))
                val remaining = db.rawQuery("SELECT COUNT(*) FROM archive", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
                if (remaining == 0) {
                    db.close()
                    file.delete()
                }
            }
        }
    }

    private fun removeSqliteSite(file: File, targetSite: String) {
        if (!file.isFile || file.length() == 0L) return
        val toDelete = readSqliteEntries(file).filter { parseGalleryDlKey(it).first == targetSite }
        if (toDelete.isEmpty()) return
        runCatching {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.beginTransaction()
                try {
                    val stmt = db.compileStatement("DELETE FROM archive WHERE entry = ?")
                    for (entry in toDelete) {
                        stmt.clearBindings()
                        stmt.bindString(1, entry)
                        stmt.executeUpdateDelete()
                    }
                    stmt.close()
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                val remaining = db.rawQuery("SELECT COUNT(*) FROM archive", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
                if (remaining == 0) {
                    db.close()
                    file.delete()
                }
            }
        }
    }
}
