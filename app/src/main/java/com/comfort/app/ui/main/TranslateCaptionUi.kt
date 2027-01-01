package com.comfort.app.ui.main

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.theme.ContinuousCapsuleShape
import com.comfort.app.ui.icons.outlined.Language
import com.comfort.app.util.PostTranslator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Shared state machine for on-demand and optional auto-translation of a single caption/title. */
@Stable
internal class CaptionTranslationState(
    private val text: String?,
    private val context: Context,
    private val scope: CoroutineScope,
    private val alreadyMsg: String,
    private val failedMsg: String,
) {
    var loading by mutableStateOf(false)
        private set
    var translated by mutableStateOf<String?>(null)
        private set
    var showing by mutableStateOf(false)
        private set
    var statusNote by mutableStateOf<String?>(null)
        private set

    internal suspend fun runAutoTranslate() {
        val clean = text?.trim().orEmpty()
        if (clean.isEmpty() || loading || translated != null) return
        loading = true
        try {
            val res = PostTranslator.translate(clean, context = context)
            if (res != null && !res.alreadyInTargetLanguage) {
                translated = res.translatedText
                showing = true
            }
        } finally {
            loading = false
        }
    }

    fun toggleOrTranslate() {
        val clean = text?.trim().orEmpty()
        if (clean.isEmpty() || loading) return
        if (translated != null) {
            showing = !showing
            return
        }
        loading = true
        statusNote = null
        scope.launch {
            try {
                val res = PostTranslator.translate(clean, context = context)
                when {
                    res == null -> statusNote = failedMsg
                    res.alreadyInTargetLanguage -> statusNote = alreadyMsg
                    else -> {
                        translated = res.translatedText
                        showing = true
                    }
                }
            } finally {
                loading = false
            }
        }
    }
}

@Composable
internal fun rememberCaptionTranslationState(
    text: String?,
    autoTranslate: Boolean = false,
): CaptionTranslationState {
    val clean = remember(text) { text?.trim()?.takeIf { it.isNotEmpty() } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val alreadyMsg = stringResource(R.string.already_in_your_language)
    val failedMsg = stringResource(R.string.translation_failed)
    val state = remember(clean, alreadyMsg, failedMsg) {
        CaptionTranslationState(clean, context, scope, alreadyMsg, failedMsg)
    }
    LaunchedEffect(state, autoTranslate) {
        if (autoTranslate) state.runAutoTranslate()
    }
    return state
}

@Composable
internal fun translationButtonLabel(state: CaptionTranslationState): String = when {
    state.loading -> stringResource(R.string.translating_post)
    state.translated != null && state.showing -> stringResource(R.string.show_original)
    state.translated != null -> stringResource(R.string.show_translation)
    else -> stringResource(R.string.translate_post)
}

/**
 * Compact on-demand Translate pill used in media info sheets (ExifDetailsSheet, VideoDetailsSheet).
 * Translates [text] into the active app/device language via [PostTranslator] and displays the
 * translated caption in a selectable card right below, with a toggle to show/hide it.
 */
@Composable
fun TranslateCaptionButton(
    text: String,
    modifier: Modifier = Modifier,
) {
    val clean = remember(text) { text.trim() }
    if (clean.isEmpty()) return
    val state = rememberCaptionTranslationState(clean)

    Column(modifier = modifier.fillMaxWidth()) {
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = { state.toggleOrTranslate() },
                shape = ContinuousCapsuleShape,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(34.dp),
            ) {
                if (state.loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        Icons.Outlined.Language,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = translationButtonLabel(state),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            state.statusNote?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (state.showing && state.translated != null) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        text = state.translated.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}
