package com.comfort.app.theme

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalMaterial3Api::class)
class AppBottomSheetBounceTest {

    @Test
    fun isOpeningBounceActive_trueOnlyWhileHiddenToExpanded() {
        assertTrue(isOpeningBounceActive(SheetValue.Hidden, SheetValue.Expanded))
        assertFalse(isOpeningBounceActive(SheetValue.Expanded, SheetValue.Expanded))
        assertFalse(isOpeningBounceActive(SheetValue.Expanded, SheetValue.Hidden))
        assertFalse(isOpeningBounceActive(SheetValue.Hidden, SheetValue.Hidden))
    }

    @Test
    fun isBounceDragActive_staysActiveDuringOpenAndInProgressDragOrReturn() {
        assertTrue(
            isBounceDragActive(
                currentValue = SheetValue.Hidden,
                targetValue = SheetValue.Expanded,
                bounceDismissing = false,
                bounceOffsetPx = 0f,
                bounceAnimating = false,
            ),
        )
        assertTrue(
            isBounceDragActive(
                currentValue = SheetValue.Expanded,
                targetValue = SheetValue.Expanded,
                bounceDismissing = false,
                bounceOffsetPx = 12f,
                bounceAnimating = false,
            ),
        )
        assertTrue(
            isBounceDragActive(
                currentValue = SheetValue.Expanded,
                targetValue = SheetValue.Expanded,
                bounceDismissing = false,
                bounceOffsetPx = 0f,
                bounceAnimating = true,
            ),
        )
    }

    @Test
    fun isBounceDragActive_falseOnceSettledOrWhenDismissing() {
        assertFalse(
            isBounceDragActive(
                currentValue = SheetValue.Expanded,
                targetValue = SheetValue.Expanded,
                bounceDismissing = false,
                bounceOffsetPx = 0f,
                bounceAnimating = false,
            ),
        )
        assertFalse(
            isBounceDragActive(
                currentValue = SheetValue.Hidden,
                targetValue = SheetValue.Expanded,
                bounceDismissing = true,
                bounceOffsetPx = 80f,
                bounceAnimating = true,
            ),
        )
    }
}
