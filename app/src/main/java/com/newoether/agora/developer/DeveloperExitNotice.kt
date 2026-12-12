package com.newoether.agora.developer

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.newoether.agora.util.CrashReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class DeveloperExitReport(val timestamp: Long, val text: String)

@RequiresApi(30)
private fun systemExit(context: Context): DeveloperExitReport? {
    val manager = context.getSystemService(ActivityManager::class.java) ?: return null
    val exit = manager.getHistoricalProcessExitReasons(context.packageName, 0, 20)
        .filter { it.processName == context.packageName }
        .filter { it.reason in setOf(
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ) }.maxByOrNull { it.timestamp } ?: return null
    val reason = when (exit.reason) {
        ApplicationExitInfo.REASON_CRASH -> "JAVA_CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        else -> "UNKNOWN"
    }
    return DeveloperExitReport(exit.timestamp, buildString {
        appendLine("Android exit: $reason (${exit.reason})")
        appendLine("Signal/exit status: ${exit.status}")
        appendLine("RSS: ${exit.rss} KiB; PSS: ${exit.pss} KiB")
        appendLine("Timestamp: ${exit.timestamp}; Android API: ${Build.VERSION.SDK_INT}")
    })
}

private fun javaExit(context: Context): DeveloperExitReport? {
    val pending = CrashReporter.pendingReport(context) ?: return null
    val json = JSONObject(pending)
    val ts = json.optLong("ts")
    if (ts <= 0) return null
    // Keep exception types and stack frames only. Omit messages, breadcrumbs, prompts and credentials.
    val type = Regex("^(?:Caused by: |Suppressed: )?([A-Za-z0-9_.$]+)(?::.*)?$")
    val frame = Regex("^at [A-Za-z0-9_.$<>]+\\([A-Za-z0-9_.$: -]+\\)$")
    val trace = json.optString("trace").lineSequence().map { it.trim() }.mapNotNull { line ->
        if (frame.matches(line)) line else type.matchEntire(line)?.groupValues?.get(1)
    }.take(100).joinToString("\n")
    return DeveloperExitReport(ts, "Java stack (messages omitted):\n$trace\nTimestamp: $ts")
}

private fun readExit(context: Context): DeveloperExitReport? {
    val os = if (Build.VERSION.SDK_INT >= 30) runCatching { systemExit(context) }.getOrNull() else null
    val java = runCatching { javaExit(context) }.getOrNull()
    val newest = listOfNotNull(os, java).maxByOrNull { it.timestamp } ?: return null
    val seen = context.getSharedPreferences("developer-exit-notice", Context.MODE_PRIVATE).getLong("seen", 0)
    if (newest.timestamp <= seen) return null
    val related = listOfNotNull(os, java).filter { kotlin.math.abs(it.timestamp - newest.timestamp) < 120000 }
    return newest.copy(text = related.joinToString("\n") { it.text })
}

/** Local, opt-in clipboard export. No network request or diagnostic-mode prerequisite. */
@Composable
internal fun DeveloperExitNotice() {
    val context = LocalContext.current
    if (context.packageName != "com.newoether.agora.development") return
    var report by remember { mutableStateOf<DeveloperExitReport?>(null) }
    LaunchedEffect(context) {
        report = withContext(Dispatchers.IO) { runCatching { readExit(context) }.getOrNull() }
    }
    val current = report ?: return
    val ru = context.resources.configuration.locales[0].language == "ru"
    fun dismiss() {
        context.getSharedPreferences("developer-exit-notice", Context.MODE_PRIVATE)
            .edit().putLong("seen", current.timestamp).apply()
        report = null
    }
    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text(if (ru) "Предыдущий сбой Agora" else "Previous Agora process exit") },
        text = {
            SelectionContainer {
                Text(current.text, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("Agora crash", current.text))
                    dismiss()
                }
            }) { Text(if (ru) "Копировать" else "Copy") }
        },
        dismissButton = {
            TextButton(onClick = { dismiss() }) { Text(if (ru) "Закрыть" else "Close") }
        },
    )
}
