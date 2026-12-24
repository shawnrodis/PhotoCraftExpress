package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.engine.AdjustMask
import com.shawnrodis.photocraftexpress.engine.BackgroundFx
import com.shawnrodis.photocraftexpress.engine.BackgroundMode
import com.shawnrodis.photocraftexpress.engine.EditState
import com.shawnrodis.photocraftexpress.engine.FaceAdjust
import com.shawnrodis.photocraftexpress.ui.BitmapBridge
import com.shawnrodis.photocraftexpress.ui.EditorTool
import com.shawnrodis.photocraftexpress.ui.UpdateChecker
import com.shawnrodis.photocraftexpress.ui.mlNeedsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.11 patch batch (2026-12-24): rollback-watch ordering
 * support, retained-APK cleanup, editor-open preparation,
 * deferred ML, warm-resume recheck, and the split→universal
 * downgrade-loop guard. Pure logic only — the Android wiring
 * (onCreate ordering, lifecycle resume, file deletion) is traced
 * in the audit, these pin the decisions it makes.
 */
class V0211PatchBatchTest {

    private fun fp(assetName: String, size: Long = 37_134_255) =
        UpdateChecker.assetFingerprint(assetName, size, "2026-12-24T00:00:00Z", "sha256:abc")

    // --- Split→universal downgrade-loop guard ---

    @Test
    fun universalAssetOverSplitInstallIsBlocked() {
        val universal = UpdateChecker.expectedAssetName("0.2.11")
        val split = UpdateChecker.abiAssetName("0.2.11", "arm64-v8a")
        // Running the arm64 split (141), release only has universal
        // (140): Android would refuse it — never offered, manual
        // checks included, so there is no download/refuse loop.
        assertTrue(UpdateChecker.isDowngradeAsset("0.2.11", 141, "0.2.11", universal))
        assertEquals(
            UpdateChecker.Decision.BLOCKED_DOWNGRADE,
            UpdateChecker.decision(
                "0.2.11", "0.2.11", fp(universal, 58_562_352), fp(split), "",
                manual = false, currentCode = 141, assetName = universal
            )
        )
        assertEquals(
            UpdateChecker.Decision.BLOCKED_DOWNGRADE,
            UpdateChecker.decision(
                "0.2.11", "0.2.11", fp(universal, 58_562_352), fp(split), "",
                manual = true, currentCode = 141, assetName = universal
            )
        )
        // The split asset over the split install is a normal patch.
        assertFalse(UpdateChecker.isDowngradeAsset("0.2.11", 141, "0.2.11", split))
        assertEquals(
            UpdateChecker.Decision.PATCH_AVAILABLE,
            UpdateChecker.decision(
                "0.2.11", "0.2.11", fp(split, 37_134_256), fp(split), "",
                manual = false, currentCode = 141, assetName = split
            )
        )
    }

    @Test
    fun universalInstallAndNewerVersionsAreNotBlocked() {
        val universal = UpdateChecker.expectedAssetName("0.2.11")
        val split = UpdateChecker.abiAssetName("0.2.11", "arm64-v8a")
        // Universal install (140) can take either asset.
        assertFalse(UpdateChecker.isDowngradeAsset("0.2.11", 140, "0.2.11", universal))
        assertFalse(UpdateChecker.isDowngradeAsset("0.2.11", 140, "0.2.11", split))
        // A newer version's universal build has a higher base.
        assertFalse(
            UpdateChecker.isDowngradeAsset(
                "0.2.11", 141, "0.2.12",
                UpdateChecker.expectedAssetName("0.2.12")
            )
        )
        // Pre-scheme builds are not judged by the offset scheme.
        assertFalse(
            UpdateChecker.isDowngradeAsset(
                "0.2.10", 13, "0.2.10",
                UpdateChecker.expectedAssetName("0.2.10")
            )
        )
        // Unknown code / foreign asset: no block (other checks apply).
        assertFalse(UpdateChecker.isDowngradeAsset("0.2.11", 0, "0.2.11", universal))
        assertFalse(UpdateChecker.isDowngradeAsset("0.2.11", 141, "0.2.11", "other.apk"))
    }

    @Test
    fun archiveVersionCodeDowngradeIsRejected() {
        val pkg = "com.shawnrodis.photocraftexpress"
        // Universal archive (140) over split install (141).
        assertFalse(
            UpdateChecker.archiveMatches(pkg, "0.2.11", pkg, "0.2.11", 140, 141)
        )
        assertTrue(
            UpdateChecker.archiveMatches(pkg, "0.2.11", pkg, "0.2.11", 141, 141)
        )
        assertTrue(
            UpdateChecker.archiveMatches(pkg, "0.2.11", pkg, "0.2.11", 150, 141)
        )
    }

    // --- Warm-resume recheck ---

    @Test
    fun resumeRechecksOnlyAfterAnHour() {
        val hour = 60L * 60 * 1000
        val last = 1_000_000_000L
        assertFalse(UpdateChecker.shouldRecheckOnResume(last + hour - 1, last))
        assertTrue(UpdateChecker.shouldRecheckOnResume(last + hour, last))
        assertTrue(UpdateChecker.shouldRecheckOnResume(last + 6 * hour, last))
        // No check recorded yet: cold-start check is still coming.
        assertFalse(UpdateChecker.shouldRecheckOnResume(last + 6 * hour, 0))
        // Clock moved backwards: no spurious recheck.
        assertFalse(UpdateChecker.shouldRecheckOnResume(last - hour, last))
    }

    // --- Retained-APK cleanup ---

    @Test
    fun downloadedApkCleanupRules() {
        val split = UpdateChecker.abiAssetName("0.2.11", "arm64-v8a")
        val installed = fp(split)
        fun delete(name: String, size: Long, watch: Boolean = false) =
            UpdateChecker.shouldDeleteDownloadedApk(
                name, size, "0.2.11", installed, watch
            )
        // Exactly the installed asset, watch over: delete.
        assertTrue(delete(split, 37_134_255))
        // Same file while the crash watch is active: keep.
        assertFalse(delete(split, 37_134_255, watch = true))
        // Same version, different size: a patch download still
        // waiting to install — keep.
        assertFalse(delete(split, 37_134_256))
        // Newer version pending install: keep, part file included.
        assertFalse(delete(UpdateChecker.abiAssetName("0.2.12", "arm64-v8a"), 1))
        assertFalse(delete(UpdateChecker.abiAssetName("0.2.12", "arm64-v8a") + ".part", 1))
        assertFalse(delete(split + ".part", 1_000))
        // Older version: useless either way.
        assertTrue(delete(UpdateChecker.expectedAssetName("0.2.10"), 58_000_000))
        assertTrue(delete(UpdateChecker.expectedAssetName("0.2.10") + ".part", 1_000))
        // Foreign files are never touched.
        assertFalse(delete("notes.txt", 1))
    }

    @Test
    fun rollbackStashCleanupRules() {
        fun delete(
            watch: Boolean, healthy: Boolean, stashCode: Long,
            witness: Long = 1000, currentUpdate: Long = 2000
        ) = UpdateChecker.shouldDeleteRollbackStash(
            watchActive = watch, healthyConfirmed = healthy,
            stashCode = stashCode, currentCode = 141,
            stashWitness = witness, currentLastUpdateTime = currentUpdate
        )
        // Healthy install, watch cleared: delete the stash.
        assertTrue(delete(watch = false, healthy = true, stashCode = 141))
        // Watch still active: the stash is the rollback — keep.
        assertFalse(delete(watch = true, healthy = false, stashCode = 141))
        // No watch, not yet healthy-confirmed (e.g. hand-installed
        // patch): keep for manual rollback in About.
        assertFalse(delete(watch = false, healthy = false, stashCode = 141))
        // Android could never install it (older versionCode):
        // delete even during the watch.
        assertTrue(delete(watch = true, healthy = false, stashCode = 140))
        // Copy of the running build itself: useless.
        assertTrue(
            delete(
                watch = true, healthy = false, stashCode = 141,
                witness = 2000, currentUpdate = 2000
            )
        )
    }

    // --- Deferred ML ---

    @Test
    fun mlRunsOnlyForDependentTools() {
        val plain = EditState()
        // Photo opens on Looks: no ML at all.
        assertEquals(
            false to false,
            mlNeedsFor(EditorTool.Looks, plain).let { it.faces to it.person }
        )
        for (tool in listOf(
            EditorTool.Crop, EditorTool.Heal, EditorTool.Smooth,
            EditorTool.Reshape, EditorTool.Draw, EditorTool.Text,
            EditorTool.Stickers, EditorTool.Borders, EditorTool.Overlays,
            EditorTool.InsertObjects
        )) {
            val needs = mlNeedsFor(tool, plain)
            assertFalse("$tool must not run face detection", needs.faces)
            assertFalse("$tool must not run segmentation", needs.person)
        }
        // Face-dependent tools run face detection only.
        for (tool in listOf(EditorTool.Face, EditorTool.Makeup, EditorTool.Eyes)) {
            val needs = mlNeedsFor(tool, plain)
            assertTrue("$tool needs faces", needs.faces)
            assertFalse("$tool must not run segmentation", needs.person)
        }
        // Person-dependent tools run segmentation only.
        for (tool in listOf(EditorTool.Adjustments, EditorTool.Background)) {
            val needs = mlNeedsFor(tool, plain)
            assertFalse("$tool must not run face detection", needs.faces)
            assertTrue("$tool needs person", needs.person)
        }
    }

    @Test
    fun mlRunsForDependentEditsInAnyToolAndExport() {
        // Existing face/makeup/eye edits need a face even in Looks
        // and at export (tool = null).
        assertTrue(mlNeedsFor(EditorTool.Looks, EditState(face = FaceAdjust(faceSize = 10f))).faces)
        assertTrue(mlNeedsFor(null, EditState(makeupLip = 50f)).faces)
        assertTrue(mlNeedsFor(null, EditState(eyesEnhance = 50f)).faces)
        // Mask selection / background effect need the person mask.
        assertTrue(
            mlNeedsFor(EditorTool.Looks, EditState(adjustMask = AdjustMask.SUBJECT)).person
        )
        assertTrue(
            mlNeedsFor(
                null,
                EditState(background = BackgroundFx(mode = BackgroundMode.BLUR, amount = 50f))
            ).person
        )
        // A plain export runs neither model.
        val plain = mlNeedsFor(null, EditState())
        assertFalse(plain.any)
    }

    // --- Editor-open preparation sizes ---

    @Test
    fun editorOpenDownscaleDims() {
        // 1600x1200 source: preview 1024, drag 512, looks base 240.
        assertEquals(1024 to 768, BitmapBridge.downscaleDims(1600, 1200, 1024))
        assertEquals(512 to 384, BitmapBridge.downscaleDims(1024, 768, 512))
        assertEquals(240 to 180, BitmapBridge.downscaleDims(1600, 1200, 240))
        // Portrait and already-small photos.
        assertEquals(768 to 1024, BitmapBridge.downscaleDims(1200, 1600, 1024))
        assertEquals(800 to 600, BitmapBridge.downscaleDims(800, 600, 1024))
        assertEquals(1024 to 1, BitmapBridge.downscaleDims(4000, 3, 1024))
    }
}
