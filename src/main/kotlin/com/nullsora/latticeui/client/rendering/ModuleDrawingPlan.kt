package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.client.ModuleFrameTint
import com.nullsora.latticeui.client.rendering.ModuleTitleBars.subtract
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.resources.ResourceLocation
import kotlin.math.ceil

/** Source texels and target GUI geometry are independent; HD packs retain normalized UVs. */
internal data class TextureQuad(
    val rect: UiRect, val u: Int, val v: Int, val rotated: Boolean = false,
    val uOffset: Float = 0f, val vOffset: Float = 0f,
    val tintInstanceId: String? = null,
    val texture: ResourceLocation = ATLAS,
    val textureWidth: Int = 63, val textureHeight: Int = 27,
    val sourceWidth: Double? = null, val sourceHeight: Double? = null,
    val tint: Int = -1,
    val frameTint: ModuleFrameTint? = null,
) {
    val source = UiRect(u + uOffset.toDouble(), v + vOffset.toDouble(), sourceWidth ?: rect.width, sourceHeight ?: rect.height)
    val normalizedUv = source.let { listOf((it.left / textureWidth).toFloat(), (it.top / textureHeight).toFloat(),
        (it.right / textureWidth).toFloat(), (it.bottom / textureHeight).toFloat()) }
    companion object { val ATLAS: ResourceLocation = ResourceLocation.parse("latticeui:textures/gui/module_atlas.png") }
}
internal enum class EdgeSide(val horizontal: Boolean) { TOP(true), BOTTOM(true), LEFT(false), RIGHT(false) }
internal data class DecorativeEdge(val moduleId: String, val side: EdgeSide, val rect: UiRect)
internal data class TitleSideJoint(val neighbour: String, val bounds: UiRect, val trimCuts: List<UiRect>)

/** A raised pane at the supplied body bounds, plus the remaining painted surface after clipping. */
internal class ModuleHoverFrame(
    val bounds: UiRect,
    val quads: List<TextureQuad>,
    private val titleBounds: UiRect?,
    private val viewport: UiRect,
    private val protectedRegions: List<UiRect>,
) {
    fun containsSurface(x: Double, y: Double): Boolean {
        // The title is painted in its own pass but still contributes to the inside-GUI surface.
        if (titleBounds?.contains(x, y) == true && viewport.contains(x, y) &&
            protectedRegions.none { it.contains(x, y) }) return true
        return quads.any { it.rect.contains(x, y) }
    }

    fun withSlotBackgrounds(cells: List<UiRect>): List<TextureQuad> {
        if (cells.isEmpty()) return quads
        val slots = inventorySlotBackgroundQuads(cells).flatMap { ModuleDrawingPlan.clipInside(it, bounds) }
        return quads + ModuleDrawingPlan.clipOutside(slots, protectedRegions)
    }
}

/** Scoped to a single screen: normal frames only reread already-resolved views, not tile geometry. */
internal class ModuleDrawingPlanCache(
    private val appearances: () -> ModuleAppearanceSnapshot = { ModuleAppearances.snapshot },
    private val create: (List<ModuleView>, ModuleAppearanceSnapshot, List<UiRect>) -> ModuleDrawingPlan = ModuleDrawingPlan::create,
) {
    private var revision = -1L
    private var appearanceRevision = -1L
    private var protected: List<UiRect> = emptyList()
    private var plan: ModuleDrawingPlan? = null
    private var stack: List<ModuleView> = emptyList()
    private var raised: Pair<String, ModuleDrawingPlan>? = null
    private data class TrimKey(val raisedInstance: String?, val titleInstance: String, val joints: List<TitleSideJoint>)
    private var trimmed: Pair<TrimKey, ModuleDrawingPlan>? = null

    fun forLayout(calculationCount: Long, modules: List<ModuleView>, protectedRegions: List<UiRect> = emptyList(),
        raisedInstance: String? = null, titleInstance: String? = null, titleJoints: List<TitleSideJoint> = emptyList()): ModuleDrawingPlan {
        val appearance = appearances()
        val changed = revision != calculationCount || appearanceRevision != appearance.revision ||
            protected != protectedRegions || plan == null
        // Activation, pinning and temporary hide/show don't recalculate committed geometry.
        val reordered = changed || stack.size != modules.size || stack.indices.any {
            stack[it].instanceId != modules[it].instanceId || stack[it].alwaysOnTop != modules[it].alwaysOnTop
        }
        if (changed || (reordered && plan?.sameJoints(modules) != true)) {
            plan = create(modules, appearance, protectedRegions)
            raised = null
            trimmed = null
            revision = calculationCount
            appearanceRevision = appearance.revision
            protected = protectedRegions.toList()
        }
        if (reordered) stack = modules.toList()
        val ordinary = requireNotNull(plan)
        val base = if (raisedInstance == null) ordinary else
            raised?.takeIf { it.first == raisedInstance }?.second
                ?: ordinary.without(raisedInstance).also { raised = raisedInstance to it }
        if (titleInstance == null || titleInstance == raisedInstance) return base
        val key = TrimKey(raisedInstance, titleInstance, titleJoints)
        trimmed?.takeIf { it.first == key }?.let { return it.second }
        val bounds = modules.firstOrNull { it.instanceId == titleInstance }?.displayBounds ?: return base
        return base.withoutTrim(titleInstance, bounds, titleJoints).also { trimmed = key to it }
    }
}

internal fun inventorySlotBackgroundQuads(cells: List<UiRect>): List<TextureQuad> {
    val size = InventorySlotGeometry.CELL_SIZE.toDouble()
    return cells.filter { it.width == size && it.height == size }.map { TextureQuad(it, 27, 0) }
}

internal fun craftingArrowQuad(bounds: UiRect, pointsDown: Boolean) = TextureQuad(bounds, 45, 0, pointsDown)

/** Ordered material runs, never a global texture sort. */
internal fun textureRuns(quads: List<TextureQuad>): List<List<TextureQuad>> {
    val runs = mutableListOf<MutableList<TextureQuad>>()
    for (quad in quads) {
        if (runs.lastOrNull()?.last()?.texture != quad.texture) runs += mutableListOf(quad)
        else runs.last() += quad
    }
    return runs
}

/** The only drawing-plan seam: immutable geometry, separated at the native-item/preview boundaries. */
internal class ModuleDrawingPlan private constructor(
    private val modules: List<ModulePaint>,
    private val detached: Map<String, Set<String>> = emptyMap(),
) {
    private data class ModulePaint(
        val id: String,
        val footprint: UiRect?,
        val background: List<TextureQuad> = emptyList(),
        val slots: List<TextureQuad> = emptyList(),
        val arrows: List<TextureQuad> = emptyList(),
        val preview: List<TextureQuad> = emptyList(),
        val edges: List<DecorativeEdge> = emptyList(),
    )

    val background: List<TextureQuad> = modules.flatMap { it.background }
    val slots: List<TextureQuad> = modules.flatMap { it.slots }
    val arrows: List<TextureQuad> = modules.flatMap { it.arrows }
    val preview: List<TextureQuad> = modules.flatMap { it.preview }
    val edges: List<DecorativeEdge> = modules.flatMap { it.edges }
    private val footprints = modules.mapNotNull { it.footprint }

    /** Background, slot covers, then arrows in vertex order; only adjacent materials are batched. */
    val committedQuads: List<TextureQuad> = background + slots + arrows
    val committedRuns = textureRuns(committedQuads)
    val previewRuns = textureRuns(preview)

    // A pure reorder can reuse every tile unless it changes which touching pairs remain independent.
    internal fun sameJoints(stack: List<ModuleView>): Boolean =
        modules.map { it.id } == stack.filter { it.displayBounds != null }.map { it.instanceId }.sorted() &&
            detached == detachedContacts(stack)

    // Slice only after resolving all joints. A raised window has no base paint but still needs its
    // own composition turn.
    private val windows by lazy(LazyThreadSafetyMode.NONE) {
        modules.associate { it.id to ModuleDrawingPlan(listOf(it)) }
    }
    fun forWindow(instanceId: String): ModuleDrawingPlan = windows[instanceId] ?: EMPTY

    /** Inside-GUI surface only, not layout occupancy, pointer ownership or a real Slot hit.
     * Do not approximate clipped sides/corners with an outset. */
    fun containsSurface(x: Double, y: Double, includeDecoration: Boolean = true): Boolean =
        footprints.any { it.contains(x, y) } || includeDecoration && committedQuads.any { it.rect.contains(x, y) }

    // Filter already-resolved paint, not layout inputs: neighbours keep their committed joints.
    internal fun without(instanceId: String): ModuleDrawingPlan =
        if (modules.none { it.id == instanceId }) this else ModuleDrawingPlan(modules.filterNot { it.id == instanceId })

    /** In a title-only hover, keep normal contents and slots; replace only the old outer rim. */
    private fun ModulePaint.withoutTrim(bounds: UiRect): ModulePaint = copy(
        background = background.flatMap { clipInside(it, bounds) },
        preview = preview.flatMap { clipInside(it, bounds) },
        edges = emptyList(),
    )

    internal fun withoutTrim(instanceId: String, bounds: UiRect, joints: List<TitleSideJoint>): ModuleDrawingPlan =
        ModuleDrawingPlan(modules.map { paint ->
            if (paint.id == instanceId) return@map paint.withoutTrim(bounds)
            val cuts = joints.firstOrNull { it.neighbour == paint.id }?.trimCuts ?: return@map paint
            paint.copy(background = clipOutside(paint.background, cuts),
                edges = cuts.fold(paint.edges) { edges, cut ->
                    edges.flatMap { edge -> edge.rect.subtract(cut).map { edge.copy(rect = it) } }
                })
        })

    companion object {
        private val EMPTY = ModuleDrawingPlan(emptyList())

        // A dragged window still occupies its saved footprint for its neighbours until drop.
        private fun ModuleView.normalBounds(): UiRect? =
            if (displayBounds != null && isDragging) committedBounds else displayBounds

        /** Input is back to front, not the stable ID order used to emit quads. For two touching
         * rectangles, an intervening footprint intersects both iff it crosses their shared segment
         * with positive length. That breaks the whole contact, not just the covered pixels. */
        private fun detachedContacts(stack: List<ModuleView>): Map<String, Set<String>> {
            val detached = mutableMapOf<String, MutableSet<String>>()
            for ((index, back) in stack.withIndex()) {
                val bounds = back.normalBounds() ?: continue
                val intervening = mutableListOf<UiRect>()
                for (next in index + 1 until stack.size) {
                    val front = stack[next]
                    val other = front.normalBounds() ?: continue
                    val sameLayer = back.alwaysOnTop == front.alwaysOnTop
                    if (bounds.intersects(other)) {
                        if (sameLayer) intervening += other
                    } else if (attached(bounds, other) && (!sameLayer || intervening.any { it.intersects(other) })) {
                        detached.getOrPut(back.instanceId) { mutableSetOf() }.add(front.instanceId)
                        detached.getOrPut(front.instanceId) { mutableSetOf() }.add(back.instanceId)
                    }
                }
            }
            return detached
        }

        // Only an existing vertical joint can continue into the title. Never use a decoration
        // or the expanded row itself to decide whether two windows overlap or a joint is broken.
        fun titleSideJoints(stack: List<ModuleView>, owner: ModuleView, title: ModuleTitle): List<TitleSideJoint> {
            val body = requireNotNull(owner.displayBounds)
            val detached = detachedContacts(stack)[owner.instanceId].orEmpty()
            return stack.mapNotNull { other ->
                val bounds = other.normalBounds() ?: return@mapNotNull null
                if (!body.beside(bounds) || !attached(body, bounds) || other.instanceId in detached) return@mapNotNull null
                // A widened title may cover the neighbour. Keep its entire body underneath,
                // including image backgrounds visible through a translucent title.
                val cuts = title.paintBounds.flatMap { it.withSideCaps(bounds).subtract(bounds) }
                TitleSideJoint(other.instanceId, bounds, cuts)
            }
        }

        private fun UiRect.beside(other: UiRect) = left == other.right || right == other.left

        // At flush ends the horizontal strips continue across the joint instead of two inner corners.
        private fun UiRect.withSideCaps(other: UiRect): UiRect {
            if (!beside(other)) return this
            val above = if (top == other.top) 9.0 else 0.0
            val below = if (bottom == other.bottom) 9.0 else 0.0
            return copy(top = top - above, height = height + above + below)
        }

        fun create(modules: List<ModuleView>, appearances: ModuleAppearanceSnapshot = ModuleAppearances.snapshot,
            protectedRegions: List<UiRect> = emptyList()): ModuleDrawingPlan {
            val detached = detachedContacts(modules)
            // At a T junction a retained side and the neighbour's top slice overlap outside
            // both footprints. The supplied opaque pixels differ there: a persisted ID fixes
            // which edge finishes the joint, independent of layout/session iteration order.
            // Dragged geometry still goes into the separate preview pass after committed tiles.
            val visible = modules.filter { it.displayBounds != null }.sortedBy { it.instanceId }
            val skins = visible.associate { it.instanceId to appearances.resolve(it) }
            val committed = visible.mapNotNull { module -> module.normalBounds()?.let { module to it } }
            // Use the same neighbours for edge removal, image clipping and corner caps. A detached
            // contact must not crop the rim again later. Keep ordinary diagonal pixel clipping.
            fun clippingNeighbours(module: ModuleView, bounds: UiRect): List<Pair<ModuleView, UiRect>> {
                val independent = detached[module.instanceId].orEmpty()
                return committed.filter { (other, footprint) ->
                    other !== module && !bounds.intersects(footprint) && other.instanceId !in independent
                }
            }
            val retainedEdges = committed.associate { (module, bounds) ->
                module.instanceId to if (skins[module.instanceId] is ModuleSkin.Image) emptyList() else
                    edgeSegments(module.instanceId, bounds, clippingNeighbours(module, bounds).map { it.second })
            }
            return ModuleDrawingPlan(visible.map { module ->
                val skin = skins.getValue(module.instanceId)
                val bounds = module.displayBounds!!
                val content = requireNotNull(module.contentBounds)
                val cells = if (skin.slots) cells(module).map { it.translated(content.left, content.top) } else emptyList()
                val neighbours = if (module.isDragging) emptyList() else clippingNeighbours(module, bounds)
                val edges = when {
                    skin is ModuleSkin.Image -> emptyList()
                    module.isDragging -> edgeSegments(module.instanceId, bounds, emptyList())
                    else -> retainedEdges.getValue(module.instanceId)
                }
                val backdrop = if (skin is ModuleSkin.Image) {
                    val sx = if (skin.fit == ModuleSkin.Fit.STRETCH) content.width / skin.logicalWidth else 1.0
                    val sy = if (skin.fit == ModuleSkin.Fit.STRETCH) content.height / skin.logicalHeight else 1.0
                    val image = TextureQuad(UiRect(content.left - skin.originX * sx, content.top - skin.originY * sy,
                        skin.logicalWidth * sx, skin.logicalHeight * sy), skin.source.left.toInt(), skin.source.top.toInt(),
                        uOffset = (skin.source.left % 1).toFloat(), vOffset = (skin.source.top % 1).toFloat(),
                        texture = skin.texture, textureWidth = skin.textureWidth, textureHeight = skin.textureHeight,
                        sourceWidth = skin.source.width, sourceHeight = skin.source.height)
                    val allowed = UiRect(content.left - skin.decoration.left, content.top - skin.decoration.top,
                        content.width + skin.decoration.left + skin.decoration.right,
                        content.height + skin.decoration.top + skin.decoration.bottom)
                    clipOutside(clipInside(image, allowed), neighbours.map { it.second })
                } else {
                    val occupiedAndBorders = neighbours.map { it.second } + neighbours.flatMap { (other, footprint) ->
                        if (attached(bounds, footprint)) retainedEdges.getValue(other.instanceId).map(DecorativeEdge::rect)
                        else emptyList()
                    }
                    centerTiles(bounds, cells) + tiledTrim(bounds, edges, occupiedAndBorders)
                }
                val slots = inventorySlotBackgroundQuads(cells)
                val arrows = if (skin.arrows && module.type == ModuleType.INVENTORY_CRAFTING) {
                    val arrow = InventorySlotGeometry.craftingArrow(requireNotNull(module.variantId))
                    listOf(craftingArrowQuad(arrow.bounds.translated(content.left, content.top), arrow.pointsDown))
                } else emptyList()
                val tintInstance = module.instanceId.takeIf { module.type == ModuleType.CARRIED_SHULKER }
                fun paint(quads: List<TextureQuad>, instanceTint: String? = null, frame: ModuleFrameTint? = null): List<TextureQuad> {
                    val tinted = if (skin.tint == -1 && instanceTint == null && frame == null) quads
                        else quads.map { it.copy(tint = skin.tint, tintInstanceId = instanceTint, frameTint = frame) }
                    return clipOutside(tinted, protectedRegions)
                }
                val base = paint(backdrop, tintInstance, appearances.frameTint(module))
                ModulePaint(module.instanceId, bounds.takeUnless { module.isDragging },
                    background = if (!module.isDragging) base else emptyList(),
                    slots = if (!module.isDragging) paint(slots, tintInstance) else emptyList(),
                    arrows = if (!module.isDragging) paint(arrows) else emptyList(),
                    preview = if (module.isDragging) base + paint(slots + arrows, tintInstance) else emptyList(),
                    edges = if (module.isDragging) emptyList() else edges)
            }, detached)
        }

        /** The caller supplies the combined body. An image skin is never stretched to the
         * temporary size; the expanded frame uses the tiled atlas with the resolved tint. */
        fun hoverFrame(module: ModuleView, body: UiRect, viewport: UiRect, protectedRegions: List<UiRect>,
            title: UiRect? = null): ModuleHoverFrame {
            val paint = centerTiles(body) + frameTrim(module.instanceId, framePieces(body, title))
            val clipped = clipFrame(paint, viewport, protectedRegions)
            val appearance = ModuleAppearances.snapshot
            val tint = appearance.resolve(module).tint
            val frame = appearance.frameTint(module)
            val quads = if (tint == -1 && frame == null) clipped else clipped.map { it.copy(tint = tint, frameTint = frame) }
            return ModuleHoverFrame(body, quads, title, viewport, protectedRegions)
        }

        fun floatingTrim(module: ModuleView, title: UiRect?, extension: UiRect?, viewport: UiRect, obstacles: List<UiRect>,
            appearances: ModuleAppearanceSnapshot, joints: List<TitleSideJoint> = emptyList()): List<TextureQuad> {
            val pieces = framePieces(requireNotNull(module.contentBounds), title)
            val trim = frameTrim(module.instanceId, if (extension == null) pieces else pieces + extension, joints)
            val tint = appearances.resolve(module).tint
            val tintId = module.instanceId.takeIf { module.type == ModuleType.CARRIED_SHULKER }
            val clipped = clipFrame(trim, viewport, obstacles)
            val frame = appearances.frameTint(module)
            return if (tint == -1 && tintId == null && frame == null) clipped
                else clipped.map { it.copy(tint = tint, tintInstanceId = tintId, frameTint = frame) }
        }

        // Only the exposed title pieces join the shape. Never fill the bounding box of an overhang.
        private fun framePieces(body: UiRect, title: UiRect?): List<UiRect> =
            listOf(body) + title?.let { clipOutside(TextureQuad(it, 9, 9), body).map(TextureQuad::rect) }.orEmpty()

        private fun frameTrim(instanceId: String, pieces: List<UiRect>, joints: List<TitleSideJoint> = emptyList()): List<TextureQuad> {
            // Remove shared sides before computing the diagonal joins. Otherwise the body's
            // missing vertical strip still cuts a notch out of an overhanging title's underside.
            val sides = pieces.associateWith { piece -> joints.map { it.bounds }.filter { piece.beside(it) } }
            val edges = pieces.associateWith { piece ->
                edgeSegments(instanceId, piece, pieces.filterNot { it == piece } + sides.getValue(piece))
            }
            return buildList {
                for (piece in pieces) {
                    val others = pieces.filterNot { it == piece }
                    // A side pane and the title can meet at just one point. Their outer
                    // strips still form a concave joint even without a shared side.
                    val neighbours = others.flatMap { edges.getValue(it) }
                    val perimeter = edges.getValue(piece)
                    val caps = others + neighbours.map(DecorativeEdge::rect) + sides.getValue(piece).map { it.withSideCaps(piece) }
                    val joins = perimeter.flatMap { edge -> neighbours.flatMap { joinCuts(edge, it) } }
                    val border = clipOutside(tiledTrim(piece, perimeter, caps), others + joins)
                    // Only residual corner caps can still overlap beyond the edge strips.
                    if (pieces.size > 2 && others.any { !attached(piece, it) }) {
                        val vicinity = UiRect(piece.left - 9, piece.top - 9, piece.width + 18, piece.height + 18)
                        addAll(clipOutside(border, mapNotNull { it.rect.takeIf(vicinity::intersects) }))
                    } else addAll(border)
                }
            }
        }

        /** At a concave join, keep the closer edge's texels, giving ties to the horizontal strip.
         * A pixel-stepped diagonal preserves both arms even when the atlas is transparent. */
        private fun joinCuts(edge: DecorativeEdge, neighbour: DecorativeEdge): List<UiRect> {
            val horizontal = edge.side.horizontal
            if (!edge.rect.intersects(neighbour.rect)) return emptyList()
            val left = maxOf(edge.rect.left, neighbour.rect.left)
            val right = minOf(edge.rect.right, neighbour.rect.right)
            val top = maxOf(edge.rect.top, neighbour.rect.top)
            val bottom = minOf(edge.rect.bottom, neighbour.rect.bottom)
            if (horizontal == neighbour.side.horizontal) {
                if (edge.side == neighbour.side) return emptyList()
                // A protection cut can leave a narrow gap between the title and the pane.
                // Both strips are equally deep: split halfway, retaining each opaque inner edge.
                val halfWidth = (right - left) / 2
                val halfHeight = (bottom - top) / 2
                return listOf(when (edge.side) {
                    EdgeSide.LEFT -> UiRect(left, top, halfWidth, bottom - top)
                    EdgeSide.RIGHT -> UiRect(left + halfWidth, top, halfWidth, bottom - top)
                    EdgeSide.TOP -> UiRect(left, top, right - left, halfHeight)
                    EdgeSide.BOTTOM -> UiRect(left, top + halfHeight, right - left, halfHeight)
                })
            }
            val across = if (horizontal) edge else neighbour
            val upright = if (horizontal) neighbour else edge
            val facesRight = upright.side == EdgeSide.RIGHT
            val facesDown = across.side == EdgeSide.BOTTOM
            val cutBelow = horizontal == facesDown

            return buildList {
                for (column in 0 until 9) {
                    val start = if (facesRight) upright.rect.left + column else upright.rect.right - column - 1
                    val x = maxOf(left, start)
                    val endX = minOf(right, start + 1)
                    val split = if (facesDown) across.rect.top + column + 1 else across.rect.bottom - column - 1
                    val y = if (cutBelow) maxOf(top, split) else top
                    val endY = if (cutBelow) bottom else minOf(bottom, split)
                    if (x < endX && y < endY) add(UiRect(x, y, endX - x, endY - y))
                }
            }
        }

        private fun clipFrame(quads: List<TextureQuad>, viewport: UiRect, obstacles: List<UiRect>) =
            clipOutside(quads.flatMap { clipInside(it, viewport) }, obstacles)

        private fun attached(bounds: UiRect, other: UiRect): Boolean =
            ((bounds.left == other.right || bounds.right == other.left) &&
                maxOf(bounds.top, other.top) < minOf(bounds.bottom, other.bottom)) ||
                ((bounds.top == other.bottom || bounds.bottom == other.top) &&
                    maxOf(bounds.left, other.left) < minOf(bounds.right, other.right))

        private fun tiledTrim(bounds: UiRect, edges: List<DecorativeEdge>, cornerBlockers: List<UiRect>): List<TextureQuad> = buildList {
            for (edge in edges) {
                val side = edge.side
                val horizontal = side.horizontal
                val start = if (horizontal) bounds.left else bounds.top
                val rect = edge.rect
                // Keep the tile phase at the original module edge when a segment is clipped.
                var position = if (horizontal) rect.left else rect.top
                val end = if (horizontal) rect.right else rect.bottom
                while (position < end) {
                    val phase = (position - start) % 9.0
                    val length = minOf(9.0 - phase, end - position)
                    val tile = if (horizontal) UiRect(position, rect.top, length, 9.0)
                        else UiRect(rect.left, position, 9.0, length)
                    add(TextureQuad(tile,
                        if (side == EdgeSide.LEFT) 0 else if (side == EdgeSide.RIGHT) 18 else 9,
                        if (side == EdgeSide.TOP) 0 else if (side == EdgeSide.BOTTOM) 18 else 9,
                        uOffset = if (horizontal) phase.toFloat() else 0f,
                        vOffset = if (!horizontal) phase.toFloat() else 0f))
                    if (length == end - position) break
                    position += length
                }
            }
            // Corners may enter a diagonal neighbour's footprint. Clip occupied pixels;
            // only attached neighbours' retained borders suppress otherwise-unoccupied caps.
            for (bottom in listOf(false, true)) for (right in listOf(false, true)) {
                val corner = TextureQuad(UiRect(if (right) bounds.right else bounds.left - 9,
                    if (bottom) bounds.bottom else bounds.top - 9, 9.0, 9.0),
                    if (right) 18 else 0, if (bottom) 18 else 0)
                addAll(clipOutside(listOf(corner), cornerBlockers))
            }
        }

        /** The nine-slice center covers the footprint; decorative sides/corners stay outside. */
        fun centerTiles(bounds: UiRect, cells: List<UiRect> = emptyList()): List<TextureQuad> = buildList {
            for (y in 0 until ceil(bounds.height).toInt() step 9) for (x in 0 until ceil(bounds.width).toInt() step 9) {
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
                val horizontal = side.horizontal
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

        internal fun clipInside(quad: TextureQuad, allowed: UiRect): List<TextureQuad> {
            val r = quad.rect
            val left = maxOf(r.left, allowed.left); val top = maxOf(r.top, allowed.top)
            val right = minOf(r.right, allowed.right); val bottom = minOf(r.bottom, allowed.bottom)
            return if (left == r.left && top == r.top && right == r.right && bottom == r.bottom) listOf(quad)
                else if (left < right && top < bottom) listOf(crop(quad, UiRect(left, top, right - left, bottom - top)))
                else emptyList()
        }

        private fun crop(quad: TextureQuad, rect: UiRect): TextureQuad {
            if (quad.rotated) {
                val sx = quad.source.width / quad.rect.height; val sy = quad.source.height / quad.rect.width
                return quad.copy(rect = rect,
                    uOffset = quad.uOffset + ((rect.top - quad.rect.top) * sx).toFloat(),
                    vOffset = quad.vOffset + ((quad.rect.right - rect.right) * sy).toFloat(),
                    sourceWidth = rect.height * sx, sourceHeight = rect.width * sy)
            }
            val sx = quad.source.width / quad.rect.width; val sy = quad.source.height / quad.rect.height
            return quad.copy(rect = rect,
                uOffset = quad.uOffset + ((rect.left - quad.rect.left) * sx).toFloat(),
                vOffset = quad.vOffset + ((rect.top - quad.rect.top) * sy).toFloat(),
                sourceWidth = quad.sourceWidth?.let { rect.width * sx }, sourceHeight = quad.sourceHeight?.let { rect.height * sy })
        }

        private fun clipOutside(quad: TextureQuad, occupied: UiRect): List<TextureQuad> {
            val rect = quad.rect
            val left = maxOf(rect.left, occupied.left)
            val top = maxOf(rect.top, occupied.top)
            val right = minOf(rect.right, occupied.right)
            val bottom = minOf(rect.bottom, occupied.bottom)
            if (left >= right || top >= bottom) return listOf(quad)
            fun piece(x: Double, y: Double, width: Double, height: Double) = crop(quad, UiRect(x, y, width, height))
            return listOfNotNull(
                (left - rect.left).takeIf { it > 0 }?.let { piece(rect.left, rect.top, it, rect.height) },
                (rect.right - right).takeIf { it > 0 }?.let { piece(right, rect.top, it, rect.height) },
                (top - rect.top).takeIf { it > 0 }?.let { piece(left, rect.top, right - left, it) },
                (rect.bottom - bottom).takeIf { it > 0 }?.let { piece(left, bottom, right - left, it) },
            )
        }

        internal fun clipOutside(quads: List<TextureQuad>, blockers: List<UiRect>): List<TextureQuad> =
            blockers.fold(quads) { pieces, blocker -> pieces.flatMap { clipOutside(it, blocker) } }
    }
}
