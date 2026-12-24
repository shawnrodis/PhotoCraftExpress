package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.ui.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.time.Instant

/**
 * v0.2.10 tests: patch detection matching the desktop updater —
 * fingerprint (name|size|updated_at|digest), per-asset dismissal,
 * baseline handling, and verified downloads (size + SHA-256 vs
 * GitHub's digest). Pure logic and temp files only.
 */
class UpdateCheckerTest {

    private fun fp(version: String, size: Long = 100, updated: String = "2026-12-19T00:00:00Z", digest: String = "sha256:abc") =
        UpdateChecker.assetFingerprint(UpdateChecker.expectedAssetName(version), size, updated, digest)

    @Test
    fun fingerprintFormatAndVersion() {
        assertEquals(
            "PhotoCraftExpress_v0.2.10.apk|100|2026-12-19T00:00:00Z|sha256:abc",
            fp("0.2.10")
        )
        assertEquals("0.2.10", UpdateChecker.fingerprintVersion(fp("0.2.10")))
        assertNull(UpdateChecker.fingerprintVersion(""))
        assertNull(UpdateChecker.fingerprintVersion("other.apk|1|x|y"))
    }

    @Test
    fun newerVersionAvailableUnlessDismissedSilently() {
        val f = fp("0.2.11")
        assertEquals(
            UpdateChecker.Decision.AVAILABLE,
            UpdateChecker.decision("0.2.10", "0.2.11", f, fp("0.2.10"), "", manual = false)
        )
        assertEquals(
            UpdateChecker.Decision.DISMISSED,
            UpdateChecker.decision("0.2.10", "0.2.11", f, fp("0.2.10"), f, manual = false)
        )
        // Manual checks always show it.
        assertEquals(
            UpdateChecker.Decision.AVAILABLE,
            UpdateChecker.decision("0.2.10", "0.2.11", f, fp("0.2.10"), f, manual = true)
        )
        // A re-patched asset (different fingerprint) asks again.
        val f2 = fp("0.2.11", size = 101)
        assertEquals(
            UpdateChecker.Decision.AVAILABLE,
            UpdateChecker.decision("0.2.10", "0.2.11", f2, fp("0.2.10"), f, manual = false)
        )
    }

    @Test
    fun sameVersionDifferentFingerprintIsPatch() {
        val installed = fp("0.2.10")
        val patched = fp("0.2.10", size = 101, updated = "2026-12-20T00:00:00Z", digest = "sha256:def")
        assertEquals(
            UpdateChecker.Decision.PATCH_AVAILABLE,
            UpdateChecker.decision("0.2.10", "0.2.10", patched, installed, "", manual = false)
        )
        assertEquals(
            UpdateChecker.Decision.DISMISSED,
            UpdateChecker.decision("0.2.10", "0.2.10", patched, installed, patched, manual = false)
        )
        assertEquals(
            UpdateChecker.Decision.PATCH_AVAILABLE,
            UpdateChecker.decision("0.2.10", "0.2.10", patched, installed, patched, manual = true)
        )
        assertEquals(
            UpdateChecker.Decision.UP_TO_DATE,
            UpdateChecker.decision("0.2.10", "0.2.10", installed, installed, "", manual = false)
        )
    }

    @Test
    fun neverDowngrades() {
        assertEquals(
            UpdateChecker.Decision.OLDER,
            UpdateChecker.decision("0.2.10", "0.2.9", fp("0.2.9"), fp("0.2.10"), "", manual = true)
        )
        assertTrue(UpdateChecker.isNewer("v0.2.10", "0.2.9"))
        assertFalse(UpdateChecker.isNewer("0.2.9", "0.2.10"))
    }

    @Test
    fun baselineRules() {
        // Never recorded, same version: baseline, no phantom patch.
        assertTrue(UpdateChecker.needsBaseline("0.2.10", "0.2.10", ""))
        // Recorded for another version (installed by hand): re-baseline.
        assertTrue(UpdateChecker.needsBaseline("0.2.10", "0.2.10", fp("0.2.9")))
        // Recorded for this version: keep it, patch can be detected.
        assertFalse(UpdateChecker.needsBaseline("0.2.10", "0.2.10", fp("0.2.10")))
        // Newer release pending: no baseline reset.
        assertFalse(UpdateChecker.needsBaseline("0.2.10", "0.2.11", ""))
        assertFalse(UpdateChecker.needsBaseline("0.2.10", "0.2.9", ""))
    }

    @Test
    fun pendingPromotesOnlyWhenPackageChanged() {
        val pending = fp("0.2.10", size = 101)
        // Install really happened: lastUpdateTime moved, same version.
        assertTrue(
            UpdateChecker.shouldPromotePending(pending, 1000L, 2000L, "0.2.10")
        )
        // Cancelled installer prompt: witness unchanged, no baseline.
        assertFalse(
            UpdateChecker.shouldPromotePending(pending, 1000L, 1000L, "0.2.10")
        )
        // No witness recorded / unreadable: never promote blind.
        assertFalse(
            UpdateChecker.shouldPromotePending(pending, 0L, 2000L, "0.2.10")
        )
        assertFalse(
            UpdateChecker.shouldPromotePending(pending, 1000L, 0L, "0.2.10")
        )
        assertFalse(
            UpdateChecker.shouldPromotePending("", 1000L, 2000L, "0.2.10")
        )
        // Package changed to a different version than the pending
        // asset (installed by hand): do not claim the pending asset.
        assertFalse(
            UpdateChecker.shouldPromotePending(fp("0.2.11"), 1000L, 2000L, "0.2.10")
        )
        // Newer-version update installed: promotes once running it.
        assertTrue(
            UpdateChecker.shouldPromotePending(fp("0.2.11"), 1000L, 2000L, "0.2.11")
        )
    }

    @Test
    fun parseLatestPicksExactAssetWithFingerprintFields() {
        val json = """
            {"tag_name":"v0.2.10","body":"notes","assets":[
              {"name":"PhotoCraftExpress_v0.2.9.apk","size":1,"updated_at":"x","digest":"sha256:old","browser_download_url":"https://example.invalid/old.apk"},
              {"name":"PhotoCraftExpress_v0.2.10.apk","size":12345,"updated_at":"2026-12-19T01:02:03Z","digest":"sha256:beef","browser_download_url":"https://example.invalid/new.apk"},
              {"name":"notes.txt","size":2,"updated_at":"x","digest":"","browser_download_url":"https://example.invalid/n.txt"}
            ]}
        """.trimIndent()
        val info = UpdateChecker.parseLatest(json)
        assertNotNull(info)
        info!!
        assertEquals("0.2.10", info.versionName)
        assertEquals("PhotoCraftExpress_v0.2.10.apk", info.assetName)
        assertEquals(12345L, info.assetSize)
        assertEquals("2026-12-19T01:02:03Z", info.assetUpdatedAt)
        assertEquals("sha256:beef", info.assetDigest)
        assertEquals(
            "PhotoCraftExpress_v0.2.10.apk|12345|2026-12-19T01:02:03Z|sha256:beef",
            info.fingerprint
        )
        assertNull(UpdateChecker.parseLatest("not json"))
        assertNull(UpdateChecker.parseLatest("{}"))
    }

    private fun tempApk(name: String, bytes: ByteArray): File {
        val dir = createTempDir("pce-update-test")
        return File(dir, name).apply { writeBytes(bytes) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @Test
    fun verifyDownloadAcceptsMatchingApk() {
        val bytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(100) { it.toByte() }
        val file = tempApk("PhotoCraftExpress_v0.2.10.apk", bytes)
        val info = UpdateChecker.ReleaseInfo(
            tag = "v0.2.10", versionName = "0.2.10", notes = "",
            apkUrl = "https://example.invalid/x.apk",
            assetName = "PhotoCraftExpress_v0.2.10.apk",
            assetSize = bytes.size.toLong(),
            assetUpdatedAt = "2026-12-19T00:00:00Z",
            assetDigest = "sha256:${sha256(bytes)}"
        )
        assertNull(UpdateChecker.verifyDownload(file, info))
        // No digest published: fail closed, never install.
        assertNotNull(UpdateChecker.verifyDownload(file, info.copy(assetDigest = "")))
        assertNotNull(UpdateChecker.verifyDownload(file, info.copy(assetDigest = "md5:abc")))
    }

    @Test
    fun verifyDownloadRejectsMismatch() {
        val bytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(100) { it.toByte() }
        val file = tempApk("PhotoCraftExpress_v0.2.10.apk", bytes)
        val info = UpdateChecker.ReleaseInfo(
            tag = "v0.2.10", versionName = "0.2.10", notes = "",
            apkUrl = "https://example.invalid/x.apk",
            assetName = "PhotoCraftExpress_v0.2.10.apk",
            assetSize = bytes.size.toLong(),
            assetUpdatedAt = "2026-12-19T00:00:00Z",
            assetDigest = "sha256:${sha256(bytes)}"
        )
        // Tampered digest.
        assertNotNull(UpdateChecker.verifyDownload(file, info.copy(assetDigest = "sha256:0000")))
        // Wrong size.
        assertNotNull(UpdateChecker.verifyDownload(file, info.copy(assetSize = 999)))
        // Wrong file name.
        val renamed = tempApk("evil.apk", bytes)
        assertNotNull(UpdateChecker.verifyDownload(renamed, info))
        // Error page instead of an APK.
        val html = "<html>not found</html>".toByteArray()
        val page = tempApk("PhotoCraftExpress_v0.2.10.apk", html)
        assertNotNull(
            UpdateChecker.verifyDownload(
                page,
                info.copy(assetSize = html.size.toLong(), assetDigest = "sha256:${sha256(html)}")
            )
        )
    }

    @Test
    fun archiveMustBeThisAppAtPromisedVersion() {
        val pkg = "com.shawnrodis.photocraftexpress"
        assertTrue(UpdateChecker.archiveMatches(pkg, "0.2.11", pkg, "0.2.11"))
        assertFalse(UpdateChecker.archiveMatches("com.evil", "0.2.11", pkg, "0.2.11"))
        assertFalse(UpdateChecker.archiveMatches(pkg, "0.2.10", pkg, "0.2.11"))
        assertFalse(UpdateChecker.archiveMatches(null, "0.2.11", pkg, "0.2.11"))
        assertFalse(UpdateChecker.archiveMatches(pkg, null, pkg, "0.2.11"))
    }

    @Test
    fun firstLaunchCrashWatchRollsBackAfterTwoCrashes() {
        val f = fp("0.2.11")
        assertEquals(
            UpdateChecker.FirstLaunchAction.NONE,
            UpdateChecker.firstLaunchAction("", 5, true)
        )
        assertEquals(
            UpdateChecker.FirstLaunchAction.WATCHING,
            UpdateChecker.firstLaunchAction(f, 0, false)
        )
        assertEquals(
            UpdateChecker.FirstLaunchAction.WATCHING,
            UpdateChecker.firstLaunchAction(f, 0, true)
        )
        assertEquals(
            UpdateChecker.FirstLaunchAction.ROLLBACK,
            UpdateChecker.firstLaunchAction(f, 1, true)
        )
        // Quick closes without a crash never roll back.
        assertEquals(
            UpdateChecker.FirstLaunchAction.WATCHING,
            UpdateChecker.firstLaunchAction(f, 1, false)
        )
    }

    @Test
    fun quietHoursAreTueSatWorkHoursEastern() {
        // 2026-12-22 is a Tuesday; 18:00Z = 13:00 EST (quiet).
        assertTrue(UpdateChecker.isQuietTime(Instant.parse("2026-12-22T18:00:00Z").toEpochMilli()))
        // Tuesday 12:29 EST not yet, 21:00 EST over.
        assertFalse(UpdateChecker.isQuietTime(Instant.parse("2026-12-22T17:29:00Z").toEpochMilli()))
        assertFalse(UpdateChecker.isQuietTime(Instant.parse("2026-12-23T02:00:00Z").toEpochMilli()))
        // Sunday 2026-12-27 13:00 EST: not quiet. Monday neither.
        assertFalse(UpdateChecker.isQuietTime(Instant.parse("2026-12-27T18:00:00Z").toEpochMilli()))
        assertFalse(UpdateChecker.isQuietTime(Instant.parse("2026-12-28T18:00:00Z").toEpochMilli()))
        // Saturday 2026-12-26 13:00 EST: quiet.
        assertTrue(UpdateChecker.isQuietTime(Instant.parse("2026-12-26T18:00:00Z").toEpochMilli()))
    }

    @Test
    fun autoActionPresentsImmediatelyOutsideQuietDeferrals() {
        // Sunday 2026-12-27 13:00 EST: no staged-rollout wait, a
        // build detected right now presents right now.
        val now = Instant.parse("2026-12-27T18:00:00Z").toEpochMilli()
        val f = fp("0.2.11")
        assertEquals(
            UpdateChecker.AutoAction.PRESENT,
            UpdateChecker.autoAction(now, false, f, "", 0)
        )
        // Editing/fullscreen and work hours defer presentation
        // only (the download already happened by then).
        assertEquals(
            UpdateChecker.AutoAction.DEFER_BUSY,
            UpdateChecker.autoAction(now, true, f, "", 0)
        )
        val tuesdayShift = Instant.parse("2026-12-22T18:00:00Z").toEpochMilli()
        assertEquals(
            UpdateChecker.AutoAction.DEFER_QUIET,
            UpdateChecker.autoAction(tuesdayShift, false, f, "", 0)
        )
        // Already auto-presented this asset an hour ago: 24 h cooldown.
        assertEquals(
            UpdateChecker.AutoAction.DEFER_COOLDOWN,
            UpdateChecker.autoAction(now, false, f, f, now - 3_600_000L)
        )
    }

    @Test
    fun backoffAndPeriodicDelays() {
        assertTrue(UpdateChecker.backoffDelayMs(1, 0) in 15 * 60_000L..17 * 60_000L)
        assertTrue(UpdateChecker.backoffDelayMs(2, 0) > UpdateChecker.backoffDelayMs(1, 0))
        assertTrue(UpdateChecker.backoffDelayMs(20, 0) <= 6 * 3_600_000L + 36 * 60_000L)
        assertTrue(UpdateChecker.periodicDelayMs(0) == 6 * 3_600_000L)
        assertTrue(UpdateChecker.initialDelayMs(0) == 3_000L)
    }

    @Test
    fun parseLatestPrefersArm64SplitOnArm64() {
        val json = """
            {"tag_name":"v0.2.11","body":"notes","published_at":"2026-12-24T12:00:00Z","assets":[
              {"name":"PhotoCraftExpress_v0.2.11.apk","size":58000000,"updated_at":"x","digest":"sha256:uni","browser_download_url":"https://example.invalid/uni.apk"},
              {"name":"PhotoCraftExpress_v0.2.11_arm64-v8a.apk","size":37000000,"updated_at":"x","digest":"sha256:arm","browser_download_url":"https://example.invalid/arm.apk"}
            ]}
        """.trimIndent()
        val arm = UpdateChecker.parseLatest(json, listOf("arm64-v8a", "armeabi-v7a"))!!
        assertEquals("PhotoCraftExpress_v0.2.11_arm64-v8a.apk", arm.assetName)
        assertEquals("0.2.11", UpdateChecker.fingerprintVersion(arm.fingerprint))
        val other = UpdateChecker.parseLatest(json, listOf("armeabi-v7a"))!!
        assertEquals("PhotoCraftExpress_v0.2.11.apk", other.assetName)
        // No split in the release: arm64 falls back to universal.
        val uniOnly = UpdateChecker.parseLatest(
            json.replace("_arm64-v8a", "_x86"), listOf("arm64-v8a")
        )!!
        assertEquals("PhotoCraftExpress_v0.2.11.apk", uniOnly.assetName)
    }
}
