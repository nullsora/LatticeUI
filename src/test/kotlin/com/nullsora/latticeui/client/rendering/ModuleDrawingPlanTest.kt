package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.client.support.placeVariantTestModule
import com.nullsora.latticeui.client.support.setVariantWithoutMovingSiblings
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.layout.ModuleView
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.floor
import javax.imageio.ImageIO
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ModuleDrawingPlanTest {
    @Test
    fun `minimizing the last module removes its blank background and decoration from the inside surface`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.PLAYER_PREVIEW)).also { it.resize(801, 601) }
        val module = session.visibleModuleViews.single()
        val bounds = requireNotNull(module.displayBounds)
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        val display = InventorySlotDisplay(session.visibleModuleViews)
        val blankX = bounds.left + bounds.width / 2
        val blankY = bounds.top + bounds.height / 2
        assertTrue(plan.containsSurface(blankX, blankY, includeDecoration = false))
        assertTrue(display.visibleSlotIndices.none { display.hits(it, blankX, blankY) })
        val edgeX = bounds.left - 4.5
        val edgeY = bounds.top + bounds.height / 2
        assertTrue(plan.background.any { it.rect.contains(edgeX, edgeY) })
        assertTrue(plan.containsSurface(edgeX, edgeY))
        assertFalse(plan.containsSurface(edgeX, edgeY, includeDecoration = false))
        assertTrue(display.visibleSlotIndices.none { display.hits(it, edgeX, edgeY) })
        assertTrue(session.minimizeModule(module.instanceId))
        val minimized = ModuleDrawingPlan.create(session.moduleViews)
        assertTrue(minimized.committedQuads.isEmpty())
        assertTrue(minimized.preview.isEmpty())
        assertFalse(minimized.containsSurface(blankX, blankY))
        assertFalse(minimized.containsSurface(edgeX, edgeY))
        assertTrue(session.restoreModule(module.instanceId))
        assertEquals(plan.committedQuads, ModuleDrawingPlan.create(session.visibleModuleViews).committedQuads)
    }

    @Test
    fun shulkerGridWithAlwaysVisibleTitlesDoesNotShowForeignDiagonalCornerPixelsInTitles() {
        val rowMajor = alwaysTitleCornerScene((0..8).toList())
        val reverseOpening = alwaysTitleCornerScene((8 downTo 0).toList())
        val ordinary = visibleDiagonalCorners(rowMajor)
        val changedIdentity = visibleDiagonalCorners(reverseOpening)
        val rowPlan = ModuleDrawingPlan.create(rowMajor.modules)
        assertEquals(rowPlan.committedQuads, ModuleDrawingPlan.create(rowMajor.modules.reversed()).committedQuads,
            "reversing one existing list is not changing source identity/open order")
        val cache = ModuleDrawingPlanCache()
        assertEquals(rowPlan.committedQuads, cache.forLayout(1, rowMajor.modules).committedQuads)
        assertSame(cache.forLayout(1, rowMajor.modules), cache.forLayout(1, rowMajor.modules))
        assertTrue(ordinary.isEmpty() && changedIdentity.isEmpty(),
            "No foreign diagonal decorative corner may contribute visible pixels inside a title. " +
                "row-major=$ordinary; reversed source opening=$changedIdentity")
    }

    @Test
    fun positiveFractionalGapsPreserveEdgesAndOnlyCropOccupiedCornerPixelsWithTheirOriginalUv() {
        val scene = alwaysTitleCornerScene(listOf(4, 0))
        val source = scene.modules.single { it.instanceId.endsWith("cell-0") }
        val target = scene.modules.single { it.instanceId.endsWith("cell-4") }.copy(
            displayBounds = UiRect(267.0, 166.0, 162.0, 63.0), committedBounds = UiRect(267.0, 166.0, 162.0, 63.0))
        val plan = ModuleDrawingPlan.create(listOf(source, target))
        val pieces = plan.background.filter { it.tintInstanceId == source.instanceId && it.u == 18 && it.v == 18 }
        assertEquals(setOf(
            TextureQuad(UiRect(262.5, 163.5, 4.5, 9.0), 18, 18, tintInstanceId = source.instanceId),
            TextureQuad(UiRect(267.0, 163.5, 4.5, 2.5), 18, 18, uOffset = 4.5f, tintInstanceId = source.instanceId),
        ), pieces.toSet())
        assertTrue(pieces.none { it.rect.intersects(target.displayBounds!!) })
        assertEquals(ModuleDrawingPlan.create(listOf(source)).edges,
            plan.edges.filter { it.moduleId == source.instanceId }, "positive gaps never remove a whole non-shared edge")
        assertEquals(54, plan.slots.size)
        assertEquals(plan.committedQuads, ModuleDrawingPlan.create(listOf(target, source)).committedQuads)
    }

    @Test
    fun mixedShulkerEnderAndTitleDisplaysKeepAllCornersOutsideCommittedFootprintsUnderEitherIdentityOrder() {
        for (sourceType in listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)) {
            val targetType = if (sourceType == ModuleType.CARRIED_ENDER) ModuleType.CARRIED_SHULKER else ModuleType.CARRIED_ENDER
            for (sourceDisplay in ModuleTitleDisplay.entries) for (targetDisplay in ModuleTitleDisplay.entries) {
                val session = LayoutSession(availableTypes = listOf(sourceType, targetType)).also { it.resize(1201, 901) }
                val source = session.activateCarriedContainer(session.planCarriedContainerOpen(sourceDisplay == ModuleTitleDisplay.ALWAYS, sourceType)!!)!!
                val target = session.activateCarriedContainer(session.planCarriedContainerOpen(targetDisplay == ModuleTitleDisplay.ALWAYS, targetType)!!)!!
                val sourceHeight = requireNotNull(source.displayBounds).height
                val targetHeight = requireNotNull(target.displayBounds).height
                val from = source.copy(instanceId = "z-source", displayBounds = UiRect(100.5, 100.5, 162.0, sourceHeight))
                val to = target.copy(instanceId = "a-target", displayBounds = UiRect(262.5, 100.5 + sourceHeight, 162.0, targetHeight))
                for (modules in listOf(listOf(from, to), listOf(from.copy(instanceId = "a-source"), to.copy(instanceId = "z-target")))) {
                    val plan = ModuleDrawingPlan.create(modules)
                    assertTrue(plan.background.filter { it.u in listOf(0, 18) && it.v in listOf(0, 18) }.none { quad ->
                        modules.any { quad.rect.intersects(it.displayBounds!!) }
                    }, "mixed types and title heights cannot rely on identity order to cover an occupied corner")
                    assertEquals(54, plan.slots.size)
                    for (module in modules) {
                        assertEquals(ModuleDrawingPlan.create(listOf(module)).edges,
                            plan.edges.filter { it.moduleId == module.instanceId }, "a point contact has no shared edge interval")
                        val expectedTint = module.instanceId.takeIf { module.type == ModuleType.CARRIED_SHULKER }
                        assertTrue(plan.slots.filter { it.rect.intersects(module.displayBounds!!) }.all { it.tintInstanceId == expectedTint })
                    }
                }
            }
        }
    }

    @Test
    fun diagonalFootprintClippingIgnoresMinimizedAndCollapsedViewsAndRetainsCommittedDragAndPreviewSemantics() {
        val scene = alwaysTitleCornerScene(listOf(4, 0))
        val source = scene.modules.single { it.instanceId.endsWith("cell-0") }
        val target = scene.modules.single { it.instanceId.endsWith("cell-4") }
        val baseline = ModuleDrawingPlan.create(scene.modules)
        for (absent in listOf(target.copy(displayBounds = null, isVisible = false, minimizedOrder = 1L),
            target.copy(displayBounds = null, isTemporarilyCollapsed = true))) {
            assertEquals(ModuleDrawingPlan.create(listOf(source)).committedQuads,
                ModuleDrawingPlan.create(listOf(source, absent)).committedQuads,
                "a minimized/collapsed footprint cannot erase corners")
        }
        val movingTarget = target.copy(isDragging = true, displayBounds = target.displayBounds!!.translated(300.0, 0.0))
        val targetDrag = ModuleDrawingPlan.create(listOf(source, movingTarget))
        assertEquals(baseline.background.filter { it.tintInstanceId == source.instanceId },
            targetDrag.background.filter { it.tintInstanceId == source.instanceId }, "dragging keeps the neighbour's committed corner clipping")
        val movingSource = source.copy(isDragging = true, isDragPreviewValid = false,
            displayBounds = source.displayBounds!!.translated(0.0, 9.0))
        val sourceDrag = ModuleDrawingPlan.create(listOf(movingSource, target))
        assertEquals(baseline.background.filter { it.tintInstanceId == target.instanceId },
            sourceDrag.background.filter { it.tintInstanceId == target.instanceId })
        assertEquals(baseline.edges.filter { it.moduleId == target.instanceId }, sourceDrag.edges.filter { it.moduleId == target.instanceId })
        assertTrue(sourceDrag.preview.any { it.u == 18 && it.v == 18 && it.rect.intersects(target.displayBounds!!) },
            "preview decoration may overlap; only committed corners obey occupied-footprint clipping")
    }

    private data class CornerScene(val modules: List<ModuleView>, val colors: Map<String, Int>)

    private fun alwaysTitleCornerScene(openOrder: List<Int>): CornerScene {
        val colors = listOf(0x835432, 0xfed83d, 0x474f52, 0xb02e26, 0x3ab3da, 0x5e7c16, 0x3c44aa, 0x80c71f, 0x169c9c)
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(1201, 901) }
        val tintColors = linkedMapOf<String, Int>()
        val modules = openOrder.mapIndexed { openedIndex, cell ->
            val view = session.activateCarriedContainer(session.planCarriedContainerOpen(showTitle = true)!!)!!
            val id = "opened-%02d-cell-%d".format(openedIndex + 1, cell)
            tintColors[id] = colors[cell]
            // Use actual session footprints and cells, then the screenshot's exact 9px-grid contacts.
            // The same physical cell/color keeps its place; only opening-assigned identity changes.
            val footprint = requireNotNull(view.displayBounds)
            val bounds = footprint.copy(left = 100.5 + cell % 3 * footprint.width, top = 100.5 + cell / 3 * footprint.height)
            view.copy(instanceId = id, displayBounds = bounds, committedBounds = bounds)
        }
        return CornerScene(modules, tintColors)
    }

    private val cornerAtlas: BufferedImage by lazy {
        ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
    }

    /** Observe the real plan and published atlas; never substitute an edge-generation/render mock.
     * Include the complete background -> opaque slots -> arrows order. A corner counts only
     * when removing that specific foreign corner changes the final sampled RGB, not merely
     * because some other background was the last quad at the point. */
    private fun visibleDiagonalCorners(scene: CornerScene): List<String> {
        val quads = ModuleDrawingPlan.create(scene.modules).committedQuads
        val modulesById = scene.modules.associateBy { it.instanceId }
        val witnesses = mutableListOf<String>()
        for (target in scene.modules) {
            val title = target.displayBounds!!.let { UiRect(it.left, it.top, it.width, 9.0) }
            for ((quadIndex, quad) in quads.withIndex()) {
                if (quad.u !in listOf(0, 18) || quad.v !in listOf(0, 18) || quad.tintInstanceId == target.instanceId || !quad.rect.intersects(title)) continue
                val source = modulesById[quad.tintInstanceId] ?: continue
                val from = source.displayBounds!!
                val to = target.displayBounds!!
                if (!((from.right == to.left || from.left == to.right) && (from.bottom == to.top || from.top == to.bottom))) continue
                var witness: String? = null
                for (y in 0 until 9) for (x in 0 until 162) {
                    if (witness != null) continue
                    val px = title.left + x + 0.5
                    val py = title.top + y + 0.5
                    if (!quad.rect.contains(px, py)) continue
                    val actual = atlasPixel(scene, quads, px, py)
                    val withoutCorner = atlasPixel(scene, quads, px, py, quadIndex)
                    if (actual.indices.any { abs(actual[it] - withoutCorner[it]) > 0.1 }) {
                        witness = "${source.instanceId}->${target.instanceId} at ($px,$py), corner=${quad.rect} uv=(${quad.u},${quad.v}) " +
                            "sourceTint=%06x".format(scene.colors.getValue(source.instanceId)) +
                            " finalRGB=${actual.map { it.toInt() }} withoutCornerRGB=${withoutCorner.map { it.toInt() }}"
                    }
                }
                witness?.let(witnesses::add)
            }
        }
        return witnesses
    }

    private fun atlasPixel(scene: CornerScene, quads: List<TextureQuad>, x: Double, y: Double, omitted: Int = -1): DoubleArray {
        val rgb = DoubleArray(3)
        for ((index, quad) in quads.withIndex()) {
            if (index == omitted || !quad.rect.contains(x, y)) continue
            check(!quad.rotated) // The shulker-only fixture has no crafting-arrow rotation.
            val texel = cornerAtlas.getRGB(floor(quad.u + quad.uOffset + x - quad.rect.left).toInt(),
                floor(quad.v + quad.vOffset + y - quad.rect.top).toInt())
            val alpha = (texel ushr 24) / 255.0
            val tint = scene.colors[quad.tintInstanceId] ?: 0xffffff
            for ((channel, shift) in listOf(16, 8, 0).withIndex()) {
                val source = (texel ushr shift and 255) * (tint ushr shift and 255) / 255.0
                rgb[channel] = source * alpha + rgb[channel] * (1 - alpha)
            }
        }
        return rgb
    }

    @Test
    fun `parallel shulker titles cells borders and drag preview carry their own tint identity while ender stays neutral`() {
        val session = LayoutSession().also { it.resize(1201, 901) }
        val a = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val b = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        val cache = ModuleDrawingPlanCache()
        val plan = cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews)
        assertEquals(setOf(a.instanceId, b.instanceId), plan.committedQuads.mapNotNull { it.tintInstanceId }.toSet())
        for (view in listOf(a, b, ender)) {
            val bounds = view.displayBounds!!
            val expectedTint = if (view.type == ModuleType.CARRIED_ENDER) null else view.instanceId
            val cells = plan.slots.filter { it.rect.intersects(bounds) }
            assertEquals(27, cells.size)
            assertTrue(cells.all { it.tintInstanceId == expectedTint })
            val title = plan.background.filter { it.rect.top == bounds.top && it.rect.intersects(bounds) }
            assertEquals(18, title.size)
            assertTrue(title.all { it.tintInstanceId == expectedTint })
            // An attached neighbour's side slice can occupy the same band. Only the
            // retained top slices belong to this module; shared edges are intentionally absent.
            val topBorder = plan.background.filter { it.u == 9 && it.v == 0 && it.rect.top == bounds.top - 9 &&
                it.rect.left >= bounds.left && it.rect.right <= bounds.right }
            assertTrue(topBorder.all { it.tintInstanceId == expectedTint })
        }
        // Geometry has only per-instance color sources; changing source colors does not
        // bake a global tint into cached tiles or create a second item-icon drawing pass.
        assertSame(plan, cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews.reversed()))
        assertEquals(plan.committedQuads, ModuleDrawingPlan.create(session.visibleModuleViews.reversed()).committedQuads)
        val destination = requireNotNull(a.displayBounds).copy(left = 897.5, top = 720.5)
        assertTrue(session.visibleModuleViews.none { it.displayBounds?.intersects(destination) == true })
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.beginEditPreview(a.instanceId))
        assertTrue(session.moveEditPreview(destination.left, destination.top))
        val activePreview = session.visibleModuleViews.single { it.instanceId == a.instanceId }
        assertTrue(activePreview.isDragPreviewValid)
        assertEquals(destination, activePreview.displayBounds)
        val dragged = ModuleDrawingPlan.create(session.visibleModuleViews)
        assertTrue(dragged.preview.isNotEmpty())
        assertTrue(dragged.preview.all { it.tintInstanceId == a.instanceId })
        assertEquals(27, dragged.slots.count { it.tintInstanceId == b.instanceId })
        assertEquals(27, dragged.slots.count { it.tintInstanceId == null && it.rect.intersects(ender.displayBounds!!) })
        assertTrue(session.commitEditPreview(destination.left, destination.top))
        assertEquals(destination, session.visibleModuleViews.single { it.instanceId == a.instanceId }.committedBounds)
        assertTrue(session.endCarriedContainer(b.instanceId))
        val afterClose = ModuleDrawingPlan.create(session.visibleModuleViews)
        assertEquals(setOf(a.instanceId), afterClose.committedQuads.mapNotNull { it.tintInstanceId }.toSet())
        assertEquals(27, afterClose.slots.count { it.tintInstanceId == a.instanceId })
        assertEquals(27, afterClose.slots.count { it.tintInstanceId == null && it.rect.intersects(ender.displayBounds!!) })
    }

    @Test
    fun `single slot and filled inventory omit covered center without adding hit padding`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val plan = ModuleDrawingPlan.create(modules)
        val offhand = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }.displayBounds!!
        val main = modules.single { it.type == ModuleType.INVENTORY_MAIN }.displayBounds!!
        assertTrue(plan.background.none { it.rect.intersects(offhand) || it.rect.intersects(main) })
        assertEquals(28, plan.slots.count { it.rect.intersects(offhand) || it.rect.intersects(main) })
        assertTrue(plan.background.any { it.rect == UiRect(offhand.left - 9, offhand.top - 9, 9.0, 9.0) })
        assertTrue(plan.background.any { it.rect == UiRect(offhand.right, offhand.bottom, 9.0, 9.0) })
        assertEquals(offhand, UiRect(plan.slots.single { it.rect == offhand }.rect.left, offhand.top, 18.0, 18.0))
    }

    @Test
    fun `both axes and directions tile only the combined perimeter and use real cell backgrounds`() {
        val source = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val viewport = UiRect(0.0, 0.0, 400.0, 400.0)
        for (horizontal in listOf(true, false)) for (forward in listOf(true, false)) {
            val strip = UiRect(100.5, 100.5, if (horizontal) 72.0 else 18.0, if (horizontal) 18.0 else 72.0)
            val shift = if (forward) 0.0 else -36.0
            val body = if (horizontal) UiRect(strip.left, strip.top + shift, 72.0, 54.0)
                else UiRect(strip.left + shift, strip.top, 54.0, 72.0)
            val frame = ModuleDrawingPlan.hoverFrame(source.copy(displayBounds = strip), body, viewport, emptyList())
            assertEquals(body, frame.bounds)

            val centers = frame.quads.filter { it.u == 9 && it.v == 9 }
            assertEquals(48, centers.size)
            assertEquals(28, frame.quads.count { (it.u == 9) != (it.v == 9) })
            assertEquals(4, frame.quads.count { it.u in listOf(0, 18) && it.v in listOf(0, 18) })
            assertTrue(frame.quads.all { it in centers || !it.rect.intersects(body) }, "no decorative trim at either internal seam")
            assertTrue(frame.quads.none { it.u == 27 }, "the frame never projects slots")

            fun cell(track: Int, index: Int): UiRect {
                val across = (if (forward) track else -track) * 18.0
                val along = index * 18.0
                return UiRect(strip.left + if (horizontal) along else across,
                    strip.top + if (horizontal) across else along, 18.0, 18.0)
            }
            val realCells = (0 until 11).map { cell(it / 4, it % 4) }
            val unused = cell(2, 3)
            val hit = realCells.first().translated(1.0, 1.0).copy(width = 16.0, height = 16.0)
            val backgrounds = frame.withSlotBackgrounds(realCells + listOf(hit, unused.copy(height = 17.5)))
                .filter { it.u == 27 }
            assertEquals(realCells.map { TextureQuad(it, 27, 0) }, backgrounds,
                "keep the absolute half-pixel coordinates and use the ordinary slot sprite only for full cells")
            val join = if (horizontal) (if (forward) strip.bottom else strip.top)
                else if (forward) strip.right else strip.left
            for (across in listOf(join - 0.25, join + 0.25)) {
                val x = if (horizontal) strip.left + 8.0 else across
                val y = if (horizontal) across else strip.top + 8.0
                assertEquals(1, backgrounds.count { it.rect.contains(x, y) }, "the emitted atlas quads cover both sides of the fractional join")
            }
            assertTrue(backgrounds.none { it.rect.intersects(unused) })
            assertTrue(frame.containsSurface(unused.left + 9, unused.top + 9), "the unfilled corner remains pane")
        }
    }

    @Test
    fun `raised decorative geometry clips to viewport and protection with matching UVs`() {
        val owner = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews.first()
        val body = UiRect(4.5, 6.5, 36.0, 36.0)
        val viewport = UiRect(0.0, 0.0, 44.0, 40.0)
        val protected = UiRect(4.5, 0.0, 2.0, 12.0)
        val frame = ModuleDrawingPlan.hoverFrame(owner.copy(displayBounds = body), body, viewport, listOf(protected))
        assertEquals(UiRect(11.0, 2.5, 7.0, 6.5),
            frame.quads.single { it.rect == UiRect(6.5, 0.0, 7.0, 6.5) }.source)
        assertTrue(frame.quads.all { it.rect.left >= 0.0 && it.rect.top >= 0.0 &&
            it.rect.right <= viewport.right && it.rect.bottom <= viewport.bottom && !it.rect.intersects(protected) })
        assertTrue(frame.containsSurface(6.5, 0.0), "painted decoration counts as inside")
        assertTrue(frame.containsSurface(0.1, 5.0), "the unblocked piece of a clipped corner counts as inside")
        assertFalse(frame.containsSurface(5.0, 0.0))
        assertFalse(frame.containsSurface(5.0, 8.0))
        assertFalse(frame.containsSurface(6.5, -0.01))
        assertFalse(frame.containsSurface(20.0, 40.0))
        val slots = frame.withSlotBackgrounds(listOf(UiRect(body.left - 1.0, body.top, 18.0, 18.0))).filter { it.u == 27 }
        assertTrue(slots.any { it.rect.contains(7.0, 8.0) })
        assertTrue(slots.all { it.rect.left >= body.left && !it.rect.intersects(protected) })
    }

    @Test
    fun `raised title joins the body perimeter and is clipped without moving or covering slot geometry`() {
        val owner = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_OFFHAND }
        val body = UiRect(20.5, 18.5, 36.0, 36.0)
        val title = UiRect(20.5, 9.5, 63.0, 9.0)
        val viewport = UiRect(0.0, 3.5, 80.0, 80.0)
        val protected = UiRect(66.5, 8.5, 4.5, 18.0)
        val frame = ModuleDrawingPlan.hoverFrame(owner, body, viewport, listOf(protected), title)
        assertEquals(body, frame.bounds)
        assertTrue(frame.containsSurface(62.5, 12.5), "the separately painted title still counts as inside")
        assertFalse(frame.containsSurface(68.5, 12.5), "the title and its trim obey protection")
        assertFalse(frame.containsSurface(80.0, 12.5), "the frame clips to the half-open viewport")
        assertFalse(frame.containsSurface(75.5, 36.5), "do not fill the bounding box of the body and overhanging title")
        assertTrue(frame.quads.none { it.rect.intersects(title) }, "the stock atlas leaves the joined title to its own pass")
        assertEquals(1, frame.quads.count { it.rect.contains(57.0, 20.0) }, "the raised frame paints its concave join once")
        val cell = UiRect(body.left, body.top, 18.0, 18.0)
        val slot = frame.withSlotBackgrounds(listOf(cell)).last()
        assertEquals(cell, slot.rect)
        assertEquals(27, slot.u)
    }

    @Test
    fun `raised pane keeps its entire perimeter over adjacent and underlying ordinary modules`() {
        val source = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews.single { it.type == ModuleType.PLAYER_PREVIEW }
        val body = UiRect(100.5, 100.5, 36.0, 36.0)
        val owner = source.copy(displayBounds = body.copy(height = 18.0))
        val attached = UiRect(body.right, body.top, 18.0, body.height)
        val overlap = UiRect(110.5, 130.5, 18.0, 18.0)
        val diagonal = UiRect(87.5, 87.5, 9.0, 9.0)
        val lower = ModuleDrawingPlan.create(listOf(attached, overlap, diagonal).mapIndexed { index, bounds ->
            source.copy(instanceId = "lower:$index", displayBounds = bounds, committedBounds = bounds)
        })
        val frame = ModuleDrawingPlan.hoverFrame(owner, body, UiRect(0.0, 0.0, 400.0, 400.0), emptyList())
        val coveredTrim = listOf(111.0 to 140.0, 140.0 to 120.0, 94.0 to 94.0)
        assertTrue(coveredTrim.all { (x, y) -> lower.containsSurface(x, y, includeDecoration = false) })
        assertTrue(frame.containsSurface(111.0, 133.0), "lower footprint cannot punch a hole in the center")
        assertTrue(frame.containsSurface(111.0, 140.0), "bottom trim is painted above the lower module")
        assertTrue(frame.containsSurface(140.0, 120.0), "even an exactly adjacent module cannot remove the right trim")
        assertTrue(frame.containsSurface(140.0, 97.0), "the raised pane supplies its own corner at the former joint")
        assertTrue(frame.containsSurface(94.0, 94.0), "an ordinary module does not crop the raised corner")
        assertTrue(coveredTrim.none { (x, y) -> frame.bounds.contains(x, y) }, "the decorative pixels do not enlarge the interactive body")
    }

    @Test
    fun `raised owner is removed without replanning neighbours and ordinary paint returns on close`() {
        val (modules) = alwaysTitleCornerScene(listOf(0, 1))
        val (owner, neighbour) = modules
        val bounds = owner.displayBounds!!
        var creates = 0
        val cache = ModuleDrawingPlanCache(create = { views, appearance, protection ->
            creates++
            ModuleDrawingPlan.create(views, appearance, protection)
        })
        val ordinary = cache.forLayout(1, modules)
        val raised = cache.forLayout(1, modules, raisedInstance = owner.instanceId)
        assertNotSame(ordinary, raised)
        assertSame(raised, cache.forLayout(1, modules, raisedInstance = owner.instanceId))
        assertEquals(ordinary.background.filter { it.tintInstanceId == neighbour.instanceId }, raised.background)
        assertEquals(ordinary.slots.filter { it.tintInstanceId == neighbour.instanceId }, raised.slots)
        assertEquals(ordinary.edges.filter { it.moduleId == neighbour.instanceId }, raised.edges)
        assertTrue(ordinary.containsSurface(bounds.left + 2, bounds.top + 2))
        assertTrue(ordinary.containsSurface(bounds.left - 2, bounds.top + 2))
        assertFalse(raised.containsSurface(bounds.left + 2, bounds.top + 2))
        assertFalse(raised.containsSurface(bounds.left - 2, bounds.top + 2))
        assertFalse(raised.containsSurface(bounds.right - 2, bounds.top + 2), "the neighbour must not reclaim the shared edge")

        val switched = cache.forLayout(1, modules, raisedInstance = neighbour.instanceId)
        assertEquals(setOf(owner.instanceId), switched.committedQuads.mapNotNull { it.tintInstanceId }.toSet())
        assertSame(ordinary, cache.forLayout(1, modules))
        assertEquals(1, creates, "raising and lowering filters the custom factory's paint without regenerating the committed geometry")
    }

    @Test
    fun `raised atlas uses the tiled skin tint and never stretches a fixed image skin`() {
        val owner = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_OFFHAND }
        val bounds = owner.displayBounds!!
        val body = bounds.copy(height = 54.0)
        val viewport = UiRect(0.0, 0.0, 801.0, 601.0)
        val tint = 0xFF40EEDD.toInt()
        fun frame() = ModuleDrawingPlan.hoverFrame(owner, body, viewport, emptyList())
        try {
            ModuleAppearances.replace(mapOf(ModuleAppearances.TILED to ModuleSkin.Tiled(tint = tint))) { _, _ -> }
            assertTrue(frame().quads.all { it.tint == tint })
            val texture = ResourceLocation.parse("example:textures/gui/hover_owner.png")
            val image = ModuleSkin.Image(texture, 18, 18, UiRect(0.0, 0.0, 18.0, 18.0), 18.0, 18.0)
            ModuleAppearances.replace(mapOf(ModuleAppearances.TILED to image)) { _, _ -> }
            assertEquals(texture, ModuleDrawingPlan.create(listOf(owner)).background.single().texture)
            val fallback = frame()
            assertTrue(fallback.quads.all { it.texture == TextureQuad.ATLAS })
            assertTrue(fallback.containsSurface(body.left + 9.0, body.bottom - 1.0))
        } finally {
            ModuleAppearances.replace(emptyMap()) { _, _ -> }
        }
    }

    @Test
    fun `crafting variants retain a translucent slotless gap and rotate only its arrow`() {
        val session = LayoutSession().also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        placeVariantTestModule(session, crafting.instanceId, 625.5, 111.5)
        for ((variant, x, y, down) in listOf(Quad("horizontal", 36.0, 9.0, false), Quad("vertical", 9.0, 36.0, true))) {
            if (variant == "vertical") setVariantWithoutMovingSiblings(session, crafting.instanceId, variant)
            val bounds = session.moduleViews.single { it.instanceId == crafting.instanceId }.displayBounds!!
            val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
            val arrow = plan.arrows.single()
            assertEquals(UiRect(bounds.left + x, bounds.top + y, 18.0, 18.0), arrow.rect)
            assertEquals(down, arrow.rotated)
            assertTrue(plan.background.any { it.rect.intersects(arrow.rect) })
            assertTrue(plan.slots.none { it.rect.intersects(arrow.rect) })
            assertEquals(5, plan.slots.count { bounds.contains(it.rect.left, it.rect.top) })
        }
    }

    private data class Quad(val variant: String, val x: Double, val y: Double, val down: Boolean)

    @Test
    fun `middle window crossing both upper contacts restores the entire pink rim but leaves the lower joint intact`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(1201, 901) }
        repeat(5) { requireNotNull(session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)) }
        // Open pink first so neither ID order nor management order describes the eventual stack.
        val (pink, grey, green, lower, middle) = session.visibleModuleViews
        session.setMode(LayoutMode.EDIT)
        fun place(window: ModuleView, x: Int, y: Int) {
            assertTrue(session.beginEditPreview(window.instanceId))
            assertTrue(session.commitEditPreview(300.0 + x, 300.0 + y))
        }
        place(pink, 0, 0)
        place(grey, -90, -63)
        place(green, 90, -63)
        place(lower, 0, 63)
        place(middle, 0, -27)
        session.setMode(LayoutMode.USE)
        val revision = session.layoutMetrics.calculationCount
        val cache = ModuleDrawingPlanCache()
        fun frame() = cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews)
        val bounds = session.visibleModuleView(pink.instanceId)!!.displayBounds!!
        val joined = frame()
        assertEquals(listOf(UiRect(bounds.left + 72, bounds.top - 9, 18.0, 9.0)),
            joined.forWindow(pink.instanceId).edges.filter { it.side == EdgeSide.TOP }.map { it.rect })

        assertTrue(session.activateWindow(pink.instanceId))
        val split = frame()
        assertSame(split, frame())
        val stack = session.visibleModuleViews
        val independent = ModuleDrawingPlan.create(stack.filter { it.instanceId in setOf(pink.instanceId, lower.instanceId) })
        val front = split.forWindow(pink.instanceId)
        assertEquals(independent.forWindow(pink.instanceId).committedQuads, front.committedQuads,
            "both top corners, all tinted top tiles and the unrelated bottom joint must match")
        assertEquals(UiRect(bounds.left, bounds.top - 9, bounds.width, 9.0), front.edges.single { it.side == EdgeSide.TOP }.rect)
        assertFalse(front.edges.any { it.side == EdgeSide.BOTTOM })
        for (window in listOf(grey, green, middle)) {
            val alone = ModuleDrawingPlan.create(listOf(session.visibleModuleView(window.instanceId)!!))
            assertEquals(alone.committedQuads, split.forWindow(window.instanceId).committedQuads)
        }
        assertEquals(split.committedQuads, ModuleDrawingPlan.create(stack.reversed()).committedQuads)
        assertTrue(session.activateWindow(middle.instanceId))
        assertEquals(joined.committedQuads, frame().committedQuads, "a window above both cannot break either contact")
        assertEquals(revision, session.layoutMetrics.calculationCount)
    }

    @Test
    fun `vertical contact requires matching pin tiers and an intervening body strictly across the seam`() {
        val (left, right, source) = alwaysTitleCornerScene(listOf(0, 1, 2)).modules
        val bounds = left.displayBounds!!
        val crossing = bounds.copy(left = bounds.right - 9, top = bounds.bottom - 9)
        val middle = source.copy(displayBounds = crossing, committedBounds = crossing)
        val cache = ModuleDrawingPlanCache()
        fun frame(stack: List<ModuleView>, raised: String? = null, title: String? = null) =
            cache.forLayout(1, stack, raisedInstance = raised, titleInstance = title)
        val alone = ModuleDrawingPlan.create(listOf(left))
        val joined = frame(listOf(left, right))
        assertFalse(joined.forWindow(left.instanceId).edges.any { it.side == EdgeSide.RIGHT })
        val pinned = right.copy(alwaysOnTop = true)
        assertEquals(alone.committedQuads, frame(listOf(left, pinned)).forWindow(left.instanceId).committedQuads)
        assertEquals(joined.committedQuads, frame(listOf(left.copy(alwaysOnTop = true), pinned)).committedQuads)

        val behind = listOf(middle, left, right)
        val between = listOf(left, middle, right)
        val baseline = frame(behind)
        assertEquals(joined.forWindow(left.instanceId).committedQuads, baseline.forWindow(left.instanceId).committedQuads)
        assertSame(baseline, frame(listOf(left, right, middle)))
        for (owner in listOf(null, middle.instanceId)) {
            frame(behind, raised = owner, title = right.instanceId)
            assertEquals(alone.committedQuads, frame(between, raised = owner, title = right.instanceId)
                .forWindow(left.instanceId).committedQuads, "derived plans must not keep stale joints")
        }
        val touching = middle.copy(displayBounds = crossing.copy(left = bounds.right))
        assertFalse(ModuleDrawingPlan.create(listOf(left, touching, right)).forWindow(left.instanceId)
            .edges.any { it.side == EdgeSide.RIGHT }, "touching only one side cannot break the seam")
        val dragging = middle.copy(isDragging = true, displayBounds = source.displayBounds)
        assertEquals(alone.committedQuads, ModuleDrawingPlan.create(listOf(left, dragging, right))
            .forWindow(left.instanceId).committedQuads, "dragging keeps its committed crossing until release")
    }

    @Test
    fun `adjacent modules lose only the shared section of both decorative edges`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val a = modules.first { it.type == ModuleType.INVENTORY_MAIN }.copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val b = modules.first { it.type == ModuleType.INVENTORY_EQUIPMENT }.copy(displayBounds = UiRect(262.5, 118.5, 18.0, 72.0))
        val plan = ModuleDrawingPlan.create(listOf(a, b))
        assertEquals(listOf(UiRect(262.5, 100.5, 9.0, 18.0)),
            plan.edges.filter { it.moduleId == a.instanceId && it.side == EdgeSide.RIGHT }.map { it.rect })
        assertEquals(listOf(UiRect(253.5, 154.5, 9.0, 36.0)),
            plan.edges.filter { it.moduleId == b.instanceId && it.side == EdgeSide.LEFT }.map { it.rect })
        assertEquals(31, plan.slots.size)
        assertEquals(ModuleDrawingPlan.create(listOf(a)).slots.size + ModuleDrawingPlan.create(listOf(b)).slots.size,
            plan.slots.size) // Only decorative edges are clipped; native slot lines stay whole.
        assertEquals(plan.edges.toSet(), ModuleDrawingPlan.create(listOf(b, a)).edges.toSet())
    }

    @Test
    fun `T junction keeps identical complete atlas vertex order regardless of session list order`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val main = modules.single { it.type == ModuleType.INVENTORY_MAIN }
            .copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val preview = modules.single { it.type == ModuleType.PLAYER_PREVIEW }
            .copy(displayBounds = UiRect(262.5, 118.5, 54.0, 72.0))
        val first = ModuleDrawingPlan.create(listOf(main, preview))
        val reversed = ModuleDrawingPlan.create(listOf(preview, main))
        val crossing = UiRect(262.5, 109.5, 9.0, 9.0)
        assertTrue(first.background.any { it.rect == crossing && it.u == 18 && it.v == 9 })
        assertTrue(first.background.any { it.rect == crossing && it.u == 9 && it.v == 0 })
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream(
            "/assets/latticeui/textures/gui/module_atlas.png")))
        val sidePixel = atlas.getRGB(18, 15)
        val topPixel = atlas.getRGB(9, 6)
        assertEquals(255, sidePixel ushr 24)
        assertEquals(255, topPixel ushr 24)
        assertNotEquals(sidePixel, topPixel) // The overlapping opaque colors need a fixed paint order.
        assertEquals(first.committedQuads, reversed.committedQuads)
        assertEquals(first.preview, reversed.preview)
    }

    @Test
    fun `aligned equipment and offhand keep one continuous bottom edge without inner corners`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val equipment = modules.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
            .copy(displayBounds = UiRect(100.5, 100.5, 18.0, 72.0))
        val offhand = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(118.5, 154.5, 18.0, 18.0))
        val plan = ModuleDrawingPlan.create(listOf(equipment, offhand))
        val joint = UiRect(109.5, 172.5, 18.0, 9.0)
        assertEquals(listOf(UiRect(100.5, 172.5, 18.0, 9.0)), plan.edges
            .filter { it.moduleId == equipment.instanceId && it.side == EdgeSide.BOTTOM }.map { it.rect })
        assertEquals(listOf(UiRect(118.5, 172.5, 18.0, 9.0)), plan.edges
            .filter { it.moduleId == offhand.instanceId && it.side == EdgeSide.BOTTOM }.map { it.rect })
        assertFalse(plan.background.any { it.u == 0 && it.v == 18 && it.rect.intersects(joint) },
            "offhand's inner bottom-left corner must not overlap the equipment bottom edge")
        assertFalse(plan.background.any { it.u == 18 && it.v == 18 && it.rect.intersects(joint) },
            "equipment's inner bottom-right corner must not overlap the offhand bottom edge")
        assertTrue(plan.background.any { it.u == 0 && it.v == 18 &&
            it.rect == UiRect(91.5, 172.5, 9.0, 9.0) })
        assertTrue(plan.background.any { it.u == 18 && it.v == 18 &&
            it.rect == UiRect(136.5, 172.5, 9.0, 9.0) })
    }

    @Test
    fun `offset half pixel crops only the overlapping corner with its matching UV`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val equipment = modules.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
            .copy(displayBounds = UiRect(100.5, 100.5, 18.0, 72.0))
        val offhand = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(118.5, 155.0, 18.0, 18.0))
        val plan = ModuleDrawingPlan.create(listOf(equipment, offhand))
        assertTrue(plan.background.any { it.rect == UiRect(109.5, 181.5, 9.0, 0.5) &&
            it.u == 0 && it.v == 18 && it.vOffset == 8.5f })
        assertTrue(plan.background.none { it.rect == UiRect(118.5, 172.5, 9.0, 9.0) &&
            it.u == 18 && it.v == 18 })
        assertEquals(5, plan.slots.size)
    }

    @Test
    fun `drag preview cannot change committed neighbours edges before release`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val main = modules.first { it.type == ModuleType.INVENTORY_MAIN }
            .copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val offhand = modules.first { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(262.5, 118.5, 18.0, 18.0))
        val committed = ModuleDrawingPlan.create(listOf(main, offhand))
        val preview = offhand.copy(isDragging = true, displayBounds = UiRect(300.5, 200.5, 18.0, 18.0),
            committedBounds = offhand.displayBounds, isDragPreviewValid = false)
        val dragging = ModuleDrawingPlan.create(listOf(main, preview))
        assertEquals(committed.edges.filter { it.moduleId == main.instanceId },
            dragging.edges.filter { it.moduleId == main.instanceId })
        assertEquals(1, dragging.preview.count { it.u == 27 && it.rect == preview.displayBounds })
        assertEquals(emptyList<DecorativeEdge>(), dragging.edges.filter { it.moduleId == preview.instanceId })
        assertFalse(dragging.containsSurface(309.5, 209.5), "an inventory drag preview is not a committed inside surface")
        val released = ModuleDrawingPlan.create(listOf(main, preview.copy(isDragging = false)))
        assertNotEquals(committed.edges.filter { it.moduleId == main.instanceId },
            released.edges.filter { it.moduleId == main.instanceId })
    }

    @Test
    fun `several contacts clip their union while a point and a positive gap do not`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val main = modules.first { it.type == ModuleType.INVENTORY_MAIN }
            .copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val first = modules.first { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(262.5, 109.5, 18.0, 18.0))
        val second = first.copy(instanceId = "second", displayBounds = UiRect(262.5, 127.5, 18.0, 18.0))
        val right = { list: List<com.nullsora.latticeui.layout.ModuleView> ->
            ModuleDrawingPlan.create(list).edges.filter { it.moduleId == main.instanceId && it.side == EdgeSide.RIGHT }.map { it.rect }
        }
        assertEquals(listOf(UiRect(262.5, 100.5, 9.0, 9.0), UiRect(262.5, 145.5, 9.0, 9.0)),
            right(listOf(main, first, second)))
        assertEquals(listOf(UiRect(262.5, 100.5, 9.0, 54.0)),
            right(listOf(main, first.copy(displayBounds = UiRect(262.5, 154.5, 18.0, 18.0)))))
        assertEquals(listOf(UiRect(262.5, 100.5, 9.0, 54.0)),
            right(listOf(main, first.copy(displayBounds = UiRect(262.51, 109.5, 18.0, 18.0)))))
        assertEquals(listOf(UiRect(262.5, 100.5, 9.0, 54.0)), right(listOf(main)))
    }

    @Test
    fun `fractional contact clips edge UV without rounding the remaining half pixel`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val main = modules.single { it.type == ModuleType.INVENTORY_MAIN }
            .copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val neighbour = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(262.5, 118.0, 18.0, 18.0))
        val quads = ModuleDrawingPlan.create(listOf(main, neighbour)).background
        assertTrue(quads.any { it.rect == UiRect(262.5, 136.0, 9.0, 0.5) &&
            it.u == 18 && it.v == 9 && it.vOffset == 8.5f })
    }

    @Test
    fun `atlas submission phases put slot lines over backgrounds and preview last before native items`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        assertTrue(plan.background.isNotEmpty())
        assertEquals(46, plan.slots.size) // 27 + 9 + 4 + 1 + 5
        assertEquals(1, plan.arrows.size)
        assertTrue(plan.preview.isEmpty())
        assertEquals(plan.background + plan.slots + plan.arrows, plan.committedQuads)
        val main = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_MAIN }
        val preview = main.copy(isDragging = true, displayBounds = main.displayBounds!!.translated(9.0, 0.0),
            committedBounds = main.displayBounds)
        val dragging = ModuleDrawingPlan.create(session.visibleModuleViews.map { if (it.instanceId == main.instanceId) preview else it })
        assertEquals(27, dragging.preview.count { it.u == 27 && preview.displayBounds!!.contains(it.rect.left, it.rect.top) })
        assertEquals(19, dragging.slots.size)
        assertEquals(dragging.background + dragging.slots + dragging.arrows, dragging.committedQuads)

        val crafting = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val content = requireNotNull(crafting.contentBounds)
        val footprint = content.copy(top = content.top - 9, height = content.height + 9)
        val movingCrafting = ModuleDrawingPlan.create(listOf(crafting.copy(titleDisplay = ModuleTitleDisplay.ALWAYS,
            displayBounds = footprint.translated(18.0, 27.0), committedBounds = footprint, isDragging = true)))
        assertTrue(movingCrafting.committedQuads.isEmpty())
        assertEquals(5, movingCrafting.preview.count { it.u == 27 })
        assertEquals(plan.arrows.single().rect.translated(18.0, 27.0), movingCrafting.preview.single { it.u == 45 }.rect)
    }

    @Test
    fun `static frames reuse the same plan until a committed or preview layout changes`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        session.setMode(LayoutMode.EDIT)
        placeVariantTestModule(session, session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.instanceId, 625.5, 111.5)
        session.setMode(LayoutMode.USE)
        val cache = ModuleDrawingPlanCache()
        fun frame() = cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews)
        val initial = frame()
        repeat(3) { assertSame(initial, frame()) }
        session.setMode(LayoutMode.EDIT)
        assertSame(initial, frame()) // Edit outlines and guide are dynamic; geometry stays put.
        val offhand = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }
        val bounds = offhand.displayBounds!!
        assertTrue(session.beginEditPreview(offhand.instanceId))
        val captured = frame()
        assertNotSame(initial, captured)
        assertSame(captured, frame())
        session.moveEditPreview(bounds.left + 9, bounds.top)
        val dragged = frame()
        assertNotSame(captured, dragged)
        assertTrue(dragged.preview.isNotEmpty())
        assertSame(dragged, frame())
        session.commitEditPreview(bounds.left + 9, bounds.top)
        val committed = frame()
        assertNotSame(dragged, committed)
        assertTrue(committed.preview.isEmpty())
        assertTrue(session.minimizeModule(offhand.instanceId))
        val minimized = frame()
        assertNotSame(committed, minimized)
        assertEquals(committed.slots.size - 1, minimized.slots.size)
        assertTrue(session.restoreModule(offhand.instanceId))
        assertNotSame(minimized, frame())
        assertEquals(committed.committedQuads, frame().committedQuads)
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        setVariantWithoutMovingSiblings(session, crafting.instanceId, "vertical")
        assertTrue(frame().arrows.single().rotated)
        val beforeResize = frame()
        session.resize(803, 603)
        assertNotSame(beforeResize, frame())
    }
}
