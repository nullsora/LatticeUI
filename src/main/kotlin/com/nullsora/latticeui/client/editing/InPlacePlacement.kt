package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.layout.UiRect

/** GUI-space doubles throughout: odd viewports and half-pixel targets use the same geometry. */
internal object InPlacePlacement {
    data class Placement(val bounds: UiRect, val candidate: Int, val readable: Boolean)
    fun candidates(target: UiRect, width: Double, height: Double, viewportWidth: Int, viewportHeight: Int, gap: Double = 3.0): List<UiRect> {
        val rightFirst = target.left + target.width / 2 <= viewportWidth / 2.0
        val topFirst = target.top + target.height / 2 <= viewportHeight / 2.0
        val sides = if (rightFirst) listOf(target.right + gap, target.left - gap - width)
            else listOf(target.left - gap - width, target.right + gap)
        val endsY = if (topFirst) listOf(target.top, target.bottom - height) else listOf(target.bottom - height, target.top)
        val endsX = if (rightFirst) listOf(target.left, target.right - width) else listOf(target.right - width, target.left)
        val vertical = if (topFirst) listOf(target.bottom + gap, target.top - gap - height)
            else listOf(target.top - gap - height, target.bottom + gap)
        return sides.flatMap { x -> endsY.map { y -> UiRect(x, y, width, height) } } +
            vertical.flatMap { y -> endsX.map { x -> UiRect(x, y, width, height) } }
    }

    fun place(target: UiRect, desiredWidth: Double, desiredHeight: Double, minimumWidth: Double, minimumHeight: Double,
        viewportWidth: Int, viewportHeight: Int, management: UiRect?, gap: Double = 3.0): Placement {
        val width = desiredWidth.coerceAtMost(viewportWidth.toDouble()).coerceAtLeast(0.0)
        val height = desiredHeight.coerceAtMost(viewportHeight.toDouble()).coerceAtLeast(0.0)
        val candidates = candidates(target, width, height, viewportWidth, viewportHeight, gap)
        val external = candidates.indexOfFirst {
            it.left >= 0 && it.top >= 0 && it.right <= viewportWidth && it.bottom <= viewportHeight &&
                !it.intersects(target) && (management == null || !it.intersects(management))
        }
        val rect = if (external >= 0) candidates[external] else UiRect(
            (target.right - width).coerceIn(0.0, (viewportWidth - width).coerceAtLeast(0.0)),
            target.top.coerceIn(0.0, (viewportHeight - height).coerceAtLeast(0.0)), width, height)
        return Placement(rect, if (external >= 0) external else 8, width >= minimumWidth && height >= minimumHeight)
    }
}
