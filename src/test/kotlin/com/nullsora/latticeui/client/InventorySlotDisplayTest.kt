package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.LayoutScope
import com.nullsora.latticeui.layout.ScreenProtectionKey
import com.nullsora.latticeui.layout.ScreenProtectionStore
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.client.RecipeBookCategories
import net.minecraft.client.gui.components.StateSwitchingButton
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent
import net.minecraft.client.gui.screens.recipebook.RecipeBookTabButton
import net.neoforged.fml.loading.LoadingModList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

class InventorySlotDisplayTest {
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
        // Both native parent arrangements: furnace has no book child, crafting has the
        // non-hoverable book child. Execute the same production ownership query as the host.
        for (children in listOf(emptyList(), listOf(book))) {
            assertFalse(plan.ownsPointer(x, y, nativeRegions.values) { children.any { it.isMouseOver(x, y) } },
                "decorative-only overlap must not consume the recipe tab's press")
        }
        val paddingX = 210.25
        assertFalse(tab.isMouseOver(paddingX, y), "the known paint reservation includes non-clickable tab padding")
        assertFalse(plan.ownsPointer(paddingX, y, nativeRegions.values) { false })
        assertTrue(plan.containsSurface(paddingX, y), "yielding a padded native region must still prevent outside-drop")

        tab.visible = false
        val hiddenTab = sharedOverlayProtectedRegions(body, bookBounds, listOf(null))
        session.setProtectedRegions(hiddenTab.values.toList())
        assertFalse(tab.isMouseOver(x, y))
        assertTrue(ModuleDrawingPlan.create(session.visibleModuleViews).ownsPointer(x, y, hiddenTab.values) { false })

        tab.visible = true
        tab.setPosition(301, 220)
        val moved = sharedOverlayProtectedRegions(body.translated(90.0, 0.0), bookBounds.translated(90.0, 0.0),
            listOf(tabBounds.translated(90.0, 0.0)))
        session.setProtectedRegions(moved.values.toList())
        assertFalse(tab.isMouseOver(x, y))
        assertTrue(ModuleDrawingPlan.create(session.visibleModuleViews).ownsPointer(x, y, moved.values) { false },
            "native geometry changes cannot leave the previous tab target behind")

        val closedBook = sharedOverlayProtectedRegions(UiRect(312.0, 217.0, 176.0, 166.0), null, listOf(tabBounds))
        session.setProtectedRegions(closedBook.values.toList())
        assertEquals(setOf("body"), closedBook.keys, "hidden book ignores even stale tab snapshots")
        assertTrue(ModuleDrawingPlan.create(session.visibleModuleViews).ownsPointer(x, y, closedBook.values) { false })
    }

    @Test
    fun `deleted protection does not erase native book targets while actual module footprints and slots remain exclusive`(@TempDir root: Path) {
        val body = UiRect(309.0, 97.0, 176.0, 166.0)
        val book = UiRect(160.0, 97.0, 147.0, 166.0)
        val nativeRegions = sharedOverlayProtectedRegions(body, book, listOf(UiRect(128.0, 98.0, 37.0, 31.0)))
        val protection = ScreenProtectionStore(root).open(LayoutScope.multiplayer("issue18-priority.example"),
            ScreenProtectionKey("net.minecraft.client.gui.screens.inventory.CraftingScreen", "net.minecraft.world.inventory.CraftingMenu"))
        protection.updateGeometry(body, nativeRegions)
        assertTrue(protection.remove("recipe_book"))
        assertTrue(protection.remove("recipe_tabs:0"))
        assertEquals(listOf(body), protection.effectiveRegions)
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY, availableTypes = listOf(ModuleType.CARRIED_SHULKER))
            .also { it.resize(640, 360); it.setProtectedRegions(protection.effectiveRegions) }
        val module = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.setMode(LayoutMode.EDIT)
        placeVariantTestModule(session, module.instanceId, 104.0, 99.0)
        session.setMode(LayoutMode.USE)
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
        val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(module.instanceId to 46))
        val filter = StateSwitchingButton(270, 109, 26, 16, false)
        assertTrue(filter.isMouseOver(271.0, 115.0), "real native filter-button geometry from RecipeBookComponent.initVisuals")
        assertTrue(plan.containsSurface(271.0, 115.0))
        assertFalse(plan.ownsPointer(271.0, 115.0, nativeRegions.values) { false },
            "the internal book target is not a direct Screen child and survives edited protection")
        assertTrue(display.visibleSlotIndices.none { display.hits(it, 271.0, 115.0) })
        assertTrue(plan.ownsPointer(200.0, 115.0, nativeRegions.values) { error("a footprint never queries targets underneath it") })
        assertEquals(1, display.visibleSlotIndices.count { display.hits(it, 200.0, 115.0) })

        val nativeWidget = StateSwitchingButton(95, 110, 10, 10, false)
        assertFalse(plan.ownsPointer(100.0, 115.0, nativeRegions.values) { nativeWidget.isMouseOver(100.0, 115.0) },
            "real original child widgets outside known book regions keep priority too")
        nativeWidget.visible = false
        assertTrue(plan.ownsPointer(100.0, 115.0, nativeRegions.values) { nativeWidget.isMouseOver(100.0, 115.0) })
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
            assertFalse(plan.ownsPointer(book.right - 0.01, y, regions.values) { false })
            assertTrue(plan.ownsPointer(book.right, y, regions.values) { false }, "book right is half-open, not a merged body reservation")
            assertTrue(plan.ownsPointer(body.left - 0.01, y, regions.values) { false }, "the native gap stays free")
            assertFalse(plan.ownsPointer(body.left, y, regions.values) { false })
            assertTrue(plan.ownsPointer(book.right - 0.01, book.top - 0.01, regions.values) { false })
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
        assertFalse(plan.ownsPointer(150.0, 218.5, regions.values) { false })
        assertFalse(plan.ownsPointer(90.0, 218.5, regions.values) { false })
        assertTrue(plan.ownsPointer(50.0, 218.5, regions.values) { false })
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
                assertEquals(listOf(module.instanceId), session.collapsedCarriedContainerIds)
            } else assertTrue(session.endCarriedContainer(module.instanceId))
            val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(module.instanceId to 46))
            assertTrue(points.none { (x, y) -> frame().containsSurface(x, y) }, "old coordinates cannot keep intercepting invisible modules")
            assertTrue(display.visibleSlotIndices.isEmpty())
            if (collapse) {
                assertTrue(session.endCarriedContainer(module.instanceId)) // Existing host withdrawal, not authorization restoration.
                session.setProtectedRegions(emptyList())
                assertTrue(points.none { (x, y) -> frame().containsSurface(x, y) })
            }
        }
    }

    @Test
    fun `both native floating item sites have exactly one cursor or snapback redirect at pinned ordinals`() {
        val target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V"
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("$name.class")).use { ClassReader(it).accept(node, 0) }
        }
        val native = readClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen")
        val render = native.methods.single { it.name == "render" && it.desc == "(Lnet/minecraft/client/gui/GuiGraphics;IIF)V" }
        assertEquals(2, render.instructions.filterIsInstance<MethodInsnNode>().count {
            "L${it.owner};${it.name}${it.desc}" == target
        })
        val mixin = readClass("com/nullsora/latticeui/mixin/InventorySlotDisplayMixin")
        val redirects = mixin.methods.flatMap { it.visibleAnnotations.orEmpty() }
            .filter { it.desc == "Lorg/spongepowered/asm/mixin/injection/Redirect;" }
            .map { it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
            .filter { settings ->
                val at = settings["at"] as AnnotationNode
                at.values.chunked(2).any { it[0] == "target" && it[1] == target }
            }
        assertEquals(2, redirects.size)
        assertEquals(setOf(0, 1), redirects.map { settings ->
            assertEquals(listOf("render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V"), settings["method"])
            assertEquals(1, settings["require"])
            assertEquals(1, settings["allow"])
            val at = (settings["at"] as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
            assertEquals("INVOKE", at["value"])
            at["ordinal"] as Int
        }.toSet())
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
    fun `all direct source modules map explicit high addresses independently of order and collapse only for real viewport space`() {
        val session = LayoutSession().also { it.resize(2401, 1801) }
        val views = (0..35).map { index ->
            val type = if (index == 35) ModuleType.CARRIED_ENDER else ModuleType.CARRIED_SHULKER
            val placement = session.planCarriedContainerOpen(index % 2 == 0, type)
            assertTrue(placement != null, "sufficient geometry must allow source module $index")
            session.activateCarriedContainer(placement!!)!!
        }
        // Reverse bank assignments as well as view iteration: neither can infer a source.
        val firstSlots = views.mapIndexed { index, view -> view.instanceId to 46 + (35 - index) * 27 }.toMap()
        val display = InventorySlotDisplay(session.visibleModuleViews, firstSlots)
        val reversed = InventorySlotDisplay(session.visibleModuleViews.reversed(), firstSlots)
        assertEquals((0..1017).toSet(), display.visibleSlotIndices)
        for (index in 0..1017) assertEquals(display.rect(index), reversed.rect(index))
        for ((index, view) in views.withIndex()) {
            val bounds = view.displayBounds!!
            val titleHeight = if (index % 2 == 0) 9 else 0
            val firstSlot = firstSlots.getValue(view.instanceId)
            for (cell in 0 until 27) {
                val rect = UiRect(bounds.left + cell % 9 * 18 + 1, bounds.top + titleHeight + cell / 9 * 18 + 1, 16.0, 16.0)
                assertEquals(rect, display.rect(firstSlot + cell))
                assertTrue(display.hits(firstSlot + cell, rect.left + 7, rect.top + 7))
                assertEquals(1, (46..1017).count { display.hits(it, rect.left + 7, rect.top + 7) })
            }
            if (titleHeight != 0) assertFalse((46..1017).any { display.hits(it, bounds.left + 3, bounds.top + 3) })
        }
        val high = views.first().displayBounds!!
        assertEquals(UiRect(high.left + 1, high.top + 10, 16.0, 16.0), display.rect(991))
        assertEquals(UiRect(high.left + 145, high.top + 46, 16.0, 16.0), display.rect(1017))
        assertNull(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)) // still a singleton
        val ended = views[17]
        assertTrue(session.endCarriedContainer(ended.instanceId))
        val afterClose = InventorySlotDisplay(session.visibleModuleViews, firstSlots - ended.instanceId)
        for (index in 46..1017) {
            if (index in firstSlots.getValue(ended.instanceId) until firstSlots.getValue(ended.instanceId) + 27) assertNull(afterClose.rect(index))
            else assertEquals(display.rect(index), afterClose.rect(index))
        }
        val persistedGeometry = session.moduleViews.filter { it.type.isCarried }.map { Triple(it.instanceId, it.anchor, it.gridOffset) }
        session.resize(100, 100)
        assertEquals(views.filter { it.instanceId != ended.instanceId }.map { it.instanceId }.toSet(), session.collapsedCarriedContainerIds.toSet())
        assertEquals(persistedGeometry, session.moduleViews.filter { it.type.isCarried }.map { Triple(it.instanceId, it.anchor, it.gridOffset) })
        assertNull(session.planCarriedContainerOpen(true)) // no_room, not a quantity cap
        assertTrue(InventorySlotDisplay(session.visibleModuleViews, firstSlots).visibleSlotIndices.none { it >= 46 })
        // Use the existing Screen-facing collapse result to end invisible accesses.
        for (id in session.collapsedCarriedContainerIds.toList()) assertTrue(session.endCarriedContainer(id))
        assertTrue(session.moduleViews.none { it.type.isCarried })
        session.resize(2401, 1801)
        assertTrue(session.planCarriedContainerOpen(true) != null)
        assertTrue(session.moduleViews.none { it.type.isCarried }) // geometry restoration is not authorization restoration
    }

    @Test
    fun `two shulkers and ender retain explicit twenty seven slot bindings through reorder drag variant and selected close`() {
        val session = LayoutSession().also { it.resize(1201, 901) }
        val a = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val b = session.activateCarriedContainer(session.planCarriedContainerOpen(false)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        // Deliberately not instance creation order: bank assignment is independent of geometry.
        val firstSlots = mapOf(a.instanceId to 100, b.instanceId to 46, ender.instanceId to 73)
        val before = InventorySlotDisplay(session.visibleModuleViews, firstSlots)
        val reversed = InventorySlotDisplay(session.visibleModuleViews.reversed(), firstSlots)
        assertEquals(127, before.visibleSlotIndices.size)
        for (index in 0 until 127) assertEquals(before.rect(index), reversed.rect(index))
        for ((view, firstSlot, titleHeight) in listOf(Triple(a, 100, 9), Triple(b, 46, 0), Triple(ender, 73, 9))) {
            val bounds = view.displayBounds!!
            for (index in 0 until 27) {
                val rect = UiRect(bounds.left + index % 9 * 18 + 1, bounds.top + titleHeight + index / 9 * 18 + 1, 16.0, 16.0)
                assertEquals(rect, before.rect(firstSlot + index))
                assertTrue(before.hits(firstSlot + index, rect.left + 7, rect.top + 7))
                assertEquals(1, (46..126).count { before.hits(it, rect.left + 7, rect.top + 7) })
            }
            if (titleHeight != 0) assertFalse((46..126).any { before.hits(it, bounds.left + 3, bounds.top + 3) })
        }
        assertTrue((46..126).all { InventorySlotDisplay(session.visibleModuleViews).rect(it) == null },
            "a layout view without an access binding cannot invent an interactive inventory")
        session.setMode(LayoutMode.EDIT)
        val from = a.displayBounds!!
        assertTrue(session.mouseClicked(from.left + 3, from.top + 3, 0))
        assertTrue(session.mouseReleased(21.5, 21.5, 0))
        assertTrue(session.setVariant(a.instanceId, "untitled"))
        val movedA = session.moduleViews.single { it.instanceId == a.instanceId }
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
    fun `authorized carried variants map all 27 independent logical addresses without including the title`() {
        for (type in listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)) {
            for ((titled, top) in listOf(true to 9, false to 0)) {
                val session = LayoutSession().also { it.resize(801, 601) }
                val placement = session.planCarriedContainerOpen(titled, type)!!
                val view = session.activateCarriedContainer(placement)!!
                val bounds = view.displayBounds!!
                val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(view.instanceId to 46))
                assertEquals(if (titled) 63 else 54, view.size.height)
                for (i in 0 until 27) {
                    val expected = UiRect(bounds.left + i % 9 * 18 + 1, bounds.top + top + i / 9 * 18 + 1, 16.0, 16.0)
                    assertEquals(expected, display.rect(46 + i))
                    assertTrue(display.hits(46 + i, expected.left - 1, expected.top - 1))
                    val cell = UiRect(expected.left - 1, expected.top - 1, 18.0, 18.0)
                    assertEquals(1, ModuleDrawingPlan.create(session.visibleModuleViews).slots.count { it.rect == cell })
                }
                if (titled) assertFalse((46..72).any { display.hits(it, bounds.left + 3, bounds.top + 3) })
                assertFalse(display.hits(72, bounds.right, bounds.bottom))
            }
        }
    }
    @Test
    fun `all variant slot textures coincide with fractional native item display rectangles`() {
        val session = LayoutSession().also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val equipmentId = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }.instanceId
        val craftingId = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.instanceId
        // Default horizontal armor / vertical crafting footprints overlap the main inventory.
        // Keep the full sibling scene and the 3x2 variant matrix, but explicitly make room first.
        placeVariantTestModule(session, equipmentId, 112.5, 111.5)
        placeVariantTestModule(session, craftingId, 625.5, 111.5)
        for (armor in listOf("vertical", "horizontal", "square")) {
            if (armor != "vertical") setVariantWithoutMovingSiblings(session, equipmentId, armor)
            for (craft in listOf("horizontal", "vertical")) {
                if (session.moduleViews.single { it.instanceId == craftingId }.variantId != craft) {
                    setVariantWithoutMovingSiblings(session, craftingId, craft)
                }
                val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
                val display = InventorySlotDisplay(session.visibleModuleViews)
                val equipment = session.visibleModuleViews.single { it.instanceId == equipmentId }.displayBounds!!
                val crafting = session.visibleModuleViews.single { it.instanceId == craftingId }.displayBounds!!
                for ((bounds, indices) in listOf(equipment to (5..8), crafting to (0..4))) {
                    for (index in indices) {
                        val item = display.rect(index)!!
                        val cell = UiRect(item.left - 1, item.top - 1, 18.0, 18.0)
                        assertEquals(0.5, cell.left % 1.0)
                        assertEquals(0.5, cell.top % 1.0)
                        assertTrue(bounds.contains(cell.left, cell.top))
                        assertEquals(1, plan.slots.count { it.rect == cell && it.u == 27 }, "$armor/$craft slot $index")
                        assertTrue(display.hits(index, cell.left, cell.top))
                    }
                }
                val arrow = plan.arrows.single().rect
                assertTrue((0..4).none { display.hits(it, arrow.left + 9, arrow.top + 9) })
            }
        }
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
        assertTrue(session.hideModule(crafting.instanceId))
        assertTrue((0..4).all { InventorySlotDisplay(session.visibleModuleViews).rect(it) == null })
        assertTrue(session.restoreModule(crafting.instanceId))
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 10, bounds.top + 1, 0))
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
            val slots = listOf(geometry.second, 0 to 0, 18 to 0, 0 to 18, 18 to 18)
            assertEquals(slots, view.type.variants.single { it.stableId == id }
                .slotOffsets.map { it.x to it.y })
            slots.forEachIndexed { index, (x, y) ->
                assertEquals(UiRect(origin.left + x + 1, origin.top + y + 1, 16.0, 16.0), display.rect(index))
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
    fun `center anchored armor and offhand slot hits share main grid phase at odd viewport widths`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val display = InventorySlotDisplay(session.visibleModuleViews)
        val main = display.rect(9)!!
        assertEquals(UiRect(320.5, 274.5, 16.0, 16.0), main)
        assertEquals(UiRect(275.5, 265.5, 16.0, 16.0), display.rect(5))
        assertEquals(UiRect(275.5, 319.5, 16.0, 16.0), display.rect(8))
        assertEquals(UiRect(284.5, 355.5, 16.0, 16.0), display.rect(45))
        for (slot in listOf(5, 6, 7, 8, 45)) {
            assertEquals(0.0, kotlin.math.abs((display.rect(slot)!!.left - main.left) % 9.0), "menu slot $slot x phase")
        }
    }

    @Test
    fun `native slot cells fill the entire equipment and offhand footprints`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val offhand = session.moduleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }
        assertEquals(18, offhand.size.width)
        assertEquals(0.0, InventorySlotGeometry.cell(0, 0).left)
        assertEquals(0.0, offhand.size.width - InventorySlotGeometry.cell(0, 0).right)
        for ((variantId, width) in listOf("vertical" to 18, "horizontal" to 72, "square" to 36)) {
            val variant = equipment.type.variants.single { it.stableId == variantId }
            assertEquals(width, variant.size.width, "$variantId width")
            val cells = (0..3).map { InventorySlotGeometry.equipmentCell(variantId, it) }
            assertEquals(0.0, cells.minOf { it.left }, "$variantId left padding")
            assertEquals(0.0, variant.size.width - cells.maxOf { it.right }, "$variantId right padding")
        }
    }

    @Test
    fun `equipment variant definitions own the ordered four native slot cells`() {
        val expected = mapOf(
            "vertical" to listOf(0 to 0, 0 to 18, 0 to 36, 0 to 54),
            "horizontal" to listOf(0 to 0, 18 to 0, 36 to 0, 54 to 0),
            "square" to listOf(0 to 0, 18 to 0, 0 to 18, 18 to 18),
        )
        for (variant in ModuleType.INVENTORY_EQUIPMENT.variants) {
            val positions = expected.getValue(variant.stableId)
            assertEquals(positions, variant.slotOffsets.map { it.x to it.y })
            positions.forEachIndexed { index, (x, y) ->
                assertEquals(UiRect(x.toDouble(), y.toDouble(), 18.0, 18.0),
                    InventorySlotGeometry.equipmentCell(variant.stableId, index))
            }
        }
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
        assertTrue(session.hideModule(armor.instanceId))
        assertNull(InventorySlotDisplay(session.visibleModuleViews).rect(5))
        assertEquals(display.rect(45), InventorySlotDisplay(session.visibleModuleViews).rect(45))
        assertTrue(session.hideModule(session.moduleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }.instanceId))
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
        val main = session.moduleViews.first().displayBounds!!
        assertTrue(session.mouseClicked(main.left + 1, main.top + 1, 0))
        assertTrue(session.mouseReleased(main.left + 10, main.top + 1, 0))
        val moved = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(329.5, 274.5, 16.0, 16.0), moved.rect(9))
        assertEquals(display.rect(36), moved.rect(36))
    }

    @Test
    fun `hiding a module removes direct targets but retains the other module's half pixel hit bounds`() {
        val session = inventorySession()
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first().instanceId))
        val display = InventorySlotDisplay(session.visibleModuleViews)
        assertNull(display.rect(9))
        assertNull(display.rect(35))
        assertTrue(display.hits(36, 319.6, 345.6)) // Vanilla's one-pixel hit padding reaches the visible cell edge.
        assertFalse(display.hits(36, 319.49, 345.6))
        assertFalse(display.hits(36, 337.5, 346.5))
        assertFalse(display.hits(9, 320.5, 274.5))
    }
}

/** Real edit-session fixture placement, retaining every registered sibling and half-pixel phase.
 * The default CENTER anchors keep the same top-left for all these named arrangements. */
internal fun placeVariantTestModule(session: LayoutSession, id: String, left: Double, top: Double) {
    val target = session.visibleModuleViews.single { it.instanceId == id }
    val siblings = session.moduleViews.filter { it.instanceId != id }
    val from = requireNotNull(target.displayBounds)
    assertEquals(LayoutMode.EDIT, session.mode)
    assertEquals(com.nullsora.latticeui.layout.LayoutAnchor.CENTER, target.anchor)
    val allVariantSpace = UiRect(left, top, target.type.variants.maxOf { it.size.width }.toDouble(),
        target.type.variants.maxOf { it.size.height }.toDouble())
    assertTrue(siblings.none { it.displayBounds?.intersects(allVariantSpace) == true },
        "all variants of ${target.type} need the explicit clear fixture space $allVariantSpace")
    assertTrue(session.mouseClicked(from.left + 3, from.top + 3, 0))
    assertTrue(session.mouseDragged(left + 3, top + 3, 0))
    assertTrue(session.mouseReleased(left + 3, top + 3, 0))
    val placed = session.visibleModuleViews.single { it.instanceId == id }
    assertEquals(UiRect(left, top, from.width, from.height), placed.displayBounds)
    assertFalse(placed.isTemporarilyCollapsed)
    assertEquals(siblings, session.moduleViews.filter { it.instanceId != id }, "fixture drag must not relocate a sibling")
}

internal fun setVariantWithoutMovingSiblings(session: LayoutSession, id: String, variant: String) {
    val siblings = session.moduleViews.filter { it.instanceId != id }
    val before = requireNotNull(session.visibleModuleViews.single { it.instanceId == id }.displayBounds)
    assertTrue(session.setVariant(id, variant), "$variant must fit in the explicitly cleared fixture space")
    val selected = session.visibleModuleViews.single { it.instanceId == id }
    assertEquals(variant, selected.variantId)
    assertEquals(before.left to before.top, requireNotNull(selected.displayBounds).let { it.left to it.top },
        "variant selection must remain in place")
    assertEquals(siblings, session.moduleViews.filter { it.instanceId != id }, "variant selection must not relocate a sibling")
}
