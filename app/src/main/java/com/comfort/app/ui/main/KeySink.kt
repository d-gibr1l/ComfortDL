package com.comfort.app.ui.main

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent

/**
 * The volume keys for what's over everything (the photo and video viewer, the comic reader),
 * without that taking focus itself. Keys only reach what has focus, so the viewer used to take it;
 * when the viewer went, focus went with it, Compose gave it to a card in the Library, and the
 * Library scrolled that card fully into view: the grid moved up a row a moment after the viewer
 * shrank back into a card behind the navigation bar (reported). Here focus is taken by [Host],
 * which is never removed, and passed on to whichever [Keys] is newest.
 */
object KeySink {
    private val requester = FocusRequester()
    private val handlers = ArrayList<(KeyEvent) -> Boolean>()

    /** Once, under everything, for as long as the window's content is up. */
    @Composable
    fun Host() {
        Box(
            Modifier
                .focusRequester(requester)
                .focusable()
                .onPreviewKeyEvent { e -> handlers.lastOrNull()?.invoke(e) ?: false },
        )
    }

    /** Keys to [handler] while this is composed (true: the key is used up). */
    @Composable
    fun Keys(handler: (KeyEvent) -> Boolean) {
        val current by rememberUpdatedState(handler)
        DisposableEffect(Unit) {
            val h: (KeyEvent) -> Boolean = { current(it) }
            handlers += h
            runCatching { requester.requestFocus() }
            onDispose { handlers.remove(h) }
        }
    }
}
