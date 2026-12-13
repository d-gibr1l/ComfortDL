package com.comfort.app.ui.main

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.comfort.app.R
import com.comfort.app.data.PrivateVault

/**
 * Moves downloads into private, or (private = false) back out, as the Library's selection bar, a
 * download's ⋮ menu and the viewer's do: into private only with a screen lock, and after the
 * one-time note (PrivateWarningDialog); then a toast of how it went.
 */
@Composable
internal fun rememberMovePrivate(viewModel: com.comfort.app.viewmodel.DownloadsViewModel): (Set<String>, Boolean) -> Unit {
    val context = LocalContext.current
    var afterWarning by remember { mutableStateOf<Set<String>?>(null) }
    val move: (Set<String>, Boolean) -> Unit = androidx.compose.runtime.remember(viewModel) {
        { ids, private ->
            viewModel.setPrivate(ids, private) { outcome ->
                val text = when {
                    outcome.moved > 0 && outcome.skipped > 0 -> context.resources.getQuantityString(
                        if (private) R.plurals.moved_to_private_some_skipped else R.plurals.unhidden_some_skipped,
                        outcome.moved, outcome.moved, outcome.skipped,
                    )
                    outcome.moved > 0 -> context.resources.getQuantityString(
                        if (private) R.plurals.moved_to_private else R.plurals.unhidden, outcome.moved, outcome.moved,
                    )
                    else -> context.getString(if (private) R.string.couldnt_move_to_private else R.string.couldnt_unhide)
                }
                // The app's: the screen may be gone by now (a move goes on after it).
                Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()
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

/** Said once, before the first private download: where they're kept, and what removes them. */
@Composable
internal fun PrivateWarningDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(stringResource(R.string.private_warning_title)) },
        text = { Text(stringResource(R.string.private_warning_message)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.private_warning_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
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
    val keyguardLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        PrivateVault.authenticating = false
        if (result.resultCode == Activity.RESULT_OK) {
            PrivateVault.unlock()
            pending.onDone?.invoke()
        }
        pending.onDone = null
    }
    return remember(context) {
        { onDone ->
            when {
                PrivateVault.unlocked.value -> onDone()
                !PrivateVault.canLock(context) ->
                    Toast.makeText(context, context.getString(R.string.private_needs_screen_lock), Toast.LENGTH_LONG).show()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && biometricUnlock(context, onDone) -> Unit
                else -> {
                    val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                    @Suppress("DEPRECATION")
                    val intent = keyguard.createConfirmDeviceCredentialIntent(context.getString(R.string.private_unlock_title), null)
                    if (intent == null) {
                        PrivateVault.unlock(); onDone()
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

@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
/** False when the prompt couldn't be shown: the screen-lock confirmation is used instead. */
private fun biometricUnlock(context: Context, onDone: () -> Unit): Boolean {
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
        CancellationSignal(),
        context.mainExecutor,
        object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                PrivateVault.authenticating = false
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
