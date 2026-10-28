package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.client.HostGuiRect
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect

/** Uses the host's resolved presentation and exact drawing plan, not a second layout. */
internal object HostAreaProjection {
    fun project(width: Int, height: Int, modules: List<ModuleView>, plan: ModuleDrawingPlan,
        surfaces: List<UiRect>, controls: UiRect?, modulesVisible: Boolean = true): List<HostGuiRect> {
        val footprints = if (modulesVisible) modules.filter { it.isVisible && !it.isTemporarilyCollapsed }.mapNotNull { it.displayBounds } else emptyList()
        val painted = buildList {
            addAll(footprints)
            if (modulesVisible) (plan.committedQuads + plan.controls + plan.preview).forEach { quad ->
                // Footprints already cover interior tiles. Keep the actual clipped exterior pieces.
                if (footprints.none { quad.rect.left >= it.left && quad.rect.top >= it.top && quad.rect.right <= it.right && quad.rect.bottom <= it.bottom }) add(quad.rect)
            }
            addAll(surfaces)
            controls?.let(::add)
        }
        return painted.mapNotNull { rect ->
            val left = maxOf(0.0, rect.left); val top = maxOf(0.0, rect.top)
            val right = minOf(width.toDouble(), rect.right); val bottom = minOf(height.toDouble(), rect.bottom)
            if (left < right && top < bottom) HostGuiRect(left, top, right - left, bottom - top) else null
        }.distinct()
    }
}
