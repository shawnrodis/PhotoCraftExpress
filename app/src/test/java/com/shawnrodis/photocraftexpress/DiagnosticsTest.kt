package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.ui.Diagnostics
import com.shawnrodis.photocraftexpress.ui.buildCrashReport
import com.shawnrodis.photocraftexpress.ui.crashFileName
import com.shawnrodis.photocraftexpress.ui.diagSanitize
import com.shawnrodis.photocraftexpress.ui.diagTail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Diagnostics log helpers: the ~1 MB rotation rule and the clipboard
 * tail. Pure logic only — the file writing itself needs Android.
 */
class DiagnosticsTest {

    @Test
    fun rotationRule() {
        val max = Diagnostics.MAX_LOG_BYTES
        assertEquals(1024L * 1024L, max)
        // Empty / small files never rotate.
        assertFalse(Diagnostics.shouldRotate(0, 100))
        assertFalse(Diagnostics.shouldRotate(100, 100))
        // Exactly at the cap is fine; one byte past it rotates.
        assertFalse(Diagnostics.shouldRotate(max - 100, 100))
        assertTrue(Diagnostics.shouldRotate(max - 100, 101))
        assertTrue(Diagnostics.shouldRotate(max, 1))
    }

    @Test
    fun sanitizeDropsUrlsPathsEmailsAndSecrets() {
        val s = diagSanitize(
            "fetch https://example.com/x?token=<redacted> open " +
                "/storage/emulated/0/DCIM/IMG_0001.jpg user@example.com " +
                "Bearer abc123 content://media/external/images/42 password: hunter2"
        )
        assertFalse(s.contains("example.com"))
        assertFalse(s.contains("SECRET"))
        assertFalse(s.contains("IMG_0001"))
        assertFalse(s.contains("user@example.com"))
        assertFalse(s.contains("abc123"))
        assertFalse(s.contains("content://"))
        assertFalse(s.contains("hunter2"))
    }

    @Test
    fun crashFileNameUniqueAndTimestamped() {
        val a = crashFileName("PhotoCraftExpress", 1_700_000_000_123L, "00ff")
        val b = crashFileName("PhotoCraftExpress", 1_700_000_000_123L, "0a10")
        assertTrue(a.startsWith("PhotoCraftExpress-crash-"))
        assertTrue(a.endsWith("-00ff.log"))
        assertTrue(a.contains("-123-"))
        assertFalse(a == b)
    }

    @Test
    fun crashReportHasHeaderCauseStackAndSanitizedTail() {
        val error = IllegalStateException(
            "boom /storage/emulated/0/DCIM/IMG_0001.jpg",
            java.io.IOException("disk full")
        )
        val report = buildCrashReport(
            app = "PhotoCraft Express", version = "0.2.11", build = "141",
            device = "Google Pixel", android = "15 (API 35)",
            timestampIso = "2026-12-27T00:00:00.000Z",
            threadName = "main", error = error,
            recentLog = listOf("line one", "open IMG_0001.jpg")
        )
        assertTrue(report.contains("PhotoCraft Express crash report"))
        assertTrue(report.contains("Version: 0.2.11 (build 141)"))
        assertTrue(report.contains("Thread: main"))
        assertTrue(report.contains("Caused by: java.io.IOException"))
        assertTrue(report.contains("Stack trace:"))
        assertTrue(report.contains("line one"))
        assertFalse(report.contains("/storage/"))
    }

    @Test
    fun tailKeepsWholeRecentLinesUnderCap() {
        val lines = (0 until 100).map { "entry $it " + "x".repeat(50) }
        val tail = diagTail(lines, maxChars = 500)
        assertTrue(tail.sumOf { it.length + 1 } <= 500)
        assertEquals(lines.last(), tail.last())
    }

    @Test
    fun tailKeepsShortTextWhole() {
        assertEquals("one\ntwo\n", Diagnostics.tail("one\ntwo\n", 100))
        assertEquals("", Diagnostics.tail("", 100))
    }

    @Test
    fun tailTrimsToRecentLines() {
        val text = (1..100).joinToString("") { "line $it\n" }
        val tail = Diagnostics.tail(text, 50)
        assertTrue(tail.startsWith("…(earlier log lines trimmed)…\n"))
        assertTrue(tail.endsWith("line 100\n"))
        assertFalse(tail.contains("line 1\n"))
    }
}
