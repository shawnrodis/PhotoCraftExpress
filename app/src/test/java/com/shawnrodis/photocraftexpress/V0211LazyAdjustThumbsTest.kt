package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.engine.BlurMode
import com.shawnrodis.photocraftexpress.ui.adjustStripEntries
import com.shawnrodis.photocraftexpress.ui.adjustThumbStates
import com.shawnrodis.photocraftexpress.ui.visibleAdjustThumbNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.11 patch tests: adjustment thumbnails render lazily, like
 * Looks. Opening the editor requests none of the 18 demo renders;
 * the strip reports only its visible window (plus immediate
 * neighbours), and sections without a photo thumbnail request
 * nothing. Pure data, no composition.
 */
class V0211LazyAdjustThumbsTest {

    private val entries = adjustStripEntries(BlurMode.NONE)
    private val allNames = adjustThumbStates().map { it.first }

    @Test fun nothingVisibleRequestsNothing() {
        // Editor just opened, Adjustments never shown: zero renders.
        assertEquals(emptyList<String>(), visibleAdjustThumbNames(entries, emptyList()))
    }

    @Test fun firstWindowRendersOnlyVisiblePlusNeighbours() {
        // A phone-width strip shows roughly the first five 75dp items.
        val names = visibleAdjustThumbNames(entries, listOf(0, 1, 2, 3, 4))
        assertEquals(allNames.subList(0, 6), names)
        assertTrue("lazy window must be far below all 18", names.size < allNames.size)
    }

    @Test fun midStripWindowIsBounded() {
        val names = visibleAdjustThumbNames(entries, listOf(9, 10, 11))
        assertEquals(allNames.subList(8, 13), names)
    }

    @Test fun lastAdjustmentNeighbourStopsAtSectionBoundary() {
        // Index 17 is Texture, the last adjustment; 18 is Split Tone.
        val names = visibleAdjustThumbNames(entries, listOf(16, 17))
        assertEquals(allNames.subList(15, 18), names)
    }

    @Test fun nonAdjustmentSectionsRequestNothing() {
        // Split Tone starts at 18; everything from there on has no
        // photo thumbnail. One neighbour back into Adjustments (17)
        // is still requested when 18 itself is visible.
        assertEquals(
            listOf(allNames.last()),
            visibleAdjustThumbNames(entries, listOf(18, 19, 20))
        )
        assertEquals(
            emptyList<String>(),
            visibleAdjustThumbNames(entries, listOf(22, 30, 38))
        )
    }

    @Test fun scrollingThroughRequestsEachNameOnce() {
        // Every adjustment is eventually requested exactly once as
        // the strip scrolls, so the full set still renders on demand.
        val seen = mutableListOf<String>()
        for (start in entries.indices step 4) {
            seen += visibleAdjustThumbNames(
                entries, (start until minOf(start + 4, entries.size)).toList()
            )
        }
        assertEquals(allNames.toSet(), seen.toSet())
    }

    @Test fun outOfRangeIndicesAreIgnored() {
        // -3 and its neighbours fall off the strip; 0 pulls in 1.
        assertEquals(
            allNames.subList(0, 2),
            visibleAdjustThumbNames(entries, listOf(-3, 0))
        )
        assertEquals(emptyList<String>(), visibleAdjustThumbNames(entries, listOf(999)))
    }
}
