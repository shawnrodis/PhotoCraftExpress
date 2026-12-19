package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.engine.BrushKind
import com.shawnrodis.photocraftexpress.engine.DrawStroke
import com.shawnrodis.photocraftexpress.engine.HealMath
import com.shawnrodis.photocraftexpress.engine.LayerRaster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * v0.2.10 tests: upgraded heal (blemish tap + scrub brush, median
 * donor, capped overlap, strength) and doodle draw presets
 * (Pen/Marker/Neon/Chalk, softness, eraser). Pure pixel math.
 */
class HealDrawUpgradeTest {

    private fun argb(r: Int, g: Int, b: Int) =
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun red(p: Int) = (p shr 16) and 0xFF

    private fun skinWithBlemish(w: Int = 100): IntArray {
        val px = IntArray(w * w) { argb(210, 170, 140) }
        // Dark red blemish at the centre.
        for (y in 46..54) for (x in 46..54) px[y * w + x] = argb(150, 40, 40)
        return px
    }

    @Test
    fun blemishTapHealsTowardSkin() {
        val w = 100
        val out = HealMath.heal(skinWithBlemish(w), w, w, listOf(HealMath.HealSpot(0.5f, 0.5f, 0.08f)))
        val centre = out[50 * w + 50]
        assertTrue("centre red ${red(centre)} should approach skin 210", red(centre) > 185)
        // Far away pixels are untouched.
        assertEquals(argb(210, 170, 140), out[5 * w + 5])
    }

    @Test
    fun healStrengthIsPartial() {
        val w = 100
        val full = HealMath.heal(skinWithBlemish(w), w, w, listOf(HealMath.HealSpot(0.5f, 0.5f, 0.08f, 1f)))
        val half = HealMath.heal(skinWithBlemish(w), w, w, listOf(HealMath.HealSpot(0.5f, 0.5f, 0.08f, 0.4f)))
        assertTrue(red(half[50 * w + 50]) < red(full[50 * w + 50]))
        assertTrue(red(half[50 * w + 50]) > 150)
    }

    @Test
    fun overlappingScrubDabsDoNotStackPastStrength() {
        val w = 100
        val one = HealMath.heal(skinWithBlemish(w), w, w, listOf(HealMath.HealSpot(0.5f, 0.5f, 0.08f, 0.5f)))
        val many = HealMath.heal(
            skinWithBlemish(w), w, w,
            List(12) { HealMath.HealSpot(0.5f, 0.5f, 0.08f, 0.5f) }
        )
        assertEquals(one[50 * w + 50], many[50 * w + 50])
    }

    @Test
    fun scrubStrokeSpotsAreSpaced() {
        val spots = HealMath.strokeSpots(listOf(0.1f to 0.5f, 0.9f to 0.5f), radius = 0.05f)
        // 0.8 of width at 0.025 spacing = 32 steps + the first dab.
        assertTrue(spots.size in 30..35)
        assertEquals(0.1f, spots.first().x, 0.001f)
        assertTrue(spots.last().x > 0.85f)
        // A scrub across the blemish heals it like a tap does.
        val w = 100
        val out = HealMath.heal(skinWithBlemish(w), w, w, spots)
        assertTrue(red(out[50 * w + 50]) > 180)
    }

    @Test
    fun medianDonorIgnoresHairInRing() {
        val w = 100
        val px = skinWithBlemish(w)
        // Black hair strand crossing part of the donor ring.
        for (y in 28..36) for (x in 28..36) px[y * w + x] = argb(10, 10, 10)
        val out = HealMath.heal(px, w, w, listOf(HealMath.HealSpot(0.5f, 0.5f, 0.08f)))
        assertTrue("median donor keeps patch skin-toned", red(out[50 * w + 50]) > 180)
    }

    private fun blank(w: Int = 100) = IntArray(w * w) { argb(0, 0, 0) }

    private fun stroke(kind: BrushKind, softness: Float = 0f) = DrawStroke(
        points = listOf(0.2f to 0.5f, 0.8f to 0.5f),
        color = argb(255, 255, 255), width = 0.04f, opacity = 1f,
        kind = kind, softness = softness
    )

    @Test
    fun penDrawsSolidLine() {
        val w = 100
        val out = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.PEN)))
        assertTrue(red(out[50 * w + 50]) > 200)
        assertEquals(0, red(out[20 * w + 50]))
    }

    @Test
    fun neonGlowsWiderThanPen() {
        val w = 100
        val pen = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.PEN)))
        val neon = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.NEON)))
        // 4px above the centre line: inside neon's halo, outside pen.
        assertTrue(red(neon[46 * w + 50]) > red(pen[46 * w + 50]))
        assertTrue(red(neon[50 * w + 50]) > 200)
    }

    @Test
    fun markerIsTranslucent() {
        val w = 100
        val marker = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.MARKER)))
        val centre = red(marker[50 * w + 50])
        assertTrue("marker centre $centre should be translucent", centre in 40..220)
    }

    @Test
    fun chalkIsDeterministicAndSpeckled() {
        val w = 100
        val a = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.CHALK)))
        val b = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.CHALK)))
        assertTrue(a.contentEquals(b))
        val pen = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.PEN)))
        fun lit(img: IntArray) = (45..55).sumOf { y -> (20..80).count { x -> red(img[y * w + x]) > 200 } }
        assertTrue("chalk should light fewer pixels than pen", lit(a) < lit(pen))
    }

    @Test
    fun softnessFeathersEdge() {
        val w = 100
        val hard = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.PEN, 0f)))
        val soft = LayerRaster.drawStrokes(blank(w), w, w, listOf(stroke(BrushKind.PEN, 1f)))
        // Near the stroke edge the soft brush lays down less paint.
        assertTrue(red(soft[48 * w + 50]) < red(hard[48 * w + 50]))
    }

    @Test
    fun eraserDropsTouchedStrokesOnly() {
        val keep = stroke(BrushKind.PEN).copy(points = listOf(0.2f to 0.15f, 0.8f to 0.15f))
        val gone = stroke(BrushKind.NEON)
        val remaining = LayerRaster.eraseStrokes(
            listOf(keep, gone), listOf(0.5f to 0.5f), radius = 0.04f
        )
        assertEquals(listOf(keep), remaining)
        // Erasing empty space changes nothing.
        assertEquals(
            2,
            LayerRaster.eraseStrokes(listOf(keep, gone), listOf(0.05f to 0.95f), 0.04f).size
        )
        assertTrue(abs(0.5f - 0.5f) < 0.001f)
    }
}
