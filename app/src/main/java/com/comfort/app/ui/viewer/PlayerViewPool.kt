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
 * Comfort: one video player view built ahead, while the app has nothing else to do, for the
 * next video opened. Built as the video opened (inflated from viewer_player_view.xml), it held
 * the main thread ~70 ms on a slow phone, in the middle of the viewer's growth out of its card.
 *
 * Only for the activity that built it (the view keeps its context), and dropped when that ends.
 */
internal object PlayerViewPool {
    private var spare: PlayerView? = null
    private var pending = false
    private var observed: java.lang.ref.WeakReference<LifecycleOwner>? = null
    private val main = Handler(Looper.getMainLooper())

    /** The spare view, if one was built for [context]; otherwise a new one. */
    fun take(context: Context): PlayerView {
        val view = spare?.takeIf { it.context === context && it.parent == null }
        spare = null
        android.util.Log.d("PlayerViewPool", if (view != null) "spare taken" else "none spare: built")
        return view ?: inflate(context)
    }

    /**
     * Builds a spare view for [context] after [delayMs], at the first moment the main thread is
     * idle then (between frames, not in one), unless there's one already.
     */
    fun prepare(context: Context, owner: LifecycleOwner, delayMs: Long) {
        if (pending || spare?.context === context) return
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) return
        pending = true
        main.postDelayed({
            Looper.myQueue().addIdleHandler {
                pending = false
                if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED) && spare?.context !== context) {
                    spare = inflate(context)
                    if (observed?.get() !== owner) {
                        observed = java.lang.ref.WeakReference(owner)
                        owner.lifecycle.addObserver(object : LifecycleEventObserver {
                            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                                if (event == Lifecycle.Event.ON_DESTROY) {
                                    spare = null
                                    observed = null
                                    source.lifecycle.removeObserver(this)
                                }
                            }
                        })
                    }
                }
                false
            }
        }, delayMs)
    }

    private fun inflate(context: Context): PlayerView =
        LayoutInflater.from(context).inflate(R.layout.viewer_player_view, null) as PlayerView
}
