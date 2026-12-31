package com.shawnrodis.photocraftexpress.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.StatFs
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
import kotlin.random.Random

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
 * Fleet behaviour (v0.2.11): checks on opening (after a short
 * cold-start jitter) and periodically while the app stays open,
 * with exponential backoff + jitter after failures. An available
 * update or same-version patch is downloaded and verified
 * automatically and handed straight to the system installer — no
 * in-app press. Android still shows its own install confirmation;
 * no sideloaded app can install truly silently, and that system
 * prompt is the limit. There is no staged-rollout wait and no
 * deferral: a wanted build downloads and verifies as soon
 * as it is detected, even while editing or in fullscreen, — that work is silent and steals no focus. Only
 * auto-presentation of the system installer (the
 * focus-stealing step) waits out fullscreen (or the app not
 * being in front), and for 24 h after an auto-presented asset
 * (e.g. the installer was cancelled). The manual About-dialog
 * check bypasses all of that. Before installing, the current APK
 * is stashed for rollback; Android refuses downgrades, so rollback
 * only works to a same-or-higher versionCode build (in practice a
 * same-version patch). If the new build crash-loops on its first
 * launches (two uncaught crashes before one launch stays healthy
 * ~15 seconds), the stashed build is re-presented automatically
 * when Android allows it; otherwise that limit is logged and
 * shown in the status line instead of wiping data to force it.
 * Downloads fail closed: no published SHA-256 digest, no install,
 * and the downloaded archive must really be this app at the
 * promised version. A dismissible changelog note is shown once
 * after the new build is actually installed.
 *
 * Patch (2026-12-24): the pending-install promotion that arms the
 * first-launch crash watch runs synchronously in onCreate, before
 * the cold-start jitter and before any network fetch (like
 * Toolbox), so a build that crash-loops before its first check —
 * or with no network at all — is still watched and counted. Once
 * a launch stays healthy, the retained update APKs (the verified
 * download in cache and the rollback stash) are deleted instead
 * of sitting on disk forever. Returning to the app after more
 * than an hour re-checks promptly instead of waiting out the
 * periodic timer. And a same-version universal asset is never
 * offered over an arm64 split install: its versionCode is one
 * lower, Android would refuse it as a downgrade, and offering it
 * would loop download → refused install → offer again.
 */
object UpdateChecker {

    const val REPO = "shawnrodis/PhotoCraftExpress"

    private const val PREFS = "photocraft_express"
    private const val KEY_INSTALLED_FINGERPRINT = "update_installed_fingerprint"
    private const val KEY_DISMISSED_FINGERPRINT = "update_dismissed_fingerprint"
    private const val KEY_PENDING_FINGERPRINT = "update_pending_fingerprint"
    private const val KEY_PENDING_LAST_UPDATE_TIME = "update_pending_last_update_time"
    private const val KEY_SEED = "update_device_seed"
    private const val KEY_STATUS = "update_status"
    private const val KEY_STATUS_AT = "update_status_at"
    private const val KEY_AUTO_PRESENTED_FP = "update_auto_presented_fingerprint"
    private const val KEY_AUTO_PRESENTED_AT = "update_auto_presented_at"
    private const val KEY_CHANGELOG_VERSION = "update_changelog_version"
    private const val KEY_CHANGELOG_NOTES = "update_changelog_notes"
    private const val KEY_CHANGELOG_WITNESS = "update_changelog_witness"
    private const val KEY_ROLLBACK_VERSION = "update_rollback_version"
    private const val KEY_ROLLBACK_CODE = "update_rollback_code"
    private const val KEY_ROLLBACK_WITNESS = "update_rollback_witness"
    private const val KEY_FIRST_LAUNCH_FP = "update_first_launch_fingerprint"
    private const val KEY_FIRST_LAUNCH_ATTEMPTS = "update_first_launch_attempts"
    private const val KEY_LAST_CHECK_AT = "update_last_check_at"
    private const val KEY_CLOCK_SKEW_MS = "update_clock_skew_ms"
    private const val KEY_CLOCK_SKEW_AT = "update_clock_skew_at"

    data class ReleaseInfo(
        val tag: String,
        val versionName: String,
        val notes: String,
        val apkUrl: String?,
        val assetName: String = "",
        val assetSize: Long = 0,
        val assetUpdatedAt: String = "",
        val assetDigest: String = "",
        // Delta updates (patched 2026-12-31): the release's
        // delta-manifest.json URL and every .bsdiff asset's
        // verbatim download URL by exact name. Never constructed.
        val deltaManifestUrl: String? = null,
        val deltaAssetUrls: Map<String, String> = emptyMap()
    ) {
        /** name|size|updated_at|digest of the release APK asset. */
        val fingerprint: String
            get() = assetFingerprint(assetName, assetSize, assetUpdatedAt, assetDigest)
    }

    enum class Decision {
        AVAILABLE, PATCH_AVAILABLE, DISMISSED, UP_TO_DATE, OLDER,
        /** Same version, but the asset's versionCode is lower than
         *  the running build's (universal over arm64 split): Android
         *  would refuse it, so it is never offered. */
        BLOCKED_DOWNGRADE
    }

    /** Visible updating banner text; null hides it. */
    fun updatingBannerText(version: String, phase: String): String? = when (phase) {
        "downloading" -> "Updating to $version — downloading…"
        "waiting" -> "Update $version downloaded — will install when fullscreen ends"
        "ready" -> "Update $version ready — confirm in the system installer"
        "permission" -> "Update $version downloaded — allow installing unknown apps to finish"
        else -> null
    }

    fun assetFingerprint(name: String, size: Long, updatedAt: String, digest: String): String =
        "$name|$size|$updatedAt|$digest"

    /** The universal APK asset name for a version — exact match. */
    fun expectedAssetName(version: String): String = "PhotoCraftExpress_v$version.apk"

    /** Per-ABI asset (arm64 split); the universal asset stays published
     *  so older updaters that only know the universal name still work. */
    fun abiAssetName(version: String, abi: String): String =
        "PhotoCraftExpress_v${version}_$abi.apk"

    /** Version embedded in a fingerprint's asset name, if it is ours. */
    fun fingerprintVersion(fingerprint: String): String? {
        val name = fingerprint.substringBefore("|")
        if (!name.startsWith("PhotoCraftExpress_v") || !name.endsWith(".apk")) return null
        val v = name.removePrefix("PhotoCraftExpress_v").removeSuffix(".apk")
            .substringBefore("_")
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

    /** ABI offset in the versionCode scheme (base*10 + offset,
     *  from v0.2.11): universal +0, arm64 split +1. Null when the
     *  asset name is not one of ours. */
    fun assetAbiOffset(assetName: String): Int? {
        if (fingerprintVersion(assetName) == null) return null
        val rest = assetName.removePrefix("PhotoCraftExpress_v")
        return when {
            rest.endsWith("_arm64-v8a.apk") -> 1
            rest.endsWith(".apk") &&
                !rest.removeSuffix(".apk").contains("_") -> 0
            else -> null
        }
    }

    /**
     * True when installing [assetName] of [latestVersion] over the
     * running [currentVersion] (versionCode [currentCode]) would be
     * a versionCode downgrade Android refuses: the same version
     * under the base*10+offset scheme, where the asset's offset is
     * lower than the running build's — in practice the universal
     * asset (…0) over an arm64 split install (…1), which happens
     * if a release is missing its split asset. A newer version
     * always carries a higher base, so it is never blocked; builds
     * before the scheme (v0.2.10 and earlier) are not judged by it.
     */
    fun isDowngradeAsset(
        currentVersion: String,
        currentCode: Long,
        latestVersion: String,
        assetName: String
    ): Boolean {
        if (currentCode <= 0) return false
        if (compareVersions(latestVersion, currentVersion) != 0) return false
        if (compareVersions(currentVersion, "0.2.11") < 0) return false
        val offset = assetAbiOffset(assetName) ?: return false
        return offset < (currentCode % 10).toInt()
    }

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
        manual: Boolean,
        currentCode: Long = 0,
        assetName: String = ""
    ): Decision {
        // Split→universal guard first, manual checks included: a
        // same-version asset Android would refuse as a downgrade
        // must never be offered, or every check re-downloads it and
        // re-presents a doomed installer.
        if (isDowngradeAsset(current, currentCode, latest, assetName)) {
            return Decision.BLOCKED_DOWNGRADE
        }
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


    // --- Auto-update policy (pure, unit-tested) ---

    enum class AutoAction { PRESENT, DEFER_BUSY, DEFER_COOLDOWN }

    /** Whether the system installer may be presented right now.
     *  This gates presentation only — downloading and verifying a
     *  wanted build happen immediately, busy or not. [busy] is
     *  fullscreen / app-not-in-front; there is no
     *  editing wait. */
    fun autoAction(
        nowMs: Long,
        busy: Boolean,
        fingerprint: String,
        lastPresentedFingerprint: String,
        lastPresentedAtMs: Long
    ): AutoAction = when {
        fingerprint.isNotEmpty() && fingerprint == lastPresentedFingerprint &&
            nowMs - lastPresentedAtMs < 24L * 60 * 60 * 1000 -> AutoAction.DEFER_COOLDOWN
        busy -> AutoAction.DEFER_BUSY
        else -> AutoAction.PRESENT
    }

    /** Periodic re-check while open: ~6 h plus up to 30 min jitter. */
    fun periodicDelayMs(seed: Long): Long =
        6L * 60 * 60 * 1000 + Math.floorMod(seed, 30L) * 60_000L

    /** Failure backoff: 15 min doubling to a 6 h cap, + up to 10% jitter. */
    fun backoffDelayMs(failures: Int, seed: Long): Long {
        val shift = (failures - 1).coerceIn(0, 5)
        val base = minOf(15L * 60 * 1000 shl shift, 6L * 60 * 60 * 1000)
        return base + Math.floorMod(seed + failures * 7919L, base / 10 + 1)
    }

    /** Cold-start jitter so the first check never competes with launch. */
    fun initialDelayMs(seed: Long): Long = 3_000L + Math.floorMod(seed, 7_000L)

    /** Warm-resume recheck: returning to the app more than ~1 h
     *  after the last check attempt checks promptly instead of
     *  waiting out the ~6 h periodic timer (or a failure backoff).
     *  No recorded check yet means the cold-start check is still
     *  coming, so resume does not double it. */
    fun shouldRecheckOnResume(nowMs: Long, lastCheckAtMs: Long): Boolean =
        lastCheckAtMs > 0 && nowMs - lastCheckAtMs >= 60L * 60 * 1000

    /** Records a check attempt (any fetch of the latest release). */
    fun recordCheckAttempt(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_CHECK_AT, System.currentTimeMillis()).apply()
    }

    fun lastCheckAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK_AT, 0L)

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

    /** Stable per-device seed for check jitter. */
    fun deviceSeed(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var seed = prefs.getLong(KEY_SEED, 0L)
        if (seed == 0L) {
            seed = Random.nextLong().let { if (it == 0L) 1L else it }
            prefs.edit().putLong(KEY_SEED, seed).apply()
        }
        return seed
    }

    /** One-line update status for the About/diagnostics section. */
    fun recordStatus(context: Context, status: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STATUS, status)
            .putLong(KEY_STATUS_AT, System.currentTimeMillis()).apply()
        Diagnostics.log("update", "status: $status")
    }

    fun statusLine(context: Context, version: String = ""): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val status = prefs.getString(KEY_STATUS, "") ?: ""
        val at = maxOf(prefs.getLong(KEY_STATUS_AT, 0L), lastCheckAt(context))
        val whenText = if (at > 0) {
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                .format(java.util.Date(at))
        } else "never"
        val result = status.ifEmpty { "not checked yet this install" }
        return "fleet: PhotoCraft Express $version role=android " +
            "last-update-check=$whenText result=$result (installed $version " +
            "fp=${shortFingerprint(installedFingerprint(context))})"
    }

    /**
     * Compact update state for the diagnostics health line: last
     * check result plus the installed-asset fingerprint prefix.
     */
    fun compactStatus(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val status = (prefs.getString(KEY_STATUS, "") ?: "")
            .ifEmpty { "not checked yet" }
        return "$status fp=${shortFingerprint(installedFingerprint(context))}"
    }

    // --- Pre-update environment check (warn-only, logged) ---
    // A nearly-full disk and a badly skewed clock are the two
    // environment faults that make an update fail confusingly
    // (truncated download / installer refusal, TLS or "asset from
    // the future" weirdness). Both are checked before a download
    // and only ever logged as warnings — they never block an
    // update the user or the auto-updater asked for.

    /** Parses an HTTP Date header (RFC 1123, GMT). Null if absent/bad. */
    fun parseHttpDate(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        return try {
            java.text.SimpleDateFormat(
                "EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US
            ).apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }
                .parse(header.trim())?.time
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Pure pre-update warnings. Disk: an update needs roughly the
     * download + rollback stash + installer headroom, ~3x the APK
     * (or a flat 150 MB when the asset size is unknown). Clock:
     * skew vs GitHub beyond 5 minutes is worth naming. Empty list
     * means the environment looks fine. Warn-only by design.
     */
    fun preUpdateWarnings(
        freeBytes: Long,
        assetSizeBytes: Long,
        clockSkewMs: Long?
    ): List<String> {
        val warnings = mutableListOf<String>()
        val needed = if (assetSizeBytes > 0) assetSizeBytes * 3
            else 150L * 1024 * 1024
        if (freeBytes in 0 until needed) {
            warnings += "low free disk: ${freeBytes / (1024 * 1024)}MB free, " +
                "update wants ~${needed / (1024 * 1024)}MB headroom"
        }
        if (clockSkewMs != null && kotlin.math.abs(clockSkewMs) > 5 * 60_000L) {
            warnings += "clock skew vs GitHub ${clockSkewMs / 1000}s " +
                "(device clock ${if (clockSkewMs > 0) "ahead" else "behind"})"
        }
        return warnings
    }

    /** Records clock skew measured against GitHub's Date header. */
    fun recordClockSkew(context: Context, skewMs: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_CLOCK_SKEW_MS, skewMs)
            .putLong(KEY_CLOCK_SKEW_AT, System.currentTimeMillis()).apply()
    }

    /** Last measured skew, or null if none / measured over 6 h ago. */
    fun lastClockSkewMs(context: Context): Long? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong(KEY_CLOCK_SKEW_AT, 0L)
        if (at == 0L || System.currentTimeMillis() - at > 6L * 60 * 60 * 1000) {
            return null
        }
        return prefs.getLong(KEY_CLOCK_SKEW_MS, 0L)
    }

    /**
     * Logs the pre-update environment check (free disk where the
     * download lands, clock skew vs GitHub from the last check).
     * Warn-only: the caller proceeds regardless. Call off the main
     * thread (StatFs).
     */
    fun logPreUpdateCheck(context: Context, info: ReleaseInfo) {
        try {
            val freeBytes = try {
                StatFs(context.cacheDir.absolutePath).availableBytes
            } catch (e: Exception) {
                -1L
            }
            val skewMs = lastClockSkewMs(context)
            val warnings = preUpdateWarnings(freeBytes, info.assetSize, skewMs)
            Diagnostics.log(
                "update",
                "pre-update check: freeDisk=" +
                    (if (freeBytes >= 0) "${freeBytes / (1024 * 1024)}MB" else "unknown") +
                    " asset=${info.assetSize} bytes clockSkewVsGitHub=" +
                    (skewMs?.let { "${it / 1000}s" } ?: "unknown") +
                    if (warnings.isEmpty()) " warnings=none"
                    else " WARNINGS (continuing anyway): " +
                        warnings.joinToString("; ")
            )
        } catch (e: Exception) {
            // Warn-only diagnostics must never block an update.
        }
    }

    fun recordAutoPresented(context: Context, fingerprint: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_AUTO_PRESENTED_FP, fingerprint)
            .putLong(KEY_AUTO_PRESENTED_AT, System.currentTimeMillis()).commit()
    }

    fun lastAutoPresented(context: Context): Pair<String, Long> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return (prefs.getString(KEY_AUTO_PRESENTED_FP, "") ?: "") to
            prefs.getLong(KEY_AUTO_PRESENTED_AT, 0L)
    }

    data class Changelog(val version: String, val notes: String)

    /** Remember the notes to show once, after this install lands. */
    fun recordPendingChangelog(context: Context, info: ReleaseInfo) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CHANGELOG_VERSION, info.versionName)
            .putString(KEY_CHANGELOG_NOTES, info.notes)
            .putLong(KEY_CHANGELOG_WITNESS, packageLastUpdateTime(context))
            .commit()
    }

    /**
     * The changelog to show now, or null. Only once the running build
     * is the recorded version AND the package actually changed since
     * the installer was launched (a cancelled prompt shows nothing).
     */
    fun pendingChangelog(context: Context, currentVersion: String): Changelog? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val version = prefs.getString(KEY_CHANGELOG_VERSION, "") ?: ""
        if (version.isEmpty() || compareVersions(version, currentVersion) != 0) return null
        val witness = prefs.getLong(KEY_CHANGELOG_WITNESS, 0L)
        if (witness == 0L || packageLastUpdateTime(context) == witness) return null
        return Changelog(version, prefs.getString(KEY_CHANGELOG_NOTES, "") ?: "")
    }

    fun clearChangelog(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_CHANGELOG_VERSION).remove(KEY_CHANGELOG_NOTES)
            .remove(KEY_CHANGELOG_WITNESS).apply()
    }

    // --- Rollback stash ---
    // Android refuses to install a lower versionCode over a higher
    // one, so rollback can only reinstall a same-or-higher build —
    // in practice undoing a same-version patch. The stash is the
    // currently installed APK, copied before an update installs.

    private fun rollbackFile(context: Context): File =
        File(File(context.filesDir, "updates").apply { mkdirs() }, "previous.apk")

    /** Copies the installed APK aside (skipped if already stashed for
     *  this exact package state). Call off the main thread. */
    fun stashCurrentApk(context: Context, currentVersion: String) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val witness = packageLastUpdateTime(context)
            val file = rollbackFile(context)
            if (file.isFile && prefs.getLong(KEY_ROLLBACK_WITNESS, 0L) == witness &&
                witness != 0L
            ) return
            val source = File(context.applicationInfo.sourceDir)
            if (!source.isFile) return
            val tmp = File(file.parentFile, "previous.apk.part")
            source.inputStream().use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            }
            if (!tmp.renameTo(file)) { tmp.delete(); return }
            val code = currentVersionCode(context)
            prefs.edit()
                .putString(KEY_ROLLBACK_VERSION, currentVersion)
                .putLong(KEY_ROLLBACK_CODE, code)
                .putLong(KEY_ROLLBACK_WITNESS, witness).apply()
            Diagnostics.log(
                "update", "rollback stash saved: $currentVersion ($code), ${file.length()} bytes"
            )
        } catch (e: Exception) {
            Diagnostics.error("update", "rollback stash failed", e)
        }
    }

    /** Stashed version, when a rollback APK is on disk. */
    fun rollbackVersion(context: Context): String? {
        val v = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ROLLBACK_VERSION, "") ?: ""
        return if (v.isNotEmpty() && rollbackFile(context).isFile) v else null
    }

    /** True only when Android would accept the stash (no downgrade). */
    fun canRollback(context: Context): Boolean {
        if (rollbackVersion(context) == null) return false
        val stashCode = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_ROLLBACK_CODE, 0L)
        val currentCode = currentVersionCode(context)
        return stashCode > 0 && currentCode > 0 && stashCode >= currentCode &&
            packageLastUpdateTime(context) !=
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_ROLLBACK_WITNESS, 0L)
    }

    /** Hands the stashed APK to the system installer. */
    fun installRollback(context: Context): Boolean {
        val file = rollbackFile(context)
        if (!file.isFile) return false
        Diagnostics.log("update", "rollback installer launched for ${rollbackVersion(context)}")
        return installApk(context, file)
    }

    // --- Retained-APK cleanup ---
    // A verified download (37 MB arm64 / 59 MB universal) and the
    // rollback stash (a copy of the previous installed APK) used to
    // sit on disk forever after an update landed. They are deleted
    // once they provably have no job left — never while the
    // first-launch crash watch could still need the stash, and
    // never a download that is still waiting to install.

    /**
     * Pure rule for one file in cache/updates. Delete when it is
     * an older version than the running build (useless), or when
     * it is exactly the asset this install came from (same name
     * and size as the installed fingerprint) and no crash watch is
     * active — that build is installed and healthy. A same-version
     * file that is not the installed asset is a patch download
     * still waiting to install, and a newer-version file is a
     * pending update; both stay, as do their .part resumes.
     */
    fun shouldDeleteDownloadedApk(
        fileName: String,
        fileSize: Long,
        currentVersion: String,
        installedFingerprint: String,
        watchActive: Boolean
    ): Boolean {
        val baseName = fileName.removeSuffix(".part")
        val version = fingerprintVersion(baseName) ?: return false
        val cmp = compareVersions(version, currentVersion)
        if (cmp < 0) return true
        if (cmp > 0 || watchActive || fileName.endsWith(".part")) return false
        val installedName = installedFingerprint.substringBefore("|")
        val installedSize = installedFingerprint.split("|")
            .getOrNull(1)?.toLongOrNull() ?: -1L
        return baseName == installedName && fileSize == installedSize
    }

    /**
     * Pure rule for the rollback stash. Delete when Android could
     * never install it (lower versionCode than the running build)
     * or it is a copy of the running build itself (witness
     * unchanged), and — the healthy-install case — once a launch
     * has stayed healthy with no crash watch active. While the
     * watch is active the stash stays: it is the rollback.
     */
    fun shouldDeleteRollbackStash(
        watchActive: Boolean,
        healthyConfirmed: Boolean,
        stashCode: Long,
        currentCode: Long,
        stashWitness: Long,
        currentLastUpdateTime: Long
    ): Boolean {
        if (stashCode > 0 && currentCode > 0 && stashCode < currentCode) return true
        if (stashWitness != 0L && stashWitness == currentLastUpdateTime) return true
        return healthyConfirmed && !watchActive
    }

    /**
     * Deletes retained update APKs that [shouldDeleteDownloadedApk]
     * and [shouldDeleteRollbackStash] clear, returning bytes freed.
     * Call off the main thread; safe to call on every launch (it is
     * a no-op when nothing is retained). [healthyConfirmed] is true
     * only after this launch stayed healthy ~15 seconds.
     */
    fun cleanupRetainedApks(
        context: Context,
        currentVersion: String,
        healthyConfirmed: Boolean
    ): Long {
        var freed = 0L
        try {
            val watchActive = firstLaunchWatchFingerprint(context).isNotEmpty()
            val installed = installedFingerprint(context)
            val cacheDir = File(context.cacheDir, "updates")
            cacheDir.listFiles()?.forEach { file ->
                if (file.isFile && shouldDeleteDownloadedApk(
                        file.name, file.length(), currentVersion,
                        installed, watchActive
                    )
                ) {
                    val size = file.length()
                    if (file.delete()) freed += size
                }
            }
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stash = rollbackFile(context)
            if (stash.isFile && shouldDeleteRollbackStash(
                    watchActive = watchActive,
                    healthyConfirmed = healthyConfirmed,
                    stashCode = prefs.getLong(KEY_ROLLBACK_CODE, 0L),
                    currentCode = currentVersionCode(context),
                    stashWitness = prefs.getLong(KEY_ROLLBACK_WITNESS, 0L),
                    currentLastUpdateTime = packageLastUpdateTime(context)
                )
            ) {
                val size = stash.length()
                if (stash.delete()) {
                    freed += size
                    prefs.edit()
                        .remove(KEY_ROLLBACK_VERSION)
                        .remove(KEY_ROLLBACK_CODE)
                        .remove(KEY_ROLLBACK_WITNESS)
                        .apply()
                }
            }
            if (freed > 0) {
                Diagnostics.log(
                    "update", "retained update APKs cleaned up: $freed bytes freed"
                )
            }
        } catch (e: Exception) {
            Diagnostics.error("update", "retained APK cleanup failed", e)
        }
        return freed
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

    fun currentVersionCode(context: Context): Long = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        // longVersionCode is API 28+; minSdk is 26.
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (e: Exception) {
        0L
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
     * prompt), so the patch is offered again. Promotion also arms
     * the first-launch crash watch for the new build.
     *
     * This must run synchronously at startup (onCreate, before the
     * cold-start jitter and before any network fetch — the Toolbox
     * ordering): previously it only ran inside decide(), after a
     * successful fetch, so a new build that crash-looped before its
     * first check completed (or with no network) was never watched
     * and its crashes were never counted. Writes commit
     * synchronously: an apply() could still be in flight when the
     * crash this watch exists to count kills the process.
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
            Diagnostics.log("update", "install confirmed (landed) for ${fingerprintVersion(pending)} fp=${shortFingerprint(pending)}; baselined, crash watch armed")
            prefs.edit()
                .putString(KEY_INSTALLED_FINGERPRINT, pending)
                .putString(KEY_FIRST_LAUNCH_FP, pending)
                .putInt(KEY_FIRST_LAUNCH_ATTEMPTS, 0)
                .remove(KEY_PENDING_FINGERPRINT)
                .remove(KEY_PENDING_LAST_UPDATE_TIME)
                .commit()
        } else {
            Diagnostics.log("update", "pending install not confirmed (installer cancelled?); dropped")
            clearPendingInstall(context)
        }
    }

    enum class FirstLaunchAction { NONE, WATCHING, ROLLBACK }

    /** Pure first-launch decision: two crash launches before one
     *  healthy launch means roll back; a quick close never counts. */
    fun firstLaunchAction(
        watchFingerprint: String,
        attempts: Int,
        crashed: Boolean
    ): FirstLaunchAction {
        if (watchFingerprint.isEmpty()) return FirstLaunchAction.NONE
        val after = attempts + if (crashed) 1 else 0
        return if (after >= 2) FirstLaunchAction.ROLLBACK
        else FirstLaunchAction.WATCHING
    }

    fun firstLaunchWatchFingerprint(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FIRST_LAUNCH_FP, "") ?: ""

    fun clearFirstLaunch(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_FIRST_LAUNCH_FP)
            .remove(KEY_FIRST_LAUNCH_ATTEMPTS)
            .commit()
    }

    /**
     * Settles the first-launch watch for this opening. ROLLBACK
     * means the new build crash-looped: the caller presents the
     * stashed previous build (same-or-higher versionCode only).
     * WATCHING means the caller should clear the watch once this
     * launch has stayed healthy ~15 seconds.
     */
    fun checkFirstLaunch(context: Context): FirstLaunchAction {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val watchFp = prefs.getString(KEY_FIRST_LAUNCH_FP, "") ?: ""
        val crashed = Diagnostics.consumeCrashMarker(context)
        val attempts = prefs.getInt(KEY_FIRST_LAUNCH_ATTEMPTS, 0)
        val action = firstLaunchAction(watchFp, attempts, crashed)
        when (action) {
            FirstLaunchAction.ROLLBACK -> {
                Diagnostics.log(
                    "update",
                    "new build crashed on first launches; rolling back if Android allows"
                )
                clearFirstLaunch(context)
            }
            FirstLaunchAction.WATCHING -> {
                // Commit, not apply: the count must survive the
                // crash it is counting.
                prefs.edit()
                    .putInt(
                        KEY_FIRST_LAUNCH_ATTEMPTS,
                        attempts + if (crashed) 1 else 0
                    )
                    .commit()
            }
            FirstLaunchAction.NONE -> {}
        }
        return action
    }

    /** True when a downloaded archive really is this app at the
     *  version the release promised — never a swapped asset — and
     *  not a versionCode downgrade Android would refuse (the
     *  universal-over-split case, checked again on the real
     *  archive in case the asset name ever surprises us). */
    fun archiveMatches(
        archivePackage: String?,
        archiveVersion: String?,
        expectedPackage: String,
        expectedVersion: String,
        archiveCode: Long = 0,
        currentCode: Long = 0
    ): Boolean =
        archivePackage == expectedPackage &&
            archiveVersion != null &&
            compareVersions(archiveVersion, expectedVersion) == 0 &&
            !(archiveCode > 0 && currentCode > 0 && archiveCode < currentCode)

    private fun archiveProblem(context: Context, file: File, info: ReleaseInfo): String? {
        val archive = try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        } catch (e: Exception) {
            null
        }
        val archiveCode = archive?.let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode
            else @Suppress("DEPRECATION") it.versionCode.toLong()
        } ?: 0L
        return if (archiveMatches(
                archive?.packageName, archive?.versionName,
                context.packageName, info.versionName,
                archiveCode, currentVersionCode(context)
            )
        ) null
        else "Downloaded APK is not an installable PhotoCraft Express ${info.versionName} build."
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
            manual = manual,
            currentCode = currentVersionCode(context),
            assetName = latest.assetName
        )
        Diagnostics.log(
            "update",
            "check ${if (manual) "manual" else "launch"}: current=$currentVersion " +
                "latest=${latest.versionName} asset=${latest.assetName} " +
                "size=${latest.assetSize} decision=$result " +
                "installedFp=${shortFingerprint(installed)} " +
                "latestFp=${shortFingerprint(latest.fingerprint)}"
        )
        return result
    }

    /**
     * Parses a GitHub "latest release" JSON body. Null on bad input.
     * Prefers the arm64 split asset on arm64 devices (roughly 20 MB
     * smaller: no armeabi-v7a native libraries); everyone else, and
     * any release without a split, gets the universal asset.
     */
    fun parseLatest(json: String, supportedAbis: List<String> = emptyList()): ReleaseInfo? {
        return try {
            val obj = JSONObject(json)
            val tag = obj.optString("tag_name", "")
            if (tag.isEmpty()) return null
            val version = tag.removePrefix("v")
            val wanted = buildList {
                if ("arm64-v8a" in supportedAbis) add(abiAssetName(version, "arm64-v8a"))
                add(expectedAssetName(version))
            }
            var apkUrl: String? = null
            var assetName = ""
            var assetSize = 0L
            var assetUpdatedAt = ""
            var assetDigest = ""
            var deltaManifestUrl: String? = null
            val deltaAssetUrls = mutableMapOf<String, String>()
            val assets = obj.optJSONArray("assets")
            if (assets != null) {
                for (want in wanted) {
                    var found = false
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        // Exact asset name for this release, same
                        // strictness as the desktop updater.
                        if (a.optString("name", "") == want) {
                            apkUrl = a.optString("browser_download_url", null)
                            assetName = want
                            assetSize = a.optLong("size", 0)
                            assetUpdatedAt = a.optString("updated_at", "")
                            assetDigest = a.optString("digest", "")
                            found = true
                            break
                        }
                    }
                    if (found) break
                }
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val url = a.optString("browser_download_url", null)
                        ?: continue
                    val name = a.optString("name", "")
                    if (name == "delta-manifest.json") deltaManifestUrl = url
                    if (name.endsWith(".bsdiff")) deltaAssetUrls[name] = url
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
                assetDigest = assetDigest,
                deltaManifestUrl = deltaManifestUrl,
                deltaAssetUrls = deltaAssetUrls
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Fetches the latest release from GitHub. Null on any failure.
     *  Records the attempt time, which the warm-resume recheck
     *  measures from. */
    suspend fun fetchLatest(context: Context): ReleaseInfo? = withContext(Dispatchers.IO) {
        recordCheckAttempt(context)
        try {
            val url = URL("https://api.github.com/repos/$REPO/releases/latest")
            val conn = url.openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "PhotoCraftExpress")
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            // Clock skew vs GitHub, from the response Date header:
            // recorded for the pre-update check (warn-only there).
            parseHttpDate(conn.getHeaderField("Date"))?.let { serverMs ->
                val skewMs = System.currentTimeMillis() - serverMs
                recordClockSkew(context, skewMs)
                if (kotlin.math.abs(skewMs) > 60_000L) {
                    Diagnostics.log(
                        "update",
                        "clock skew vs GitHub ${skewMs / 1000}s"
                    )
                }
            }
            if (conn.responseCode != 200) {
                Diagnostics.error("update", "check failed: GitHub HTTP ${conn.responseCode}")
                return@withContext null
            }
            val body = conn.inputStream.bufferedReader().readText()
            conn.disconnect()
            val info = parseLatest(body, Build.SUPPORTED_ABIS?.toList() ?: emptyList())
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
     * against GitHub's published digest — required, fail-closed:
     * no digest, no install. Null when OK,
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
        val wantSha = info.assetDigest.trim().lowercase()
            .removePrefix("sha256:")
        if (wantSha.length != 64 || wantSha.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            return "This release has no SHA-256 digest to verify against, so it was not installed."
        }
        if (!sha256Hex(file).equals(wantSha, ignoreCase = true)) {
            return "Downloaded APK SHA-256 does not match GitHub's digest."
        }
        return null
    }

    /**
     * Delta path (patched 2026-12-31): if this release carries a
     * delta-manifest.json and an APK already on the device (the
     * installed copy, else the rollback stash) hashes to one of
     * its `from_sha256` entries, download the bsdiff delta,
     * reconstruct the new APK into [file], and verify it exactly
     * like a full download. True only when [file] is verified;
     * any failure logs its reason and returns false so the caller
     * does the normal full download. Never throws.
     */
    private fun tryDeltaDownload(
        context: Context,
        info: ReleaseInfo,
        dir: File,
        file: File
    ): Boolean {
        val startedAt = System.currentTimeMillis()
        val manifestUrl = info.deltaManifestUrl
        if (manifestUrl.isNullOrEmpty() || info.assetName.isEmpty() ||
            info.assetDigest.isEmpty()
        ) {
            Diagnostics.log(
                "update",
                "delta update: not offered " +
                    "(manifest=${manifestUrl != null}); full download"
            )
            return false
        }
        val deltaFile = File(dir, "update.bsdiff.part")
        val rebuilt = File(dir, file.name + ".rebuilt")
        try {
            val manifest = parseDeltaManifest(httpGetCapped(manifestUrl))
            val bases = listOf(
                "installed" to File(context.applicationInfo.sourceDir),
                "rollback-stash" to rollbackFile(context)
            )
            var chosen: Triple<DeltaEntry, File, String>? = null
            var lastReason = "no-base"
            for ((label, base) in bases) {
                if (!base.isFile) continue
                val hashStarted = System.currentTimeMillis()
                val baseSha = deltaSha256Hex(base)
                Diagnostics.log(
                    "update",
                    "delta update: $label base ${base.length()} bytes " +
                        "sha=${baseSha.take(12)}… hashed in " +
                        "${System.currentTimeMillis() - hashStarted}ms"
                )
                val (entry, reason) = selectDelta(
                    manifest, "photocraftexpress", info.versionName,
                    info.assetName, info.assetDigest, baseSha, base.length()
                )
                lastReason = reason
                if (entry != null) {
                    chosen = Triple(entry, base, label)
                    break
                }
            }
            val (entry, base, label) = chosen ?: run {
                Diagnostics.log(
                    "update",
                    "delta update: no usable delta ($lastReason); full download"
                )
                return false
            }
            val deltaUrl = info.deltaAssetUrls[entry.deltaAsset] ?: run {
                Diagnostics.log(
                    "update",
                    "delta update: ${entry.deltaAsset} not in release " +
                        "assets; full download"
                )
                return false
            }
            Diagnostics.log(
                "update",
                "delta update: downloading ${entry.deltaSize} bytes " +
                    "instead of ${info.assetSize} (base=$label)"
            )
            downloadToFile(deltaUrl, deltaFile)
            if (deltaFile.length() != entry.deltaSize ||
                deltaSha256Hex(deltaFile) != entry.deltaSha256
            ) {
                Diagnostics.log(
                    "update",
                    "delta update: delta file failed size/hash check; " +
                        "full download"
                )
                return false
            }
            applyBsdiffPatch(base, deltaFile, rebuilt)
            // The rebuilt file carries the expected asset name for
            // verifyDownload's exact-name check.
            if (file.exists()) file.delete()
            if (!rebuilt.renameTo(file)) {
                Diagnostics.log(
                    "update",
                    "delta update: could not finalize APK; full download"
                )
                return false
            }
            val problem = verifyDownload(file, info)
                ?: archiveProblem(context, file, info)
            if (problem != null) {
                Diagnostics.log(
                    "update",
                    "delta update: reconstructed APK failed " +
                        "verification ($problem); full download"
                )
                file.delete()
                return false
            }
            Diagnostics.log(
                "update",
                "delta update: reconstructed and verified " +
                    "${file.length()} bytes from a ${entry.deltaSize}-byte " +
                    "delta in ${System.currentTimeMillis() - startedAt}ms"
            )
            return true
        } catch (e: Exception) {
            Diagnostics.error(
                "update",
                "delta update failed; falling back to full download",
                e
            )
            return false
        } finally {
            deltaFile.delete()
            rebuilt.delete()
        }
    }

    /** GET with a hard size cap (the delta manifest is small). */
    private fun httpGetCapped(url: String, maxBytes: Int = 1024 * 1024): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", "PhotoCraftExpress")
        try {
            if (conn.responseCode != 200) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size > maxBytes) {
                throw IllegalStateException("response over $maxBytes bytes")
            }
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadToFile(url: String, dest: File) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 60000
        conn.setRequestProperty("User-Agent", "PhotoCraftExpress")
        try {
            if (conn.responseCode != 200) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Downloads the release APK into cache/updates/ and verifies it.
     * A previously downloaded file that still verifies is reused
     * (no re-download on retry); an interrupted download resumes
     * with a Range request when the server allows it. Returns the
     * file on success; null on failure (a file that fails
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
        // Free-disk + clock-skew check, warn-only and logged,
        // before any download (or cache reuse) starts.
        logPreUpdateCheck(context, info)
        try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val file = File(dir, info.assetName.ifEmpty { expectedAssetName(info.versionName) })
            if (file.isFile && verifyDownload(file, info) == null &&
                archiveProblem(context, file, info) == null
            ) {
                Diagnostics.log("update", "download reused verified cache (${file.length()} bytes)")
                return@withContext file
            }
            // Delta first when offered and the on-device base
            // matches; any failure logs its reason and falls
            // through to the full download below.
            if (tryDeltaDownload(context, info, dir, file)) {
                return@withContext file
            }
            val part = File(dir, file.name + ".part")
            if (info.assetSize > 0 && part.length() >= info.assetSize) part.delete()
            val resumeFrom = if (part.isFile) part.length() else 0L
            val startedAt = System.currentTimeMillis()
            Diagnostics.log(
                "update",
                "download start: v${info.versionName} (${info.assetSize} bytes" +
                    (if (resumeFrom > 0) ", resuming at $resumeFrom" else "") + ")"
            )
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            if (resumeFrom > 0) conn.setRequestProperty("Range", "bytes=$resumeFrom-")
            val code = conn.responseCode
            if (code != 200 && code != 206) {
                Diagnostics.error("update", "download failed: HTTP $code")
                onError("Download failed.")
                return@withContext null
            }
            val append = code == 206 && resumeFrom > 0
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { output -> input.copyTo(output) }
            }
            conn.disconnect()
            if (file.exists()) file.delete()
            if (!part.renameTo(file)) {
                Diagnostics.error("update", "download failed: could not finalize file")
                onError("Download failed.")
                return@withContext null
            }
            val problem = verifyDownload(file, info)
                ?: archiveProblem(context, file, info)
            if (problem != null) {
                Diagnostics.error("update", "download verification failed: $problem")
                file.delete()
                onError(problem)
                return@withContext null
            }
            Diagnostics.log(
                "update",
                "download ok and verified: v${info.versionName} " +
                    "(${file.length()} bytes) in " +
                    "${System.currentTimeMillis() - startedAt}ms"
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
            Diagnostics.log("update", "installer launched (${apkFile.length()} bytes)")
            true
        } catch (e: Exception) {
            Diagnostics.error("update", "installer launch failed", e)
            false
        }
    }
}
