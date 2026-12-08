package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect

/** One set of half-open screen-space edges for drawing, text budgets, clicks and drop markers. */
internal class CarriedTabRow private constructor(val bounds: UiRect, count: Int) {
    private val divisor = maxOf(3, count)
    private val edges = (0..count).map { bounds.left + bounds.width * it / divisor }
    private val iconSize = if (count == 5) 7.0 else 8.0
    val cells = edges.zipWithNext().mapIndexed { index, (left, right) ->
        val closeLeft = maxOf(left, right - 8.0)
        Cell(index, UiRect(left, bounds.top, right - left, bounds.height),
            UiRect(closeLeft, bounds.top, right - closeLeft, bounds.height), iconSize)
    }

    data class Cell(val index: Int, val bounds: UiRect, val close: UiRect, private val iconSize: Double) {
        fun label(showClose: Boolean, hasIcon: Boolean = false): Label {
            val start = minOf(bounds.left + 2.0, bounds.right)
            // Only draw an icon that fits even when X appears, so it never jumps on hover.
            val icon = if (hasIcon && start + iconSize <= close.left - 1.0)
                UiRect(start, bounds.top + (bounds.height - iconSize) / 2.0, iconSize, iconSize) else null
            val left = icon?.let { it.right + 1.0 } ?: start
            val right = (if (showClose) close.left else bounds.right) - 1.0
            return Label(icon, UiRect(left, bounds.top + (bounds.height - NAME_HEIGHT) / 2.0,
                (right - left).coerceAtLeast(0.0), NAME_HEIGHT))
        }
    }

    data class Label(val icon: UiRect?, val text: UiRect)

    fun hit(x: Double, y: Double): Cell? = cells.firstOrNull { it.bounds.contains(x, y) }

    /** Original array boundary, before removing the dragged source page from that array. */
    fun insertionAt(x: Double, y: Double): Int? {
        if (!bounds.contains(x, y)) return null
        return cells.firstOrNull { x < it.bounds.left + it.bounds.width / 2.0 }?.index ?: cells.size
    }

    fun insertionMarker(index: Int): UiRect {
        val left = (edges[index] - 0.5).coerceIn(bounds.left, maxOf(bounds.left, bounds.right - 1.0))
        return UiRect(left, bounds.top, minOf(1.0, bounds.width), bounds.height)
    }

    companion object {
        const val HEIGHT = 9.0
        private const val NAME_HEIGHT = 8.0

        fun at(title: ModuleTitle, count: Int): CarriedTabRow? =
            title.tabBounds.takeIf { count > 0 && it.width > 0.0 }?.let { CarriedTabRow(it, count) }

        // A projected multi-page carried group has the same grip and whole-group close as a
        // committed one, but has no effective title for hit testing until the move commits.
        fun projected(title: UiRect, count: Int): CarriedTabRow {
            val left = title.left + 8.0
            val right = title.right - 8.0
            return CarriedTabRow(UiRect(left, title.top, (right - left).coerceAtLeast(0.0), title.height), count)
        }
    }
}
