package com.comfort.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Swipe gestures that can be turned off (Settings › Look & feel › Gestures), and the navigation
 * bar's Queue tab, as flows so the screens already open follow a change at once:
 * - [swipeToRemove]: a Library card swiped sideways is removed (its ⋮ menu's Remove stays);
 * - [swipeBetweenPages]: swiping sideways moves between Home, Library and Settings, and between the
 *   Queue's tabs (the nav bar and the tabs stay);
 * - [queueInNavBar]: the Queue as a tab of its own in the navigation bar (Look & feel ›
 *   Navigation bar), between Library and Settings. Off, it opens from the Library tab.
 */
object GestureSettings {
    private const val PREFS = "gesture_settings"
    private const val KEY_SWIPE_TO_REMOVE = "swipe_to_remove"
    private const val KEY_SWIPE_BETWEEN_PAGES = "swipe_between_pages"
    private const val KEY_QUEUE_IN_NAV_BAR = "queue_in_nav_bar"
    private const val KEY_QUEUE_SWIPE_PAGES = "queue_swipe_pages"

    private val _swipeToRemove = MutableStateFlow(false)
    val swipeToRemove: StateFlow<Boolean> = _swipeToRemove.asStateFlow()
    private val _swipeBetweenPages = MutableStateFlow(true)
    val swipeBetweenPages: StateFlow<Boolean> = _swipeBetweenPages.asStateFlow()
    private val _queueInNavBar = MutableStateFlow(false)
    val queueInNavBar: StateFlow<Boolean> = _queueInNavBar.asStateFlow()
    // When the Queue is in the navigation bar: false (default) = swiping sideways moves between
    // the Queue's tabs; true = swiping moves between app pages (Home <-> Library <-> Queue <-> Settings).
    private val _queueSwipePages = MutableStateFlow(false)
    val queueSwipePages: StateFlow<Boolean> = _queueSwipePages.asStateFlow()

    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _swipeToRemove.value = p.getBoolean(KEY_SWIPE_TO_REMOVE, false)
        _swipeBetweenPages.value = p.getBoolean(KEY_SWIPE_BETWEEN_PAGES, true)
        _queueInNavBar.value = p.getBoolean(KEY_QUEUE_IN_NAV_BAR, false)
        _queueSwipePages.value = p.getBoolean(KEY_QUEUE_SWIPE_PAGES, false)
        loaded = true
    }

    fun setSwipeToRemove(context: Context, on: Boolean) {
        _swipeToRemove.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SWIPE_TO_REMOVE, on).apply()
    }

    fun setSwipeBetweenPages(context: Context, on: Boolean) {
        _swipeBetweenPages.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SWIPE_BETWEEN_PAGES, on).apply()
    }

    fun setQueueInNavBar(context: Context, on: Boolean) {
        _queueInNavBar.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_QUEUE_IN_NAV_BAR, on).apply()
    }

    fun setQueueSwipePages(context: Context, on: Boolean) {
        _queueSwipePages.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_QUEUE_SWIPE_PAGES, on).apply()
    }
}
