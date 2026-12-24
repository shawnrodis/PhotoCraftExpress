package com.shawnrodis.photocraftexpress.ui

import com.shawnrodis.photocraftexpress.engine.PixelImage
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A built-in sample photo for "Capture all sections": a painted
 * mountain-lake scene generated from plain pixel math, so the
 * screenshot tour never touches the real photo library and the
 * captures carry no personal data. [variant] shifts the palette,
 * sun position and ridge line so a grid or collage of samples does
 * not look like the same photo repeated. Deterministic: the same
 * variant always paints the same pixels.
 */
object SamplePhoto {

    // Sky top, horizon glow, far ridge, near ridge, lake top,
    // lake bottom — one palette per variant family.
    private val PALETTES = listOf(
        intArrayOf(0x2E5A8C, 0xF2B880, 0x5B7FA6, 0x2F4A5E, 0x7FA8C4, 0x2C4E66),
        intArrayOf(0x3A4A8C, 0xF28C6B, 0x6B6BA6, 0x33355E, 0x8C7FB8, 0x35355E),
        intArrayOf(0x1F6E7A, 0xF7D08A, 0x4E8C7A, 0x1F4A44, 0x6BB8A6, 0x1F4E52),
        intArrayOf(0x274B73, 0xE8E0C8, 0x7A94B0, 0x2E4459, 0x9DB8CC, 0x33526B),
        intArrayOf(0x5E3A6E, 0xF2A65A, 0x8C5E7A, 0x40264A, 0xB87A8C, 0x402E52)
    )

    fun paint(width: Int = 1200, height: Int = 900, variant: Int = 0): PixelImage {
        val pal = PALETTES[abs(variant) % PALETTES.size]
        val phase = variant * 1.7f
        val sunX = 0.30f + 0.11f * (abs(variant) % 4)
        val sunY = 0.30f + 0.03f * (abs(variant) % 3)
        val horizon = 0.62f
        val px = IntArray(width * height)
        for (y in 0 until height) {
            val v = y.toFloat() / height
            for (x in 0 until width) {
                val u = x.toFloat() / width
                var c: Int
                if (v < horizon) {
                    // Sky: deep at the top, warm at the horizon.
                    val t = (v / horizon)
                    c = mix(pal[0], pal[1], t * t * 0.92f + t * 0.08f)
                    // Sun disc + glow.
                    val aspect = width.toFloat() / height
                    val d = sqrt(
                        (u - sunX) * (u - sunX) * aspect * aspect +
                            (v - sunY) * (v - sunY)
                    )
                    if (d < 0.055f) {
                        c = mix(c, 0xFFF3D6, 0.95f)
                    } else {
                        c = mix(c, 0xFFD9A0, (0.55f * exp(-d * 7f)).coerceIn(0f, 0.6f))
                    }
                    // Far ridge, then near ridge in front of it.
                    val far = 0.44f + 0.07f * sin(u * 9f + phase) +
                        0.035f * sin(u * 23f + phase * 2f)
                    if (v > far) {
                        val snow = ((far + 0.035f - v) / 0.035f).coerceIn(0f, 1f)
                        c = mix(pal[2], 0xEAF2F8, snow * 0.75f)
                        c = shade(c, 0.92f + 0.08f * sin(u * 40f + phase))
                    }
                    val near = 0.53f + 0.055f * sin(u * 7f + phase + 2.1f) +
                        0.028f * sin(u * 19f + phase)
                    if (v > near) {
                        c = shade(pal[3], 0.9f + 0.1f * sin(u * 31f + phase * 3f))
                        // Pine silhouettes along the shore.
                        val tree = pine(u, v, near, phase)
                        if (tree) c = 0x1C2E26
                    }
                } else {
                    // Lake: horizon colour deepening downward, a
                    // sun glitter path, and deterministic sparkle.
                    val t = (v - horizon) / (1f - horizon)
                    c = mix(pal[4], pal[5], t)
                    val glitter = exp(-abs(u - sunX) * 14f) * (1f - t * 0.7f)
                    c = mix(c, 0xFFE3B0, (glitter * 0.5f).coerceIn(0f, 0.55f))
                    val sparkle = hash(x, y, variant)
                    if (sparkle > 0.997f) c = mix(c, 0xFFFFFF, 0.55f)
                    // Soft horizontal ripple shading.
                    c = shade(c, 0.97f + 0.03f * sin(v * 220f + sin(u * 30f) * 2f))
                }
                // Gentle vignette so it reads like a photo, not a diagram.
                val du = u - 0.5f
                val dv = v - 0.5f
                val vig = 1f - 0.22f * (du * du + dv * dv) * 2f
                px[y * width + x] = -0x1000000 or shade(c, vig.coerceIn(0.7f, 1f))
            }
        }
        return PixelImage(px, width, height)
    }

    /** Little triangle pines standing on the near ridge near the shore. */
    private fun pine(u: Float, v: Float, ridge: Float, phase: Float): Boolean {
        val spacing = 0.045f
        val cell = ((u + phase * 0.01f) / spacing).toInt()
        val frac = (u + phase * 0.01f) / spacing - cell
        val hgt = 0.035f + 0.02f * hash(cell, 7, 0)
        val base = ridge + 0.085f + 0.01f * hash(cell, 13, 0)
        if (v > base || v < base - hgt) return false
        val t = (base - v) / hgt // 0 at base, 1 at tip
        val halfWidth = 0.30f * (1f - t) + 0.03f
        return abs(frac - 0.5f) < halfWidth
    }

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h shr 13)) * 1274126177
        return ((h xor (h shr 16)) and 0xFFFF) / 65535f
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        val tt = t.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val ca = (a shr shift) and 0xFF
            val cb = (b shr shift) and 0xFF
            return (ca + (cb - ca) * tt + 0.5f).toInt().coerceIn(0, 255)
        }
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun shade(c: Int, f: Float): Int {
        fun ch(shift: Int): Int =
            min(255, max(0, (((c shr shift) and 0xFF) * f + 0.5f).toInt()))
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
