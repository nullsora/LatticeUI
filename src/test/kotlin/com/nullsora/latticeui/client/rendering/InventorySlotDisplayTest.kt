package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.client.host.NativeProtectionRegions.sharedOverlayProtectedRegions
import com.nullsora.latticeui.client.support.placeVariantTestModule
import com.nullsora.latticeui.client.support.setVariantWithoutMovingSiblings
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.LayoutGeometry
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.client.RecipeBookCategories
import net.minecraft.client.gui.components.StateSwitchingButton
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent
import net.minecraft.client.gui.screens.recipebook.RecipeBookTabButton
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.Items
import net.minecraft.world.item.ItemStack
import net.neoforged.fml.loading.LoadingModList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InventorySlotDisplayTest {
    @Test fun `half an inventory cell remains usable but a front blank blocks the rest and underlying hover stock`() {
        val windows = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        val back = windows.single { it.type == ModuleType.INVENTORY_MAIN }
        val origin = requireNotNull(back.contentBounds)
        val front = windows.single { it.type == ModuleType.PLAYER_PREVIEW }
            .copy(displayBounds = UiRect(origin.left + 9, origin.top, 72.0, 72.0))
        val stack = listOf(back, front)
        val slots = InventorySlotDisplay(stack)
        val x = origin.left + 9
        val y = origin.top + 1
        assertEquals(back.instanceId, slots.owner(9))
        assertTrue(slots.hits(9, x - 0.01, y))
        assertFalse(slots.hits(9, x, y))
        assertFalse(WindowComposition.exposed(stack, back.instanceId, x, y))
        assertTrue(WindowComposition.exposed(stack, back.instanceId, x - 0.01, y))
        assertTrue(WindowComposition.exposed(stack.reversed(), back.instanceId, x, y))
        assertFalse(WindowComposition.exposed(listOf(front), back.instanceId, x, y))
        assertTrue(slots.hits(9, x, y, back.instanceId), "activation changes the winner without remapping addresses")
    }

    @Test fun `live window preview moves native stock and cancel restores it without publishing the preview`() {
        val session = inventorySession()
        val main = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_MAIN }
        val before = InventorySlotDisplay(session.visibleModuleViews)
        val start = requireNotNull(main.displayBounds)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.beginEditPreview(main.instanceId))
        assertTrue(session.moveEditPreview(start.left + 9, start.top + 18))
        val preview = session.visibleModuleViews
        assertEquals(start, preview.single { it.instanceId == main.instanceId }.committedBounds)
        assertEquals(requireNotNull(before.rect(9)).translated(9.0, 18.0), InventorySlotDisplay(preview).rect(9))
        session.cancelInput()
        session.setMode(LayoutMode.USE)
        assertEquals(before.rect(9), InventorySlotDisplay(session.visibleModuleViews).rect(9))
        val cache = ModuleDrawingPlanCache()
        fun plan() = cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews)
        assertTrue(plan().containsSurface(start.left, start.top))
        session.toggleWindowsHidden()
        assertFalse(plan().containsSurface(start.left, start.top))
        session.toggleWindowsHidden()
        assertTrue(plan().containsSurface(start.left, start.top))
    }

    @Test fun `every native slot variant declares its complete fixed set of in-bounds cells`() {
        for ((native, count) in mapOf(ModuleType.INVENTORY_EQUIPMENT to 4, ModuleType.INVENTORY_CRAFTING to 5,
            ModuleType.CARRIED_SHULKER to 27, ModuleType.CARRIED_ENDER to 27)) {
            assertTrue(native.variants.all { it.expectedSlotCount == count && it.slotOffsets.size == count &&
                it.footprint is com.nullsora.latticeui.api.FootprintSpec.Fixed })
            assertTrue(native.variants.all { variant -> variant.slotOffsets.all {
                it.x >= 0 && it.y >= 0 && it.x + 18 <= variant.size.width && it.y + 18 <= variant.size.height
            } })
        }
    }

    @Test fun `current backpack pointer resolves the current real slot without a hover render and ignores a minimized or inactive slot`() {
        if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        val session = inventorySession()
        val container = SimpleContainer(36)
        val stale = Slot(container, 9, 0, 0).apply { index = 9 }
        var active = true
        val source = object : Slot(container, 0, 0, 0) {
            override fun isActive() = active
        }.apply { index = 36; set(ItemStack(Items.SHULKER_BOX)) }
        val slots = listOf(stale, source)
        val display = InventorySlotDisplay(session.visibleModuleViews)
        val former = requireNotNull(display.rect(stale.index))
        val now = requireNotNull(display.rect(source.index))
        assertSame(stale, display.activeSlotAt(slots, former.left + 1, former.top + 1))
        val target = requireNotNull(display.activeSlotAt(slots, now.left + 1, now.top + 1))
        assertSame(source, target)
        assertTrue(target.item.`is`(Items.SHULKER_BOX), "V sees the real source stack, not the previous target's")
        active = false
        assertNull(display.activeSlotAt(slots, now.left + 1, now.top + 1))
        active = true
        assertTrue(session.minimizeModule(session.moduleViews.single { it.type == ModuleType.INVENTORY_HOTBAR }.instanceId))
        assertNull(InventorySlotDisplay(session.visibleModuleViews).activeSlotAt(slots, now.left + 1, now.top + 1))
    }

    @Test
    fun `legal decoration beside a recipe tab yields to its native target even when the book is not a hovered child`() {
        if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        val book = RecipeBookComponent()
        val tab = RecipeBookTabButton(RecipeBookCategories.FURNACE_SEARCH).also {
            it.setPosition(211, 220)
            it.setStateTriggered(true)
        }
        val body = UiRect(389.0, 217.0, 176.0, 166.0)
        val bookBounds = UiRect(241.0, 217.0, 147.0, 166.0)
        val tabBounds = UiRect(209.0, 218.0, 37.0, 31.0)
        val nativeRegions = sharedOverlayProtectedRegions(body, bookBounds, listOf(tabBounds))
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY, availableTypes = listOf(ModuleType.CARRIED_SHULKER))
            .also { it.resize(801, 601); it.setProtectedRegions(nativeRegions.values.toList()) }
        val module = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.setMode(LayoutMode.EDIT)
        placeVariantTestModule(session, module.instanceId, 40.5, 210.5)
        session.setMode(LayoutMode.USE)
        val bounds = session.visibleModuleViews.single().displayBounds!!
        assertTrue(nativeRegions.values.none { it.intersects(bounds) }, "a legal footprint can still decorate a native tab")
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(module.instanceId to 46))
        val x = 211.25
        val y = 230.25
        assertTrue(tab.isMouseOver(x, y), "real RecipeBookTabButton hit, not a synthetic child control")
        assertFalse(book.isMouseOver(x, y), "the native book never reports its internal tab as its own hover")
        assertTrue(plan.containsSurface(x, y))
        assertFalse(session.hasVisibleModuleAt(x, y))
        assertTrue(display.visibleSlotIndices.none { display.hits(it, x, y) })
        assertNull(session.windowAt(x, y), "decorative-only overlap must not consume the recipe tab's press")
        val paddingX = 210.25
        assertFalse(tab.isMouseOver(paddingX, y), "the known paint reservation includes non-clickable tab padding")
        assertNull(session.windowAt(paddingX, y))
        assertTrue(plan.containsSurface(paddingX, y), "yielding a padded native region must still prevent outside-drop")

        tab.visible = false
        val hiddenTab = sharedOverlayProtectedRegions(body, bookBounds, listOf(null))
        session.setProtectedRegions(hiddenTab.values.toList())
        assertFalse(tab.isMouseOver(x, y))
        assertNull(session.windowAt(x, y))

        tab.visible = true
        tab.setPosition(301, 220)
        val moved = sharedOverlayProtectedRegions(body.translated(90.0, 0.0), bookBounds.translated(90.0, 0.0),
            listOf(tabBounds.translated(90.0, 0.0)))
        session.setProtectedRegions(moved.values.toList())
        assertFalse(tab.isMouseOver(x, y))
        assertNull(session.windowAt(x, y), "native geometry cannot make a decorative edge interactive")

        val closedBook = sharedOverlayProtectedRegions(UiRect(312.0, 217.0, 176.0, 166.0), null, listOf(tabBounds))
        session.setProtectedRegions(closedBook.values.toList())
        assertEquals(setOf("body"), closedBook.keys, "hidden book ignores even stale tab snapshots")
        assertNull(session.windowAt(x, y))
    }

    @Test
    fun `book hints do not clip manually positioned windows and their decoration never owns a native target`() {
        val body = UiRect(309.0, 97.0, 176.0, 166.0)
        val book = UiRect(160.0, 97.0, 147.0, 166.0)
        val nativeRegions = sharedOverlayProtectedRegions(body, book, listOf(UiRect(128.0, 98.0, 37.0, 31.0)))
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY, availableTypes = listOf(ModuleType.CARRIED_SHULKER))
            .also { it.resize(640, 360); it.setProtectedRegions(nativeRegions.values.toList()) }
        val module = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.setMode(LayoutMode.EDIT)
        placeVariantTestModule(session, module.instanceId, 104.0, 99.0)
        session.setMode(LayoutMode.USE)
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(module.instanceId to 46))
        val filter = StateSwitchingButton(270, 109, 26, 16, false)
        assertTrue(filter.isMouseOver(271.0, 115.0), "real native filter-button geometry from RecipeBookComponent.initVisuals")
        assertTrue(plan.containsSurface(271.0, 115.0))
        assertNull(session.windowAt(271.0, 115.0), "the internal book target is outside the actual window")
        assertTrue(display.visibleSlotIndices.none { display.hits(it, 271.0, 115.0) })
        assertEquals(module.instanceId, session.windowAt(200.0, 115.0)?.instanceId)
        assertEquals(1, display.visibleSlotIndices.count { display.hits(it, 200.0, 115.0) })

        val nativeWidget = StateSwitchingButton(95, 110, 10, 10, false)
        assertTrue(nativeWidget.isMouseOver(100.0, 115.0))
        assertNull(session.windowAt(100.0, 115.0))
        nativeWidget.visible = false
        assertNull(session.windowAt(100.0, 115.0))
        assertTrue(plan.containsSurface(100.0, 115.0))
    }

    @Test
    fun `native region edges gaps and narrow book geometry retain exact decoration ownership across viewport phases`() {
        for (odd in listOf(false, true)) {
            val width = if (odd) 801 else 640
            val height = if (odd) 601 else 360
            val body = if (odd) UiRect(389.0, 217.0, 176.0, 166.0) else UiRect(309.0, 97.0, 176.0, 166.0)
            val book = if (odd) UiRect(241.0, 217.0, 147.0, 166.0) else UiRect(160.0, 97.0, 147.0, 166.0)
            val regions = sharedOverlayProtectedRegions(body, book, emptyList())
            val session = LayoutSession(LayoutKind.SHARED_OVERLAY, availableTypes = listOf(ModuleType.CARRIED_SHULKER))
                .also { it.resize(width, height); it.setProtectedRegions(regions.values.toList()) }
            val module = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
            session.setMode(LayoutMode.EDIT)
            placeVariantTestModule(session, module.instanceId, if (odd) 319.5 else 203.0, if (odd) 147.5 else 27.0)
            session.setMode(LayoutMode.USE)
            val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
            val y = book.top + 0.5
            for (x in listOf(book.right - 0.01, book.right, body.left - 0.01, body.left)) {
                assertNull(session.windowAt(x, y))
                assertTrue(plan.containsSurface(x, y), "the painted edge is independent of hints and gaps")
            }
            assertTrue(plan.containsSurface(body.left, y), "inside-drop protection is independent of native target ownership")
            assertFalse(plan.containsSurface(body.left, if (odd) 219.5 else 99.0), "the bottom of the painted edge is half-open too")
        }

        val narrow = LayoutSession(LayoutKind.SHARED_OVERLAY, availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(377, 601) }
        val regions = sharedOverlayProtectedRegions(UiRect(100.0, 217.0, 176.0, 166.0),
            UiRect(115.0, 217.0, 147.0, 166.0), listOf(UiRect(83.0, 218.0, 37.0, 31.0)))
        narrow.setProtectedRegions(regions.values.toList())
        val module = narrow.activateCarriedContainer(narrow.planCarriedContainerOpen(true)!!)!!
        narrow.setMode(LayoutMode.EDIT)
        placeVariantTestModule(narrow, module.instanceId, 17.5, 147.5)
        narrow.setMode(LayoutMode.USE)
        val plan = ModuleDrawingPlan.create(narrow.visibleModuleViews)
        for (x in listOf(150.0, 90.0, 50.0)) assertNull(narrow.windowAt(x, 218.5))
        assertTrue(plan.containsSurface(90.0, 218.5), "even non-clickable tab paint padding cannot become outside-drop")
    }

    @Test
    fun `visible overlay decoration stays inside without becoming an inventory target`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY, availableTypes = listOf(ModuleType.CARRIED_SHULKER))
            .also { it.resize(801, 601) }
        val module = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val bounds = module.displayBounds!!
        val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(module.instanceId to 46))
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        assertEquals(0.5, bounds.left % 1)
        assertEquals(0.5, bounds.top % 1)
        for ((dx, dy) in listOf(-4.5 to -4.5, 81.0 to -4.5, 166.5 to -4.5,
            -4.5 to 31.5, 166.5 to 31.5, -4.5 to 67.5, 81.0 to 67.5, 166.5 to 67.5)) {
            val x = bounds.left + dx
            val y = bounds.top + dy
            assertTrue(plan.committedQuads.any { it.rect.contains(x, y) }, "the actual renderer paints this edge/corner")
            assertFalse(display.visibleSlotIndices.any { display.hits(it, x, y) })
            assertFalse(session.hasVisibleModuleAt(x, y), "decoration must remain outside layout/edit occupancy")
            assertTrue(plan.containsSurface(x, y), "visible decoration must prevent native outside-drop (-999)")
            assertFalse(plan.containsSurface(x, y, includeDecoration = false), "an original GUI target keeps decorative-only points")
        }
        val titleX = bounds.left + 81
        val titleY = bounds.top + 4.5
        assertTrue(plan.containsSurface(titleX, titleY, includeDecoration = false), "slotless title is still module-owned")
        assertFalse(display.visibleSlotIndices.any { display.hits(it, titleX, titleY) })
        assertTrue(display.hits(46, bounds.left, bounds.top + 9))
        assertTrue(display.hits(72, bounds.right - 0.01, bounds.bottom - 0.01))
        assertFalse(display.hits(72, bounds.right, bounds.bottom - 0.01))
        assertFalse(display.hits(72, bounds.right - 0.01, bounds.bottom))
        assertTrue(plan.containsSurface(bounds.left - 9, bounds.top - 9))
        assertFalse(plan.containsSurface(bounds.left - 9.01, bounds.top - 9))
        assertTrue(plan.containsSurface(bounds.right + 8.99, bounds.bottom + 8.99))
        assertFalse(plan.containsSurface(bounds.right + 9, bounds.bottom + 8.99))
        assertFalse(plan.containsSurface(bounds.right + 8.99, bounds.bottom + 9))
    }

    @Test
    fun `touching overlay modules retain their own real slots instead of acquiring decorative hit padding`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY,
            availableTypes = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)).also { it.resize(1201, 901) }
        val a = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val b = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        session.setMode(LayoutMode.EDIT)
        val from = a.displayBounds!!
        placeVariantTestModule(session, a.instanceId, from.left - 180, from.top - 180)
        val bounds = session.visibleModuleViews.single { it.instanceId == a.instanceId }.displayBounds!!
        placeVariantTestModule(session, b.instanceId, bounds.right, bounds.top + 18)
        session.setMode(LayoutMode.USE)
        val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(a.instanceId to 46, b.instanceId to 73))
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        val x = bounds.right
        val y = bounds.top + 27
        assertTrue(session.hasVisibleModuleAt(x, y))
        assertTrue(plan.containsSurface(x, y, includeDecoration = false), "the neighbouring footprint owns this point, not the first module's border")
        assertTrue(display.hits(73, x, y))
        assertEquals(listOf(73), display.visibleSlotIndices.filter { display.hits(it, x, y) })
        assertTrue(plan.edges.none { it.moduleId == a.instanceId && it.rect.contains(x, y) })
        val nativeOnlyX = bounds.left - 4.5
        val nativeOnlyY = bounds.top + 18
        assertTrue(plan.containsSurface(nativeOnlyX, nativeOnlyY))
        assertFalse(plan.containsSurface(nativeOnlyX, nativeOnlyY, includeDecoration = false))
        assertTrue(display.visibleSlotIndices.none { display.hits(it, nativeOnlyX, nativeOnlyY) },
            "an outside-body native Slot/widget must not turn into an external bank target")
    }

    @Test
    fun `ending or collapsing an overlay removes its old blank edge corner and slot targets from the cached plan`() {
        for (collapse in listOf(false, true)) {
            val session = LayoutSession(LayoutKind.SHARED_OVERLAY, availableTypes = listOf(ModuleType.CARRIED_SHULKER))
                .also { it.resize(801, 601) }
            val module = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
            val bounds = module.displayBounds!!
            val cache = ModuleDrawingPlanCache()
            fun frame() = cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews)
            val points = listOf(bounds.left + 81 to bounds.top + 4.5,
                bounds.left + 81 to bounds.top - 4.5, bounds.left - 4.5 to bounds.top - 4.5,
                bounds.left + 9 to bounds.top + 18)
            assertTrue(points.all { (x, y) -> frame().containsSurface(x, y) })
            if (collapse) {
                session.setProtectedRegions(listOf(bounds))
                assertTrue(session.isModuleExpanded(module.instanceId), "avoidance hints cannot collapse a window")
                session.resize(100, 100)
                assertEquals(listOf(module.instanceId), session.collapsedCarriedContainerIds)
            } else assertTrue(session.endCarriedContainer(module.instanceId))
            val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(module.instanceId to 46))
            assertTrue(points.none { (x, y) -> frame().containsSurface(x, y) }, "old coordinates cannot keep intercepting invisible modules")
            assertTrue(display.visibleSlotIndices.isEmpty())
            if (collapse) {
                assertTrue(session.endCarriedContainer(module.instanceId)) // Existing host withdrawal, not authorization restoration.
                session.resize(801, 601)
                session.setProtectedRegions(emptyList())
                assertTrue(points.none { (x, y) -> frame().containsSurface(x, y) })
            }
        }
    }

    @Test
    fun `a sparse bank thirty five has only its own logical addresses and leaves native display unchanged`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val native = InventorySlotDisplay(session.visibleModuleViews)
        val view = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val first = 46 + 35 * 27
        val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(view.instanceId to first))
        assertEquals((0 until 46).toSet() + (first until first + 27).toSet(), display.visibleSlotIndices)
        for (index in 0 until 46) assertEquals(native.rect(index), display.rect(index))
        for (index in 46 until first) assertNull(display.rect(index))
        assertEquals(27, display.visibleSlotIndices.count { it >= 46 })
        session.endCarriedContainer(view.instanceId)
        val closed = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(native.visibleSlotIndices, closed.visibleSlotIndices)
        for (index in first until first + 27) assertNull(closed.rect(index))
    }

    @Test
    fun `two shulkers and ender retain explicit twenty seven slot bindings through reorder drag title change and selected close`() {
        val session = LayoutSession().also { it.resize(1201, 901) }
        val a = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val b = session.activateCarriedContainer(session.planCarriedContainerOpen(false)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        // Deliberately not instance creation order: bank assignment is independent of geometry.
        val firstSlots = mapOf(a.instanceId to 100, b.instanceId to 46, ender.instanceId to 73)
        val before = InventorySlotDisplay(session.visibleModuleViews, firstSlots)
        val reversed = InventorySlotDisplay(session.visibleModuleViews.reversed(), firstSlots)
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        assertEquals(127, before.visibleSlotIndices.size)
        for (index in 0 until 127) assertEquals(before.rect(index), reversed.rect(index))
        for ((view, firstSlot, titleHeight) in listOf(Triple(a, 100, 9), Triple(b, 46, 0), Triple(ender, 73, 9))) {
            val bounds = view.displayBounds!!
            for (index in 0 until 27) {
                val rect = UiRect(bounds.left + index % 9 * 18 + 1, bounds.top + titleHeight + index / 9 * 18 + 1, 16.0, 16.0)
                assertEquals(rect, before.rect(firstSlot + index))
                assertTrue(before.hits(firstSlot + index, rect.left + 7, rect.top + 7))
                assertEquals(1, (46..126).count { before.hits(it, rect.left + 7, rect.top + 7) })
                assertEquals(1, plan.slots.count {
                    it.rect == UiRect(rect.left - 1, rect.top - 1, 18.0, 18.0)
                })
            }
            if (titleHeight != 0) assertFalse((46..126).any { before.hits(it, bounds.left + 3, bounds.top + 3) })
        }
        assertTrue((46..126).all { InventorySlotDisplay(session.visibleModuleViews).rect(it) == null },
            "a layout view without an access binding cannot invent an interactive inventory")
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.beginEditPreview(a.instanceId))
        val original = requireNotNull(a.displayBounds)
        val movedTo = LayoutGeometry.candidateOffsets(1201, 901).drop(1)
            .map { original.translated(it.x * GRID_SIZE, it.y * GRID_SIZE) }
            .first { candidate ->
                assertTrue(session.moveEditPreview(candidate.left, candidate.top))
                session.moduleViews.single { it.instanceId == a.instanceId }.isDragPreviewValid
            }
        assertTrue(session.commitEditPreview(movedTo.left, movedTo.top))
        assertNotEquals(original, session.visibleModuleViews.single { it.instanceId == a.instanceId }.displayBounds)
        val beforeTitleChange = session.moduleViews.single { it.instanceId == a.instanceId }.contentBounds
        assertTrue(session.setTitleDisplay(a.instanceId, ModuleTitleDisplay.ON_HOVER))
        val movedA = session.moduleViews.single { it.instanceId == a.instanceId }
        assertEquals(beforeTitleChange, movedA.contentBounds)
        assertNotEquals(a.displayBounds, movedA.displayBounds)
        val moved = InventorySlotDisplay(session.visibleModuleViews.reversed(), firstSlots)
        val bounds = movedA.displayBounds!!
        for (index in 0 until 27) {
            assertEquals(UiRect(bounds.left + index % 9 * 18 + 1, bounds.top + index / 9 * 18 + 1, 16.0, 16.0), moved.rect(100 + index))
            assertEquals(before.rect(46 + index), moved.rect(46 + index))
            assertEquals(before.rect(73 + index), moved.rect(73 + index))
        }
        session.setMode(LayoutMode.USE)
        assertTrue(session.endCarriedContainer(a.instanceId))
        val afterClose = InventorySlotDisplay(session.visibleModuleViews, firstSlots - a.instanceId)
        for (index in 0 until 27) {
            assertNull(afterClose.rect(100 + index))
            assertEquals(before.rect(46 + index), afterClose.rect(46 + index))
            assertEquals(before.rect(73 + index), afterClose.rect(73 + index))
        }
        assertEquals(setOf(b.instanceId, ender.instanceId), session.moduleViews.filter { it.type.isCarried }.map { it.instanceId }.toSet())
        val reused = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val afterReuse = InventorySlotDisplay(session.visibleModuleViews, (firstSlots - a.instanceId) + (reused.instanceId to 100))
        assertNotEquals(a.instanceId, reused.instanceId)
        assertEquals(UiRect(reused.displayBounds!!.left + 1, reused.displayBounds.top + 10, 16.0, 16.0), afterReuse.rect(100))
        for (index in 46..99) assertEquals(before.rect(index), afterReuse.rect(index))
    }

    @Test
    fun `switching a native module to an always visible title does not move the item or padded hit geometry`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_MAIN)).also {
            it.resize(801, 601)
            it.setMode(LayoutMode.EDIT)
        }
        val before = session.visibleModuleViews.single()
        val oldSlot = InventorySlotDisplay(listOf(before)).rect(9)
        assertTrue(session.setTitleDisplay(before.instanceId, ModuleTitleDisplay.ALWAYS))
        val after = session.visibleModuleViews.single()
        val footprint = requireNotNull(after.displayBounds)
        val content = requireNotNull(after.contentBounds)
        val display = InventorySlotDisplay(listOf(after))
        assertEquals(before.displayBounds, after.contentBounds)
        assertEquals(content.top - 9.0, footprint.top)
        assertEquals(oldSlot, display.rect(9))
        assertTrue(display.hits(9, content.left, content.top))
        assertFalse(display.hits(9, content.left, content.top - 0.25))
    }

    @Test
    fun `crafting result and inputs use original menu indices and visible module cells`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val bounds = crafting.displayBounds!!
        val display = InventorySlotDisplay(session.visibleModuleViews)
        for ((index, x, y) in listOf(Triple(0, 54, 9), Triple(1, 0, 0), Triple(2, 18, 0), Triple(3, 0, 18), Triple(4, 18, 18))) {
            val expected = UiRect(bounds.left + x + 1, bounds.top + y + 1, 16.0, 16.0)
            assertEquals(expected, display.rect(index), "menu slot $index")
            assertTrue(display.hits(index, bounds.left + x, bounds.top + y))
        }
        assertEquals(0.5, display.rect(0)!!.top % 1.0)
        assertFalse(display.hits(0, bounds.left + 53.99, bounds.top + 18))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.minimizeModule(crafting.instanceId))
        assertTrue((0..4).all { InventorySlotDisplay(session.visibleModuleViews).rect(it) == null })
        assertTrue(session.restoreModule(crafting.instanceId))
        assertTrue(session.beginEditPreview(crafting.instanceId))
        assertTrue(session.commitEditPreview(bounds.left + 9, bounds.top))
        val moved = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(display.rect(0)!!.translated(9.0, 0.0), moved.rect(0))
        assertEquals(display.rect(4)!!.translated(9.0, 0.0), moved.rect(4))
        assertEquals(display.rect(9), moved.rect(9))
    }

    @Test
    fun `crafting variants position five native slots around a slotless arrow gap`() {
        val session = LayoutSession().also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        placeVariantTestModule(session, crafting.instanceId, 625.5, 111.5)
        val expected = mapOf(
            "horizontal" to Triple(ModuleSize(72, 36), 54 to 9, 45 to 18),
            "vertical" to Triple(ModuleSize(36, 72), 9 to 54, 18 to 45),
        )
        for ((id, geometry) in expected) {
            if (id == "vertical") setVariantWithoutMovingSiblings(session, crafting.instanceId, id)
            val view = session.moduleViews.single { it.instanceId == crafting.instanceId }
            assertEquals(geometry.first, view.size)
            val display = InventorySlotDisplay(session.visibleModuleViews)
            assertEquals(0.5, display.rect(0)!!.left % 1.0)
            assertEquals(0.5, display.rect(0)!!.top % 1.0)
            val origin = view.displayBounds!!
            val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
            val slots = listOf(geometry.second, 0 to 0, 18 to 0, 0 to 18, 18 to 18)
            assertEquals(slots, view.type.variants.single { it.stableId == id }
                .slotOffsets.map { it.x to it.y })
            slots.forEachIndexed { index, (x, y) ->
                val cell = UiRect(origin.left + x, origin.top + y, 18.0, 18.0)
                assertEquals(UiRect(cell.left + 1, cell.top + 1, 16.0, 16.0), display.rect(index))
                assertEquals(1, plan.slots.count { it.rect == cell })
                assertTrue(display.hits(index, origin.left + x, origin.top + y))
            }
            val (gapX, gapY) = geometry.third
            assertEquals(if (id == "horizontal") UiRect(36.0, 9.0, 18.0, 18.0)
                else UiRect(9.0, 36.0, 18.0, 18.0),
                InventorySlotGeometry.craftingArrow(id).bounds)
            assertTrue(session.hasVisibleModuleAt(origin.left + gapX, origin.top + gapY))
            assertTrue((0..4).none { display.hits(it, origin.left + gapX, origin.top + gapY) })
            if (id == "vertical") {
                assertFalse(display.hits(0, origin.left + 54, origin.top + 9))
            }
        }
    }

    private fun inventorySession() = LayoutSession(availableTypes = listOf(
        ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR,
    )).also { it.resize(801, 601) }

    @Test
    fun `visible cell bounds equal module footprints and padded item hits meet exactly at cell edges`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val display = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(320.5, 274.5, 16.0, 16.0), display.rect(9))
        assertEquals(UiRect(464.5, 310.5, 16.0, 16.0), display.rect(35))
        assertEquals(UiRect(320.5, 346.5, 16.0, 16.0), display.rect(36))
        assertEquals(UiRect(275.5, 265.5, 16.0, 16.0), display.rect(5))
        assertEquals(UiRect(284.5, 355.5, 16.0, 16.0), display.rect(45))
        val main = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_MAIN }.displayBounds!!
        assertEquals(UiRect(319.5, 273.5, 162.0, 54.0), main)
        assertEquals(UiRect(0.0, 0.0, 18.0, 18.0), InventorySlotGeometry.cell(0, 0))
        assertEquals(UiRect(144.0, 36.0, 18.0, 18.0), InventorySlotGeometry.cell(8, 2))
        assertTrue(display.hits(9, main.left, main.top))
        assertFalse(display.hits(9, main.left - 0.01, main.top))
        assertFalse(display.hits(9, main.left + 18, main.top))
        assertTrue(display.hits(10, main.left + 18, main.top))
        assertTrue(session.hasVisibleModuleAt(main.left, main.top))
        assertFalse(session.hasVisibleModuleAt(main.left - 0.01, main.top))
        assertFalse(session.hasVisibleModuleAt(main.right, main.top))
        val offhand = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }.displayBounds!!
        assertTrue(display.hits(45, offhand.left, offhand.top))
        assertFalse(display.hits(45, offhand.right, offhand.top))
        assertFalse(session.hasVisibleModuleAt(offhand.right, offhand.top))
    }

    @Test
    fun `equipment cells use explicit variant ID even if two views have the same footprint`() {
        val armor = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val horizontal = InventorySlotDisplay(listOf(armor.copy(variantId = "horizontal", size = ModuleSize(18, 72))))
        val square = InventorySlotDisplay(listOf(armor.copy(variantId = "square", size = ModuleSize(18, 72))))
        assertEquals(armor.size, ModuleSize(18, 72))
        assertEquals(armor.displayBounds!!.left + 55, horizontal.rect(8)!!.left)
        assertEquals(armor.displayBounds.left + 19, square.rect(8)!!.left)
        assertEquals(armor.displayBounds.top + 19, square.rect(8)!!.top)
    }

    @Test
    fun `equipment and offhand use native menu indices while player preview has no slots`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val display = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(275.5, 265.5, 16.0, 16.0), display.rect(5))
        assertEquals(UiRect(275.5, 319.5, 16.0, 16.0), display.rect(8))
        assertEquals(UiRect(284.5, 355.5, 16.0, 16.0), display.rect(45))
        (0..4).forEach { assertTrue(display.rect(it) != null) }
        assertTrue(display.hits(45, 288.0, 355.0))

        session.setMode(LayoutMode.EDIT)
        val armor = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        placeVariantTestModule(session, armor.instanceId, 112.5, 111.5)
        setVariantWithoutMovingSiblings(session, armor.instanceId, "horizontal")
        val horizontal = InventorySlotDisplay(session.visibleModuleViews)
        val horizontalBounds = session.moduleViews.single { it.instanceId == armor.instanceId }.displayBounds!!
        assertEquals(UiRect(horizontalBounds.left + 1, horizontalBounds.top + 1, 16.0, 16.0), horizontal.rect(5))
        assertEquals(UiRect(horizontalBounds.left + 55, horizontalBounds.top + 1, 16.0, 16.0), horizontal.rect(8))
        assertFalse(horizontal.hits(8, horizontalBounds.left, horizontalBounds.top + 54))
        setVariantWithoutMovingSiblings(session, armor.instanceId, "square")
        val square = InventorySlotDisplay(session.visibleModuleViews)
        val squareBounds = session.moduleViews.single { it.instanceId == armor.instanceId }.displayBounds!!
        assertEquals(UiRect(squareBounds.left + 19, squareBounds.top + 1, 16.0, 16.0), square.rect(6))
        assertEquals(UiRect(squareBounds.left + 1, squareBounds.top + 19, 16.0, 16.0), square.rect(7))
        assertFalse(square.hits(8, squareBounds.left + 54, squareBounds.top))
        assertEquals(display.rect(45), square.rect(45))
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        for (index in 5..8) {
            val rect = square.rect(index)!!
            assertEquals(1, plan.slots.count {
                it.rect == UiRect(rect.left - 1, rect.top - 1, 18.0, 18.0)
            })
        }
        assertTrue(session.minimizeModule(armor.instanceId))
        assertNull(InventorySlotDisplay(session.visibleModuleViews).rect(5))
        assertEquals(display.rect(45), InventorySlotDisplay(session.visibleModuleViews).rect(45))
        assertTrue(session.minimizeModule(session.moduleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }.instanceId))
        assertNull(InventorySlotDisplay(session.visibleModuleViews).rect(45))
    }

    @Test
    fun `the main inventory and hotbar retain real slot indices at fractional screen positions`() {
        val session = inventorySession()
        val display = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(320.5, 274.5, 16.0, 16.0), display.rect(9))
        assertEquals(UiRect(464.5, 310.5, 16.0, 16.0), display.rect(35))
        assertEquals(UiRect(320.5, 346.5, 16.0, 16.0), display.rect(36))
        assertEquals(UiRect(464.5, 346.5, 16.0, 16.0), display.rect(44))
        assertEquals(UiRect(0.0, 0.0, 18.0, 18.0), InventorySlotGeometry.cell(0, 0))
        assertEquals(UiRect(144.0, 36.0, 18.0, 18.0), InventorySlotGeometry.cell(8, 2))
        (0..8).forEach { assertNull(display.rect(it)) }
        assertNull(display.rect(45))

        session.setMode(LayoutMode.EDIT)
        val main = session.moduleViews.first()
        val bounds = requireNotNull(main.displayBounds)
        assertTrue(session.beginEditPreview(main.instanceId))
        assertTrue(session.commitEditPreview(bounds.left + 9, bounds.top))
        val moved = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(329.5, 274.5, 16.0, 16.0), moved.rect(9))
        assertEquals(display.rect(36), moved.rect(36))
    }

    @Test
    fun `minimizing a module removes direct targets but retains the other module's half pixel hit bounds`() {
        val session = inventorySession()
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.minimizeModule(session.moduleViews.first().instanceId))
        val display = InventorySlotDisplay(session.visibleModuleViews)
        assertNull(display.rect(9))
        assertNull(display.rect(35))
        assertTrue(display.hits(36, 319.6, 345.6)) // Vanilla's one-pixel hit padding reaches the visible cell edge.
        assertFalse(display.hits(36, 319.49, 345.6))
        assertFalse(display.hits(36, 337.5, 346.5))
        assertFalse(display.hits(9, 320.5, 274.5))
    }
}
