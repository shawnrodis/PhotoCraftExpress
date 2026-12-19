package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.ui.Diagnostics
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
