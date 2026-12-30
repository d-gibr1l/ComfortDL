package com.comfort.app.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.R
import java.io.File

/** A crash, kept for the next launch: the app's uncaught exceptions are written to a file (with
 * the app version, phone and Android version) before the process dies as it would have, and the
 * next time Comfort opens it shows them once, to copy or share. */
object CrashReport {
    private fun file(context: Context) = File(context.noBackupFilesDir, "last_crash.txt")
    private fun legacyFile(context: Context) = File(context.filesDir, "last_crash.txt")

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { file(app).writeText(DownloadLog.redact(describe(app, thread, error))) }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun describe(context: Context, thread: Thread, error: Throwable): String {
        val version = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()})"
        }.getOrDefault("?")
        return buildString {
            appendLine("Comfort $version · ${context.packageName}")
            appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(java.util.Date())} · thread ${thread.name}")
            appendLine()
            append(android.util.Log.getStackTraceString(error))
        }
    }

    /** The report left by the last crash, if there is one not yet seen. */
    fun pending(context: Context): String? {
        legacyFile(context).takeIf { it.isFile }?.delete()
        return file(context).takeIf { it.isFile }?.let { runCatching { DownloadLog.redact(it.readText()) }.getOrNull() }
    }

    fun clear(context: Context) {
        file(context).delete()
        legacyFile(context).delete()
    }
}

/** "Comfort closed unexpectedly", once after a crash: the report, with Copy, Share and Dismiss.
 * Any of them clears it. */
@Composable
fun CrashReportDialog() {
    val context = LocalContext.current
    var report by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context) {
        report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            CrashReport.pending(context)
        }
    }
    val text = report ?: return
    fun done() {
        CrashReport.clear(context)
        report = null
    }
    com.comfort.app.theme.SoftActionDialog(
        onDismissRequest = ::done,
        title = stringResource(R.string.crash_title),
        icon = Icons.Outlined.Warning,
        accentColor = MaterialTheme.colorScheme.error,
        maxWidth = 360.dp,
        extraActions = { close ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = { close(::done) },
                    modifier = Modifier.weight(1f),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                ) {
                    Text(
                        stringResource(R.string.dismiss),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                FilledTonalButton(
                    onClick = {
                        close {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.crash_title), text))
                            done()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                ) {
                    Text(
                        stringResource(R.string.copy),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = {
                        close {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                            runCatching { context.startActivity(Intent.createChooser(send, null)) }
                            done()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                ) {
                    Text(
                        stringResource(R.string.share),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        },
    ) {
        Column {
            Text(
                stringResource(R.string.crash_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = com.comfort.app.theme.ContinuousRoundedRectShape(16.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
            ) {
                Text(
                    text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                )
            }
        }
    }
}
