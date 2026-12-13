package com.comfort.app.data

import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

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

    private val _unlocked = MutableStateFlow(false)
    /** Unlocked with the phone's lock: private downloads show (the Library's Private filter, the
     * viewer). Locked again when the filter is left or the app goes to the background. */
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    /** The phone's lock prompt is up: the app going out of sight for it (older Android shows it as
     * an activity of its own) isn't leaving. */
    @Volatile var authenticating = false

    fun unlock() { _unlocked.value = true }
    fun lock() { _unlocked.value = false }

    /** The phone has a screen lock: without one there's nothing to keep private downloads behind. */
    fun canLock(context: Context): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceSecure == true

    /** Whether the "kept only in Comfort" warning was seen (once, before the first private download). */
    fun warned(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WARNED, false)

    fun setWarned(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WARNED, true).apply()
    }

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR).apply { mkdirs() }

    private fun authority(context: Context) = "${context.packageName}.fileprovider"

    fun isPrivateUri(context: Context, uri: Uri): Boolean =
        uri.authority == authority(context) && uri.pathSegments.firstOrNull() == DIR

    fun isPrivateUri(context: Context, uri: String): Boolean =
        runCatching { isPrivateUri(context, Uri.parse(uri)) }.getOrDefault(false)

    /** The file behind a private Uri, or null for any other Uri (or a path leaving the folder). */
    fun fileFor(context: Context, uri: Uri): File? {
        if (!isPrivateUri(context, uri)) return null
        val root = dir(context)
        val file = File(root, uri.pathSegments.drop(1).joinToString("/"))
        return file.takeIf { it.canonicalPath.startsWith(root.canonicalPath + File.separator) }
    }

    /** Moves [source] into the private folder (a copy when it can't be moved) under a name not
     * taken yet, and returns its Uri; null when it couldn't be saved (storage full). */
    fun save(context: Context, source: File): Uri? = runCatching {
        val target = uniqueFile(dir(context), source.name)
        if (!source.renameTo(target)) {
            source.copyTo(target)
            source.delete()
        }
        FileProvider.getUriForFile(context, authority(context), target)
    }.onFailure { android.util.Log.w("PrivateVault", "couldn't save ${source.name}", it) }.getOrNull()

    /** Copies [input] (a gallery file being made private) into the private folder as [name]. */
    fun saveStream(context: Context, input: java.io.InputStream, name: String): Uri? = runCatching {
        val target = uniqueFile(dir(context), name)
        try {
            input.use { src -> target.outputStream().use { src.copyTo(it) } }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        FileProvider.getUriForFile(context, authority(context), target)
    }.onFailure { android.util.Log.w("PrivateVault", "couldn't save $name", it) }.getOrNull()

    fun exists(context: Context, uri: Uri): Boolean = fileFor(context, uri)?.isFile == true

    fun delete(context: Context, uri: Uri): Boolean = fileFor(context, uri)?.delete() == true

    internal fun uniqueFile(dir: File, name: String): File {
        val first = File(dir, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (true) {
            val candidate = File(dir, "$base ($n)$ext")
            if (!candidate.exists()) return candidate
            n++
        }
    }
}
