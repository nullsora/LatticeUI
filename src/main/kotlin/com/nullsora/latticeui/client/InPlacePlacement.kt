package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.UiRect

/** GUI-space doubles throughout: odd viewports and half-pixel targets use the same geometry. */
internal object InPlacePlacement {
    data class Placement(val bounds: UiRect, val candidate: Int, val readable: Boolean)
    const val WIDTH = 208.0
    const val MIN_WIDTH = 160.0
    const val MIN_HEIGHT = 74.0 // Header + status/footer + at least one complete labelled row.
    private const val GAP = 3.0

    fun candidates(target: UiRect, width: Double, height: Double, viewportWidth: Int, viewportHeight: Int): List<UiRect> {
        val rightFirst = target.left + target.width / 2 <= viewportWidth / 2.0
        val topFirst = target.top + target.height / 2 <= viewportHeight / 2.0
        val sides = if (rightFirst) listOf(target.right + GAP, target.left - GAP - width)
            else listOf(target.left - GAP - width, target.right + GAP)
        val endsY = if (topFirst) listOf(target.top, target.bottom - height) else listOf(target.bottom - height, target.top)
        val endsX = if (rightFirst) listOf(target.left, target.right - width) else listOf(target.right - width, target.left)
        val vertical = if (topFirst) listOf(target.bottom + GAP, target.top - GAP - height)
            else listOf(target.top - GAP - height, target.bottom + GAP)
        return sides.flatMap { x -> endsY.map { y -> UiRect(x, y, width, height) } } +
            vertical.flatMap { y -> endsX.map { x -> UiRect(x, y, width, height) } }
    }

    fun place(target: UiRect, desiredHeight: Double, viewportWidth: Int, viewportHeight: Int, management: UiRect?): Placement {
        val width = WIDTH.coerceAtMost(viewportWidth.toDouble()).coerceAtLeast(0.0)
        val height = desiredHeight.coerceAtMost(viewportHeight.toDouble()).coerceAtLeast(0.0)
        val candidates = candidates(target, width, height, viewportWidth, viewportHeight)
        val external = candidates.indexOfFirst {
            it.left >= 0 && it.top >= 0 && it.right <= viewportWidth && it.bottom <= viewportHeight &&
                !it.intersects(target) && (management == null || !it.intersects(management))
        }
        val rect = if (external >= 0) candidates[external] else UiRect(
            (target.right - width).coerceIn(0.0, (viewportWidth - width).coerceAtLeast(0.0)),
            target.top.coerceIn(0.0, (viewportHeight - height).coerceAtLeast(0.0)), width, height)
        return Placement(rect, if (external >= 0) external else 8, width >= MIN_WIDTH && height >= MIN_HEIGHT)
    }
}
