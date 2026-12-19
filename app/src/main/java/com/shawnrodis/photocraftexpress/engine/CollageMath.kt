package com.shawnrodis.photocraftexpress.engine

import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Collage layout math (v0.2.10): up to nine photos in a Grid, Rows or
 * Columns arrangement on a chosen canvas aspect. Pure geometry in
 * normalized canvas coordinates; rendering lives in the UI layer.
 */
object CollageMath {

    enum class Layout { GRID, ROWS, COLUMNS }

    /** One photo cell, normalized (0..1) canvas coordinates. */
    data class Cell(val left: Float, val top: Float, val width: Float, val height: Float)

    const val MAX_PHOTOS = 9

    fun columnsFor(count: Int, layout: Layout): Int = when {
        count <= 1 -> 1
        layout == Layout.ROWS -> 1
        layout == Layout.COLUMNS -> count
        count == 2 -> 2
        count == 3 -> 3
        count == 4 -> 2
        else -> ceil(sqrt(count.toDouble())).toInt()
    }

    /**
     * Cells for [count] photos with [spacing] (fraction of canvas
     * width) between and around cells. Last row stretches to fill.
     */
    fun cells(count: Int, layout: Layout, spacing: Float): List<Cell> {
        val n = count.coerceIn(0, MAX_PHOTOS)
        if (n == 0) return emptyList()
        val cols = columnsFor(n, layout)
        val rows = ceil(n.toDouble() / cols).toInt()
        val gap = spacing.coerceIn(0f, 0.08f)
        val cellH = (1f - gap * (rows + 1)) / rows
        val result = mutableListOf<Cell>()
        var index = 0
        for (row in 0 until rows) {
            val inRow = minOf(cols, n - index)
            val cellW = (1f - gap * (inRow + 1)) / inRow
            for (col in 0 until inRow) {
                result += Cell(
                    left = gap + col * (cellW + gap),
                    top = gap + row * (cellH + gap),
                    width = cellW,
                    height = cellH
                )
                index++
            }
        }
        return result
    }

    /** Canvas pixel size for an aspect ratio at a long edge of 2048. */
    fun canvasSize(aspect: Float): Pair<Int, Int> {
        val longEdge = 2048
        return if (aspect >= 1f) {
            longEdge to (longEdge / aspect).toInt().coerceAtLeast(1)
        } else {
            (longEdge * aspect).toInt().coerceAtLeast(1) to longEdge
        }
    }
}
