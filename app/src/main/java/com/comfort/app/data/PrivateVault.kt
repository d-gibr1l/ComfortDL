package com.comfort.app.data

import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Private downloads: saved in the app's own storage (filesDir/private) instead of the gallery, so
 * no gallery, file manager or other app sees them, and shown only behind the phone's own lock
 * (fingerprint, face or screen-lock PIN) in the Library's Private filter. Like Google Photos'
 * Locked Folder: not encrypted (Android already keeps app storage to the app), and gone if the
 * app is uninstalled or its data cleared, which the app says before the first one.
 *
 * Their files are reached through the app's FileProvider (content://<app>.fileprovider/private/…),
 * so the viewer, thumbnails and Share treat them like any other saved file.
 */
object PrivateVault {
    private const val DIR = "private"
    private const val PREFS = "private_vault"
    private const val KEY_WARNED = "warned"
    private const val KEY_LOCK_AFTER = "lock_after_seconds"
    private const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"
    private const val KEY_HIDE_AUDIO_NOTIFICATIONS = "hide_private_audio_notifications"
    private const val KEY_CHIP_ALWAYS = "chip_always"
    private const val KEY_BY_DEFAULT = "private_by_default"
    private const val KEY_PIN_SALT = "custom_pin_salt"
    private const val KEY_PIN_HASH = "custom_pin_hash"
    private const val KEY_PIN_FAILED_COUNT = "custom_pin_failed_count"
    private const val KEY_PIN_LOCKOUT_UNTIL_MS = "custom_pin_lockout_until_ms"
    private const val KEY_PIN_LOCKOUT_UNTIL_ELAPSED_MS = "custom_pin_lockout_until_elapsed_ms"
    private const val KEY_PIN_LOCKOUT_BOOT_COUNT = "custom_pin_lockout_boot_count"
    private const val KEY_PIN_LOCKOUT_DURATION_MS = "custom_pin_lockout_duration_ms"

    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 8
    private const val PIN_PBKDF2_ITERATIONS = 100_000
    private const val PIN_HASH_BITS = 256

    /** The choices for [lockAfterSeconds]: right away, after a minute, after five. */
    val LOCK_AFTER_CHOICES = listOf(0, 60, 300)

    private val _unlocked = MutableStateFlow(false)
    /** Unlocked with the phone's lock: private downloads show (the Library's Private filter, the
     * viewer). Locked again when the filter is left or the app goes to the background. */
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    /** The phone's lock prompt is up: the app going out of sight for it (older Android shows it as
     * an activity of its own) isn't leaving. */
    @Volatile var authenticating = false

    fun unlock() { _unlocked.value = true }
    fun lock() {
        _unlocked.value = false
        stoppedAt = 0L
        com.comfort.app.util.PostTranslator.clearCache()
    }

    // Settings › Library › Private. Flows, so what's open follows a change at once.
    private val _lockAfterSeconds = MutableStateFlow(0)
    /** How long after the app goes out of sight private downloads lock again (0: right away).
     * Leaving the Library, or turning its Private filter off, locks them at once whatever this is. */
    val lockAfterSeconds: StateFlow<Int> = _lockAfterSeconds.asStateFlow()
    private val _blockScreenshots = MutableStateFlow(true)
    /** No screenshots or screen recording while they're open (Recents shows a blank card either way). */
    val blockScreenshots: StateFlow<Boolean> = _blockScreenshots.asStateFlow()
    private val _hideAudioNotifications = MutableStateFlow(false)
    /** Hides private track titles, artists, and covers on notifications, lock screen, and Bluetooth. Off by default. */
    val hideAudioNotifications: StateFlow<Boolean> = _hideAudioNotifications.asStateFlow()
    private val _chipAlways = MutableStateFlow(false)
    /** The Library's Private chip even with no private downloads (otherwise only once there are). */
    val chipAlways: StateFlow<Boolean> = _chipAlways.asStateFlow()
    private val _byDefault = MutableStateFlow(false)
    /** New downloads are private unless turned off for one (Configure's Private chip). */
    val byDefault: StateFlow<Boolean> = _byDefault.asStateFlow()
    private val _hasCustomPin = MutableStateFlow(false)
    /** True when the user has set Comfort's own 4–8 digit Private PIN (kept separate from the phone's lock). */
    val hasCustomPin: StateFlow<Boolean> = _hasCustomPin.asStateFlow()

    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _lockAfterSeconds.value = p.getInt(KEY_LOCK_AFTER, 0)
        // On unless it's a debug build (those are checked with screenshots), as before the setting.
        val debuggable = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        _blockScreenshots.value = p.getBoolean(KEY_BLOCK_SCREENSHOTS, !debuggable)
        _hideAudioNotifications.value = p.getBoolean(KEY_HIDE_AUDIO_NOTIFICATIONS, false)
        _chipAlways.value = p.getBoolean(KEY_CHIP_ALWAYS, false)
        _byDefault.value = p.getBoolean(KEY_BY_DEFAULT, false)
        _hasCustomPin.value = !p.getString(KEY_PIN_HASH, null).isNullOrEmpty() &&
            !p.getString(KEY_PIN_SALT, null).isNullOrEmpty()
        loaded = true
    }

    fun setLockAfterSeconds(context: Context, seconds: Int) {
        _lockAfterSeconds.value = seconds
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_LOCK_AFTER, seconds).apply()
    }

    fun setBlockScreenshots(context: Context, on: Boolean) {
        _blockScreenshots.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BLOCK_SCREENSHOTS, on).apply()
    }

    fun setHideAudioNotifications(context: Context, on: Boolean) {
        _hideAudioNotifications.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HIDE_AUDIO_NOTIFICATIONS, on).apply()
    }

    fun setChipAlways(context: Context, on: Boolean) {
        _chipAlways.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CHIP_ALWAYS, on).apply()
    }

    fun setByDefault(context: Context, on: Boolean) {
        _byDefault.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BY_DEFAULT, on).apply()
    }

    /** Whether a download with no choice of its own is private: [byDefault], when the phone has a lock. */
    fun privateByDefault(context: Context): Boolean {
        init(context)
        return _byDefault.value && canLock(context)
    }

    // When the app went out of sight while they were open (elapsedRealtime), for [lockAfterSeconds].
    @Volatile private var stoppedAt = 0L

    /** The app went out of sight: locked now, or its time noted for [onAppStarted]. */
    fun onAppStopped() {
        if (!_unlocked.value) return
        if (_lockAfterSeconds.value <= 0) lock() else stoppedAt = android.os.SystemClock.elapsedRealtime()
    }

    /** Back in sight: locked if it was away for [lockAfterSeconds] or longer. */
    fun onAppStarted() {
        val at = stoppedAt
        stoppedAt = 0L
        if (at > 0L && android.os.SystemClock.elapsedRealtime() - at >= _lockAfterSeconds.value * 1000L) lock()
    }

    /** True when [pin] is a valid 4–8 digit numeric PIN. */
    fun isValidPin(pin: String): Boolean =
        pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }

    internal fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PIN_PBKDF2_ITERATIONS, PIN_HASH_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun hasCustomPin(context: Context): Boolean {
        init(context)
        return _hasCustomPin.value
    }

    /** Cooldown duration after [failedAttempts] consecutive wrong custom PIN entries. */
    private val pinLock = Any()

    internal fun pinLockoutDurationMs(failedAttempts: Int): Long = when {
        failedAttempts < 5 -> 0L
        failedAttempts == 5 -> 30_000L
        failedAttempts == 6 -> 60_000L
        else -> 300_000L
    }

    internal fun computePinLockoutRemainingMs(
        untilElapsedMs: Long,
        storedBootCount: Int,
        durationMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Int,
    ): Long {
        if (untilElapsedMs <= 0L) return 0L
        val cappedDuration = durationMs.coerceIn(0L, 300_000L)
        if (storedBootCount != currentBootCount || nowElapsedMs < 0L) {
            return (cappedDuration - nowElapsedMs.coerceAtLeast(0L)).coerceIn(0L, 300_000L)
        }
        return (untilElapsedMs - nowElapsedMs).coerceIn(0L, 300_000L)
    }

    private fun currentBootCount(context: Context): Int = runCatching {
        android.provider.Settings.Global.getInt(
            context.contentResolver,
            android.provider.Settings.Global.BOOT_COUNT,
            0,
        )
    }.getOrDefault(0)

    /** Remaining cooldown in ms before another custom PIN guess is allowed, or 0 if not locked out. */
    fun pinLockoutRemainingMs(
        context: Context,
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime(),
    ): Long {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val untilElapsed = p.getLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED_MS, 0L)
        if (untilElapsed > 0L) {
            return computePinLockoutRemainingMs(
                untilElapsedMs = untilElapsed,
                storedBootCount = p.getInt(KEY_PIN_LOCKOUT_BOOT_COUNT, -1),
                durationMs = p.getLong(KEY_PIN_LOCKOUT_DURATION_MS, 300_000L),
                nowElapsedMs = nowElapsedMs,
                currentBootCount = currentBootCount(context),
            )
        }
        // Legacy fallback if a wall-clock lockout was stored before upgrading.
        val legacyUntil = p.getLong(KEY_PIN_LOCKOUT_UNTIL_MS, 0L)
        return (legacyUntil - System.currentTimeMillis()).coerceIn(0L, 300_000L)
    }

    fun setCustomPin(context: Context, pin: String) = synchronized(pinLock) {
        require(isValidPin(pin)) { "PIN must be $MIN_PIN_LENGTH–$MAX_PIN_LENGTH digits" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hashPin(pin, salt)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .remove(KEY_PIN_FAILED_COUNT)
            .remove(KEY_PIN_LOCKOUT_UNTIL_MS)
            .remove(KEY_PIN_LOCKOUT_UNTIL_ELAPSED_MS)
            .remove(KEY_PIN_LOCKOUT_BOOT_COUNT)
            .remove(KEY_PIN_LOCKOUT_DURATION_MS)
            .commit()
        _hasCustomPin.value = true
    }

    fun verifyCustomPin(context: Context, pin: String): Boolean = synchronized(pinLock) {
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (pinLockoutRemainingMs(context, nowElapsed) > 0L) return false
        if (!isValidPin(pin)) return false
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saltB64 = p.getString(KEY_PIN_SALT, null) ?: return false
        val hashB64 = p.getString(KEY_PIN_HASH, null) ?: return false
        val matched = runCatching {
            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val expected = Base64.decode(hashB64, Base64.NO_WRAP)
            val actual = hashPin(pin, salt)
            MessageDigest.isEqual(actual, expected)
        }.getOrDefault(false)
        if (matched) {
            p.edit()
                .remove(KEY_PIN_FAILED_COUNT)
                .remove(KEY_PIN_LOCKOUT_UNTIL_MS)
                .remove(KEY_PIN_LOCKOUT_UNTIL_ELAPSED_MS)
                .remove(KEY_PIN_LOCKOUT_BOOT_COUNT)
                .remove(KEY_PIN_LOCKOUT_DURATION_MS)
                .commit()
            return true
        }
        val failed = p.getInt(KEY_PIN_FAILED_COUNT, 0) + 1
        val lockoutMs = pinLockoutDurationMs(failed)
        p.edit().apply {
            putInt(KEY_PIN_FAILED_COUNT, failed)
            remove(KEY_PIN_LOCKOUT_UNTIL_MS)
            if (lockoutMs > 0L) {
                putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED_MS, nowElapsed + lockoutMs)
                putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, currentBootCount(context))
                putLong(KEY_PIN_LOCKOUT_DURATION_MS, lockoutMs)
            }
        }.commit()
        return false
    }

    fun clearCustomPin(context: Context) = synchronized(pinLock) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .remove(KEY_PIN_FAILED_COUNT)
            .remove(KEY_PIN_LOCKOUT_UNTIL_MS)
            .remove(KEY_PIN_LOCKOUT_UNTIL_ELAPSED_MS)
            .remove(KEY_PIN_LOCKOUT_BOOT_COUNT)
            .remove(KEY_PIN_LOCKOUT_DURATION_MS)
            .commit()
        _hasCustomPin.value = false
    }

    /** True when either Comfort's own Private PIN is set or the phone has a screen lock. */
    fun canLock(context: Context): Boolean =
        hasCustomPin(context) ||
            (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceSecure == true

    /** Whether the "kept only in Comfort" warning was seen (once, before the first private download). */
    fun warned(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WARNED, false)

    fun setWarned(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WARNED, true).apply()
    }

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR).apply { mkdirs() }

    private fun authority(context: Context) = "${context.packageName}.fileprovider"

    internal fun isPrivateUriForAuthority(expectedAuthority: String, uri: Uri): Boolean {
        val rawAuthority = uri.authority ?: return false
        val stripped = rawAuthority.substringAfterLast('@')
        return stripped.equals(expectedAuthority, ignoreCase = true) &&
            uri.pathSegments.firstOrNull() == DIR
    }

    fun isPrivateUri(context: Context, uri: Uri): Boolean =
        isPrivateUriForAuthority(authority(context), uri)

    fun isPrivateUri(context: Context, uri: String): Boolean =
        runCatching { isPrivateUri(context, Uri.parse(uri)) }.getOrDefault(false)

    /** The file behind a private Uri, or null for any other Uri (or a path leaving the folder). */
    fun fileFor(context: Context, uri: Uri): File? {
        if (!isPrivateUri(context, uri)) return null
        val root = dir(context)
        val file = File(root, uri.pathSegments.drop(1).joinToString("/"))
        return file.takeIf { it.canonicalPath.startsWith(root.canonicalPath + File.separator) }
    }

    /** Count of in-flight [save]/[saveStream] writes so cold-start cleanup never deletes a file
     * before its URI has been recorded in Room. */
    private val activeSaves = java.util.concurrent.atomic.AtomicInteger(0)

    fun hasActiveSaves(): Boolean = activeSaves.get() > 0

    /** Moves [source] into the private folder (a copy when it can't be moved) under a name not
     * taken yet, and returns its Uri; null when it couldn't be saved (storage full). */
    fun save(context: Context, source: File): Uri? = runCatching {
        activeSaves.incrementAndGet()
        try {
            val target = uniqueFile(dir(context), source.name)
            try {
                if (!source.renameTo(target)) {
                    source.copyTo(target, overwrite = true)
                    source.delete()
                }
                FileProvider.getUriForFile(context, authority(context), target)
            } catch (e: Exception) {
                target.delete()
                throw e
            }
        } finally {
            activeSaves.decrementAndGet()
        }
    }.onFailure { android.util.Log.w("PrivateVault", "couldn't save private file", it) }.getOrNull()

    /** Copies [input] (a gallery file being made private) into the private folder as [name]. */
    fun saveStream(
        context: Context,
        input: java.io.InputStream,
        name: String,
        onBytesCopied: ((Long) -> Unit)? = null,
    ): Uri? = runCatching {
        activeSaves.incrementAndGet()
        try {
            val target = uniqueFile(dir(context), name)
            try {
                input.use { src ->
                    target.outputStream().use { dst ->
                        if (onBytesCopied == null) {
                            src.copyTo(dst)
                        } else {
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = src.read(buf)
                                if (n < 0) break
                                dst.write(buf, 0, n)
                                if (n > 0) onBytesCopied(n.toLong())
                            }
                        }
                    }
                }
                FileProvider.getUriForFile(context, authority(context), target)
            } catch (e: Exception) {
                target.delete()
                throw e
            }
        } finally {
            activeSaves.decrementAndGet()
        }
    }.onFailure { android.util.Log.w("PrivateVault", "couldn't save private stream", it) }.getOrNull()

    /** The private Uri of [file], one in the private folder. */
    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** Files beside [file] named after it: its lyrics, subtitles, info (.json, .description), tags
     * or saved thumbnail ("clip.en.vtt", "clip.info.json" beside "clip.mp4"). A download keeps
     * them without recording them, as in the gallery; they go where it goes. */
    fun companionsOf(file: File, bases: Set<String> = emptySet()): List<File> {
        val base = file.nameWithoutExtension.takeIf { it.isNotBlank() } ?: return emptyList()
        return file.parentFile?.listFiles()
            ?.filter { it.isFile && it.name != file.name && ownerBase(it.name, bases + base) == base }.orEmpty()
    }

    /** Which of [bases] (files' names without extension) a file named [name] goes with: the
     * longest it starts with and a dot ("clip.v2" for "clip.v2.en.vtt", not "clip": that one is
     * clip.v2.mp4's subtitles, not clip.mp4's). Null for none. */
    fun ownerBase(name: String, bases: Set<String>): String? =
        bases.filter { it.isNotEmpty() && name.startsWith("$it.") }.maxByOrNull { it.length }

    /** Whether a file named [name] goes with one of the files whose names without extension are
     * [bases] (see [companionsOf]). */
    fun isCompanionName(name: String, bases: Set<String>): Boolean {
        var dot = name.indexOf('.')
        while (dot > 0) {
            if (name.substring(0, dot) in bases) return true
            dot = name.indexOf('.', dot + 1)
        }
        return false
    }

    fun exists(context: Context, uri: Uri): Boolean = fileFor(context, uri)?.isFile == true

    fun delete(context: Context, uri: Uri): Boolean = fileFor(context, uri)?.delete() == true

    /** A file in [dir] named [name], or "name (n)" when that's taken, created empty as it's
     * chosen: two downloads saving files of the same name at once ("1.jpg") each get their own.
     * Checking that a name was free and moving a file to it later let both pick it, and the second
     * move replaced the first's file. The caller writes over it (renameTo or a copy). */
    internal fun safeFileName(name: String): String {
        val leaf = name.replace('\\', '/').substringAfterLast('/').replace("\u0000", "").trim()
        val cleaned = leaf.trimStart('.')
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "file" else cleaned
    }

    internal fun uniqueFile(dir: File, name: String): File {
        val safeName = safeFileName(name)
        val dot = safeName.lastIndexOf('.')
        val base = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var n = 0
        while (true) {
            val candidate = File(dir, if (n == 0) safeName else "$base ($n)$ext")
            if (candidate.createNewFile()) return candidate
            n++
        }
    }
}
