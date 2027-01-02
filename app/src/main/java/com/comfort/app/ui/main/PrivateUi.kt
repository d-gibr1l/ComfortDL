package com.comfort.app.ui.main

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import com.comfort.app.ui.icons.outlined.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.R
import com.comfort.app.data.PrivateVault
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.HeaderFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Moves downloads into private, or (private = false) back out, as the Library's selection bar, a
 * download's ⋮ menu and the viewer's do: into private only with a screen lock, and after the
 * one-time note (PrivateWarningDialog); then a toast of how it went.
 */
@Composable
internal fun rememberMovePrivate(viewModel: com.comfort.app.viewmodel.DownloadsViewModel): (Set<String>, Boolean) -> Unit {
    val context = LocalContext.current
    var afterWarning by remember { mutableStateOf<Set<String>?>(null) }
    var pendingConsent by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        PrivateVault.authenticating = false
        val cb = pendingConsent
        pendingConsent = null
        cb?.invoke(result.resultCode == Activity.RESULT_OK)
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            pendingConsent?.let { cb ->
                pendingConsent = null
                PrivateVault.authenticating = false
                cb(false)
            }
        }
    }
    val requestConsent: (List<android.net.Uri>, (Boolean) -> Unit) -> Unit = remember(context, deleteConsent) {
        { uris, onResult ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) {
                onResult(false)
            } else {
                val request = runCatching {
                    android.provider.MediaStore.createDeleteRequest(context.contentResolver, uris)
                }.getOrNull()
                if (request == null) {
                    onResult(false)
                } else {
                    pendingConsent?.invoke(false)
                    pendingConsent = onResult
                    PrivateVault.authenticating = true
                    runCatching {
                        deleteConsent.launch(
                            androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build(),
                        )
                    }.onFailure {
                        PrivateVault.authenticating = false
                        pendingConsent = null
                        onResult(false)
                    }
                }
            }
        }
    }
    val move: (Set<String>, Boolean) -> Unit = androidx.compose.runtime.remember(viewModel, requestConsent) {
        { ids, private ->
            viewModel.setPrivate(ids, private, onNeedConsent = if (private) requestConsent else null) { outcome ->
                val text = when {
                    outcome.moved > 0 && outcome.skipped > 0 -> context.resources.getQuantityString(
                        if (private) R.plurals.moved_to_private_some_skipped else R.plurals.unhidden_some_skipped,
                        outcome.moved, outcome.moved, outcome.skipped,
                    )
                    outcome.moved > 0 -> context.resources.getQuantityString(
                        if (private) R.plurals.moved_to_private else R.plurals.unhidden, outcome.moved, outcome.moved,
                    )
                    outcome.cancelled -> null
                    else -> context.getString(if (private) R.string.couldnt_move_to_private else R.string.couldnt_unhide)
                }
                // The app's: the screen may be gone by now (a move goes on after it).
                if (text != null) Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()
            }
        }
    }
    afterWarning?.let { ids ->
        PrivateWarningDialog(
            onConfirm = {
                afterWarning = null
                PrivateVault.setWarned(context)
                move(ids, true)
            },
            onDismiss = { afterWarning = null },
        )
    }
    return { ids, private ->
        when {
            !private -> move(ids, false)
            // Nothing to keep them behind without a screen lock.
            !PrivateVault.canLock(context) -> Toast.makeText(context, context.getString(R.string.private_needs_screen_lock), Toast.LENGTH_LONG).show()
            !PrivateVault.warned(context) -> afterWarning = ids
            else -> move(ids, true)
        }
    }
}

/** Non-blocking floating progress pill shown while moving downloads to or from Private. */
@Composable
internal fun PrivateMoveProgressBanner(
    progress: com.comfort.app.data.PrivateMoves.Progress?,
    modifier: Modifier = Modifier,
) {
    // Keep the last non-null snapshot while fading out so text doesn't vanish mid-exit.
    var lastShown by remember { mutableStateOf(progress) }
    if (progress != null) lastShown = progress
    androidx.compose.animation.AnimatedVisibility(
        visible = progress != null,
        enter = androidx.compose.animation.fadeIn(tween(180)) +
            androidx.compose.animation.slideInVertically(tween(220)) { it / 2 },
        exit = androidx.compose.animation.fadeOut(tween(160)) +
            androidx.compose.animation.slideOutVertically(tween(180)) { it / 2 },
        modifier = modifier,
    ) {
        val current = lastShown ?: return@AnimatedVisibility
        val label = when {
            current.toPrivate && current.totalItems > 1 ->
                stringResource(R.string.moving_to_private_progress, current.completedItems.coerceAtMost(current.totalItems), current.totalItems)
            current.toPrivate ->
                stringResource(R.string.moving_to_private)
            current.totalItems > 1 ->
                stringResource(R.string.unhiding_from_private_progress, current.completedItems.coerceAtMost(current.totalItems), current.totalItems)
            else ->
                stringResource(R.string.unhiding_from_private)
        }
        val fraction = current.fraction
        val smoothFraction by androidx.compose.animation.core.animateFloatAsState(
            targetValue = fraction ?: 0f,
            animationSpec = tween(120),
            label = "privateMoveFraction",
        )
        val containerColor = MaterialTheme.colorScheme.inverseSurface
        val contentColor = MaterialTheme.colorScheme.inverseOnSurface
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            shape = com.comfort.app.theme.ContinuousRoundedRectShape(20.dp),
            color = containerColor,
            contentColor = contentColor,
            shadowElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(contentColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (current.toPrivate) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = HeaderFontFamily),
                        fontWeight = FontWeight.Medium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    current.percent?.let { pct ->
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "$pct%",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = HeaderFontFamily,
                                fontFeatureSettings = "tnum",
                            ),
                            color = contentColor,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (fraction != null) {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { smoothFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = contentColor,
                        trackColor = contentColor.copy(alpha = 0.22f),
                        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                        drawStopIndicator = {},
                    )
                } else {
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = contentColor,
                        trackColor = contentColor.copy(alpha = 0.22f),
                        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/** Said once, before the first private download: where they're kept, and what removes them. */
@Composable
internal fun PrivateWarningDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    com.comfort.app.theme.SoftActionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.private_warning_title),
        icon = Icons.Outlined.Lock,
        dismissLabel = stringResource(R.string.action_cancel),
        confirmLabel = stringResource(R.string.private_warning_ok),
        onConfirm = onConfirm,
    ) {
        Text(
            stringResource(R.string.private_warning_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private class PendingUnlock { var onDone: (() -> Unit)? = null }

/**
 * Asks for the phone's own lock (fingerprint, face, or the screen-lock PIN, pattern or password)
 * and unlocks private downloads (PrivateVault) once it's given; then [onDone] runs. Android 10+
 * shows its biometric prompt with the screen lock as the other way in; older versions the
 * screen-lock confirmation. Without a screen lock it says one is needed.
 */
@Composable
internal fun rememberPrivateUnlock(): (onDone: () -> Unit) -> Unit {
    val context = LocalContext.current
    val pending = remember { PendingUnlock() }
    var activeSignal by remember { mutableStateOf<CancellationSignal?>(null) }
    var showCustomPinSheet by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            activeSignal?.let { signal ->
                signal.cancel()
                PrivateVault.authenticating = false
            }
            activeSignal = null
            pending.onDone = null
        }
    }
    val keyguardLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        PrivateVault.authenticating = false
        if (result.resultCode == Activity.RESULT_OK) {
            PrivateVault.unlock()
            pending.onDone?.invoke()
        }
        pending.onDone = null
    }
    if (showCustomPinSheet) {
        PrivatePinSheet(
            title = stringResource(R.string.private_pin_enter_title),
            subtitle = stringResource(R.string.private_pin_enter_subtitle),
            onSubmit = { pin ->
                val ok = withContext(Dispatchers.Default) { PrivateVault.verifyCustomPin(context, pin) }
                if (ok) {
                    showCustomPinSheet = false
                    PrivateVault.unlock()
                    val callback = pending.onDone
                    pending.onDone = null
                    callback?.invoke()
                    null
                } else {
                    formatPinError(context)
                }
            },
            onDismiss = {
                showCustomPinSheet = false
                pending.onDone = null
            },
        )
    }
    return remember(context) {
        { onDone ->
            when {
                PrivateVault.unlocked.value -> onDone()
                PrivateVault.hasCustomPin(context) -> {
                    pending.onDone = onDone
                    showCustomPinSheet = true
                }
                !PrivateVault.canLock(context) ->
                    Toast.makeText(context, context.getString(R.string.private_needs_screen_lock), Toast.LENGTH_LONG).show()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && run {
                    activeSignal?.cancel()
                    val signal = CancellationSignal()
                    activeSignal = signal
                    val started = biometricUnlock(context, signal) {
                        if (activeSignal === signal) activeSignal = null
                        onDone()
                    }
                    if (!started && activeSignal === signal) activeSignal = null
                    started
                } -> Unit
                else -> {
                    val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                    @Suppress("DEPRECATION")
                    val intent = keyguard.createConfirmDeviceCredentialIntent(context.getString(R.string.private_unlock_title), null)
                    if (intent == null) {
                        // Fail closed rather than unlocking without authentication.
                        Toast.makeText(context, context.getString(R.string.private_needs_screen_lock), Toast.LENGTH_LONG).show()
                    } else {
                        pending.onDone = onDone
                        PrivateVault.authenticating = true
                        keyguardLauncher.launch(intent)
                    }
                }
            }
        }
    }
}

internal fun formatPinError(context: Context): String {
    val remainingMs = PrivateVault.pinLockoutRemainingMs(context)
    if (remainingMs > 0L) {
        val seconds = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        return context.getString(R.string.private_pin_locked_out, seconds)
    }
    return context.getString(R.string.private_pin_incorrect)
}

/** Built-in 4–8 digit PIN pad sheet for unlocking Private or setting/changing/removing the custom
 * PIN. [onSubmit] returns an error message string to shake and clear, or `null` on success. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PrivatePinSheet(
    title: String,
    subtitle: String? = null,
    onSubmit: suspend (String) -> String?,
    onDismiss: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var pin by remember(title) { mutableStateOf("") }
    var errorText by remember(title) { mutableStateOf<String?>(null) }
    var verifying by remember(title) { mutableStateOf(false) }
    val shakeX = remember { Animatable(0f) }

    fun triggerError(message: String) {
        errorText = message
        pin = ""
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        scope.launch {
            for (dx in listOf(-18f, 18f, -12f, 12f, -6f, 6f, 0f)) {
                shakeX.animateTo(dx, tween(35))
            }
        }
    }

    fun submit() {
        if (verifying || pin.length < PrivateVault.MIN_PIN_LENGTH) return
        val entered = pin
        verifying = true
        scope.launch {
            val err = try {
                onSubmit(entered)
            } finally {
                verifying = false
            }
            if (err != null) {
                triggerError(err)
            } else {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            }
        }
    }

    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        contentWindowInsets = { WindowInsets(0) },
    ) {
        val sheetView = androidx.compose.ui.platform.LocalView.current
        DisposableEffect(sheetView) {
            val win = (sheetView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            win?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { win?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily),
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            val statusText = errorText ?: subtitle
            if (!statusText.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (errorText != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(20.dp))
            // Dots: always at least 4 slots, growing up to 8 as the user enters a longer PIN.
            val slots = maxOf(PrivateVault.MIN_PIN_LENGTH, pin.length)
            Row(
                modifier = Modifier.offset { IntOffset(shakeX.value.roundToInt(), 0) },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(slots) { idx ->
                    val filled = idx < pin.length
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(
                                if (filled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            )
                            .border(
                                width = 1.5.dp,
                                color = if (errorText != null) MaterialTheme.colorScheme.error
                                else if (filled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape,
                            ),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        row.forEach { digit ->
                            PinKeyButton(
                                enabled = !verifying && pin.length < PrivateVault.MAX_PIN_LENGTH,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    errorText = null
                                    pin += digit
                                },
                            ) {
                                Text(
                                    text = digit,
                                    fontSize = 24.sp,
                                    fontFamily = HeaderFontFamily,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    PinKeyButton(
                        enabled = !verifying && pin.isNotEmpty(),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            errorText = null
                            pin = pin.dropLast(1)
                        },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    PinKeyButton(
                        enabled = !verifying && pin.length < PrivateVault.MAX_PIN_LENGTH,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            errorText = null
                            pin += "0"
                        },
                    ) {
                        Text(
                            text = "0",
                            fontSize = 24.sp,
                            fontFamily = HeaderFontFamily,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    val canSubmit = !verifying && pin.length >= PrivateVault.MIN_PIN_LENGTH
                    PinKeyButton(
                        enabled = canSubmit,
                        containerColor = if (canSubmit) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = if (canSubmit) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        onClick = ::submit,
                    ) {
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription = stringResource(R.string.private_pin_confirm_action),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PinKeyButton(
    enabled: Boolean,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = containerColor,
        contentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
        modifier = Modifier.size(68.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
/** False when the prompt couldn't be shown: the screen-lock confirmation is used instead. */
private fun biometricUnlock(context: Context, signal: CancellationSignal, onDone: () -> Unit): Boolean {
    val builder = android.hardware.biometrics.BiometricPrompt.Builder(context)
        .setTitle(context.getString(R.string.private_unlock_title))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        builder.setAllowedAuthenticators(
            android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL,
        )
    } else {
        @Suppress("DEPRECATION")
        builder.setDeviceCredentialAllowed(true)
    }
    PrivateVault.authenticating = true
    return runCatching { builder.build().authenticate(
        signal,
        context.mainExecutor,
        object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                PrivateVault.authenticating = false
                if (signal.isCanceled) return
                PrivateVault.unlock()
                onDone()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                PrivateVault.authenticating = false
            }
        },
    ) }.onFailure {
        PrivateVault.authenticating = false
        android.util.Log.w("PrivateUi", "biometric prompt unavailable", it)
    }.isSuccess
}
