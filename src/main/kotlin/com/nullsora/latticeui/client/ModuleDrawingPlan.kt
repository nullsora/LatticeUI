package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect

/** GUI-space texture coordinates in the published 63x27 atlas. No menu or hit geometry is modified here. */
internal data class TextureQuad(
    val rect: UiRect, val u: Int, val v: Int, val rotated: Boolean = false,
    val uOffset: Float = 0f, val vOffset: Float = 0f,
)
internal enum class EdgeSide { TOP, BOTTOM, LEFT, RIGHT }
internal data class DecorativeEdge(val moduleId: String, val side: EdgeSide, val rect: UiRect)

/** Scoped to a single screen: normal frames only reread already-resolved views, not tile geometry. */
internal class ModuleDrawingPlanCache {
    private var revision = -1L
    private var plan: ModuleDrawingPlan? = null

    fun forLayout(calculationCount: Long, modules: List<ModuleView>): ModuleDrawingPlan {
        if (revision != calculationCount || plan == null) {
            plan = ModuleDrawingPlan.create(modules)
            revision = calculationCount
        }
        return requireNotNull(plan)
    }
}

/** The only drawing-plan seam: immutable geometry, separated at the native-item/preview boundaries. */
internal class ModuleDrawingPlan private constructor(
    val background: List<TextureQuad>,
    val slots: List<TextureQuad>,
    val arrows: List<TextureQuad>,
    val preview: List<TextureQuad>,
    val edges: List<DecorativeEdge>,
) {
    /** Background, opaque slot covers, then translucent arrows in vertex order: one atlas submission. */
    val committedQuads: List<TextureQuad> = background + slots + arrows

    companion object {
        fun create(modules: List<ModuleView>): ModuleDrawingPlan {
            val background = mutableListOf<TextureQuad>()
            val slots = mutableListOf<TextureQuad>()
            val arrows = mutableListOf<TextureQuad>()
            val preview = mutableListOf<TextureQuad>()
            val edges = mutableListOf<DecorativeEdge>()
            // At a T junction a retained side and the neighbour's top slice overlap outside
            // both footprints. The supplied opaque pixels differ there: a persisted ID fixes
            // which edge finishes the joint, independent of layout/session iteration order.
            // Dragged geometry still goes into the separate preview pass after committed tiles.
            val visible = modules.filter { it.displayBounds != null }.sortedBy { it.instanceId }
            for (module in visible) {
                val bounds = module.displayBounds!!
                val base = if (module.isDragging) preview else background
                val cells = cells(module).map { it.translated(bounds.left, bounds.top) }
                // The supplied nine-slice has a 9px transparent margin with a fine outer line.
                // Its center covers the footprint; the corner and side slices extend beyond it.
                for (y in 0 until bounds.height.toInt() step 9) for (x in 0 until bounds.width.toInt() step 9) {
                    val rect = UiRect(bounds.left + x, bounds.top + y,
                        minOf(9.0, bounds.width - x), minOf(9.0, bounds.height - y))
                    if (cells.none { it.left <= rect.left && it.top <= rect.top && it.right >= rect.right && it.bottom >= rect.bottom }) {
                        base += TextureQuad(rect, 9, 9)
                    }
                }
                val neighbours = if (module.isDragging) emptyList() else visible.filter { it !== module }
                    .mapNotNull { if (it.isDragging) it.committedBounds else it.displayBounds }
                for (side in EdgeSide.entries) {
                    val start = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) bounds.left else bounds.top
                    val end = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) bounds.right else bounds.bottom
                    val blocked = neighbours.mapNotNull { other ->
                        val touches = when (side) {
                            EdgeSide.TOP -> bounds.top == other.bottom
                            EdgeSide.BOTTOM -> bounds.bottom == other.top
                            EdgeSide.LEFT -> bounds.left == other.right
                            EdgeSide.RIGHT -> bounds.right == other.left
                        }
                        if (!touches) null else {
                            val a = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) other.left else other.top
                            val b = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) other.right else other.bottom
                            maxOf(start, a).takeIf { it < minOf(end, b) }?.let { it to minOf(end, b) }
                        }
                    }.sortedBy { it.first }
                    var cursor = start
                    for ((a, b) in blocked + listOf(end to end)) {
                        if (a > cursor) {
                            val rect = when (side) {
                                EdgeSide.TOP -> UiRect(cursor, bounds.top - 9, a - cursor, 9.0)
                                EdgeSide.BOTTOM -> UiRect(cursor, bounds.bottom, a - cursor, 9.0)
                                EdgeSide.LEFT -> UiRect(bounds.left - 9, cursor, 9.0, a - cursor)
                                EdgeSide.RIGHT -> UiRect(bounds.right, cursor, 9.0, a - cursor)
                            }
                            if (!module.isDragging) edges += DecorativeEdge(module.instanceId, side, rect)
                            // Keep the tile phase at the original module edge when a segment is clipped.
                            var position = cursor
                            while (position < a) {
                                val phase = (position - start) % 9.0
                                val length = minOf(9.0 - phase, a - position)
                                val tile = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM)
                                    UiRect(position, rect.top, length, 9.0)
                                else UiRect(rect.left, position, 9.0, length)
                                base += TextureQuad(tile,
                                    if (side == EdgeSide.LEFT) 0 else if (side == EdgeSide.RIGHT) 18 else 9,
                                    if (side == EdgeSide.TOP) 0 else if (side == EdgeSide.BOTTOM) 18 else 9,
                                    uOffset = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) phase.toFloat() else 0f,
                                    vOffset = if (side == EdgeSide.LEFT || side == EdgeSide.RIGHT) phase.toFloat() else 0f)
                                position += length
                            }
                        }
                        cursor = maxOf(cursor, b)
                    }
                }
                // Corners are outside both edge intervals. Do not let a corner project into an
                // attached neighbour, but preserve it at point contacts and across positive gaps.
                val attached = neighbours.filter { other ->
                    ((bounds.left == other.right || bounds.right == other.left) &&
                        maxOf(bounds.top, other.top) < minOf(bounds.bottom, other.bottom)) ||
                        ((bounds.top == other.bottom || bounds.bottom == other.top) &&
                            maxOf(bounds.left, other.left) < minOf(bounds.right, other.right))
                }
                for ((dx, dy) in listOf(-9 to -9, bounds.width.toInt() to -9,
                    -9 to bounds.height.toInt(), bounds.width.toInt() to bounds.height.toInt())) {
                    val corner = TextureQuad(UiRect(bounds.left + dx, bounds.top + dy, 9.0, 9.0),
                        if (dx < 0) 0 else 18, if (dy < 0) 0 else 18)
                    base += if (module.isDragging) listOf(corner)
                        else attached.fold(listOf(corner)) { pieces, other -> pieces.flatMap { clipOutside(it, other) } }
                }
                val slotTarget = if (module.isDragging) preview else slots
                cells.forEach { slotTarget += TextureQuad(it, 27, 0) }
                if (module.type == ModuleType.INVENTORY_CRAFTING) {
                    val arrow = InventorySlotGeometry.craftingArrow(requireNotNull(module.variantId))
                    (if (module.isDragging) preview else arrows) += TextureQuad(
                        arrow.bounds.translated(bounds.left, bounds.top), 45, 0, arrow.pointsDown)
                }
            }
            return ModuleDrawingPlan(background, slots, arrows, preview, edges)
        }

        private fun cells(module: ModuleView): List<UiRect> = when (module.type) {
            ModuleType.INVENTORY_MAIN -> (0 until 27).map { InventorySlotGeometry.cell(it % 9, it / 9) }
            ModuleType.INVENTORY_HOTBAR -> (0 until 9).map { InventorySlotGeometry.cell(it, 0) }
            ModuleType.INVENTORY_EQUIPMENT -> (0 until 4).map {
                InventorySlotGeometry.equipmentCell(requireNotNull(module.variantId), it)
            }
            ModuleType.INVENTORY_OFFHAND -> listOf(InventorySlotGeometry.cell(0, 0))
            ModuleType.INVENTORY_CRAFTING -> InventorySlotGeometry.craftingCells(requireNotNull(module.variantId))
            else -> emptyList()
        }

        private fun clipOutside(quad: TextureQuad, occupied: UiRect): List<TextureQuad> {
            val rect = quad.rect
            val left = maxOf(rect.left, occupied.left)
            val top = maxOf(rect.top, occupied.top)
            val right = minOf(rect.right, occupied.right)
            val bottom = minOf(rect.bottom, occupied.bottom)
            if (left >= right || top >= bottom) return listOf(quad)
            fun piece(x: Double, y: Double, width: Double, height: Double): TextureQuad = quad.copy(
                rect = UiRect(x, y, width, height),
                uOffset = quad.uOffset + (x - rect.left).toFloat(),
                vOffset = quad.vOffset + (y - rect.top).toFloat(),
            )
            return listOfNotNull(
                (left - rect.left).takeIf { it > 0 }?.let { piece(rect.left, rect.top, it, rect.height) },
                (rect.right - right).takeIf { it > 0 }?.let { piece(right, rect.top, it, rect.height) },
                (top - rect.top).takeIf { it > 0 }?.let { piece(left, rect.top, right - left, it) },
                (rect.bottom - bottom).takeIf { it > 0 }?.let { piece(left, bottom, right - left, it) },
            )
        }
    }
}
