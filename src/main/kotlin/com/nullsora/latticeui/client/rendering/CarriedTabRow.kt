package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect

/** One set of half-open screen-space edges for drawing, text budgets, clicks and drop markers. */
internal class CarriedTabRow(module: UiRect, count: Int) {
    val bounds = module.copy(height = HEIGHT)
    private val divisor = if (count == 1) 1 else maxOf(3, count)
    private val edges = (0..count).map { module.left + module.width * it / divisor }
    private val nameHeight = if (count == 5) HEIGHT - 1.0 else HEIGHT
    val cells = edges.zipWithNext().mapIndexed { index, (left, right) ->
        val closeLeft = maxOf(left, right - 8.0)
        Cell(index, UiRect(left, bounds.top, right - left, HEIGHT),
            UiRect(closeLeft, bounds.top, right - closeLeft, HEIGHT), nameHeight)
    }

    data class Cell(val index: Int, val bounds: UiRect, val close: UiRect, private val nameHeight: Double) {
        fun label(showClose: Boolean, hasIcon: Boolean = false): Label {
            val start = minOf(bounds.left + 2.0, bounds.right)
            val top = bounds.top + (HEIGHT - nameHeight) / 2.0
            val iconSize = nameHeight - 1.0 // The glyphs sit inside the nominal line height.
            // Only draw an icon that fits even when X appears, so it never jumps on hover.
            val icon = if (hasIcon && start + iconSize <= close.left - 1.0)
                UiRect(start, top, iconSize, iconSize) else null
            val left = icon?.let { it.right + 1.0 } ?: start
            val right = (if (showClose) close.left else bounds.right) - 1.0
            return Label(icon, UiRect(left, top, (right - left).coerceAtLeast(0.0), nameHeight),
                (nameHeight / HEIGHT).toFloat())
        }
    }

    data class Label(val icon: UiRect?, val text: UiRect, val scale: Float)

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
