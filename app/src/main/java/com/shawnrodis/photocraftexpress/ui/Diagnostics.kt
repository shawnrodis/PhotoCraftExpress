package com.shawnrodis.photocraftexpress.ui

import android.Manifest
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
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
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Diagnostics log: a small rotating text log in app-private storage
 * (files/diagnostics/), on by default, toggleable from the About
 * dialog, where it can also be copied, shared, or sent as a
 * prefilled GitHub issue (reviewed/submitted by the user in the
 * browser; no token, nothing auto-submitted) for a bug report.
 *
 * It records startup (version/build, device, Android, display,
 * network, permission state), lifecycle, update check / download /
 * install results, image open / save / export results (dimensions,
 * format, sizes and timings only — never file names, paths, or
 * image contents), ML Kit outcomes, and uncaught-exception
 * crashes. A crash also writes a standalone report to the real
 * Downloads folder (MediaStore on API 29+, legacy public Downloads
 * on API 26-28 when the storage permission is granted, otherwise
 * the app-specific external Downloads folder) — only while logging
 * is on; off means no log lines and no crash file. Messages are
 * sanitised as a backstop (whole URLs and paths dropped, secrets
 * and email addresses redacted). Nothing leaves the device unless
 * the user copies or shares the log themselves.
 */

// Precompiled once: diagSanitize runs on every log line (and on
// every line of a crash report tail), so recompiling these per
// call was pure overhead. Patterns unchanged.
private val DIAG_URL_RE = Regex("""https?://[^\s'")]+""")
private val DIAG_CONTENT_URI_RE = Regex("""content://[^\s'")]+""")
private val DIAG_PATH_RE = Regex("""(?<![\w.])/(?:storage|data|sdcard|mnt|home|Users)/[^\s'")]*""")
private val DIAG_EMAIL_RE = Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")
private val DIAG_FILE_RE = Regex("""\b[\w.-]+\.(?:jpe?g|png|heic|heif|webp|gif|pdf|mp4|mov)\b""", RegexOption.IGNORE_CASE)
private val DIAG_SECRET_RE = Regex("""\b(token|api[-_ ]?key|password|secret|authorization|auth)\b\s*[:=]\s*\S+""", RegexOption.IGNORE_CASE)
private val DIAG_BEARER_RE = Regex("""\bBearer\s+\S+""", RegexOption.IGNORE_CASE)
private val DIAG_WHITESPACE_RE = Regex("""\s+""")

/** Backstop sanitiser for every log line and crash report. */
fun diagSanitize(msg: String?): String {
    var out = msg ?: ""
    out = DIAG_URL_RE.replace(out, "[url]")
    out = DIAG_CONTENT_URI_RE.replace(out, "[content-uri]")
    out = DIAG_PATH_RE.replace(out, "[path]")
    out = DIAG_EMAIL_RE.replace(out, "[email]")
    out = DIAG_FILE_RE.replace(out, "[file]")
    out = DIAG_SECRET_RE.replace(out, "$1=[redacted]")
    out = DIAG_BEARER_RE.replace(out, "Bearer [redacted]")
    out = out.replace(DIAG_WHITESPACE_RE, " ").trim()
    if (out.length > 500) out = out.substring(0, 500) + "…"
    return out
}

/** Crash report file name: unique per crash, never overwrites. */
fun crashFileName(app: String, millis: Long, unique: String): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(millis))
    return "$app-crash-$stamp-$unique.log"
}

/** Last [maxChars] of [lines], whole lines only. */
fun diagTail(lines: List<String>, maxChars: Int = 32768): List<String> {
    var size = 0
    var from = lines.size
    while (from > 0 && size + lines[from - 1].length + 1 <= maxChars) {
        size += lines[from - 1].length + 1
        from--
    }
    return lines.subList(from, lines.size)
}

/** Uptime as a compact one-token string: 45s, 12m03s, 3h04m. */
fun formatUptime(uptimeMs: Long): String {
    val totalSec = (uptimeMs.coerceAtLeast(0L)) / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val sec = totalSec % 60
    return when {
        h > 0 -> "%dh%02dm".format(Locale.US, h, m)
        m > 0 -> "%dm%02ds".format(Locale.US, m, sec)
        else -> "%ds".format(Locale.US, sec)
    }
}

/** Error lines (level E) present in [logText]. */
fun countLogErrors(logText: String): Int =
    logText.lineSequence().count { it.contains(" E/") }

/**
 * One-line health summary placed FIRST in every copied / shared /
 * sent log (and in crash reports), so a bug report opens with the
 * facts that decide most triage: app, version/build, OS/sdk,
 * session uptime, update state, and how many errors the log holds.
 * Components are sanitised and the update state is truncated, so
 * the line stays one short line whatever the state text contains.
 */
fun healthSummary(
    app: String,
    version: String,
    build: String,
    osRelease: String,
    sdk: Int,
    uptimeMs: Long,
    updateState: String,
    errorCount: Int
): String {
    val update = diagSanitize(updateState).take(90).ifEmpty { "unknown" }
    return diagSanitize(
        "health: app=$app version=$version build=$build " +
            "os=Android $osRelease sdk=$sdk uptime=${formatUptime(uptimeMs)} " +
            "update=[$update] errors-in-log=$errorCount"
    )
}

/**
 * Pure UI-stall watchdog rule: report once when the main thread has
 * not answered a heartbeat for over [thresholdMs], never twice for
 * the same stall episode ([alreadyReported] until a heartbeat lands
 * again), and at most once per [minIntervalMs] across episodes.
 */
fun shouldReportStall(
    nowMs: Long,
    lastHeartbeatMs: Long,
    alreadyReported: Boolean,
    lastReportedAtMs: Long,
    thresholdMs: Long = 2_000L,
    minIntervalMs: Long = 30_000L
): Boolean =
    !alreadyReported &&
        lastHeartbeatMs > 0 &&
        nowMs - lastHeartbeatMs > thresholdMs &&
        (lastReportedAtMs == 0L || nowMs - lastReportedAtMs >= minIntervalMs)

/**
 * Classifies crashes that smell like R8/resource shrinking removed
 * something still needed at runtime (missing class/method/field,
 * resource, or native library) — the failure mode to watch after
 * a shrink change. Matched by class name over the cause chain so
 * this stays a pure function. Null for ordinary crashes.
 */
fun shrinkSuspectKind(error: Throwable): String? {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 8) {
        when (current.javaClass.name) {
            "java.lang.NoClassDefFoundError",
            "java.lang.ClassNotFoundException" -> return "missing-class"
            "java.lang.NoSuchMethodError" -> return "missing-method"
            "java.lang.NoSuchFieldError" -> return "missing-field"
            "android.content.res.Resources\$NotFoundException" ->
                return "missing-resource"
            "java.lang.UnsatisfiedLinkError" -> return "missing-native-lib"
            "java.lang.VerifyError",
            "java.lang.IncompatibleClassChangeError",
            "java.lang.AbstractMethodError" -> return "binary-incompatible"
        }
        current = current.cause
        depth++
    }
    return null
}

/**
 * Standalone crash report for the Downloads folder. Exception
 * messages pass the same sanitiser as log lines; stack frames keep
 * class/method/line only.
 */
fun buildCrashReport(
    app: String,
    version: String,
    build: String,
    device: String,
    android: String,
    timestampIso: String,
    threadName: String,
    error: Throwable,
    recentLog: List<String>,
    healthLine: String = ""
): String {
    val sb = StringBuilder()
    if (healthLine.isNotEmpty()) sb.append(diagSanitize(healthLine)).append('\n')
    sb.append(app).append(" crash report\n")
    sb.append("App: ").append(app).append('\n')
    sb.append("Version: ").append(version).append(" (build ").append(build).append(")\n")
    sb.append("Device: ").append(device).append('\n')
    sb.append("Android: ").append(android).append('\n')
    sb.append("Time: ").append(timestampIso).append('\n')
    sb.append("Thread: ").append(threadName).append('\n')
    sb.append("Exception: ").append(error.javaClass.name)
        .append(": ").append(diagSanitize(error.message)).append('\n')
    shrinkSuspectKind(error)?.let {
        sb.append("Shrink-suspect: ").append(it)
            .append(" (possible R8/resource-shrink removal)").append('\n')
    }
    var cause = error.cause
    var depth = 0
    while (cause != null && depth < 8) {
        sb.append("Caused by: ").append(cause.javaClass.name)
            .append(": ").append(diagSanitize(cause.message)).append('\n')
        cause = cause.cause
        depth++
    }
    sb.append("\nStack trace:\n")
    var current: Throwable? = error
    depth = 0
    while (current != null && depth < 8) {
        if (depth > 0) sb.append("Caused by: ").append(current.javaClass.name).append('\n')
        for (frame in current.stackTrace.take(60)) {
            sb.append("    at ").append(frame.className).append('.')
                .append(frame.methodName)
            if (frame.lineNumber >= 0) sb.append(':').append(frame.lineNumber)
            sb.append('\n')
        }
        current = current.cause
        depth++
    }
    sb.append("\nRecent diagnostics log (oldest first):\n")
    if (recentLog.isEmpty()) sb.append("(empty)\n")
    else recentLog.forEach { sb.append(diagSanitize(it)).append('\n') }
    return sb.toString()
}
/**
 * Prefilled GitHub "new issue" URL carrying the recent log, for the
 * Send log button. The app holds no GitHub token and submits
 * nothing: the browser opens the issue form and the user reviews,
 * edits and submits it themselves (issues are public, so that form
 * is the review step). Lines are re-sanitised here as a backstop,
 * and the oldest drop until the encoded URL fits a conservative
 * cap, so the tail of the log is what survives truncation.
 */
fun githubIssueUrl(
    repo: String,
    appLabel: String,
    logText: String,
    keepFirstLine: Boolean = false
): String {
    var lines = logText.lines().map { diagSanitize(it) }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) lines = listOf("(log is empty)")
    fun build(ls: List<String>): String {
        val log = ls.joinToString("\n").replace("```", "` ` `")
        val body = "Describe the problem here:\n\n\n---\n" +
            "$appLabel diagnostics log (sanitised, most recent part — " +
            "please review before submitting):\n\n```text\n$log\n```\n"
        return "https://github.com/$repo/issues/new?title=" +
            URLEncoder.encode("Bug report: $appLabel", "UTF-8") +
            "&body=" + URLEncoder.encode(body, "UTF-8")
    }
    var url = build(lines)
    while (url.length > 7000 && lines.size > 1) {
        // The health summary is line 1 and must survive truncation:
        // drop the oldest lines after it, never the summary itself.
        lines = if (keepFirstLine) {
            listOf(lines.first()) +
                lines.drop(1).drop(maxOf(1, (lines.size - 1) / 10))
        } else {
            lines.drop(maxOf(1, lines.size / 10))
        }
        url = build(lines)
    }
    return url
}

/** ApplicationExitInfo reason code -> stable name for the log. */
fun exitReasonName(code: Int): String = when (code) {
    1 -> "exit_self"
    2 -> "signaled"
    3 -> "low_memory"
    4 -> "crash"
    5 -> "crash_native"
    6 -> "anr"
    7 -> "initialization_failure"
    8 -> "permission_change"
    9 -> "excessive_resource_usage"
    10 -> "user_requested"
    11 -> "user_stopped"
    12 -> "dependency_died"
    13 -> "other"
    else -> "unknown($code)"
}

/**
 * Short form of an update asset fingerprint
 * (name|size|updated_at|sha256:<hex>) for log lines: asset name
 * plus the first 12 hex of the digest — enough to tell same-version
 * patched builds apart without a 64-char hash in every line.
 */
fun shortFingerprint(fingerprint: String?): String {
    if (fingerprint.isNullOrBlank()) return "none"
    val parts = fingerprint.split("|")
    val digest = parts.getOrNull(3)?.removePrefix("sha256:") ?: ""
    return if (digest.length >= 12) "${parts[0]}@${digest.take(12)}"
    else parts[0]
}

/** Signing-certificate SHA-256 prefix (signer continuity check). */
fun signerSummary(context: Context): String = try {
    val pm = context.packageManager
    val sig = if (Build.VERSION.SDK_INT >= 28) {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(
            context.packageName, PackageManager.GET_SIGNING_CERTIFICATES
        ).signingInfo?.apkContentsSigners?.firstOrNull()
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            .signatures?.firstOrNull()
    }
    if (sig == null) "unknown" else {
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(sig.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
    }
} catch (e: Exception) {
    "unknown"
}

/**
 * Why the previous process ended (API 30+ ApplicationExitInfo):
 * crash vs low-memory kill vs user stop vs ANR, with its status
 * code and memory footprint. Null when unavailable / no record.
 * The free-text description is deliberately not logged.
 */
fun previousExitSummary(context: Context): String? {
    if (Build.VERSION.SDK_INT < 30) return null
    return try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE)
            as? ActivityManager ?: return null
        val info = am.getHistoricalProcessExitReasons(
            context.packageName, 0, 1
        ).firstOrNull() ?: return null
        val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(info.timestamp))
        "previous session ended: reason=${exitReasonName(info.reason)} " +
            "status=${info.status} importance=${info.importance} " +
            "pss=${info.pss}KB rss=${info.rss}KB at=$stamp"
    } catch (e: Exception) {
        null
    }
}

/**
 * GPU renderer/vendor/GL version from a throwaway 1x1 EGL pbuffer
 * context, plus the advertised GLES version and Vulkan support.
 * Call off the main thread; every failure degrades to "unknown".
 */
fun gpuSummary(context: Context): String {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE)
        as? ActivityManager
    val gles = am?.deviceConfigurationInfo?.glEsVersion ?: "?"
    val vulkan = try {
        context.packageManager.hasSystemFeature(
            PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL
        )
    } catch (e: Exception) {
        false
    }
    var renderer = "unknown"
    var vendor = "unknown"
    var gl = "unknown"
    try {
        val display = android.opengl.EGL14.eglGetDisplay(
            android.opengl.EGL14.EGL_DEFAULT_DISPLAY
        )
        if (display != android.opengl.EGL14.EGL_NO_DISPLAY) {
            val version = IntArray(2)
            if (android.opengl.EGL14.eglInitialize(display, version, 0, version, 1)) {
                val configAttribs = intArrayOf(
                    android.opengl.EGL14.EGL_SURFACE_TYPE,
                    android.opengl.EGL14.EGL_PBUFFER_BIT,
                    android.opengl.EGL14.EGL_RENDERABLE_TYPE,
                    android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
                    android.opengl.EGL14.EGL_NONE
                )
                val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
                val numConfigs = IntArray(1)
                if (android.opengl.EGL14.eglChooseConfig(
                        display, configAttribs, 0, configs, 0, 1, numConfigs, 0
                    ) && numConfigs[0] > 0
                ) {
                    val contextAttribs = intArrayOf(
                        android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                        android.opengl.EGL14.EGL_NONE
                    )
                    val eglContext = android.opengl.EGL14.eglCreateContext(
                        display, configs[0],
                        android.opengl.EGL14.EGL_NO_CONTEXT, contextAttribs, 0
                    )
                    val surfaceAttribs = intArrayOf(
                        android.opengl.EGL14.EGL_WIDTH, 1,
                        android.opengl.EGL14.EGL_HEIGHT, 1,
                        android.opengl.EGL14.EGL_NONE
                    )
                    val surface = android.opengl.EGL14.eglCreatePbufferSurface(
                        display, configs[0], surfaceAttribs, 0
                    )
                    if (eglContext != android.opengl.EGL14.EGL_NO_CONTEXT &&
                        surface != android.opengl.EGL14.EGL_NO_SURFACE &&
                        android.opengl.EGL14.eglMakeCurrent(
                            display, surface, surface, eglContext
                        )
                    ) {
                        renderer = android.opengl.GLES20.glGetString(
                            android.opengl.GLES20.GL_RENDERER
                        ) ?: renderer
                        vendor = android.opengl.GLES20.glGetString(
                            android.opengl.GLES20.GL_VENDOR
                        ) ?: vendor
                        gl = android.opengl.GLES20.glGetString(
                            android.opengl.GLES20.GL_VERSION
                        ) ?: gl
                        android.opengl.EGL14.eglMakeCurrent(
                            display,
                            android.opengl.EGL14.EGL_NO_SURFACE,
                            android.opengl.EGL14.EGL_NO_SURFACE,
                            android.opengl.EGL14.EGL_NO_CONTEXT
                        )
                    }
                    if (surface != android.opengl.EGL14.EGL_NO_SURFACE) {
                        android.opengl.EGL14.eglDestroySurface(display, surface)
                    }
                    if (eglContext != android.opengl.EGL14.EGL_NO_CONTEXT) {
                        android.opengl.EGL14.eglDestroyContext(display, eglContext)
                    }
                }
                android.opengl.EGL14.eglTerminate(display)
            }
        }
    } catch (e: Exception) {
        // GPU probe is best-effort diagnostics only.
    }
    return "gpu: renderer=$renderer vendor=$vendor gl=$gl " +
        "gles=$gles vulkan=$vulkan"
}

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
    @Volatile private var enabled = true
    private var crashHandlerInstalled = false
    private var versionName: String = ""
    private var versionCode: Int = 0
    // Session start (monotonic) for the health line's uptime.
    @Volatile private var startedAtElapsedMs: Long = 0L
    // UI-stall watchdog state (see startStallWatchdog).
    @Volatile private var foreground = true
    @Volatile private var lastHeartbeatMs: Long = 0L
    @Volatile private var stallReported = false
    @Volatile private var lastStallReportedAtMs: Long = 0L
    private var watchdogStarted = false
    // Per-signature throttle: identical repeats within 30 s are
    // recorded once, even when other lines interleave.
    private val recentSigs = LinkedHashMap<String, Long>()

    /** Coarse network state for the startup line; never an address. */
    fun networkSummary(context: Context): String = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        when {
            cm == null || network == null || caps == null -> "offline"
            else -> {
                val transport = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                    else -> "other"
                }
                val validated =
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                "$transport${if (validated) "" else " (unvalidated)"}" +
                    if (cm.isActiveNetworkMetered) " metered" else ""
            }
        }
    } catch (e: Exception) {
        "unknown"
    }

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
            this.versionName = versionName
            this.versionCode = versionCode
            if (startedAtElapsedMs == 0L) {
                startedAtElapsedMs = SystemClock.elapsedRealtime()
            }
        }
        installCrashHandler()
        startStallWatchdog()
        val dm = context.resources.displayMetrics
        val config = context.resources.configuration
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val freeMb = try {
            StatFs(context.filesDir.absolutePath).availableBytes / (1024 * 1024)
        } catch (e: Exception) {
            -1L
        }
        fun granted(permission: String): Boolean =
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        val media = if (Build.VERSION.SDK_INT >= 33) {
            granted(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val mediaLocation = if (Build.VERSION.SDK_INT >= 29) {
            granted(Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else {
            true
        }
        log(
            "startup",
            "PhotoCraft Express $versionName (build $versionCode) on " +
                "${Build.MANUFACTURER} ${Build.MODEL}, " +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) " +
                "osBuild=${Build.ID} patch=${Build.VERSION.SECURITY_PATCH} " +
                "abi=${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"} " +
                "signer=${signerSummary(context)}, " +
                "display ${dm.widthPixels}x${dm.heightPixels} @${dm.densityDpi}dpi " +
                "density=${dm.density} fontScale=${config.fontScale} " +
                "smallestWidth=${config.smallestScreenWidthDp}dp " +
                "orientation=${config.orientation}, " +
                "locale=${config.locales[0].toLanguageTag()} " +
                "tz=${TimeZone.getDefault().id}, " +
                "network=${networkSummary(context)}, " +
                "memoryClass=${am?.memoryClass ?: -1}MB maxHeap=" +
                "${Runtime.getRuntime().maxMemory() / (1024 * 1024)}MB, " +
                "freeStorage=${freeMb}MB, permissions media=$media " +
                "mediaLocation=$mediaLocation " +
                "installUnknown=${context.packageManager.canRequestPackageInstalls()}, " +
                "logging ${if (enabled) "on" else "off"}"
        )
        // How the previous process ended, plus the GPU (probed
        // off-thread so startup never waits on EGL).
        previousExitSummary(context)?.let { log("session", it) }
        Thread {
            try {
                log("gpu", gpuSummary(context.applicationContext))
            } catch (e: Exception) { /* best effort */ }
        }.apply { isDaemon = true; name = "diagnostics-gpu" }.start()
    }

    /** Session uptime; falls back to process start before init. */
    fun uptimeMs(): Long {
        val now = SystemClock.elapsedRealtime()
        val start = if (startedAtElapsedMs > 0) startedAtElapsedMs
            else android.os.Process.getStartElapsedRealtime()
        return (now - start).coerceAtLeast(0L)
    }

    /**
     * The one-line health summary for [logText] (error count is
     * counted in the text being exported, so it matches what the
     * reader of the log will see).
     */
    fun healthLine(context: Context, logText: String): String = healthSummary(
        app = "PhotoCraft Express",
        version = versionName.ifEmpty { "unknown" },
        build = if (versionCode == 0) "unknown" else versionCode.toString(),
        osRelease = Build.VERSION.RELEASE ?: "?",
        sdk = Build.VERSION.SDK_INT,
        uptimeMs = uptimeMs(),
        updateState = UpdateChecker.compactStatus(context),
        errorCount = countLogErrors(logText)
    )

    /**
     * Foreground gate for the stall watchdog: a backgrounded /
     * frozen process must not report its own suspension as a UI
     * stall, so returning to the foreground resets the heartbeat
     * baseline and the episode flag.
     */
    fun setForeground(value: Boolean) {
        foreground = value
        if (value) {
            lastHeartbeatMs = SystemClock.elapsedRealtime()
            stallReported = false
        }
    }

    /**
     * UI stall watchdog: a daemon thread posts a heartbeat to the
     * main looper every 500 ms and, if the main thread has not run
     * it for over 2 s while the app is in the foreground, logs one
     * deduped "ui-stall" error per stall episode (at most one per
     * 30 s). It only ever posts a no-op and writes a log line from
     * its own thread — it never blocks or touches the UI.
     */
    private fun startStallWatchdog() {
        synchronized(lock) {
            if (watchdogStarted) return
            watchdogStarted = true
        }
        val mainHandler = Handler(Looper.getMainLooper())
        lastHeartbeatMs = SystemClock.elapsedRealtime()
        Thread {
            try {
                // Cold-start grace: startup work is not a stall.
                Thread.sleep(5_000)
                lastHeartbeatMs = SystemClock.elapsedRealtime()
            } catch (e: InterruptedException) {
                return@Thread
            }
            while (true) {
                try {
                    Thread.sleep(500)
                    if (!foreground || !enabled) {
                        lastHeartbeatMs = SystemClock.elapsedRealtime()
                        stallReported = false
                        continue
                    }
                    mainHandler.post {
                        lastHeartbeatMs = SystemClock.elapsedRealtime()
                        stallReported = false
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (shouldReportStall(
                            now, lastHeartbeatMs, stallReported,
                            lastStallReportedAtMs
                        )
                    ) {
                        stallReported = true
                        lastStallReportedAtMs = now
                        error(
                            "ui-stall",
                            "main thread unresponsive for " +
                                "${now - lastHeartbeatMs}ms (>2000ms watchdog)"
                        )
                    }
                } catch (e: InterruptedException) {
                    return@Thread
                } catch (e: Exception) {
                    // The watchdog must never take the app down.
                }
            }
        }.apply { isDaemon = true; name = "ui-stall-watchdog" }.start()
    }

    fun log(tag: String, message: String) {
        append("I", tag, message, null)
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        append("E", tag, message, throwable)
    }

    private fun append(level: String, tag: String, message: String, throwable: Throwable?) {
        // Sanitise once: the throttle signature and the written
        // line use the same cleaned text.
        val clean = diagSanitize(message)
        if (level == "E" && tag == "crash") {
            appendNow(level, tag, clean, throwable)
            return
        }
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val sig = "$level/$tag $clean"
            val seenAt = recentSigs[sig]
            if (seenAt != null && now - seenAt < 30_000) return
            recentSigs[sig] = now
            if (recentSigs.size > 128) {
                val it = recentSigs.entries.iterator()
                while (recentSigs.size > 96 && it.hasNext()) { it.next(); it.remove() }
            }
        }
        try {
            writer.execute { appendNow(level, tag, clean, throwable) }
        } catch (e: Exception) {
            // Logging must never take the app down with it.
        }
    }

    private fun appendNow(level: String, tag: String, cleanMessage: String, throwable: Throwable?) {
        val context: Context
        synchronized(lock) {
            if (!enabled) return
            context = appContext ?: return
        }
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val line = StringBuilder()
                .append(stamp).append(' ').append(level).append('/').append(tag)
                .append(": ").append(cleanMessage).append('\n')
            if (throwable != null) {
                // Sanitised stack: exception messages can carry
                // paths/URLs, so every line passes the sanitiser.
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                sw.toString().lineSequence().take(80).forEach {
                    line.append(diagSanitize(it)).append('\n')
                }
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
        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                "PhotoCraft Express log",
                healthLine(context, text) + "\n" + tail(text)
            )
        )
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
            file.writeText(healthLine(context, text) + "\n" + text, Charsets.UTF_8)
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

    /**
     * Send log button: opens the prefilled GitHub issue form for
     * this app's repo in the browser. False if no browser handled it
     * (caller suggests Copy log instead). Works with an empty log —
     * the header still carries version/device for the report.
     */
    fun sendLog(context: Context): Boolean {
        log("diagnostics", "send log: opening GitHub issue form")
        val logText = readLog(context)
        val header = "PhotoCraft Express v${versionName.ifEmpty { "unknown" }} " +
            "(build ${if (versionCode == 0) "unknown" else versionCode}) on " +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android " +
            "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val url = githubIssueUrl(
            "shawnrodis/PhotoCraftExpress",
            "PhotoCraft Express v${versionName.ifEmpty { "unknown" }}",
            healthLine(context, logText) + "\n" + header + "\n" + logText,
            keepFirstLine = true
        )
        return try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
            )
            true
        } catch (e: Exception) {
            error("diagnostics", "opening the issue form failed", e)
            false
        }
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
            try {
                val context = appContext
                // Re-read the toggle synchronously: off means no
                // log line and no crash file, even pre-init.
                if (context != null && isEnabled(context)) {
                    synchronized(lock) { enabled = true }
                    // Synchronous append: the line is on disk before
                    // the process goes away.
                    error(
                        "crash",
                        "uncaught exception on thread ${thread.name}",
                        throwable
                    )
                    shrinkSuspectKind(throwable)?.let {
                        error("crash", "shrink-suspect crash: $it")
                    }
                    val now = System.currentTimeMillis()
                    val unique = "%04x".format(
                        (System.nanoTime() xor android.os.Process.myPid().toLong()) and 0xffff
                    )
                    val name = crashFileName("PhotoCraftExpress", now, unique)
                    val tail = try {
                        val dir = File(context.filesDir, LOG_DIR)
                        val lines = listOf(
                            File(dir, LOG_BACKUP_NAME), File(dir, LOG_NAME)
                        ).filter { it.isFile }
                            .flatMap {
                                try { it.readLines() } catch (e: Exception) { emptyList() }
                            }
                        diagTail(lines)
                    } catch (e: Exception) {
                        emptyList()
                    }
                    val report = buildCrashReport(
                        app = "PhotoCraft Express",
                        version = versionName.ifEmpty { "unknown" },
                        build = if (versionCode == 0) "unknown" else versionCode.toString(),
                        device = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                        timestampIso = SimpleDateFormat(
                            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US
                        ).apply { timeZone = TimeZone.getTimeZone("UTC") }
                            .format(Date(now)),
                        threadName = thread.name,
                        error = throwable,
                        recentLog = tail,
                        healthLine = healthLine(context, tail.joinToString("\n"))
                    )
                    val outcome = writeCrashFile(context, name, report)
                    error("crash", "crash report $outcome: $name")
                }
            } catch (e: Exception) { /* never mask the crash */ }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                System.exit(10)
            }
        }
    }

    /**
     * Writes the crash report to Downloads. API 29+: MediaStore
     * Downloads (no permission), IS_PENDING cleared after the write.
     * API 26-28: public Downloads when WRITE_EXTERNAL_STORAGE is
     * granted, else the app-specific external Downloads folder.
     * Any failure falls back the same way. Never overwrites.
     * Returns a short outcome phrase for the log line.
     */
    private fun writeCrashFile(context: Context, name: String, text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= 29) {
            var uri: android.net.Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                uri = context.contentResolver.insert(
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    values
                )
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: throw IllegalStateException("no output stream")
                    val done = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    context.contentResolver.update(uri, done, null, null)
                    return "written to Downloads"
                }
            } catch (e: Exception) {
                try { uri?.let { context.contentResolver.delete(it, null, null) } }
                catch (e2: Exception) { /* best effort */ }
            }
        } else if (context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            try {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS
                )
                if (writeUniqueFile(dir, name, bytes)) return "written to Downloads"
            } catch (e: Exception) { /* fall through to app folder */ }
        }
        return try {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "Downloads")
            if (writeUniqueFile(dir, name, bytes)) {
                "written to app Downloads folder (fallback)"
            } else {
                "could not be written"
            }
        } catch (e: Exception) {
            "could not be written"
        }
    }

    /** Creates [name] in [dir] without overwriting; counter suffix on clash. */
    private fun writeUniqueFile(dir: File, name: String, bytes: ByteArray): Boolean {
        if (!dir.exists()) dir.mkdirs()
        val stem = name.removeSuffix(".log")
        for (attempt in 0 until 100) {
            val candidate = if (attempt == 0) name else "$stem-$attempt.log"
            val file = File(dir, candidate)
            try {
                if (file.createNewFile()) {
                    file.writeBytes(bytes)
                    return true
                }
            } catch (e: Exception) {
                return false
            }
        }
        return false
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
                "exports, crashes) to help with bug reports, and saves a " +
                "crash report to Downloads if the app crashes. No photo " +
                "names or photos, and nothing is sent anywhere unless " +
                "you copy, share or send it.",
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
            Spacer(Modifier.size(8.dp))
            TextButton(onClick = {
                if (!Diagnostics.sendLog(context)) {
                    Toast.makeText(
                        context,
                        "No browser found — use Copy log instead.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }) { Text("Send log", maxLines = 1, softWrap = false) }
        }
        Text(
            "Send log opens a prefilled GitHub issue (public) with the " +
                "recent log for you to review and submit — nothing is " +
                "sent until you do.",
            fontSize = 12.sp,
            color = Color(0xFF9E9E9E)
        )
    }
}
