package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect

/** GUI-space texture coordinates in the published 63x27 atlas. No menu or hit geometry is modified here. */
internal data class TextureQuad(
    val rect: UiRect, val u: Int, val v: Int, val rotated: Boolean = false,
    val uOffset: Float = 0f, val vOffset: Float = 0f,
    val tintInstanceId: String? = null,
)
internal enum class EdgeSide { TOP, BOTTOM, LEFT, RIGHT }
internal data class DecorativeEdge(val moduleId: String, val side: EdgeSide, val rect: UiRect)

/** Scoped to a single screen: normal frames only reread already-resolved views, not tile geometry. */
internal class ModuleDrawingPlanCache(
    private val create: (List<ModuleView>) -> ModuleDrawingPlan = ModuleDrawingPlan::create,
) {
    private var revision = -1L
    private var plan: ModuleDrawingPlan? = null

    fun forLayout(calculationCount: Long, modules: List<ModuleView>): ModuleDrawingPlan {
        if (revision != calculationCount || plan == null) {
            plan = create(modules)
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
    /** Full ordinary-generator control geometry, committed or dragging, submitted once at L10/2600. */
    val controls: List<TextureQuad>,
    private val footprints: List<UiRect>,
) {
    /** Background, opaque slot covers, then translucent arrows in vertex order: one atlas submission. */
    val committedQuads: List<TextureQuad> = background + slots + arrows

    /** Inside-GUI surface only, not layout occupancy, pointer ownership or a real Slot hit.
     * Do not approximate clipped sides/corners with an outset. */
    fun containsSurface(x: Double, y: Double, includeDecoration: Boolean = true): Boolean =
        footprints.any { it.contains(x, y) } || includeDecoration &&
            (committedQuads.any { it.rect.contains(x, y) } || controls.any { it.rect.contains(x, y) })

    /** Pointer ownership is narrower than the painted inside surface when native UI is present. */
    fun ownsPointer(x: Double, y: Double, nativeRegions: Collection<UiRect>, nativeTarget: () -> Boolean): Boolean =
        containsSurface(x, y, includeDecoration = false) || containsSurface(x, y) &&
            nativeRegions.none { it.contains(x, y) } && !nativeTarget()

    companion object {
        fun create(modules: List<ModuleView>): ModuleDrawingPlan {
            val background = mutableListOf<TextureQuad>()
            val slots = mutableListOf<TextureQuad>()
            val arrows = mutableListOf<TextureQuad>()
            val preview = mutableListOf<TextureQuad>()
            val edges = mutableListOf<DecorativeEdge>()
            val controls = mutableListOf<TextureQuad>()
            // At a T junction a retained side and the neighbour's top slice overlap outside
            // both footprints. The supplied opaque pixels differ there: a persisted ID fixes
            // which edge finishes the joint, independent of layout/session iteration order.
            // Dragged geometry still goes into the separate preview pass after committed tiles.
            val visible = modules.filter { it.displayBounds != null }.sortedBy { it.instanceId }
            val committed = visible.mapNotNull { module ->
                (if (module.isDragging) module.committedBounds else module.displayBounds)?.let { module to it }
            }
            // A dragged module still occupies its saved footprint for its neighbours until drop.
            val retainedEdges = committed.associate { (module, bounds) ->
                module.instanceId to edgeSegments(module.instanceId, bounds,
                    committed.filter { it.first !== module }.map { it.second })
            }
            for (module in visible) {
                val backgroundStart = background.size
                val slotsStart = slots.size
                val previewStart = preview.size
                val bounds = module.displayBounds!!
                val base = when {
                    module.type == ModuleType.INVENTORY_CONTROLS -> controls
                    module.isDragging -> preview
                    else -> background
                }
                val cells = cells(module).map { it.translated(bounds.left, bounds.top) }
                base += centerTiles(bounds, cells)
                val neighbours = if (module.isDragging) emptyList() else committed.filter { it.first !== module }
                val kept = if (module.isDragging) edgeSegments(module.instanceId, bounds, emptyList())
                    else retainedEdges.getValue(module.instanceId)
                for (edge in kept) {
                    val side = edge.side
                    val start = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) bounds.left else bounds.top
                    val rect = edge.rect
                    if (!module.isDragging) edges += edge
                    // Keep the tile phase at the original module edge when a segment is clipped.
                    var position = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) rect.left else rect.top
                    val end = if (side == EdgeSide.TOP || side == EdgeSide.BOTTOM) rect.right else rect.bottom
                    while (position < end) {
                        val phase = (position - start) % 9.0
                        val length = minOf(9.0 - phase, end - position)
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
                // Corners are outside edge intervals, but may enter a diagonal neighbour's
                // committed footprint. Clip every occupied footprint; only attached neighbours'
                // retained borders suppress inner caps. Point/gap contacts keep unoccupied edges.
                val attached = neighbours.filter { (_, other) ->
                    ((bounds.left == other.right || bounds.right == other.left) &&
                        maxOf(bounds.top, other.top) < minOf(bounds.bottom, other.bottom)) ||
                        ((bounds.top == other.bottom || bounds.bottom == other.top) &&
                            maxOf(bounds.left, other.left) < minOf(bounds.right, other.right))
                }
                val occupiedAndBorders = neighbours.map { it.second } + attached.flatMap { (other, _) ->
                    retainedEdges.getValue(other.instanceId).map(DecorativeEdge::rect)
                }
                for ((dx, dy) in listOf(-9 to -9, bounds.width.toInt() to -9,
                    -9 to bounds.height.toInt(), bounds.width.toInt() to bounds.height.toInt())) {
                    val corner = TextureQuad(UiRect(bounds.left + dx, bounds.top + dy, 9.0, 9.0),
                        if (dx < 0) 0 else 18, if (dy < 0) 0 else 18)
                    base += if (module.isDragging) listOf(corner)
                        else occupiedAndBorders.fold(listOf(corner)) { pieces, blocker ->
                            pieces.flatMap { clipOutside(it, blocker) }
                        }
                }
                val slotTarget = if (module.isDragging) preview else slots
                cells.forEach { slotTarget += TextureQuad(it, 27, 0) }
                if (module.type == ModuleType.INVENTORY_CRAFTING) {
                    val arrow = InventorySlotGeometry.craftingArrow(requireNotNull(module.variantId))
                    (if (module.isDragging) preview else arrows) += TextureQuad(
                        arrow.bounds.translated(bounds.left, bounds.top), 45, 0, arrow.pointsDown)
                }
                if (module.type == ModuleType.CARRIED_SHULKER) {
                    for (i in backgroundStart until background.size) background[i] = background[i].copy(tintInstanceId = module.instanceId)
                    for (i in slotsStart until slots.size) slots[i] = slots[i].copy(tintInstanceId = module.instanceId)
                    for (i in previewStart until preview.size) preview[i] = preview[i].copy(tintInstanceId = module.instanceId)
                }
            }
            return ModuleDrawingPlan(background, slots, arrows, preview, edges, controls,
                visible.filterNot { it.isDragging }.map { it.displayBounds!! })
        }

        /** The nine-slice center covers the footprint; decorative sides/corners stay outside. */
        fun centerTiles(bounds: UiRect, cells: List<UiRect> = emptyList()): List<TextureQuad> = buildList {
            for (y in 0 until bounds.height.toInt() step 9) for (x in 0 until bounds.width.toInt() step 9) {
                val rect = UiRect(bounds.left + x, bounds.top + y,
                    minOf(9.0, bounds.width - x), minOf(9.0, bounds.height - y))
                if (cells.none { it.left <= rect.left && it.top <= rect.top && it.right >= rect.right && it.bottom >= rect.bottom }) {
                    add(TextureQuad(rect, 9, 9))
                }
            }
        }

        private fun cells(module: ModuleView): List<UiRect> = when (module.type) {
            ModuleType.INVENTORY_MAIN -> (0 until 27).map { InventorySlotGeometry.cell(it % 9, it / 9) }
            ModuleType.INVENTORY_HOTBAR -> (0 until 9).map { InventorySlotGeometry.cell(it, 0) }
            ModuleType.INVENTORY_EQUIPMENT -> (0 until 4).map {
                InventorySlotGeometry.equipmentCell(requireNotNull(module.variantId), it)
            }
            ModuleType.INVENTORY_OFFHAND -> listOf(InventorySlotGeometry.cell(0, 0))
            ModuleType.INVENTORY_CRAFTING -> InventorySlotGeometry.craftingCells(requireNotNull(module.variantId))
            ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER -> module.type.variants.single { it.stableId == module.variantId }
                .slotOffsets.map { UiRect(it.x.toDouble(), it.y.toDouble(), 18.0, 18.0) }
            else -> emptyList()
        }

        private fun edgeSegments(moduleId: String, bounds: UiRect, neighbours: List<UiRect>): List<DecorativeEdge> = buildList {
            for (side in EdgeSide.entries) {
                val horizontal = side == EdgeSide.TOP || side == EdgeSide.BOTTOM
                val start = if (horizontal) bounds.left else bounds.top
                val end = if (horizontal) bounds.right else bounds.bottom
                val blocked = neighbours.mapNotNull { other ->
                    val touches = when (side) {
                        EdgeSide.TOP -> bounds.top == other.bottom
                        EdgeSide.BOTTOM -> bounds.bottom == other.top
                        EdgeSide.LEFT -> bounds.left == other.right
                        EdgeSide.RIGHT -> bounds.right == other.left
                    }
                    if (!touches) null else {
                        val a = if (horizontal) other.left else other.top
                        val b = if (horizontal) other.right else other.bottom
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
                        add(DecorativeEdge(moduleId, side, rect))
                    }
                    cursor = maxOf(cursor, b)
                }
            }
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
