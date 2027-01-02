package com.comfort.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings > Backup & restore: the app's settings, its cookies, the Library's history and the
 * subscriptions, saved to one JSON file the user picks, and read back from one.
 *
 * History and subscription rows are copied column by column (whatever the table has), so a backup from an older
 * or newer version still restores: columns this version doesn't have are skipped, and ones the
 * backup lacks take their defaults. Restoring adds to what's there; a download already in the
 * Library is kept as it is.
 */
object BackupRestore {
    private const val FORMAT = "comfort-backup"
    private const val VERSION = 1

    // The settings files backed up: everything the user sets, and the theme.
    private val SETTINGS_FILES = listOf(GalleryDlPreferences.PREFS_NAME, "gallerydl_theme_prefs")

    // Folder choices are permissions granted to this install only: restored, they'd point
    // at folders the app can no longer write to.
    private val SKIPPED_SETTINGS = setOf(
        GalleryDlPreferences.KEY_DOWNLOAD_LOCATION_URI,
        GalleryDlPreferences.KEY_AUDIO_LOCATION_URI,
        GalleryDlPreferences.KEY_VIDEO_LOCATION_URI,
        GalleryDlPreferences.KEY_PICTURES_LOCATION_URI,
    )

    /** The app's own state, not the user's choices: never restored. A backup made while Pause all
     * was on paused every new download on the phone it was restored to, stale update checks hid
     * updates, and the one-time migration markers would skip migrations this phone still needs. */
    private val STATE_KEYS = setOf(
        "global_pause", "engine_update_last_check_ms", "engine_update_available",
        "app_update_last_check_ms", "app_update_available",
        "update_prompted_app_version", "update_prompted_app_at_ms", "update_prompted_app_count",
        "update_notified_app_version", "update_notified_app_at_ms", "update_notified_app_count",
        "update_prompted_engine_versions", "engine_updates_put_off",
        "saved_files_organized", "saved_files_unhidden",
        "old_names_tidied_2", "cookies", "aria2_off_since_ms",
    )

    /** A backup can come from someone else. An engine fork runs its code inside Comfort with the
     * logins, so it's set only through the warning in Settings › Updates, never by a restore: the
     * fork keys are skipped and a Custom channel isn't restored (the engine stays on its own). */
    private const val FORK_KEY_PREFIX = "engine_fork_"
    private val CHANNEL_KEYS = setOf(
        GalleryDlPreferences.KEY_YTDLP_UPDATE_CHANNEL,
        GalleryDlPreferences.KEY_GALLERYDL_UPDATE_CHANNEL,
        GalleryDlPreferences.KEY_INSTALOADER_UPDATE_CHANNEL,
    )

    /** Security-sensitive settings that are never restored from a backup (which may come from
     * someone else): extra commands, proxy routing, custom headers, and disabling TLS checks. */
    private val UNSAFE_RESTORE_SETTINGS = setOf(
        GalleryDlPreferences.KEY_EXTRA_ARGS,
        GalleryDlPreferences.KEY_EXTRA_ARGS_YT_DLP,
        GalleryDlPreferences.KEY_EXTRA_ARGS_GALLERY_DL,
        GalleryDlPreferences.KEY_EXTRA_ARGS_ENABLED,
        GalleryDlPreferences.KEY_EXTRACTOR_ARGS,
        GalleryDlPreferences.KEY_PROXY_ENABLED,
        GalleryDlPreferences.KEY_PROXY_URL,
        GalleryDlPreferences.KEY_NO_CHECK_CERTIFICATES,
        GalleryDlPreferences.KEY_CUSTOM_HEADERS,
        CommandTemplates.KEY,
        "instagram_user_agent_mode",
        "instagram_user_agent_custom",
    )

    private val UNSAFE_RESTORE_PREFIXES = listOf(
        "${GalleryDlPreferences.KEY_EXTRA_ARGS_ENABLED}_",
        "user_agent_mode_",
        "user_agent_custom_",
    )

    /** Settings that can embed credentials (proxy auth, Authorization/Cookie headers): exported
     * only when the user explicitly opts in to including logins/cookies. */
    private val SENSITIVE_EXPORT_SETTINGS = setOf(
        GalleryDlPreferences.KEY_PROXY_URL,
        GalleryDlPreferences.KEY_CUSTOM_HEADERS,
    )

    private val RESTORABLE_STATUSES = setOf("FINISHED", "SAVED", "DELETED")

    internal fun isUnsafeRestoredUri(uriStr: String?, packageName: String? = null): Boolean {
        if (uriStr.isNullOrBlank()) return false
        val trimmed = uriStr.trim()
        val lower = trimmed.lowercase()
        if (lower.startsWith("file:")) return true
        val authority = if ("://" in trimmed) {
            trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
        } else {
            runCatching { Uri.parse(trimmed).authority.orEmpty().lowercase() }.getOrDefault("")
        }
        if (authority.endsWith(".fileprovider")) {
            if (packageName == null || authority == "${packageName.lowercase()}.fileprovider") return true
        }
        return false
    }

    internal fun isSafeRestoredUrl(url: String?): Boolean =
        url != null && (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))

    internal fun isUnsafeRestoreSetting(key: String): Boolean =
        key in UNSAFE_RESTORE_SETTINGS || UNSAFE_RESTORE_PREFIXES.any { key.startsWith(it) }

    /** Strips per-item `extraCommands` from a restored `downloads.itemSettings` JSON blob so an
     * untrusted backup cannot smuggle `--proxy` / `--add-header` / `--no-check-certificate` flags. */
    internal fun sanitizeRestoredItemSettings(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val decoded = ItemOverrides.decode(raw)
        if (decoded.isEmpty()) return null
        val cleaned = decoded.mapValues { (_, s) -> s.copy(extraCommands = null) }
            .filterValues { it != ItemSettings() }
        return ItemOverrides.encode(cleaned)
    }

    private fun isForkSetting(key: String, o: JSONObject?): Boolean =
        key.startsWith(FORK_KEY_PREFIX) ||
            (key in CHANNEL_KEYS && o?.optString("v") == EngineUpdateChannel.CUSTOM.name)

    /** A download's id names its folders and files (staging, archives): only a real one (a UUID)
     * is restored. A crafted "../.." removed from the Library deleted the app's whole data. */
    private val DOWNLOAD_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /** A backup bigger than this isn't one (a video picked by mistake): refused before it's read
     * into memory, rather than the app running out of it. Thousands of downloads fit in a few MB. */
    private const val MAX_BACKUP_BYTES = 64L * 1024 * 1024

    // What counts as history: non-private downloads that finished (not the queue, errors, bin, or PrivateVault).
    private const val HISTORY_WHERE = "status IN ('FINISHED', 'SAVED') AND isPrivate = 0"

    /** What a backup holds, or what was restored from one. */
    data class Contents(val settings: Int, val hasCookies: Boolean, val history: Int, val subscriptions: Int = 0)

    /** Which parts to save or restore. */
    data class Parts(val settings: Boolean, val cookies: Boolean, val history: Boolean, val subscriptions: Boolean = false)

    suspend fun export(context: Context, uri: Uri, parts: Parts): Contents = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(uri, "wt")
            ?: error(context.getString(com.comfort.app.R.string.backup_couldnt_open_file))
        var settingsCount = 0
        var hasCookies = false
        var historyCount = 0
        var subscriptionCount = 0
        out.use { rawOut ->
            android.util.JsonWriter(java.io.BufferedWriter(java.io.OutputStreamWriter(rawOut, Charsets.UTF_8), 32 * 1024)).use { writer ->
                writer.beginObject()
                writer.name("format").value(FORMAT)
                writer.name("version").value(VERSION.toLong())
                writer.name("created").value(System.currentTimeMillis())

                if (parts.settings) {
                    writer.name("settings").beginObject()
                    for (file in SETTINGS_FILES) {
                        writer.name(file).beginObject()
                        context.getSharedPreferences(file, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                            if (key in SKIPPED_SETTINGS || key in STATE_KEYS) return@forEach
                            if (!parts.cookies && key in SENSITIVE_EXPORT_SETTINGS) return@forEach
                            if (writeSetting(writer, key, value)) settingsCount++
                        }
                        writer.endObject()
                    }
                    writer.endObject()
                }

                if (parts.cookies) {
                    val cookies = CookieStore.read(context)
                    if (cookies.isNotBlank()) {
                        hasCookies = true
                        writer.name("cookies").value(cookies)
                    }
                }

                if (parts.history) {
                    val db = AppDatabase.getDatabase(context).openHelper.readableDatabase
                    writer.name("history").beginObject()
                    writer.name("downloads")
                    historyCount = writeCursorRows(writer, db.query("SELECT * FROM downloads WHERE $HISTORY_WHERE"))
                    writer.name("saved_files")
                    writeCursorRows(writer, db.query("SELECT * FROM saved_files WHERE downloadId IN (SELECT id FROM downloads WHERE $HISTORY_WHERE)"))
                    writer.endObject()
                }

                if (parts.subscriptions) {
                    val db = AppDatabase.getDatabase(context).openHelper.readableDatabase
                    val count = db.query("SELECT COUNT(*) FROM subscriptions").use { c ->
                        if (c.moveToFirst()) c.getInt(0) else 0
                    }
                    if (count > 0) {
                        // With what each has already seen: restored, a subscription carries on from where it
                        // was, instead of treating its whole list as new or starting over.
                        writer.name("subscriptions").beginObject()
                        writer.name("sources")
                        subscriptionCount = writeCursorRows(writer, db.query("SELECT * FROM subscriptions"))
                        writer.name("seen")
                        writeCursorRows(writer, db.query("SELECT * FROM subscription_seen"))
                        writer.endObject()
                    }
                }

                writer.endObject()
            }
        }
        Contents(settingsCount, hasCookies, historyCount, subscriptionCount)
    }

    /** A backup file, validated and summarized, ready to [restore] without retaining its DOM in RAM. */
    class Backup internal constructor(
        internal val uri: Uri,
        val contents: Contents,
    )

    private class LimitedInputStream(
        private val delegate: java.io.InputStream,
        private val maxBytes: Long,
    ) : java.io.InputStream() {
        private var total = 0L

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) {
                total++
                require(total <= maxBytes) { "Not a Comfort backup" }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) {
                total += n
                require(total <= maxBytes) { "Not a Comfort backup" }
            }
            return n
        }

        override fun close() = delegate.close()
    }

    /** Streams [uri] to validate and count its sections; throws [IllegalArgumentException] if it isn't a Comfort backup. */
    suspend fun read(context: Context, uri: Uri): Backup = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: error(context.getString(com.comfort.app.R.string.backup_couldnt_open_file))
        var format: String? = null
        var settingsCount = 0
        var hasCookies = false
        var historyCount = 0
        var subscriptionsCount = 0
        try {
            android.util.JsonReader(
                java.io.BufferedReader(
                    java.io.InputStreamReader(LimitedInputStream(stream, MAX_BACKUP_BYTES), Charsets.UTF_8),
                    32 * 1024,
                ),
            ).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "format" -> format = readStringOrNull(reader)
                        "settings" -> {
                            if (reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    reader.nextName()
                                    if (reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                                        reader.beginObject()
                                        while (reader.hasNext()) {
                                            reader.nextName()
                                            reader.skipValue()
                                            settingsCount++
                                        }
                                        reader.endObject()
                                    } else {
                                        reader.skipValue()
                                    }
                                }
                                reader.endObject()
                            } else {
                                reader.skipValue()
                            }
                        }
                        "cookies" -> hasCookies = readStringOrNull(reader)?.isNotBlank() == true
                        "history" -> {
                            if (reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "downloads" && reader.peek() == android.util.JsonToken.BEGIN_ARRAY) {
                                        reader.beginArray()
                                        while (reader.hasNext()) {
                                            reader.skipValue()
                                            historyCount++
                                        }
                                        reader.endArray()
                                    } else {
                                        reader.skipValue()
                                    }
                                }
                                reader.endObject()
                            } else {
                                reader.skipValue()
                            }
                        }
                        "subscriptions" -> {
                            if (reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "sources" && reader.peek() == android.util.JsonToken.BEGIN_ARRAY) {
                                        reader.beginArray()
                                        while (reader.hasNext()) {
                                            reader.skipValue()
                                            subscriptionsCount++
                                        }
                                        reader.endArray()
                                    } else {
                                        reader.skipValue()
                                    }
                                }
                                reader.endObject()
                            } else {
                                reader.skipValue()
                            }
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (_: Exception) {
            throw IllegalArgumentException("Not a Comfort backup")
        }
        require(format == FORMAT) { "Not a Comfort backup" }
        Backup(uri, Contents(settingsCount, hasCookies, historyCount, subscriptionsCount))
    }

    suspend fun restore(context: Context, backup: Backup, parts: Parts): Contents = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(backup.uri)
            ?: error(context.getString(com.comfort.app.R.string.backup_couldnt_open_file))
        var settingsCount = 0
        var restoreCookies = false
        var historyCount = 0
        var subscriptionCount = 0
        val restoredIds = mutableListOf<String>()

        android.util.JsonReader(
            java.io.BufferedReader(
                java.io.InputStreamReader(LimitedInputStream(stream, MAX_BACKUP_BYTES), Charsets.UTF_8),
                32 * 1024,
            ),
        ).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "settings" -> {
                        if (parts.settings && reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                            settingsCount = restoreSettingsStream(context, reader)
                        } else {
                            reader.skipValue()
                        }
                    }
                    "cookies" -> {
                        val cookies = readStringOrNull(reader).orEmpty()
                        if (parts.cookies && cookies.isNotBlank()) {
                            restoreCookies = true
                            // Merged, not replaced: a login made on this phone since (a site the backup doesn't have)
                            // stays; the backup's sites replace their own lines (CookieStore.mergePasted).
                            CookieStore.mergePasted(CookieStore.read(context), cookies)?.let { CookieStore.write(context, it) }
                        }
                    }
                    "history" -> {
                        if (parts.history && reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                            val room = AppDatabase.getDatabase(context)
                            room.runInTransaction {
                                val db = room.openHelper.writableDatabase
                                var newlyRestored: Set<String>? = null
                                val deferredSavedFiles = mutableListOf<ContentValues>()
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "downloads" -> {
                                            historyCount = insertStreamedRows(
                                                db, "downloads", reader,
                                                insertedIds = restoredIds, idColumn = "id", backfillUrlKey = true,
                                            )
                                            // A backup from before finishedAt: filled in as MIGRATION_30_31 does.
                                            db.execSQL("UPDATE downloads SET finishedAt = erroredAt WHERE finishedAt IS NULL AND status IN ('FINISHED', 'SAVED', 'DELETED') AND erroredAt IS NOT NULL")
                                            newlyRestored = restoredIds.toSet()
                                            if (deferredSavedFiles.isNotEmpty() && newlyRestored!!.isNotEmpty()) {
                                                for (cv in deferredSavedFiles) {
                                                    val dlId = cv.getAsString("downloadId")
                                                    if (dlId != null && dlId in newlyRestored!!) {
                                                        db.insert("saved_files", SQLiteDatabase.CONFLICT_IGNORE, cv)
                                                    }
                                                }
                                                deferredSavedFiles.clear()
                                            }
                                        }
                                        "saved_files" -> {
                                            val allowed = newlyRestored
                                            if (allowed != null) {
                                                if (allowed.isNotEmpty()) {
                                                    insertStreamedRows(db, "saved_files", reader, idColumn = "downloadId", allowedIds = allowed)
                                                } else {
                                                    reader.skipValue()
                                                }
                                            } else {
                                                // Rare: saved_files appeared before downloads in JSON; buffer until downloads are inserted.
                                                readStreamedRowsInto(db, "saved_files", reader, "downloadId", deferredSavedFiles)
                                            }
                                        }
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                            }
                            dropOtherPhonesFiles(context, room, restoredIds)
                        } else {
                            reader.skipValue()
                        }
                    }
                    "subscriptions" -> {
                        if (parts.subscriptions && reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                            val room = AppDatabase.getDatabase(context)
                            room.runInTransaction {
                                val db = room.openHelper.writableDatabase
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "sources" -> subscriptionCount = insertStreamedRows(db, "subscriptions", reader)
                                        "seen" -> insertStreamedRows(db, "subscription_seen", reader)
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                            }
                            // The hourly check only runs while there's something to check.
                            if (subscriptionCount > 0) Subscriptions.reschedule(context)
                        } else {
                            reader.skipValue()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        }

        if (settingsCount > 0) {
            runCatching { VideoSiteRouter.loadSiteRules(context) }
            runCatching { LibraryCollections.reload(context) }
            runCatching { MusicPlaylists.reload(context) }
        }
        if (settingsCount > 0 || historyCount > 0) {
            runCatching { DownloadDispatcher.rescheduleQueuedDownloads(context, keepRunningJobs = true) }
            DownloadDispatcher.syncScheduleAlarmsAndWatchdog(context)
        }
        Contents(settingsCount, restoreCookies, historyCount, subscriptionCount)
    }

    private fun readStringOrNull(reader: android.util.JsonReader): String? = when (reader.peek()) {
        android.util.JsonToken.STRING -> reader.nextString()
        android.util.JsonToken.NULL -> { reader.nextNull(); null }
        else -> { reader.skipValue(); null }
    }

    private fun writeSetting(writer: android.util.JsonWriter, key: String, value: Any?): Boolean {
        when (value) {
            is Boolean -> {
                writer.name(key).beginObject()
                writer.name("t").value("b").name("v").value(value)
                writer.endObject()
            }
            is Int -> {
                writer.name(key).beginObject()
                writer.name("t").value("i").name("v").value(value.toLong())
                writer.endObject()
            }
            is Long -> {
                writer.name(key).beginObject()
                writer.name("t").value("l").name("v").value(value)
                writer.endObject()
            }
            is Float -> {
                writer.name(key).beginObject()
                writer.name("t").value("f").name("v").value(value.toDouble())
                writer.endObject()
            }
            is String -> {
                writer.name(key).beginObject()
                writer.name("t").value("s").name("v").value(value)
                writer.endObject()
            }
            is Set<*> -> {
                writer.name(key).beginObject()
                writer.name("t").value("ss").name("v").beginArray()
                for (item in value) if (item is String) writer.value(item)
                writer.endArray()
                writer.endObject()
            }
            else -> return false
        }
        return true
    }

    private fun restoreSettingsStream(context: Context, reader: android.util.JsonReader): Int {
        var count = 0
        val allowedFiles = SETTINGS_FILES.toHashSet()
        reader.beginObject()
        while (reader.hasNext()) {
            val file = reader.nextName()
            if (file !in allowedFiles || reader.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
            val current = prefs.all
            val editor = prefs.edit()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    continue
                }
                val entry = readSettingObject(reader)
                if (key in SKIPPED_SETTINGS || key in STATE_KEYS || isUnsafeRestoreSetting(key)) continue
                if (isForkSetting(key, entry)) continue
                if (decodeSetting(editor, key, entry, current[key])) count++
            }
            reader.endObject()
            // On disk before "Restored" is reported (this runs on Dispatchers.IO): the app may
            // be closed right after, and apply()'s background write lost with it.
            @android.annotation.SuppressLint("ApplySharedPref")
            editor.commit()
        }
        reader.endObject()
        return count
    }

    private fun readSettingObject(reader: android.util.JsonReader): JSONObject {
        val obj = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            when (reader.peek()) {
                android.util.JsonToken.STRING -> obj.put(field, reader.nextString())
                android.util.JsonToken.BOOLEAN -> obj.put(field, reader.nextBoolean())
                android.util.JsonToken.NUMBER -> {
                    val raw = reader.nextString()
                    val longVal = raw.toLongOrNull()
                    if (longVal != null) obj.put(field, longVal) else obj.put(field, raw.toDouble())
                }
                android.util.JsonToken.BEGIN_ARRAY -> {
                    val arr = JSONArray()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (reader.peek() == android.util.JsonToken.STRING) arr.put(reader.nextString())
                        else reader.skipValue()
                    }
                    reader.endArray()
                    obj.put(field, arr)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return obj
    }

    /** [current]: what this phone has for the key now. A value of another type is skipped: the
     * getter reading it (getInt on a String, ...) would throw on every launch — a crash only
     * clearing the app's data fixed — from a backup made by another version or edited by hand. */
    private fun decodeSetting(editor: android.content.SharedPreferences.Editor, key: String, o: JSONObject?, current: Any? = null): Boolean {
        if (o == null || !o.has("v")) return false
        val type = o.optString("t")
        val expected = when (current) {
            null -> null
            is Boolean -> "b"
            is Int -> "i"
            is Long -> "l"
            is Float -> "f"
            is String -> "s"
            is Set<*> -> "ss"
            else -> return false
        }
        if (expected != null && expected != type) return false
        when (type) {
            "b" -> editor.putBoolean(key, o.optBoolean("v"))
            "i" -> editor.putInt(key, o.optInt("v"))
            "l" -> editor.putLong(key, o.optLong("v"))
            "f" -> editor.putFloat(key, o.optDouble("v").toFloat())
            "s" -> editor.putString(key, o.optString("v"))
            "ss" -> {
                val array = o.optJSONArray("v") ?: return false
                editor.putStringSet(key, (0 until array.length()).map { array.optString(it) }.toSet())
            }
            else -> return false
        }
        return true
    }

    private fun writeCursorRows(writer: android.util.JsonWriter, cursor: Cursor): Int = cursor.use { c ->
        writer.beginArray()
        var count = 0
        val colCount = c.columnCount
        val colNames = Array(colCount) { c.getColumnName(it) }
        while (c.moveToNext()) {
            writer.beginObject()
            for (i in 0 until colCount) {
                when (c.getType(i)) {
                    Cursor.FIELD_TYPE_INTEGER -> writer.name(colNames[i]).value(c.getLong(i))
                    Cursor.FIELD_TYPE_FLOAT -> writer.name(colNames[i]).value(c.getDouble(i))
                    Cursor.FIELD_TYPE_STRING -> writer.name(colNames[i]).value(c.getString(i))
                    // Nulls are left out (the column's default); there are no blobs.
                }
            }
            writer.endObject()
            count++
        }
        writer.endArray()
        count
    }

    /** For restored history ([ids]): gallery files that aren't this app's on this phone (see
     * MediaStoreHelper.isComfortMediaFile — another phone's ids name unrelated files here) are
     * unlinked, and an entry left with none is marked as deleted from the phone: its history stays,
     * pointing at nothing rather than at someone's photo. Batched across SQLite & MediaStore. */
    private fun dropOtherPhonesFiles(context: Context, room: AppDatabase, ids: List<String>) {
        if (ids.isEmpty()) return
        val db = room.openHelper.writableDatabase
        val downloadUris = HashMap<String, Pair<String?, String?>>(ids.size * 2)
        val savedByDownload = HashMap<String, MutableList<Pair<String, String?>>>(ids.size * 2)

        // 1. Batch-read downloads and saved_files in chunks of 500 instead of 2N single-row queries.
        for (chunk in ids.chunked(500)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val args = chunk.toTypedArray()
            db.query("SELECT id, thumbnailPath, mediaUri FROM downloads WHERE id IN ($placeholders)", args).use { c ->
                while (c.moveToNext()) {
                    downloadUris[c.getString(0)] = c.getString(1) to c.getString(2)
                }
            }
            db.query("SELECT downloadId, uri, path FROM saved_files WHERE downloadId IN ($placeholders)", args).use { c ->
                while (c.moveToNext()) {
                    savedByDownload.getOrPut(c.getString(0)) { ArrayList() } += c.getString(1) to c.getString(2)
                }
            }
        }

        // 2. Collect every unique URI and batch-check MediaStore RELATIVE_PATH / DISPLAY_NAME.
        val allUris = HashSet<String>()
        for ((thumb, media) in downloadUris.values) {
            if (thumb != null) allUris += thumb
            if (media != null) allUris += media
        }
        for (list in savedByDownload.values) {
            for ((uri, _) in list) allUris += uri
        }
        if (allUris.isEmpty()) return

        val resolver = context.contentResolver
        val byVolume = HashMap<String, MutableList<Pair<String, Long>>>()
        val parsedByStr = HashMap<String, Uri>(allUris.size * 2)
        for (uriStr in allUris) {
            val parsed = runCatching { Uri.parse(uriStr) }.getOrNull() ?: continue
            parsedByStr[uriStr] = parsed
            if (parsed.authority == android.provider.MediaStore.AUTHORITY) {
                val rowId = parsed.lastPathSegment?.toLongOrNull() ?: continue
                val volume = parsed.pathSegments.firstOrNull() ?: "external"
                byVolume.getOrPut(volume) { ArrayList() } += uriStr to rowId
            }
        }

        // Map of uriStr -> Pair(relativePathOrData, displayName) for rows visible in MediaStore.
        val mediaMeta = HashMap<String, Pair<String?, String?>>()
        val pathCol = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            android.provider.MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            android.provider.MediaStore.MediaColumns.DATA
        }
        for ((volume, entries) in byVolume) {
            val contentUri = android.provider.MediaStore.Files.getContentUri(volume)
            val idToUris = entries.groupBy({ it.second }, { it.first })
            for (chunk in idToUris.keys.toList().chunked(500)) {
                val selection = "${android.provider.MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }})"
                val selectionArgs = chunk.map { it.toString() }.toTypedArray()
                runCatching {
                    resolver.query(
                        contentUri,
                        arrayOf(android.provider.MediaStore.MediaColumns._ID, pathCol, android.provider.MediaStore.MediaColumns.DISPLAY_NAME),
                        selection,
                        selectionArgs,
                        null,
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val rowId = c.getLong(0)
                            val rawPath = c.getString(1)
                            val relPath = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                                rawPath
                            } else {
                                rawPath?.substringAfter("/0/", "")
                            }
                            val displayName = c.getString(2)
                            for (u in idToUris[rowId].orEmpty()) {
                                mediaMeta[u] = relPath to displayName
                            }
                        }
                    }
                }
            }
        }

        val isComfortCache = HashMap<String, Boolean>(allUris.size * 2)
        for (uriStr in allUris) {
            val parsed = parsedByStr[uriStr]
            if (parsed == null) {
                isComfortCache[uriStr] = false
                continue
            }
            if (isUnsafeRestoredUri(uriStr, context.packageName)) {
                isComfortCache[uriStr] = false
                continue
            }
            if (parsed.authority != android.provider.MediaStore.AUTHORITY) {
                isComfortCache[uriStr] = true
                continue
            }
            val meta = mediaMeta[uriStr]
            isComfortCache[uriStr] = if (meta?.first != null) {
                com.comfort.app.util.MediaStoreHelper.isComfortRelativePath(meta.first!!)
            } else {
                !com.comfort.app.util.MediaStoreHelper.reallyGone(context, parsed)
            }
        }

        // 3. Only if any foreign saved_files have a filename to relink by name, run ONE bulk
        // MediaStore.Files index scan for DISPLAY_NAME -> unique URI (replacing N unindexed queries).
        val neededNames = HashSet<String>()
        for (id in ids) {
            for ((uri, path) in savedByDownload[id].orEmpty()) {
                if (isComfortCache[uri] == true) continue
                val name = path?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: continue
                if (mediaMeta[uri]?.second != name) neededNames += name
            }
        }
        val uniqueUriByName: Map<String, String> = if (neededNames.isEmpty()) {
            emptyMap()
        } else {
            val found = HashMap<String, String?>()
            val duplicateSentinel = ""
            neededNames.chunked(200).forEach { batch ->
                val placeholders = batch.joinToString(",") { "?" }
                runCatching {
                    resolver.query(
                        android.provider.MediaStore.Files.getContentUri("external"),
                        arrayOf(
                            android.provider.MediaStore.MediaColumns._ID,
                            android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE,
                            android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
                        ),
                        "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} IN ($placeholders)",
                        batch.toTypedArray(),
                        null,
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val name = c.getString(2) ?: continue
                            val rowId = c.getLong(0)
                            val collection = when (c.getInt(1)) {
                                android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                                android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                                else -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                                } else {
                                    android.provider.MediaStore.Files.getContentUri("external")
                                }
                            }
                            val uri = android.content.ContentUris.withAppendedId(collection, rowId).toString()
                            val prev = found[name]
                            if (prev == null) {
                                found[name] = uri
                            } else if (prev != uri) {
                                found[name] = duplicateSentinel
                            }
                        }
                    }
                }
            }
            found.mapNotNull { (k, v) -> if (!v.isNullOrEmpty()) k to v else null }.toMap()
        }

        // 4. Apply all relinks and foreign-file drops in ONE Room transaction (single fsync + invalidation).
        room.runInTransaction {
            for (id in ids) {
                val (thumb, media) = downloadUris[id] ?: continue
                val named = savedByDownload[id].orEmpty()
                var files = named.map { it.first }
                var foreign = (listOfNotNull(thumb, media) + files).toSet()
                    .filterTo(mutableSetOf()) { isComfortCache[it] != true }
                if (foreign.isEmpty()) continue

                val relinked = HashMap<String, String>()
                for ((uri, path) in named) {
                    if (uri !in foreign) continue
                    val name = path?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: continue
                    val match = if (mediaMeta[uri]?.second == name) uri else uniqueUriByName[name]
                    if (match != null) relinked[uri] = match
                }
                if (relinked.isNotEmpty()) {
                    for ((old, new) in relinked) {
                        if (old != new) {
                            db.execSQL("UPDATE OR IGNORE saved_files SET uri = ? WHERE downloadId = ? AND uri = ?", arrayOf(new, id, old))
                            db.execSQL("DELETE FROM saved_files WHERE downloadId = ? AND uri = ?", arrayOf(id, old))
                        }
                        db.execSQL("UPDATE downloads SET thumbnailPath = ? WHERE id = ? AND thumbnailPath = ?", arrayOf(new, id, old))
                        db.execSQL("UPDATE downloads SET mediaUri = ? WHERE id = ? AND mediaUri = ?", arrayOf(new, id, old))
                    }
                    files = files.map { relinked[it] ?: it }
                    foreign = foreign.filterTo(mutableSetOf()) { it !in relinked }
                    if (foreign.isEmpty()) continue
                }
                for (uri in foreign) db.delete("saved_files", "downloadId = ? AND uri = ?", arrayOf(id, uri))
                if (thumb in foreign) db.execSQL("UPDATE downloads SET thumbnailPath = NULL WHERE id = ?", arrayOf(id))
                if (media in foreign) db.execSQL("UPDATE downloads SET mediaUri = NULL WHERE id = ?", arrayOf(id))
                val keptFiles = files.any { it !in foreign }
                val keptThumb = thumb != null && thumb !in foreign
                // A song's file is its mediaUri (its thumbnail is a copy of its cover): kept, it
                // isn't deleted.
                val keptMedia = media != null && media !in foreign
                if (!keptFiles && !keptThumb && !keptMedia) db.execSQL("UPDATE downloads SET status = 'DELETED' WHERE id = ?", arrayOf(id))
            }
        }
    }

    /** The phone's file named [name] for a restored link [uri] that isn't one of this app's files
     * here: the same file moved out of Comfort's folders (the link itself still names it), else the
     * only file on the phone with that name (copied over, or copied by an app on a move). Null when
     * none, or more than one, has it. */
    internal fun relinkByName(context: Context, uri: String, name: String): String? {
        val resolver = context.contentResolver
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return null
        if (parsed.authority == android.provider.MediaStore.AUTHORITY) {
            val here = runCatching {
                resolver.query(parsed, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            if (here == name) return uri
        }
        return runCatching {
            resolver.query(
                android.provider.MediaStore.Files.getContentUri("external"),
                arrayOf(android.provider.MediaStore.MediaColumns._ID, android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE),
                "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name), null,
            )?.use { c ->
                if (c.count != 1 || !c.moveToFirst()) return@use null
                val rowId = c.getLong(0)
                val collection = when (c.getInt(1)) {
                    android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    // Downloads is Android 10+; before it, the Files collection holds the row.
                    else -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    } else {
                        android.provider.MediaStore.Files.getContentUri("external")
                    }
                }
                android.content.ContentUris.withAppendedId(collection, rowId).toString()
            }
        }.getOrNull()
    }

    private fun readRowContentValues(
        reader: android.util.JsonReader,
        table: String,
        columns: Set<String>,
        idColumn: String?,
        allowedIds: Set<String>?,
        backfillUrlKey: Boolean,
    ): Pair<ContentValues, String?>? {
        val values = ContentValues()
        var rowId: String? = null
        var idColumnVal: String? = null
        var urlVal: String? = null
        var hasUrlKey = false
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            when (reader.peek()) {
                android.util.JsonToken.STRING -> {
                    val v = reader.nextString()
                    if (key == "id") rowId = v
                    if (key == idColumn) idColumnVal = v
                    if (key == "url") urlVal = v
                    if (key == "urlKey" && v.isNotEmpty()) hasUrlKey = true
                    if (key in columns) values.put(key, v)
                }
                android.util.JsonToken.NUMBER -> {
                    val raw = reader.nextString()
                    if (key in columns) {
                        val longVal = raw.toLongOrNull()
                        if (longVal != null) values.put(key, longVal) else values.put(key, raw.toDouble())
                    }
                }
                android.util.JsonToken.BOOLEAN -> {
                    val v = reader.nextBoolean()
                    if (key in columns) values.put(key, if (v) 1L else 0L)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (idColumn != null) {
            val idVal = idColumnVal ?: return null
            if (!DOWNLOAD_ID.matches(idVal)) return null
            if (allowedIds != null && idVal !in allowedIds) return null
        }
        if (table == "downloads") {
            if (!isSafeRestoredUrl(urlVal)) return null
            if ("isPrivate" in columns) values.put("isPrivate", 0L)
            // Fresh v35-v37 installs created listedBytes INTEGER NOT NULL without a SQL DEFAULT;
            // pre-v35 backups omit it, which would otherwise fail NOT NULL under CONFLICT_IGNORE.
            if ("listedBytes" in columns && !values.containsKey("listedBytes")) {
                values.put("listedBytes", 0L)
            }
            if ("status" in columns && values.getAsString("status") !in RESTORABLE_STATUSES) {
                values.put("status", "FINISHED")
            }
            if ("extraCommands" in columns) values.putNull("extraCommands")
            if ("itemSettings" in columns) {
                val cleaned = sanitizeRestoredItemSettings(values.getAsString("itemSettings"))
                if (cleaned == null) values.putNull("itemSettings") else values.put("itemSettings", cleaned)
            }
            if ("itemFilter" in columns) {
                val rawFilter = values.getAsString("itemFilter")
                if (!rawFilter.isNullOrBlank() && ItemOverrides.numbers(rawFilter) == null) {
                    values.putNull("itemFilter")
                }
            }
            if ("mediaUri" in columns && isUnsafeRestoredUri(values.getAsString("mediaUri"))) {
                values.putNull("mediaUri")
            }
            if ("thumbnailPath" in columns && isUnsafeRestoredUri(values.getAsString("thumbnailPath"))) {
                values.putNull("thumbnailPath")
            }
        } else if (table == "saved_files") {
            if (isUnsafeRestoredUri(values.getAsString("uri"))) return null
        } else if (table == "subscriptions") {
            if (!isSafeRestoredUrl(urlVal)) return null
            if ("extraCommands" in columns) values.putNull("extraCommands")
        }
        if (backfillUrlKey && !hasUrlKey && urlVal != null && "urlKey" in columns) {
            values.put("urlKey", UrlKey.of(urlVal))
        }
        return values to rowId
    }

    /** Streams a JSON array of row objects into [table], only inserting columns [table] has. */
    private fun insertStreamedRows(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
        reader: android.util.JsonReader,
        insertedIds: MutableList<String>? = null,
        idColumn: String? = null,
        allowedIds: Set<String>? = null,
        backfillUrlKey: Boolean = false,
    ): Int {
        if (reader.peek() != android.util.JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return 0
        }
        val columns = db.query("PRAGMA table_info($table)").use { c ->
            val name = c.getColumnIndexOrThrow("name")
            buildSet { while (c.moveToNext()) add(c.getString(name)) }
        }
        var inserted = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            val (values, rowId) = readRowContentValues(reader, table, columns, idColumn, allowedIds, backfillUrlKey) ?: continue
            if (db.insert(table, SQLiteDatabase.CONFLICT_IGNORE, values) != -1L) {
                inserted++
                if (!rowId.isNullOrEmpty()) insertedIds?.add(rowId)
            }
        }
        reader.endArray()
        return inserted
    }

    private fun readStreamedRowsInto(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
        reader: android.util.JsonReader,
        idColumn: String?,
        out: MutableList<ContentValues>,
    ) {
        if (reader.peek() != android.util.JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return
        }
        val columns = db.query("PRAGMA table_info($table)").use { c ->
            val name = c.getColumnIndexOrThrow("name")
            buildSet { while (c.moveToNext()) add(c.getString(name)) }
        }
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            val (values, _) = readRowContentValues(reader, table, columns, idColumn, null, false) ?: continue
            out += values
        }
        reader.endArray()
    }
}
