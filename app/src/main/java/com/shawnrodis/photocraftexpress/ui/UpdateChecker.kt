package com.shawnrodis.photocraftexpress.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app updates: the app checks GitHub Releases every time it opens;
 * the About dialog also has a manual "Check for updates" and
 * "Reinstall / patch" (installs the latest release over this copy,
 * even the same version; never downgrades).
 *
 * Patch detection (v0.2.10, matching the desktop apps): the check
 * compares the latest release version AND the fingerprint
 * (name|size|updated_at|digest) of its APK asset against the asset
 * this install came from, so a same-version patched build re-uploaded
 * under the same version number is offered too. Dismissing is per
 * asset fingerprint: that exact asset stays quiet on silent (launch)
 * checks, a newer version or a re-patched asset asks again, and a
 * manual check always shows it. Downloads are verified before
 * anything runs them: exact asset name, exact size (when known), APK
 * (zip) header, and SHA-256 against GitHub's published digest (when
 * present).
 *
 * Handing an APK to the system installer only records a *pending*
 * fingerprint, witnessed by the package's lastUpdateTime at that
 * moment. On the next check the pending fingerprint is promoted to
 * the installed baseline only if lastUpdateTime has changed (the
 * install really happened); a cancelled installer prompt leaves it
 * unchanged, so the pending record is dropped and the patch is
 * offered again instead of being baselined away forever.
 *
 * Nothing ever installs silently — the user always taps Download,
 * then taps Install in the system prompt.
 */
object UpdateChecker {

    const val REPO = "shawnrodis/PhotoCraftExpress"

    private const val PREFS = "photocraft_express"
    private const val KEY_INSTALLED_FINGERPRINT = "update_installed_fingerprint"
    private const val KEY_DISMISSED_FINGERPRINT = "update_dismissed_fingerprint"
    private const val KEY_PENDING_FINGERPRINT = "update_pending_fingerprint"
    private const val KEY_PENDING_LAST_UPDATE_TIME = "update_pending_last_update_time"

    data class ReleaseInfo(
        val tag: String,
        val versionName: String,
        val notes: String,
        val apkUrl: String?,
        val assetName: String = "",
        val assetSize: Long = 0,
        val assetUpdatedAt: String = "",
        val assetDigest: String = ""
    ) {
        /** name|size|updated_at|digest of the release APK asset. */
        val fingerprint: String
            get() = assetFingerprint(assetName, assetSize, assetUpdatedAt, assetDigest)
    }

    enum class Decision { AVAILABLE, PATCH_AVAILABLE, DISMISSED, UP_TO_DATE, OLDER }

    fun assetFingerprint(name: String, size: Long, updatedAt: String, digest: String): String =
        "$name|$size|$updatedAt|$digest"

    /** The APK asset name for a version — exact match, like desktop. */
    fun expectedAssetName(version: String): String = "PhotoCraftExpress_v$version.apk"

    /** Version embedded in a fingerprint's asset name, if it is ours. */
    fun fingerprintVersion(fingerprint: String): String? {
        val name = fingerprint.substringBefore("|")
        if (!name.startsWith("PhotoCraftExpress_v") || !name.endsWith(".apk")) return null
        val v = name.removePrefix("PhotoCraftExpress_v").removeSuffix(".apk")
        return v.ifEmpty { null }
    }

    /** "v0.2.0" -> [0, 2, 0]; tolerates missing parts and suffixes. */
    fun parseVersion(tag: String): List<Int> {
        val clean = tag.trim().removePrefix("v").substringBefore("-")
        if (clean.isEmpty()) return emptyList()
        return clean.split(".").map { it.toIntOrNull() ?: 0 }
    }

    private fun compareVersions(a: String, b: String): Int {
        val av = parseVersion(a)
        val bv = parseVersion(b)
        for (i in 0 until maxOf(av.size, bv.size)) {
            val x = av.getOrElse(i) { 0 }
            val y = bv.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** True when [latest] is strictly newer than [current]. */
    fun isNewer(latest: String, current: String): Boolean =
        compareVersions(latest, current) > 0

    /**
     * True when the recorded installed fingerprint cannot describe the
     * running build (never recorded, or recorded for another version —
     * e.g. the update was installed by hand), so the current release
     * asset becomes the new baseline instead of a phantom "patch".
     */
    fun needsBaseline(current: String, latest: String, installedFingerprint: String): Boolean {
        if (compareVersions(current, latest) != 0) return false
        val v = fingerprintVersion(installedFingerprint) ?: return true
        return compareVersions(v, current) != 0
    }

    /**
     * Pure decision. Never offers a downgrade. Silent checks respect a
     * per-asset dismissal; manual checks ignore it.
     */
    fun decision(
        current: String,
        latest: String,
        fingerprint: String,
        installedFingerprint: String,
        dismissedFingerprint: String,
        manual: Boolean
    ): Decision {
        val dismissed = !manual && fingerprint.isNotEmpty() &&
            dismissedFingerprint == fingerprint
        val cmp = compareVersions(latest, current)
        return when {
            cmp > 0 -> if (dismissed) Decision.DISMISSED else Decision.AVAILABLE
            cmp < 0 -> Decision.OLDER
            installedFingerprint.isNotEmpty() && installedFingerprint != fingerprint ->
                if (dismissed) Decision.DISMISSED else Decision.PATCH_AVAILABLE
            else -> Decision.UP_TO_DATE
        }
    }

    // --- Persisted update state (installed / dismissed fingerprint) ---

    fun installedFingerprint(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_INSTALLED_FINGERPRINT, "") ?: ""

    fun dismissedFingerprint(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DISMISSED_FINGERPRINT, "") ?: ""

    fun recordInstalled(context: Context, fingerprint: String) {
        if (fingerprint.isEmpty()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_INSTALLED_FINGERPRINT, fingerprint).apply()
    }

    fun recordDismissed(context: Context, fingerprint: String) {
        if (fingerprint.isEmpty()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_DISMISSED_FINGERPRINT, fingerprint).apply()
    }

    /**
     * Pure promotion rule: a pending fingerprint becomes the installed
     * baseline only when the package actually changed since it was
     * recorded ([currentLastUpdateTime] differs from the witnessed
     * value) and the running build is the pending asset's version.
     * An unchanged witness means the installer prompt was cancelled.
     */
    fun shouldPromotePending(
        pendingFingerprint: String,
        witnessLastUpdateTime: Long,
        currentLastUpdateTime: Long,
        currentVersion: String
    ): Boolean {
        if (pendingFingerprint.isEmpty()) return false
        if (witnessLastUpdateTime == 0L || currentLastUpdateTime == 0L) return false
        if (currentLastUpdateTime == witnessLastUpdateTime) return false
        val v = fingerprintVersion(pendingFingerprint) ?: return false
        return compareVersions(v, currentVersion) == 0
    }

    private fun packageLastUpdateTime(context: Context): Long = try {
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    } catch (e: Exception) {
        0L
    }

    /**
     * Records [fingerprint] as pending, witnessed by the package's
     * current lastUpdateTime. Call right before launching the system
     * installer; committed synchronously because a successful install
     * replaces this process. Not yet the installed baseline — see
     * [promotePending].
     */
    fun recordPendingInstall(context: Context, fingerprint: String) {
        if (fingerprint.isEmpty()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PENDING_FINGERPRINT, fingerprint)
            .putLong(KEY_PENDING_LAST_UPDATE_TIME, packageLastUpdateTime(context))
            .commit()
    }

    /** Drops any pending record (installer never launched / cancelled). */
    fun clearPendingInstall(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_PENDING_FINGERPRINT)
            .remove(KEY_PENDING_LAST_UPDATE_TIME)
            .commit()
    }

    /**
     * Resolves a pending fingerprint against the package witness:
     * promoted to the installed baseline if the package changed since
     * the installer was launched, dropped if it did not (cancelled
     * prompt), so the patch is offered again.
     */
    fun promotePending(context: Context, currentVersion: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getString(KEY_PENDING_FINGERPRINT, "") ?: ""
        if (pending.isEmpty()) return
        val witness = prefs.getLong(KEY_PENDING_LAST_UPDATE_TIME, 0L)
        if (shouldPromotePending(
                pending, witness, packageLastUpdateTime(context), currentVersion
            )
        ) {
            Diagnostics.log("update", "install confirmed for ${fingerprintVersion(pending)}; baselined")
            recordInstalled(context, pending)
        } else {
            Diagnostics.log("update", "pending install not confirmed (installer cancelled?); dropped")
        }
        clearPendingInstall(context)
    }

    /**
     * Applies the baseline rule for [latest] against the running
     * [currentVersion], then returns the decision for this check.
     */
    fun decide(context: Context, currentVersion: String, latest: ReleaseInfo, manual: Boolean): Decision {
        // A pending install from a previous launch either really
        // installed (package changed) and becomes the baseline, or
        // was cancelled and is dropped before deciding.
        promotePending(context, currentVersion)
        var installed = installedFingerprint(context)
        if (needsBaseline(currentVersion, latest.versionName, installed)) {
            // First check with patch detection (or installed by hand):
            // this build is the baseline; only a later re-upload counts.
            installed = latest.fingerprint
            recordInstalled(context, installed)
        }
        val result = decision(
            current = currentVersion,
            latest = latest.versionName,
            fingerprint = latest.fingerprint,
            installedFingerprint = installed,
            dismissedFingerprint = dismissedFingerprint(context),
            manual = manual
        )
        Diagnostics.log(
            "update",
            "check ${if (manual) "manual" else "launch"}: current=$currentVersion " +
                "latest=${latest.versionName} asset=${latest.assetName} " +
                "size=${latest.assetSize} decision=$result"
        )
        return result
    }

    /** Parses a GitHub "latest release" JSON body. Null on bad input. */
    fun parseLatest(json: String): ReleaseInfo? {
        return try {
            val obj = JSONObject(json)
            val tag = obj.optString("tag_name", "")
            if (tag.isEmpty()) return null
            val version = tag.removePrefix("v")
            val want = expectedAssetName(version)
            var apkUrl: String? = null
            var assetName = ""
            var assetSize = 0L
            var assetUpdatedAt = ""
            var assetDigest = ""
            val assets = obj.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    // Exact asset name for this release, same strictness
                    // as the desktop updater.
                    if (a.optString("name", "") == want) {
                        apkUrl = a.optString("browser_download_url", null)
                        assetName = want
                        assetSize = a.optLong("size", 0)
                        assetUpdatedAt = a.optString("updated_at", "")
                        assetDigest = a.optString("digest", "")
                        break
                    }
                }
            }
            ReleaseInfo(
                tag = tag,
                versionName = version,
                notes = obj.optString("body", ""),
                apkUrl = apkUrl,
                assetName = assetName,
                assetSize = assetSize,
                assetUpdatedAt = assetUpdatedAt,
                assetDigest = assetDigest
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Fetches the latest release from GitHub. Null on any failure. */
    suspend fun fetchLatest(): ReleaseInfo? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://api.github.com/repos/$REPO/releases/latest")
            val conn = url.openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "PhotoCraftExpress")
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            if (conn.responseCode != 200) {
                Diagnostics.error("update", "check failed: GitHub HTTP ${conn.responseCode}")
                return@withContext null
            }
            val body = conn.inputStream.bufferedReader().readText()
            conn.disconnect()
            val info = parseLatest(body)
            if (info == null) {
                Diagnostics.error("update", "check failed: could not parse the latest release")
            }
            info
        } catch (e: Exception) {
            Diagnostics.error("update", "check failed", e)
            null
        }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Verifies a downloaded APK before anything runs it: exact asset
     * name, APK (zip) header, exact size (when known), and SHA-256
     * against GitHub's published digest (when present). Null when OK,
     * otherwise a short reason. A redirect/error page or a
     * truncated/tampered file must never reach the installer.
     */
    fun verifyDownload(file: File, info: ReleaseInfo): String? {
        if (info.assetName.isNotEmpty() && file.name != info.assetName) {
            return "Downloaded file name does not match the expected update file."
        }
        if (!file.isFile || file.length() < 4) {
            return "Downloaded file is missing or too small."
        }
        val header = ByteArray(4)
        file.inputStream().use { it.read(header) }
        // APKs are zip archives: local file header "PK\x03\x04".
        if (header[0] != 'P'.code.toByte() || header[1] != 'K'.code.toByte() ||
            header[2] != 3.toByte() || header[3] != 4.toByte()
        ) {
            return "Downloaded file is not an APK."
        }
        if (info.assetSize > 0 && file.length() != info.assetSize) {
            return "Downloaded APK size does not match the release asset."
        }
        val wantSha = info.assetDigest.trim().removePrefix("sha256:")
        if (wantSha.isNotEmpty() && !sha256Hex(file).equals(wantSha, ignoreCase = true)) {
            return "Downloaded APK SHA-256 does not match GitHub's digest."
        }
        return null
    }

    /**
     * Downloads the release APK into cache/updates/ and verifies it.
     * Returns the file on success; null on failure (a file that fails
     * verification is deleted). [onError] gets a short reason.
     */
    suspend fun downloadApk(
        context: Context,
        info: ReleaseInfo,
        onError: (String) -> Unit = {}
    ): File? = withContext(Dispatchers.IO) {
        val url = info.apkUrl ?: run {
            Diagnostics.error("update", "download failed: release ${info.versionName} has no APK attached")
            onError("This release has no APK attached.")
            return@withContext null
        }
        Diagnostics.log(
            "update", "download start: ${info.assetName} (${info.assetSize} bytes)"
        )
        try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val file = File(dir, info.assetName.ifEmpty { expectedAssetName(info.versionName) })
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            if (conn.responseCode != 200) {
                Diagnostics.error("update", "download failed: HTTP ${conn.responseCode}")
                onError("Download failed.")
                return@withContext null
            }
            conn.inputStream.use { input ->
                FileOutputStream(file).use { output -> input.copyTo(output) }
            }
            conn.disconnect()
            val problem = verifyDownload(file, info)
            if (problem != null) {
                Diagnostics.error("update", "download verification failed: $problem")
                file.delete()
                onError(problem)
                return@withContext null
            }
            Diagnostics.log(
                "update", "download ok and verified: ${file.name} (${file.length()} bytes)"
            )
            file
        } catch (e: Exception) {
            Diagnostics.error("update", "download failed", e)
            onError("Download failed.")
            null
        }
    }

    /**
     * Hands [apkFile] to the system installer. If the app may not install
     * unknown apps yet, opens the system setting for this app instead and
     * returns false (the user grants it, then taps Download again).
     */
    fun installApk(context: Context, apkFile: File): Boolean {
        return try {
            val pm = context.packageManager
            if (!pm.canRequestPackageInstalls()) {
                Diagnostics.log("update", "install blocked: unknown-apps permission not granted yet")
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return false
            }
            val uri = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            Diagnostics.log("update", "installer launched for ${apkFile.name}")
            true
        } catch (e: Exception) {
            Diagnostics.error("update", "installer launch failed for ${apkFile.name}", e)
            false
        }
    }
}
