package com.comfort.app.theme

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

/** The app's colours outside any sheet: a sheet opened from inside another isn't lifted twice. */
private val LocalSheetBaseScheme = compositionLocalOf<ColorScheme?> { null }

/**
 * Every bottom sheet in the app. In dark mode a sheet's default colour (surfaceContainerLow) is
 * the page's own near-black (#0A0A0A on pure black), so it hardly stood out from the screen behind
 * it. Here it's drawn a clear step up (surfaceContainerHighest), and the greys inside move up with
 * it: cards, chips and menus keep their contrast on the lighter sheet. Light mode is unchanged and
 * keeps [containerColor].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    /** The page's own black in dark mode, not the step up: the download sheets (a link's preview,
     * its picker and their panels), as the share screen's picker always was. */
    black: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val base = LocalSheetBaseScheme.current ?: MaterialTheme.colorScheme
    val dark = base.background.luminance() < 0.5f
    if (!dark) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            shape = shape,
            containerColor = containerColor,
            dragHandle = dragHandle,
            contentWindowInsets = contentWindowInsets,
            content = content,
        )
        return
    }
    if (black) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            shape = shape,
            containerColor = base.surface,
            contentColor = base.onSurface,
            dragHandle = dragHandle,
            contentWindowInsets = contentWindowInsets,
        ) {
            CompositionLocalProvider(LocalSheetBaseScheme provides base) {
                MaterialTheme(colorScheme = base) { content() }
            }
        }
        return
    }
    val raised = remember(base) { raisedForSheet(base) }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = raised.surfaceContainerLow,
        contentColor = raised.onSurface,
        dragHandle = dragHandle,
        contentWindowInsets = contentWindowInsets,
    ) {
        CompositionLocalProvider(LocalSheetBaseScheme provides base) {
            MaterialTheme(colorScheme = raised) { content() }
        }
    }
}

/** [base] for a sheet's inside: the sheet colour is surfaceContainerHigh (rich dark charcoal —
 * clearly elevated above pure black without looking washed-out grey), and every container steps
 * subtly above it so cards, chips, and menus keep clean contrast. */
internal fun raisedForSheet(base: ColorScheme): ColorScheme {
    val sheet = base.surfaceContainerHigh
    fun up(alpha: Float) = base.onSurface.copy(alpha = alpha).compositeOver(sheet)
    return base.copy(
        surface = sheet,
        surfaceContainerLowest = sheet,
        surfaceContainerLow = sheet,
        surfaceContainer = up(0.06f),
        surfaceContainerHigh = up(0.08f),
        surfaceContainerHighest = up(0.13f),
        surfaceVariant = up(0.13f),
        surfaceBright = up(0.17f),
    )
}
