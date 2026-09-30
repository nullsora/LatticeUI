package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import javax.imageio.ImageIO
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ModuleDrawingPlanTest {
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
        for ((variant, x, y, down) in listOf(Quad("horizontal", 36.0, 9.0, false), Quad("vertical", 9.0, 36.0, true))) {
            if (variant == "vertical") assertTrue(session.setVariant(crafting.instanceId, variant))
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
    fun `point gap hidden and drag preview cannot suppress the committed outer corners`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val equipment = modules.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
            .copy(displayBounds = UiRect(100.5, 100.5, 18.0, 72.0))
        val offhand = modules.single { it.type == ModuleType.INVENTORY_OFFHAND }
            .copy(displayBounds = UiRect(118.5, 154.5, 18.0, 18.0))
        fun hasInnerCorner(second: com.nullsora.latticeui.layout.ModuleView): Boolean =
            ModuleDrawingPlan.create(listOf(equipment, second)).background.any { it.rect ==
                UiRect(118.5, 172.5, 9.0, 9.0) && it.u == 18 && it.v == 18 }
        assertTrue(hasInnerCorner(offhand.copy(displayBounds = UiRect(118.5, 172.5, 18.0, 18.0))))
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
    fun `corner of a partly attached module does not protrude into an adjacent preview footprint`() {
        val modules = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val main = modules.single { it.type == ModuleType.INVENTORY_MAIN }
            .copy(displayBounds = UiRect(100.5, 100.5, 162.0, 54.0))
        val neighbour = modules.single { it.type == ModuleType.PLAYER_PREVIEW }
            .copy(displayBounds = UiRect(262.5, 118.5, 54.0, 72.0))
        val corner = UiRect(262.5, 154.5, 9.0, 9.0)
        assertTrue(ModuleDrawingPlan.create(listOf(main, neighbour)).background.none { it.rect == corner && it.u == 18 && it.v == 18 })
        assertTrue(ModuleDrawingPlan.create(listOf(main, neighbour.copy(
            displayBounds = UiRect(262.5, 154.5, 54.0, 72.0)))).background.any { it.rect == corner && it.u == 18 && it.v == 18 })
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
        assertTrue(session.setVariant(crafting.instanceId, "vertical"))
        assertTrue(frame().arrows.single().rotated)
        val beforeResize = frame()
        session.resize(803, 603)
        assertNotSame(beforeResize, frame())
    }
}
