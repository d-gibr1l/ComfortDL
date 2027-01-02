package com.comfort.app.ui.viewer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.ui.PlayerView
import com.comfort.app.R

/**
 * Comfort: up to two video player views built ahead, while the app has nothing else to do, for the
 * next video opened (and an adjacent video once settled). Built as the video opened (inflated from
 * viewer_player_view.xml), it held the main thread ~65–70 ms on a mid-range phone, in the middle
 * of the viewer's growth out of its card.
 *
 * Only for the activity that built them (the views keep its context), and dropped when that ends.
 */
internal object PlayerViewPool {
    private const val MAX_SPARES = 2
    private val spares = ArrayDeque<PlayerView>(MAX_SPARES)
    private var pending = false
    private var observed: java.lang.ref.WeakReference<LifecycleOwner>? = null
    private var observedContext: java.lang.ref.WeakReference<Context>? = null
    private val main = Handler(Looper.getMainLooper())
    private var pendingRunnable: Runnable? = null

    /** A spare view, if one was built for [context]; otherwise a new one. Schedules an idle refill
     * when a spare is taken so back-to-back video opens stay inflation-free. */
    fun take(context: Context): PlayerView {
        var view: PlayerView? = null
        while (spares.isNotEmpty() && view == null) {
            val candidate = spares.removeFirst()
            if (candidate.context === context && candidate.parent == null) view = candidate
        }
        val owner = observed?.get()
        if (owner != null && spares.size < MAX_SPARES) {
            prepare(context, owner, delayMs = 450L)
        }
        android.util.Log.d("PlayerViewPool", if (view != null) "spare taken (${spares.size} left)" else "none spare: built")
        return view ?: inflate(context)
    }

    /**
     * Builds spare views for [context] (up to [MAX_SPARES], one per idle turn) after [delayMs],
     * at the first moment the main thread is idle then (between frames, not in one).
     */
    fun prepare(context: Context, owner: LifecycleOwner, delayMs: Long) {
        if (observedContext?.get() !== context) {
            pendingRunnable?.let { main.removeCallbacks(it) }
            pendingRunnable = null
            pending = false
            spares.clear()
            observedContext = java.lang.ref.WeakReference(context)
        }
        if (pending || spares.size >= MAX_SPARES) return
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) return
        val ownerRef = java.lang.ref.WeakReference(owner)
        val contextRef = java.lang.ref.WeakReference(context)
        pending = true
        val runnable = Runnable {
            pendingRunnable = null
            Looper.myQueue().addIdleHandler {
                pending = false
                val liveOwner = ownerRef.get()
                val liveCtx = contextRef.get()
                if (liveOwner != null && liveCtx != null &&
                    liveOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED) &&
                    observedContext?.get() === liveCtx &&
                    spares.size < MAX_SPARES
                ) {
                    spares.addLast(inflate(liveCtx))
                    if (observed?.get() !== liveOwner) {
                        observed = java.lang.ref.WeakReference(liveOwner)
                        liveOwner.lifecycle.addObserver(object : LifecycleEventObserver {
                            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                                if (event == Lifecycle.Event.ON_DESTROY) {
                                    pendingRunnable?.let { main.removeCallbacks(it) }
                                    pendingRunnable = null
                                    pending = false
                                    spares.clear()
                                    observed = null
                                    observedContext = null
                                    source.lifecycle.removeObserver(this)
                                }
                            }
                        })
                    }
                    if (spares.size < MAX_SPARES) {
                        prepare(liveCtx, liveOwner, delayMs = 300L)
                    }
                }
                false
            }
        }
        pendingRunnable = runnable
        main.postDelayed(runnable, delayMs)
    }

    private fun inflate(context: Context): PlayerView =
        LayoutInflater.from(context).inflate(R.layout.viewer_player_view, null) as PlayerView
}
