package com.shawnrodis.photocraftexpress.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostics log: a small rotating text log in app-private storage
 * (files/diagnostics/), on by default, toggleable from the About
 * dialog, where it can also be copied or shared for a bug report.
 *
 * It records startup (app version, device, Android version), update
 * check / download / install results, image open / save / export
 * results (file names and sizes only — never image contents), and
 * uncaught-exception crashes. Nothing leaves the device unless the
 * user copies or shares the log themselves.
 */
object Diagnostics {

    private const val PREFS = "photocraft_express"
    private const val KEY_ENABLED = "diagnostics_logging_enabled"
    private const val LOG_DIR = "diagnostics"
    private const val LOG_NAME = "photocraft-express.log"
    private const val LOG_BACKUP_NAME = "photocraft-express.log.1"

    /** Rotate once the current file would pass ~1 MB. */
    const val MAX_LOG_BYTES = 1024L * 1024L

    /** Clipboard copies carry the most recent part of the log. */
    private const val MAX_COPY_CHARS = 200_000

    private val lock = Any()

    // File writes run on one background thread so logging (including
    // the startup line) never does disk I/O on the main thread.
    // Crash lines stay synchronous: the process is about to die.
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "diagnostics-writer").apply { isDaemon = true }
    }
    private var appContext: Context? = null
    private var enabled = true
    private var crashHandlerInstalled = false

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, value).apply()
        synchronized(lock) {
            appContext = context.applicationContext
            enabled = value
        }
        if (value) log("diagnostics", "logging enabled")
    }

    /**
     * Call once from MainActivity.onCreate, before anything else can
     * fail: remembers the context, installs the crash handler, and
     * writes the startup line.
     */
    fun init(context: Context, versionName: String, versionCode: Int) {
        synchronized(lock) {
            appContext = context.applicationContext
            enabled = isEnabled(context)
        }
        installCrashHandler()
        log(
            "startup",
            "PhotoCraft Express $versionName ($versionCode) on " +
                "${Build.MANUFACTURER} ${Build.MODEL}, " +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        )
    }

    fun log(tag: String, message: String) {
        append("I", tag, message, null)
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        append("E", tag, message, throwable)
    }

    private fun append(level: String, tag: String, message: String, throwable: Throwable?) {
        if (level == "E" && tag == "crash") {
            appendNow(level, tag, message, throwable)
            return
        }
        try {
            writer.execute { appendNow(level, tag, message, throwable) }
        } catch (e: Exception) {
            // Logging must never take the app down with it.
        }
    }

    private fun appendNow(level: String, tag: String, message: String, throwable: Throwable?) {
        val context: Context
        synchronized(lock) {
            if (!enabled) return
            context = appContext ?: return
        }
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val line = StringBuilder()
                .append(stamp).append(' ').append(level).append('/').append(tag)
                .append(": ").append(message).append('\n')
            if (throwable != null) {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                line.append(sw.toString())
                if (!line.endsWith("\n")) line.append('\n')
            }
            val bytes = line.toString().toByteArray(Charsets.UTF_8)
            synchronized(lock) {
                if (!enabled) return
                val dir = File(context.filesDir, LOG_DIR).apply { mkdirs() }
                val file = File(dir, LOG_NAME)
                if (shouldRotate(if (file.isFile) file.length() else 0L, bytes.size.toLong())) {
                    val backup = File(dir, LOG_BACKUP_NAME)
                    if (backup.exists()) backup.delete()
                    file.renameTo(backup)
                }
                FileOutputStream(file, true).use { it.write(bytes) }
            }
        } catch (e: Exception) {
            // Logging must never take the app down with it.
        }
    }

    /** Pure rotation rule: rotate before a write passes the cap. */
    fun shouldRotate(currentBytes: Long, incomingBytes: Long, maxBytes: Long = MAX_LOG_BYTES): Boolean =
        currentBytes > 0 && currentBytes + incomingBytes > maxBytes

    /** The most recent [maxChars] of [text], cut at a line boundary. */
    fun tail(text: String, maxChars: Int = MAX_COPY_CHARS): String {
        if (text.length <= maxChars) return text
        val cut = text.substring(text.length - maxChars)
        val firstNewline = cut.indexOf('\n')
        return if (firstNewline in 0 until cut.length - 1) {
            "…(earlier log lines trimmed)…\n" + cut.substring(firstNewline + 1)
        } else {
            cut
        }
    }

    /** Whole log, oldest (rotated backup) first. Empty if none yet. */
    fun readLog(context: Context): String {
        // Flush queued writes first so a copy/share right after an
        // event includes that event's line.
        try {
            writer.submit { }.get(2, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Exception) { }
        return synchronized(lock) {
            val dir = File(context.filesDir, LOG_DIR)
            val parts = listOf(File(dir, LOG_BACKUP_NAME), File(dir, LOG_NAME))
                .filter { it.isFile }
                .mapNotNull {
                    try { it.readText(Charsets.UTF_8) } catch (e: Exception) { null }
                }
            parts.joinToString("")
        }
    }

    /** Copies the recent log to the clipboard. False if there is none. */
    fun copyLog(context: Context): Boolean {
        val text = readLog(context)
        if (text.isBlank()) return false
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("PhotoCraft Express log", tail(text)))
        log("diagnostics", "log copied to clipboard")
        return true
    }

    /** Shares the whole log as a text file. False if there is none. */
    fun shareLog(context: Context): Boolean {
        val text = readLog(context)
        if (text.isBlank()) return false
        return try {
            val dir = File(context.cacheDir, LOG_DIR).apply { mkdirs() }
            val file = File(dir, LOG_NAME)
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "PhotoCraft Express log")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share log"))
            log("diagnostics", "log shared")
            true
        } catch (e: Exception) {
            error("diagnostics", "sharing the log failed", e)
            false
        }
    }

    /** Display name for a content Uri (file names only, for the log). */
    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        } catch (e: Exception) {
            // Fall through to the path segment.
        }
        return uri.lastPathSegment ?: "unknown"
    }

    /** True (once) if the previous process died on an uncaught crash. */
    fun consumeCrashMarker(context: Context): Boolean = try {
        val marker = java.io.File(
            context.applicationContext.filesDir, "update-crash.marker")
        val existed = marker.isFile
        if (existed) marker.delete()
        existed
    } catch (e: Exception) {
        false
    }

    private fun installCrashHandler() {
        synchronized(lock) {
            if (crashHandlerInstalled) return
            crashHandlerInstalled = true
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // Crash marker for the updater's first-launch watch:
            // the next launch tells a crash-looping new build
            // apart from a quick close. Only a real crash counts.
            try {
                appContext?.let {
                    java.io.File(it.filesDir, "update-crash.marker")
                        .writeText("crash")
                }
            } catch (e: Exception) { /* never mask the crash */ }
            // Synchronous append: the line is on disk before the
            // process goes away. Then hand off to the handler that
            // was there before (the system's crash dialog / death).
            error("crash", "uncaught exception on thread ${thread.name}", throwable)
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                System.exit(10)
            }
        }
    }
}

/**
 * About-dialog diagnostics controls: the enable toggle (default on)
 * plus Copy log / Share log. Shared by the Home and Editor About
 * dialogs so both behave the same.
 */
@Composable
fun DiagnosticsSection() {
    val context = LocalContext.current
    var loggingEnabled by remember { mutableStateOf(Diagnostics.isEnabled(context)) }
    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Diagnostics logging",
                fontSize = 14.sp,
                color = Color.White,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = loggingEnabled,
                onCheckedChange = { value ->
                    loggingEnabled = value
                    Diagnostics.setEnabled(context, value)
                }
            )
        }
        Text(
            "Keeps a small local log (startup, updates, opens, saves, " +
                "exports, crashes) to help with bug reports. File names " +
                "only — no photos, and nothing is sent anywhere unless " +
                "you copy or share it.",
            fontSize = 12.sp,
            color = Color(0xFF9E9E9E)
        )
        Spacer(Modifier.height(8.dp))
        Text(
            UpdateChecker.statusLine(context, com.shawnrodis.photocraftexpress.BuildConfig.VERSION_NAME),
            fontSize = 12.sp,
            color = Color(0xFF9E9E9E)
        )
        val rollback = UpdateChecker.rollbackVersion(context)
        if (rollback != null) {
            if (UpdateChecker.canRollback(context)) {
                TextButton(onClick = {
                    if (!UpdateChecker.installRollback(context)) {
                        Toast.makeText(
                            context,
                            "Allow installing unknown apps, then try again.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }) { Text("Roll back to previous $rollback build", maxLines = 1, softWrap = false) }
            } else {
                Text(
                    "Previous build $rollback is saved, but Android does " +
                        "not allow installing an older version over this " +
                        "one, so it can only be restored by uninstalling first.",
                    fontSize = 12.sp,
                    color = Color(0xFF9E9E9E)
                )
            }
        }
        Row {
            TextButton(onClick = {
                Toast.makeText(
                    context,
                    if (Diagnostics.copyLog(context)) "Log copied." else "No log yet.",
                    Toast.LENGTH_SHORT
                ).show()
            }) { Text("Copy log", maxLines = 1, softWrap = false) }
            Spacer(Modifier.size(8.dp))
            TextButton(onClick = {
                if (!Diagnostics.shareLog(context)) {
                    Toast.makeText(context, "No log yet.", Toast.LENGTH_SHORT).show()
                }
            }) { Text("Share log", maxLines = 1, softWrap = false) }
        }
    }
}
