package com.comfort.app.util

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Watches MediaStore for external additions, deletions, and Trash moves while the app is in the
 * foreground, and triggers an immediate verification on [onResume].
 *
 * - Registered in [onStart] and unregistered in [onStop] (and via [stop] on dispose), so it uses
 *   zero background battery when the app is backgrounded or closed.
 * - Rapid bursts of MediaStore notifications (e.g. Comfort saving a multi-item download or Gallery
 *   bulk-deleting in split-screen) are debounced by [debounceMs] into a single callback.
 * - Returning to the app ([onResume]) cancels any pending debounce and runs immediately so items
 *   deleted in Samsung Gallery / Files disappear right away.
 */
class MediaStoreDeleteObserver(
    context: Context,
    scope: CoroutineScope,
    debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    onMediaChanged: () -> Unit,
) : DefaultLifecycleObserver {

    private val appContext = context.applicationContext
    private val coalescer = MediaChangeCoalescer(scope, debounceMs, onMediaChanged)
    private val registered = AtomicBoolean(false)

    private val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            coalescer.scheduleDebounced()
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            coalescer.scheduleDebounced()
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        start()
    }

    override fun onResume(owner: LifecycleOwner) {
        coalescer.triggerImmediate()
    }

    override fun onStop(owner: LifecycleOwner) {
        stop()
    }

    fun start() {
        if (!registered.compareAndSet(false, true)) return
        val resolver = appContext.contentResolver
        var anyRegistered = false
        for (uri in OBSERVED_URIS) {
            val ok = runCatching {
                resolver.registerContentObserver(uri, true, contentObserver)
                true
            }.getOrDefault(false)
            if (ok) anyRegistered = true
        }
        if (!anyRegistered) registered.set(false)
    }

    fun stop() {
        coalescer.cancel()
        if (registered.compareAndSet(true, false)) {
            runCatching { appContext.contentResolver.unregisterContentObserver(contentObserver) }
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 200L

        private val OBSERVED_URIS: List<Uri> = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external"),
        )
    }
}

/**
 * Pure coroutine coalescer backing [MediaStoreDeleteObserver]: debounces bursts of MediaStore
 * change events while allowing [triggerImmediate] (e.g. on `ON_RESUME`) to cancel any pending
 * wait and run right away.
 */
internal class MediaChangeCoalescer(
    private val scope: CoroutineScope,
    private val debounceMs: Long,
    private val onTrigger: () -> Unit,
) {
    private val lock = Any()
    private var pendingJob: Job? = null

    fun scheduleDebounced() {
        synchronized(lock) {
            pendingJob?.cancel()
            pendingJob = scope.launch {
                delay(debounceMs)
                onTrigger()
            }
        }
    }

    fun triggerImmediate() {
        synchronized(lock) {
            pendingJob?.cancel()
            pendingJob = null
        }
        onTrigger()
    }

    fun cancel() {
        synchronized(lock) {
            pendingJob?.cancel()
            pendingJob = null
        }
    }
}
