package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.engine.Adjustments
import com.shawnrodis.photocraftexpress.engine.CollageMath
import com.shawnrodis.photocraftexpress.engine.CustomLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.2.10 audit fixes: collage layout math + custom Look encoding. */
class CollageCustomLookTest {

    @Test
    fun gridCellsCoverCanvas() {
        val cells = CollageMath.cells(4, CollageMath.Layout.GRID, spacing = 0f)
        assertEquals(4, cells.size)
        assertEquals(0.5f, cells[0].width, 0.001f)
        assertEquals(0.5f, cells[0].height, 0.001f)
        assertEquals(0.5f, cells[3].left, 0.001f)
        assertEquals(0.5f, cells[3].top, 0.001f)
    }

    @Test
    fun rowsAndColumns() {
        val rows = CollageMath.cells(3, CollageMath.Layout.ROWS, spacing = 0.01f)
        assertTrue(rows.all { it.width > 0.95f })
        assertTrue(rows[0].top < rows[1].top && rows[1].top < rows[2].top)
        val cols = CollageMath.cells(3, CollageMath.Layout.COLUMNS, spacing = 0.01f)
        assertTrue(cols.all { it.height > 0.95f })
        assertTrue(cols[0].left < cols[1].left && cols[1].left < cols[2].left)
    }

    @Test
    fun capsAtNineAndLastRowStretches() {
        assertEquals(9, CollageMath.cells(20, CollageMath.Layout.GRID, 0.01f).size)
        val five = CollageMath.cells(5, CollageMath.Layout.GRID, spacing = 0f)
        // 3 + 2: last row cells are wider than first row cells.
        assertTrue(five[4].width > five[0].width)
        assertTrue(CollageMath.cells(0, CollageMath.Layout.GRID, 0f).isEmpty())
    }

    @Test
    fun canvasSizeAspects() {
        assertEquals(2048 to 2048, CollageMath.canvasSize(1f))
        assertEquals(2048 to 1152, CollageMath.canvasSize(16f / 9f))
        assertEquals(1152 to 2048, CollageMath.canvasSize(9f / 16f))
    }

    @Test
    fun customLookRoundTrip() {
        val look = CustomLook(
            "Warm Day",
            Adjustments(exposure = 12f, temperature = 30f, vibrance = -5f, grain = 20f)
        )
        val decoded = CustomLook.decode(look.encode())
        assertEquals(look, decoded)
        assertNull(CustomLook.decode("garbage"))
        assertNull(CustomLook.decode("|1,2,3"))
        // Pipes in names cannot break the encoding.
        val piped = CustomLook("a|b", Adjustments(contrast = 10f))
        assertEquals("a b", CustomLook.decode(piped.encode())?.name)
    }
}
