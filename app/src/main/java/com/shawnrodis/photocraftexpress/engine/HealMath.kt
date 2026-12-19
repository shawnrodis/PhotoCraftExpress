package com.shawnrodis.photocraftexpress.engine

import kotlin.math.sqrt

/**
 * Spot healing (Heal tool) and eye-glare correction (Eyes tool, red-eye
 * and pet-eye modes). Both are pure pixel math and deterministic.
 *
 * Heal (upgraded v0.2.10, matching the Nov 2026 Express flow): tap a
 * blemish, or scrub with the heal brush over stains/distractions.
 * For each spot the donor is the per-channel median of a ring around
 * the spot (robust against hair/edges crossing the ring), blended in
 * with a smooth circular falloff, with a little of the original
 * luminance detail kept so skin does not go flat. Overlapping scrub
 * spots share one capped blend instead of stacking. It removes small
 * blemishes well; it is not AI inpainting and will not reconstruct
 * structure. All on-device.
 */
object HealMath {

    private fun r(p: Int) = (p shr 16) and 0xFF
    private fun g(p: Int) = (p shr 8) and 0xFF
    private fun b(p: Int) = p and 0xFF
    private fun pack(a: Int, r: Int, g: Int, b: Int) =
        a or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /** One heal tap / brush dab, in normalized image coordinates. */
    data class HealSpot(
        val x: Float,
        val y: Float,
        val radius: Float,
        val strength: Float = 1f
    )

    /**
     * Turns a heal-brush scrub path into dabs spaced half a radius
     * apart, so a drag heals continuously without piling up spots.
     */
    fun strokeSpots(
        points: List<Pair<Float, Float>>,
        radius: Float,
        strength: Float = 1f
    ): List<HealSpot> {
        if (points.isEmpty()) return emptyList()
        val spacing = (radius * 0.5f).coerceAtLeast(0.002f)
        val spots = mutableListOf(HealSpot(points[0].first, points[0].second, radius, strength))
        var last = points[0]
        for (pt in points.drop(1)) {
            var cx = last.first
            var cy = last.second
            while (true) {
                val dx = pt.first - cx
                val dy = pt.second - cy
                val d = sqrt(dx * dx + dy * dy)
                if (d < spacing) break
                cx += dx / d * spacing
                cy += dy / d * spacing
                spots += HealSpot(cx, cy, radius, strength)
            }
            last = pt
        }
        return spots
    }

    fun heal(src: IntArray, w: Int, h: Int, spots: List<HealSpot>): IntArray {
        if (spots.isEmpty() || w <= 0 || h <= 0) return src.copyOf()
        val out = src.copyOf()
        // Accumulate only inside the spots' bounding box: weighted donor
        // colour + the strongest single dab weight per pixel (capped, so
        // overlapping scrub dabs never stack past the chosen strength).
        var bx0 = w - 1
        var by0 = h - 1
        var bx1 = 0
        var by1 = 0
        for (spot in spots) {
            val rad = spot.radius * w
            bx0 = minOf(bx0, (spot.x * w - rad).toInt())
            by0 = minOf(by0, (spot.y * h - rad).toInt())
            bx1 = maxOf(bx1, (spot.x * w + rad).toInt())
            by1 = maxOf(by1, (spot.y * h + rad).toInt())
        }
        bx0 = bx0.coerceIn(0, w - 1); by0 = by0.coerceIn(0, h - 1)
        bx1 = bx1.coerceIn(0, w - 1); by1 = by1.coerceIn(0, h - 1)
        if (bx1 < bx0 || by1 < by0) return out
        val bw = bx1 - bx0 + 1
        val bh = by1 - by0 + 1
        val weightSum = FloatArray(bw * bh)
        val weightMax = FloatArray(bw * bh)
        val donorR = FloatArray(bw * bh)
        val donorG = FloatArray(bw * bh)
        val donorB = FloatArray(bw * bh)

        for (spot in spots) {
            val cx = spot.x * w
            val cy = spot.y * h
            val rad = spot.radius * w
            if (rad < 1f) continue
            // Donor colour: per-channel median of 16 ring samples at
            // 2x radius — a stray hair or edge in the ring cannot pull
            // the patch colour the way a plain average could.
            val rs = IntArray(16)
            val gs = IntArray(16)
            val bs = IntArray(16)
            for (k in 0 until 16) {
                val ang = k * (Math.PI / 8.0)
                val px = (cx + kotlin.math.cos(ang) * rad * 2.0).toInt().coerceIn(0, w - 1)
                val py = (cy + kotlin.math.sin(ang) * rad * 2.0).toInt().coerceIn(0, h - 1)
                val p = src[py * w + px]
                rs[k] = r(p); gs[k] = g(p); bs[k] = b(p)
            }
            rs.sort(); gs.sort(); bs.sort()
            val dr = (rs[7] + rs[8]) / 2f
            val dg = (gs[7] + gs[8]) / 2f
            val db = (bs[7] + bs[8]) / 2f
            val strength = spot.strength.coerceIn(0f, 1f)
            val x0 = (cx - rad).toInt().coerceAtLeast(bx0)
            val x1 = (cx + rad).toInt().coerceAtMost(bx1)
            val y0 = (cy - rad).toInt().coerceAtLeast(by0)
            val y1 = (cy + rad).toInt().coerceAtMost(by1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / rad
                    if (d >= 1f) continue
                    val t = 1f - d
                    val wgt = t * t * (3f - 2f * t) * strength
                    val i = (y - by0) * bw + (x - bx0)
                    weightSum[i] += wgt
                    if (wgt > weightMax[i]) weightMax[i] = wgt
                    donorR[i] += dr * wgt
                    donorG[i] += dg * wgt
                    donorB[i] += db * wgt
                }
            }
        }

        for (y in by0..by1) {
            for (x in bx0..bx1) {
                val i = (y - by0) * bw + (x - bx0)
                val sum = weightSum[i]
                if (sum <= 0f) continue
                val alpha = weightMax[i].coerceIn(0f, 1f)
                // Keep a little original luminance detail (pores/grain)
                // so the patch reads as skin, not plastic.
                val p = src[y * w + x]
                val detail = detailAt(src, w, h, x, y) * 0.4f
                val tr = donorR[i] / sum + detail
                val tg = donorG[i] / sum + detail
                val tb = donorB[i] / sum + detail
                out[y * w + x] = pack(
                    p and -0x1000000,
                    (r(p) + (tr - r(p)) * alpha).toInt(),
                    (g(p) + (tg - g(p)) * alpha).toInt(),
                    (b(p) + (tb - b(p)) * alpha).toInt()
                )
            }
        }
        return out
    }

    /** Luminance minus a small cross-neighbourhood average. */
    private fun detailAt(src: IntArray, w: Int, h: Int, x: Int, y: Int): Float {
        fun luma(p: Int) = 0.299f * r(p) + 0.587f * g(p) + 0.114f * b(p)
        val step = 2
        val xl = (x - step).coerceAtLeast(0)
        val xr = (x + step).coerceAtMost(w - 1)
        val yu = (y - step).coerceAtLeast(0)
        val yd = (y + step).coerceAtMost(h - 1)
        val avg = (luma(src[y * w + xl]) + luma(src[y * w + xr]) +
            luma(src[yu * w + x]) + luma(src[yd * w + x])) / 4f
        return luma(src[y * w + x]) - avg
    }

    /** One tap-to-correct eye-glare fix, in normalized coordinates. */
    data class EyeFix(val x: Float, val y: Float, val radius: Float, val pet: Boolean)

    /**
     * Red-eye: pixels where red dominates (r > 1.25*g and r > 1.25*b) get
     * their red pulled down toward the pixel's luminance, removing the
     * flash glare while keeping the iris shape. Pet-eye: the same for
     * green/yellow glare (g or r+g dominant over b), pulled toward a
     * natural dark tone. Both feather at the radius edge.
     */
    fun correctEyes(src: IntArray, w: Int, h: Int, fixes: List<EyeFix>): IntArray {
        if (fixes.isEmpty()) return src.copyOf()
        val out = src.copyOf()
        for (fix in fixes) {
            val cx = fix.x * w
            val cy = fix.y * h
            val rad = fix.radius * w
            if (rad < 1f) continue
            val r0 = (cx - rad).toInt().coerceAtLeast(0)
            val r1 = (cx + rad).toInt().coerceAtMost(w - 1)
            val c0 = (cy - rad).toInt().coerceAtLeast(0)
            val c1 = (cy + rad).toInt().coerceAtMost(h - 1)
            for (y in c0..c1) {
                for (x in r0..r1) {
                    val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / rad
                    if (d >= 1f) continue
                    val t = 1f - d
                    val wgt = t * t * (3f - 2f * t)
                    val i = y * w + x
                    val p = out[i]
                    val rf = r(p).toFloat()
                    val gf = g(p).toFloat()
                    val bf = b(p).toFloat()
                    val luma = 0.299f * rf + 0.587f * gf + 0.114f * bf
                    val isGlare = if (!fix.pet) {
                        rf > gf * 1.25f && rf > bf * 1.25f
                    } else {
                        (gf > rf * 1.1f && gf > bf * 1.2f) || // green glare
                            (rf > bf * 1.5f && gf > bf * 1.5f && kotlin.math.abs(rf - gf) < 60f) // yellow glare
                    }
                    if (!isGlare) continue
                    // Pull the dominant channel(s) toward a natural dark iris tone.
                    val target = luma * 0.55f
                    val nr = if (!fix.pet) rf + (target - rf) * wgt else rf + (target - rf) * wgt * 0.7f
                    val ng = if (fix.pet) gf + (target - gf) * wgt else gf
                    val nb = bf
                    out[i] = pack(
                        p and -0x1000000,
                        nr.toInt().coerceIn(0, 255),
                        ng.toInt().coerceIn(0, 255),
                        nb.toInt().coerceIn(0, 255)
                    )
                }
            }
        }
        return out
    }
}
