package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.layout.ModuleView
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.floor
import javax.imageio.ImageIO
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ModuleDrawingPlanTest {
    @Test
    fun `control blank background and painted decoration use the same surface query as ordinary modules`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val controls = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.displayBounds!!
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        val display = InventorySlotDisplay(session.visibleModuleViews)
        val blankX = controls.left + controls.width / 2
        val blankY = controls.top + controls.height / 2
        assertTrue(plan.containsSurface(blankX, blankY, includeDecoration = false))
        assertTrue(display.visibleSlotIndices.none { display.hits(it, blankX, blankY) })
        val edgeX = controls.left - 4.5
        val edgeY = controls.top + controls.height / 2
        assertTrue(plan.controls.any { it.rect.contains(edgeX, edgeY) })
        assertTrue(plan.containsSurface(edgeX, edgeY))
        assertFalse(plan.containsSurface(edgeX, edgeY, includeDecoration = false))
        assertTrue(display.visibleSlotIndices.none { display.hits(it, edgeX, edgeY) })
    }

    @Test
    fun titledShulkerGridDoesNotShowForeignDiagonalCornerPixelsInTitles() {
        val rowMajor = titleCornerScene((0..8).toList(), titled = true)
        val reverseOpening = titleCornerScene((8 downTo 0).toList(), titled = true)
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
    fun diagonalTitledShulkersDoNotShowForeignCornerPixelsInTitle() {
        val minimal = visibleDiagonalCorners(titleCornerScene(listOf(4, 0), titled = true))
        assertTrue(minimal.isEmpty(), "Two diagonally touching titled shulkers must not paint foreign corner pixels in a title: $minimal")
    }

    @Test
    fun diagonalCornerControlsKeepSingleModuleUntitledAndEarlierSourcePixelsClear() {
        assertTrue(visibleDiagonalCorners(titleCornerScene(listOf(4), titled = true)).isEmpty(), "target alone")
        assertTrue(visibleDiagonalCorners(titleCornerScene(listOf(0), titled = true)).isEmpty(), "source alone")
        assertTrue(visibleDiagonalCorners(titleCornerScene(listOf(0, 4), titled = true)).isEmpty(), "same two colors/geometry with earlier source identity")
        assertTrue(visibleDiagonalCorners(titleCornerScene(listOf(4, 0), titled = false)).isEmpty(), "opaque slot phase covers the corresponding untitled content")
        val separated = titleCornerScene(listOf(4, 0), titled = true).let { scene ->
            scene.copy(modules = scene.modules.map { view ->
                if (view.instanceId.endsWith("cell-4")) view.copy(displayBounds = view.displayBounds!!.translated(9.0, 0.0),
                    committedBounds = view.committedBounds!!.translated(9.0, 0.0)) else view
            })
        }
        assertTrue(visibleDiagonalCorners(separated).isEmpty(), "one full decorative width separates the footprints")
    }

    @Test
    fun positiveFractionalGapsPreserveEdgesAndOnlyCropOccupiedCornerPixelsWithTheirOriginalUv() {
        val scene = titleCornerScene(listOf(4, 0), titled = true)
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
    fun mixedShulkerEnderAndTitleVariantsKeepAllCornersOutsideCommittedFootprintsUnderEitherIdentityOrder() {
        for (sourceType in listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)) {
            val targetType = if (sourceType == ModuleType.CARRIED_ENDER) ModuleType.CARRIED_SHULKER else ModuleType.CARRIED_ENDER
            for (sourceTitled in listOf(true, false)) for (targetTitled in listOf(true, false)) {
                val session = LayoutSession(availableTypes = listOf(sourceType, targetType)).also { it.resize(1201, 901) }
                val source = session.activateCarriedContainer(session.planCarriedContainerOpen(sourceTitled, sourceType)!!)!!
                val target = session.activateCarriedContainer(session.planCarriedContainerOpen(targetTitled, targetType)!!)!!
                val from = source.copy(instanceId = "z-source", displayBounds = UiRect(100.5, 100.5, 162.0, source.size.height.toDouble()))
                val to = target.copy(instanceId = "a-target", displayBounds = UiRect(262.5, 100.5 + source.size.height, 162.0, target.size.height.toDouble()))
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
    fun diagonalFootprintClippingIgnoresHiddenAndCollapsedViewsAndRetainsCommittedDragAndPreviewSemantics() {
        val scene = titleCornerScene(listOf(4, 0), titled = true)
        val source = scene.modules.single { it.instanceId.endsWith("cell-0") }
        val target = scene.modules.single { it.instanceId.endsWith("cell-4") }
        val baseline = ModuleDrawingPlan.create(scene.modules)
        for (absent in listOf(target.copy(displayBounds = null, isVisible = false),
            target.copy(displayBounds = null, isTemporarilyCollapsed = true))) {
            assertEquals(ModuleDrawingPlan.create(listOf(source)).committedQuads,
                ModuleDrawingPlan.create(listOf(source, absent)).committedQuads,
                "a hidden/collapsed footprint cannot erase corners")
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

    private fun titleCornerScene(openOrder: List<Int>, titled: Boolean): CornerScene {
        val colors = listOf(0x835432, 0xfed83d, 0x474f52, 0xb02e26, 0x3ab3da, 0x5e7c16, 0x3c44aa, 0x80c71f, 0x169c9c)
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(1201, 901) }
        val tintColors = linkedMapOf<String, Int>()
        val modules = openOrder.mapIndexed { openedIndex, cell ->
            val view = session.activateCarriedContainer(session.planCarriedContainerOpen(titled)!!)!!
            val id = "opened-%02d-cell-%d".format(openedIndex + 1, cell)
            tintColors[id] = colors[cell]
            // Use actual session variants/cells, then the screenshot's exact 9px-grid contacts.
            // The same physical cell/color keeps its place; only opening-assigned identity changes.
            val bounds = UiRect(100.5 + cell % 3 * 162, 100.5 + cell / 3 * if (titled) 63 else 54,
                162.0, if (titled) 63.0 else 54.0)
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
        session.setMode(LayoutMode.EDIT)
        val from = a.displayBounds!!
        assertTrue(session.mouseClicked(from.left + 3, from.top + 3, 0))
        assertTrue(session.mouseDragged(21.5, 21.5, 0))
        val dragged = ModuleDrawingPlan.create(session.visibleModuleViews)
        assertTrue(dragged.preview.isNotEmpty())
        assertTrue(dragged.preview.all { it.tintInstanceId == a.instanceId })
        assertEquals(27, dragged.slots.count { it.tintInstanceId == b.instanceId })
        assertEquals(27, dragged.slots.count { it.tintInstanceId == null && it.rect.intersects(ender.displayBounds!!) })
        assertTrue(session.mouseReleased(21.5, 21.5, 0))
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
    fun `published atlas preserves source pixel colors and alpha including the translucent arrow`() {
        fun image(name: String) = ImageIO.read(requireNotNull(javaClass.getResourceAsStream(
            "/assets/latticeui/textures/gui/$name.png")))
        val atlas = image("module_atlas")
        assertEquals(63, atlas.width)
        assertEquals(27, atlas.height)
        for ((name, offset) in listOf("gui_tile" to 0, "slot" to 27, "arrow" to 45)) {
            val source = image(name)
            for (y in 0 until source.height) for (x in 0 until source.width) {
                assertEquals(source.getRGB(x, y), atlas.getRGB(x + offset, y), "$name ($x,$y)")
            }
        }
        val slot = image("slot")
        assertTrue((0 until slot.width).all { x -> (0 until slot.height).all { y ->
            slot.getRGB(x, y) ushr 24 == 255
        } })
        val arrow = image("arrow")
        assertTrue((0 until arrow.width).any { x -> (0 until arrow.height).any { y ->
            (arrow.getRGB(x, y) ushr 24) in 1..254
        } })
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
    fun `aligned slot geometry and decoration do not depend on synthetic saved bounds or drawing order`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val equipment = modules.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
            .copy(displayBounds = UiRect(100.5, 100.5, 18.0, 72.0))
        val offhand = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(118.5, 154.5, 18.0, 18.0))
        val plan = ModuleDrawingPlan.create(listOf(equipment, offhand))
        assertEquals(plan.committedQuads, ModuleDrawingPlan.create(listOf(
            offhand.copy(committedBounds = offhand.displayBounds),
            equipment.copy(committedBounds = equipment.displayBounds),
        )).committedQuads)
        val corner = UiRect(109.5, 172.5, 9.0, 9.0)
        assertTrue(plan.edges.any { it.moduleId == equipment.instanceId && it.side == EdgeSide.BOTTOM &&
            it.rect.intersects(corner) })
        assertEquals(5, plan.slots.size) // Four armor slots and one offhand slot are unaffected.
    }

    @Test
    fun `aligned top edge and left or right sides have no doubled inner corners`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val armor = modules.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val offhand = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }
        val tall = armor.copy(displayBounds = UiRect(100.5, 100.5, 18.0, 72.0))
        val nextToTop = offhand.copy(displayBounds = UiRect(118.5, 100.5, 18.0, 18.0))
        val top = ModuleDrawingPlan.create(listOf(tall, nextToTop))
        val topJoint = UiRect(109.5, 91.5, 18.0, 9.0)
        assertTrue(top.edges.any { it.moduleId == tall.instanceId && it.side == EdgeSide.TOP })
        assertTrue(top.edges.any { it.moduleId == nextToTop.instanceId && it.side == EdgeSide.TOP })
        assertTrue(top.background.none { it.v == 0 && it.u in listOf(0, 18) && it.rect.intersects(topJoint) })
        assertTrue(top.background.any { it.u == 0 && it.v == 0 && it.rect == UiRect(91.5, 91.5, 9.0, 9.0) })
        assertTrue(top.background.any { it.u == 18 && it.v == 0 && it.rect == UiRect(136.5, 91.5, 9.0, 9.0) })

        val wide = armor.copy(variantId = "horizontal", size = ModuleSize(72, 18),
            displayBounds = UiRect(100.5, 100.5, 72.0, 18.0))
        for ((x, u) in listOf(100.5 to 0, 154.5 to 18)) {
            val lower = offhand.copy(displayBounds = UiRect(x, 118.5, 18.0, 18.0))
            val plan = ModuleDrawingPlan.create(listOf(wide, lower))
            val column = if (u == 0) 91.5 else 172.5
            val joint = UiRect(column, 109.5, 9.0, 18.0)
            assertTrue(plan.edges.any { it.moduleId == wide.instanceId &&
                it.side == if (u == 0) EdgeSide.LEFT else EdgeSide.RIGHT })
            assertTrue(plan.edges.any { it.moduleId == lower.instanceId &&
                it.side == if (u == 0) EdgeSide.LEFT else EdgeSide.RIGHT })
            assertTrue(plan.background.none { it.u == u && it.v in listOf(0, 18) && it.rect.intersects(joint) },
                "side=$u must not contain inner corner caps")
            assertTrue(plan.background.any { it.rect == UiRect(column, 91.5, 9.0, 9.0) &&
                it.u == u && it.v == 0 }, "upper outside corner on side=$u")
            assertTrue(plan.background.any { it.rect == UiRect(column, 136.5, 9.0, 9.0) &&
                it.u == u && it.v == 18 }, "lower outside corner on side=$u")
            assertEquals(plan.committedQuads, ModuleDrawingPlan.create(listOf(lower, wide)).committedQuads)
        }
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
    fun `point contact clips occupied corners but preserves outer edges while gap hidden and preview keep unoccupied corners`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val equipment = modules.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
            .copy(displayBounds = UiRect(100.5, 100.5, 18.0, 72.0))
        val offhand = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(118.5, 154.5, 18.0, 18.0))
        fun hasInnerCorner(second: com.nullsora.latticeui.layout.ModuleView): Boolean =
            ModuleDrawingPlan.create(listOf(equipment, second)).background.any { it.rect ==
                UiRect(118.5, 172.5, 9.0, 9.0) && it.u == 18 && it.v == 18 }
        val diagonal = offhand.copy(displayBounds = UiRect(118.5, 172.5, 18.0, 18.0))
        assertFalse(hasInnerCorner(diagonal), "point contact is not a shared edge, but the corner cannot occupy the diagonal module")
        assertEquals(ModuleDrawingPlan.create(listOf(equipment)).edges,
            ModuleDrawingPlan.create(listOf(equipment, diagonal)).edges.filter { it.moduleId == equipment.instanceId },
            "all non-shared outer edge intervals survive point contact")
        assertTrue(hasInnerCorner(offhand.copy(displayBounds = UiRect(118.75, 154.5, 18.0, 18.0))))
        assertTrue(hasInnerCorner(offhand.copy(displayBounds = null, isVisible = false)))
        assertTrue(hasInnerCorner(offhand.copy(displayBounds = null, isTemporarilyCollapsed = true)))
        val committed = ModuleDrawingPlan.create(listOf(equipment, offhand))
        val dragged = ModuleDrawingPlan.create(listOf(equipment,
            offhand.copy(isDragging = true, committedBounds = offhand.displayBounds,
                displayBounds = UiRect(200.5, 154.5, 18.0, 18.0))))
        assertEquals(committed.edges.filter { it.moduleId == equipment.instanceId },
            dragged.edges.filter { it.moduleId == equipment.instanceId })
        val equipmentBottom = UiRect(91.5, 172.5, 27.0, 9.0)
        assertEquals(committed.background.filter { equipmentBottom.intersects(it.rect) },
            dragged.background.filter { equipmentBottom.intersects(it.rect) })
        assertTrue(dragged.preview.isNotEmpty())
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
    fun `corner never protrudes into an adjacent committed footprint even at point contact`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val main = modules.single { it.type == ModuleType.INVENTORY_MAIN }
            .copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val neighbour = modules.single { it.type == ModuleType.PLAYER_PREVIEW }
            .copy(displayBounds = UiRect(262.5, 118.5, 54.0, 72.0))
        val corner = UiRect(262.5, 154.5, 9.0, 9.0)
        assertTrue(ModuleDrawingPlan.create(listOf(main, neighbour)).background.none { it.rect == corner && it.u == 18 && it.v == 18 })
        val diagonal = neighbour.copy(displayBounds = UiRect(262.5, 154.5, 54.0, 72.0))
        val pointContact = ModuleDrawingPlan.create(listOf(main, diagonal))
        assertFalse(pointContact.background.any { it.rect == corner && it.u == 18 && it.v == 18 })
        assertEquals(ModuleDrawingPlan.create(listOf(main)).edges,
            pointContact.edges.filter { it.moduleId == main.instanceId })
        val partlyCovered = ModuleDrawingPlan.create(listOf(main, neighbour.copy(
            displayBounds = UiRect(262.5, 118.5, 54.0, 40.0)))).background
        // The neighbour occupies the first four pixels of this corner; its retained bottom
        // strip covers the other five, so no fragment of the old cap should survive.
        assertTrue(partlyCovered.none { it.rect.intersects(UiRect(262.5, 158.5, 9.0, 5.0)) &&
            it.u == 18 && it.v == 18 })
        assertTrue(partlyCovered.any { it.rect == UiRect(262.5, 158.5, 9.0, 9.0) && it.u == 9 && it.v == 18 })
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
    fun `hidden and collapsed modules do not erase a visible border`() {
        val session = LayoutSession().also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val main = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_MAIN }
            .copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val neighbour = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(262.5, 118.5, 18.0, 18.0))
        val right = { second: com.nullsora.latticeui.layout.ModuleView ->
            ModuleDrawingPlan.create(listOf(main, second)).edges
                .filter { it.moduleId == main.instanceId && it.side == EdgeSide.RIGHT }.map { it.rect }
        }
        assertEquals(2, right(neighbour).size)
        val full = listOf(UiRect(262.5, 100.5, 9.0, 54.0))
        assertEquals(full, right(neighbour.copy(isVisible = false, displayBounds = null)))
        assertEquals(full, right(neighbour.copy(isTemporarilyCollapsed = true, displayBounds = null)))
        assertEquals(2, right(neighbour).size)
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
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        val captured = frame()
        assertNotSame(initial, captured)
        assertSame(captured, frame())
        session.mouseDragged(bounds.left + 10, bounds.top + 1, 0)
        val dragged = frame()
        assertNotSame(captured, dragged)
        assertTrue(dragged.preview.isNotEmpty())
        assertSame(dragged, frame())
        session.mouseReleased(bounds.left + 10, bounds.top + 1, 0)
        val committed = frame()
        assertNotSame(dragged, committed)
        assertTrue(committed.preview.isEmpty())
        assertTrue(session.hideModule(offhand.instanceId))
        val hidden = frame()
        assertNotSame(committed, hidden)
        assertTrue(session.restoreModule(offhand.instanceId))
        assertNotSame(hidden, frame())
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        setVariantWithoutMovingSiblings(session, crafting.instanceId, "vertical")
        assertTrue(frame().arrows.single().rotated)
        val beforeResize = frame()
        session.resize(803, 603)
        assertNotSame(beforeResize, frame())
    }
}
