package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect

/** One set of half-open screen-space edges for drawing, text budgets, clicks and drop markers. */
internal class CarriedTabRow(module: UiRect, count: Int) {
    val bounds = module.copy(height = HEIGHT)
    private val divisor = if (count == 1) 1 else maxOf(3, count)
    private val edges = (0..count).map { module.left + module.width * it / divisor }
    val cells = edges.zipWithNext().mapIndexed { index, (left, right) ->
        val closeLeft = maxOf(left, right - 8.0)
        val textLeft = minOf(left + 2.0, closeLeft)
        Cell(index, UiRect(left, bounds.top, right - left, HEIGHT),
            UiRect(textLeft, bounds.top, (closeLeft - textLeft - 1.0).coerceAtLeast(0.0), HEIGHT),
            UiRect(closeLeft, bounds.top, right - closeLeft, HEIGHT))
    }

    data class Cell(val index: Int, val bounds: UiRect, val text: UiRect, val close: UiRect)

    fun hit(x: Double, y: Double): Cell? = cells.firstOrNull { it.bounds.contains(x, y) }

    /** Original array boundary, before removing the dragged source page from that array. */
    fun insertionAt(x: Double, y: Double): Int? {
        if (!bounds.contains(x, y)) return null
        return cells.firstOrNull { x < it.bounds.left + it.bounds.width / 2.0 }?.index ?: cells.size
    }

    fun insertionMarker(index: Int): UiRect {
        val left = (edges[index] - 0.5).coerceIn(bounds.left, maxOf(bounds.left, bounds.right - 1.0))
        return UiRect(left, bounds.top, minOf(1.0, bounds.width), HEIGHT)
    }

    companion object { const val HEIGHT = 9.0 }
}
