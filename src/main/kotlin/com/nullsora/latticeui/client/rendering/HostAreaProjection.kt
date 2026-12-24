package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.client.HostGuiRect
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect

/** External exclusions follow committed occupancy, not draw order, decoration or temporary paint. */
internal object HostAreaProjection {
    @Suppress("UNUSED_PARAMETER")
    fun project(width: Int, height: Int, modules: List<ModuleView>, plan: ModuleDrawingPlan,
        surfaces: List<UiRect>, controls: UiRect?, modulesVisible: Boolean = true): List<HostGuiRect> {
        val occupied = buildList {
            if (modulesVisible) for (module in modules) {
                if (module.isVisible && !module.isTemporarilyCollapsed) module.committedBounds?.let(::add)
            }
            addAll(surfaces)
            controls?.let(::add)
        }
        val clipped = occupied.mapNotNull { rect ->
            val left = maxOf(0.0, rect.left)
            val top = maxOf(0.0, rect.top)
            val right = minOf(width.toDouble(), rect.right)
            val bottom = minOf(height.toDouble(), rect.bottom)
            if (left < right && top < bottom) UiRect(left, top, right - left, bottom - top) else null
        }.distinct().sortedBy { it.left }

        // Merge horizontal runs in each strip, then extend only identical runs vertically.
        // The result is disjoint and canonical even when a hidden interior edge comes or goes.
        val edges = clipped.flatMap { listOf(it.top, it.bottom) }.distinct().sorted()
        val result = mutableListOf<HostGuiRect>()
        var previous = emptyMap<Pair<Double, Double>, Int>()
        for ((top, bottom) in edges.zipWithNext()) {
            val current = mutableMapOf<Pair<Double, Double>, Int>()
            fun emit(left: Double, right: Double) {
                val span = left to right
                val index = previous[span]
                if (index == null) {
                    current[span] = result.size
                    result += HostGuiRect(left, top, right - left, bottom - top)
                } else {
                    current[span] = index
                    result[index] = result[index].copy(height = bottom - result[index].y)
                }
            }
            var left = 0.0
            var right = 0.0
            for (rect in clipped) {
                if (rect.top >= bottom || rect.bottom <= top) continue
                if (rect.left > right) {
                    if (left < right) emit(left, right)
                    left = rect.left
                }
                right = maxOf(right, rect.right)
            }
            if (left < right) emit(left, right)
            previous = current
        }
        return result
    }
}
