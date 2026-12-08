package com.nullsora.latticeui.layout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.api.LayoutKind

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class InventoryLayoutTest {
    @TempDir lateinit var directory: Path

    // The known seven base modules, independent of newly registered activity types.
    private val defaultBackpackTypes = listOf(
        ModuleType.INVENTORY_MAIN,
        ModuleType.INVENTORY_HOTBAR,
        ModuleType.INVENTORY_CONTROLS,
        ModuleType.INVENTORY_EQUIPMENT,
        ModuleType.INVENTORY_OFFHAND,
        ModuleType.PLAYER_PREVIEW,
        ModuleType.INVENTORY_CRAFTING,
    )

    @Test
    fun `crafting is a variant singleton with a nonoverlapping default and survives hide restore and move`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        assertTrue(crafting.type.singleton)
        assertEquals("horizontal", crafting.variantId)
        assertEquals(ModuleSize(72, 36), crafting.size)
        assertEquals(ModuleSize(72, 36), crafting.type.defaultVariant.minSize)
        assertEquals(ModuleSize(72, 36), crafting.type.defaultVariant.maxSize)
        assertEquals(UiRect(400.0, 219.0, 72.0, 36.0), crafting.displayBounds)
        assertTrue(session.visibleModuleViews.filter { it != crafting }.none { it.displayBounds!!.intersects(crafting.displayBounds!!) })
        session.resize(320, 240)
        assertEquals(UiRect(160.0, 39.0, 72.0, 36.0), session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.displayBounds)
        assertEquals(7, session.visibleModuleViews.size, "all defaults fit a 320 by 240 GUI viewport")
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        assertNull(session.addModule(ModuleType.INVENTORY_CRAFTING))
        assertTrue(session.hideModule(crafting.instanceId))
        assertFalse(session.canAdd(ModuleType.INVENTORY_CRAFTING))
        assertTrue(session.restoreModule(crafting.instanceId))
        assertTrue(session.mouseClicked(crafting.displayBounds!!.left + 1, crafting.displayBounds.top + 1, 0))
        assertTrue(session.mouseReleased(crafting.displayBounds.left + 10, crafting.displayBounds.top + 1, 0))
        assertEquals(crafting.displayBounds.translated(9.0, 0.0), session.moduleViews.single { it.instanceId == crafting.instanceId }.displayBounds)
    }

    @Test
    fun `crafting variant rejects sibling conflict in place and succeeds after an explicit move`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        assertFalse(session.setVariant(crafting.instanceId, "vertical"))
        session.setMode(LayoutMode.EDIT)
        assertFalse(session.resizeModule(crafting.instanceId, 36, 72))
        assertFalse(session.setVariant(crafting.instanceId, "missing"))
        val otherBounds = session.moduleViews.filter { it.instanceId != crafting.instanceId }
            .associate { it.instanceId to it.displayBounds }
        val before = session.moduleViews
        val revision = session.layoutRevision
        assertFalse(session.setVariant(crafting.instanceId, "vertical"))
        assertEquals(before, session.moduleViews)
        assertEquals(revision, session.layoutRevision)
        val bounds = crafting.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 1, bounds.top - 35, 0))
        val moved = session.moduleViews.single { it.instanceId == crafting.instanceId }
        assertTrue(session.setVariant(crafting.instanceId, "vertical"))
        val vertical = session.moduleViews.single { it.instanceId == crafting.instanceId }
        assertEquals(ModuleSize(36, 72), vertical.size)
        assertEquals(moved.gridOffset, vertical.gridOffset)
        assertEquals(moved.anchor, vertical.anchor)
        assertTrue(vertical.isVisible)
        assertTrue(otherBounds.values.filterNotNull().none { it.intersects(vertical.displayBounds!!) })
        assertEquals(otherBounds, session.moduleViews.filter { it.instanceId != crafting.instanceId }
            .associate { it.instanceId to it.displayBounds })
        assertFalse(session.setVariant(crafting.instanceId, "vertical"))
        assertTrue(session.hideModule(crafting.instanceId))
        assertEquals("vertical", session.moduleViews.single { it.instanceId == crafting.instanceId }.variantId)
        assertTrue(session.restoreModule(crafting.instanceId))
        assertTrue(session.removeModule(crafting.instanceId))
        assertEquals("horizontal", session.addModule(ModuleType.INVENTORY_CRAFTING)?.variantId)

        val compact = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING))
            .also { it.resize(72, 36); it.setMode(LayoutMode.EDIT) }
        val compactBefore = compact.moduleViews.single()
        assertFalse(compact.setVariant(compactBefore.instanceId, "vertical"))
        assertEquals(compactBefore, compact.moduleViews.single())
    }

    private val inventoryTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR)

    @Test
    fun `player preview edges share the vertical nine pixel grid phase with slot modules`() {
        for ((width, height) in listOf(800 to 600, 801 to 601)) {
            val session = LayoutSession().also { it.resize(width, height) }
            val mainTop = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_MAIN }.displayBounds!!.top
            val equipmentTop = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }.displayBounds!!.top
            val preview = session.visibleModuleViews.single { it.type == ModuleType.PLAYER_PREVIEW }.displayBounds!!
            assertEquals(ModuleSize(54, 72), ModuleType.PLAYER_PREVIEW.defaultSize)
            assertEquals(equipmentTop, preview.top, "preview top must meet the equipment row for $width x $height")
            assertEquals(0.0, kotlin.math.abs((preview.top - mainTop) % GRID_SIZE))
            assertEquals(0.0, kotlin.math.abs((preview.bottom - mainTop) % GRID_SIZE))
            assertEquals(if (height % 2 == 0) 0.0 else 0.5, preview.top % 1.0)
        }
    }

    @Test
    fun `inventory slot modules occupy exactly their visible eighteen pixel cells`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val expected = mapOf(
            ModuleType.INVENTORY_MAIN to UiRect(319.0, 273.0, 162.0, 54.0),
            ModuleType.INVENTORY_HOTBAR to UiRect(319.0, 345.0, 162.0, 18.0),
            ModuleType.INVENTORY_EQUIPMENT to UiRect(274.0, 264.0, 18.0, 72.0),
            ModuleType.INVENTORY_OFFHAND to UiRect(283.0, 354.0, 18.0, 18.0),
            ModuleType.PLAYER_PREVIEW to UiRect(499.0, 264.0, 54.0, 72.0),
        )
        expected.forEach { (type, bounds) ->
            val module = session.visibleModuleViews.single { it.type == type }
            assertEquals(bounds, module.displayBounds, "$type visible footprint")
            assertEquals(0.0, kotlin.math.abs((bounds.left - expected.getValue(ModuleType.INVENTORY_MAIN).left) % GRID_SIZE))
        }
        val visible = session.visibleModuleViews.mapNotNull { it.displayBounds }
        visible.forEachIndexed { index, bounds ->
            assertTrue(visible.drop(index + 1).none(bounds::intersects), "default modules must not overlap")
        }
        assertEquals(mapOf("vertical" to ModuleSize(18, 72), "horizontal" to ModuleSize(72, 18),
            "square" to ModuleSize(36, 36)), ModuleType.INVENTORY_EQUIPMENT.variants.associate { it.stableId to it.size })
    }

    @Test
    fun `slot modules and preview use center aligned nine pixel footprint widths`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val modules = session.moduleViews.associateBy { it.type }
        val expectedSizes = mapOf(
            ModuleType.INVENTORY_MAIN to ModuleSize(162, 54),
            ModuleType.INVENTORY_HOTBAR to ModuleSize(162, 18),
            ModuleType.INVENTORY_EQUIPMENT to ModuleSize(18, 72),
            ModuleType.INVENTORY_OFFHAND to ModuleSize(18, 18),
            ModuleType.PLAYER_PREVIEW to ModuleSize(54, 72),
        )
        for ((type, size) in expectedSizes) {
            val view = modules.getValue(type)
            assertEquals(LayoutAnchor.CENTER, view.anchor)
            assertEquals(size, view.size, "$type footprint")
            assertEquals(0.0, kotlin.math.abs((view.displayBounds!!.left - modules.getValue(ModuleType.INVENTORY_MAIN).displayBounds!!.left) % GRID_SIZE),
                "$type must stay in the main inventory's 9px x phase")
        }
        assertEquals(UiRect(274.0, 264.0, 18.0, 72.0), modules.getValue(ModuleType.INVENTORY_EQUIPMENT).displayBounds)
        assertEquals(UiRect(283.0, 354.0, 18.0, 18.0), modules.getValue(ModuleType.INVENTORY_OFFHAND).displayBounds)
        assertEquals(UiRect(499.0, 264.0, 54.0, 72.0), modules.getValue(ModuleType.PLAYER_PREVIEW).displayBounds)
    }

    @Test
    fun `every equipment variant footprint retains grid phase when selected`() {
        val expected = mapOf("vertical" to ModuleSize(18, 72), "horizontal" to ModuleSize(72, 18),
            "square" to ModuleSize(36, 36))
        val equipmentType = ModuleType.INVENTORY_EQUIPMENT
        for (variant in equipmentType.variants) {
            assertEquals(expected.getValue(variant.stableId), variant.size, "${variant.stableId} footprint")
        }
        val session = LayoutSession().also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val equipmentId = session.moduleViews.single { it.type == equipmentType }.instanceId
        val bounds = session.moduleViews.single { it.instanceId == equipmentId }.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left - 71, bounds.top + 1, 0))
        val mainLeft = session.moduleViews.single { it.type == ModuleType.INVENTORY_MAIN }.displayBounds!!.left
        for ((id, size) in expected) {
            if (id != "vertical") assertTrue(session.setVariant(equipmentId, id))
            val view = session.moduleViews.single { it.instanceId == equipmentId }
            assertEquals(size, view.size, "$id session footprint")
            assertTrue(view.isVisible && view.displayBounds != null)
            assertEquals(0.0, kotlin.math.abs((view.displayBounds!!.left - mainLeft) % GRID_SIZE), "$id x phase")
        }
    }

    @Test
    fun `slot-only equipment still exposes a visible invalid drag preview in edit mode`() {
        val session = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val main = session.moduleViews.single { it.type == ModuleType.INVENTORY_MAIN }
        val origin = equipment.displayBounds!!
        assertTrue(session.mouseClicked(origin.left + 1, origin.top + 1, 0))
        assertTrue(session.mouseDragged(main.displayBounds!!.left + 10, origin.top + 1, 0))
        val preview = session.visibleModuleViews.single { it.instanceId == equipment.instanceId }
        assertTrue(preview.isDragging)
        assertFalse(preview.isDragPreviewValid)
        assertTrue(preview.displayBounds!!.intersects(main.displayBounds))
        assertTrue(session.mouseReleased(main.displayBounds.left + 10, origin.top + 1, 0))
        val restored = session.moduleViews.single { it.instanceId == equipment.instanceId }
        assertEquals(origin, restored.displayBounds)
        assertEquals(equipment.gridOffset, restored.gridOffset)
    }

    @Test
    fun `shared overlay cannot offer or instantiate any backpack base module`() {
        val shared = LayoutSession(LayoutKind.SHARED_OVERLAY, ModuleType.entries).also { it.resize(800, 600) }
        shared.setMode(LayoutMode.EDIT)
        assertTrue(shared.moduleTypes.isEmpty())
        for (type in ModuleType.entries) {
            assertFalse(shared.canAdd(type))
            assertNull(shared.addModule(type))
        }
        assertEquals(listOf(ModuleType.INVENTORY_CONTROLS), shared.moduleViews.map { it.type })
        val records = LayoutSession().savedModules()
        shared.loadSaved(records)
        assertEquals(listOf(ModuleType.INVENTORY_CONTROLS), shared.moduleViews.map { it.type })
        assertEquals(records, shared.savedModules()) // Dormant local records must not become inventory slots.
        assertEquals(defaultBackpackTypes,
            LayoutSession(LayoutKind.BACKPACK).moduleViews.map { it.type }.sortedBy { ModuleType.entries.indexOf(it) })
    }

    @Test
    fun `backpack defaults include independently positioned equipment offhand and player preview`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val expected = mapOf(
            ModuleType.INVENTORY_EQUIPMENT to UiRect(274.0, 264.0, 18.0, 72.0),
            ModuleType.INVENTORY_OFFHAND to UiRect(283.0, 354.0, 18.0, 18.0),
            ModuleType.PLAYER_PREVIEW to UiRect(499.0, 264.0, 54.0, 72.0),
        )
        expected.forEach { (type, bounds) ->
            val view = session.moduleViews.single { it.type == type }
            assertTrue(type.singleton)
            assertEquals(bounds, view.displayBounds)
            assertTrue(view.isVisible)
        }
        assertEquals(7, session.visibleModuleViews.size)
        assertEquals(expected.keys, session.moduleTypes.filter { it in expected }.toSet())
    }

    @Test
    fun `equipment arrangement changes reject arbitrary sizes and survive persistence`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("equipment-variant"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        assertFalse(session.setVariant(equipment.instanceId, "horizontal")) // Use mode cannot edit.
        session.setMode(LayoutMode.EDIT)
        assertEquals("vertical", equipment.variantId)
        assertFalse(session.setVariant(equipment.instanceId, "missing"))
        val bounds = equipment.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left - 71, bounds.top + 1, 0))
        val beforeRevision = session.layoutRevision
        assertFalse(session.resizeModule(equipment.instanceId, 80, 26)) // Legacy footprint cannot bypass explicit variant selection.
        assertTrue(session.setVariant(equipment.instanceId, "horizontal"))
        assertEquals(beforeRevision + 1, session.layoutRevision)
        assertFalse(session.setVariant(equipment.instanceId, "horizontal"))
        assertEquals(ModuleSize(72, 18), session.moduleViews.single { it.instanceId == equipment.instanceId }.size)
        assertEquals("horizontal", session.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        assertTrue(store.saveIfChanged(session))
        val reopened = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(ModuleSize(72, 18), reopened.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }.size)
        assertEquals("horizontal", reopened.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }.variantId)
        reopened.setMode(LayoutMode.EDIT)
        assertTrue(reopened.setVariant(equipment.instanceId, "square"))
        assertTrue(reopened.hideModule(equipment.instanceId))
        assertEquals("square", reopened.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        assertTrue(reopened.restoreModule(equipment.instanceId))
        assertEquals("square", reopened.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        assertTrue(reopened.setVariant(equipment.instanceId, "vertical"))
        assertFalse(reopened.setVariant(reopened.moduleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }.instanceId, "vertical"))
        assertTrue(reopened.removeModule(equipment.instanceId))
        assertEquals("vertical", reopened.addModule(ModuleType.INVENTORY_EQUIPMENT)?.variantId)
        assertTrue(reopened.resetToDefaultLayout())
        assertEquals("vertical", reopened.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }.variantId)
    }

    @Test
    fun `equipment variant conflict preserves every module and legal switch keeps the explicitly moved position`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        session.setMode(LayoutMode.EDIT)
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val startingBounds = equipment.displayBounds!!
        assertTrue(session.mouseClicked(startingBounds.left + 1, startingBounds.top + 1, 0))
        assertTrue(session.mouseReleased(startingBounds.left + 10, startingBounds.top + 1, 0))
        val shifted = session.moduleViews.single { it.instanceId == equipment.instanceId }
        val others = session.moduleViews.filter { it.instanceId != equipment.instanceId }
            .associate { it.instanceId to it.displayBounds }
        val before = session.moduleViews
        val revision = session.layoutRevision
        assertFalse(session.setVariant(equipment.instanceId, "horizontal"))
        assertEquals(before, session.moduleViews)
        assertEquals(revision, session.layoutRevision)
        val bounds = shifted.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left - 71, bounds.top + 1, 0))
        val moved = session.moduleViews.single { it.instanceId == equipment.instanceId }
        assertTrue(session.setVariant(equipment.instanceId, "horizontal"))
        val changed = session.moduleViews.single { it.instanceId == equipment.instanceId }
        assertTrue(changed.isVisible)
        assertEquals(moved.gridOffset, changed.gridOffset)
        assertEquals(moved.anchor, changed.anchor)
        assertEquals(others, session.moduleViews.filter { it.instanceId != equipment.instanceId }
            .associate { it.instanceId to it.displayBounds })
        assertTrue(others.values.filterNotNull().none { it.intersects(changed.displayBounds!!) })

        val compact = LayoutSession().also { it.resize(70, 70) } // Horizontal 72px cannot fit this viewport.
        compact.setMode(LayoutMode.EDIT)
        val collapsed = compact.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        assertFalse(compact.setVariant(collapsed.instanceId, "horizontal"))
        assertEquals(collapsed.size, compact.moduleViews.single { it.instanceId == collapsed.instanceId }.size)
    }

    @Test
    fun `new modules hide restore and move without changing their neighbors`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        session.setMode(LayoutMode.EDIT)
        val types = listOf(ModuleType.INVENTORY_EQUIPMENT, ModuleType.INVENTORY_OFFHAND, ModuleType.PLAYER_PREVIEW)
        for (type in types) {
            val module = session.moduleViews.single { it.type == type }
            assertFalse(session.canAdd(type))
            assertTrue(session.hideModule(module.instanceId))
            assertFalse(session.canAdd(type))
            assertFalse(session.hasVisibleModuleAt(module.displayBounds!!.left + 1, module.displayBounds.top + 1))
            assertTrue(session.restoreModule(module.instanceId))
            assertEquals(module.displayBounds, session.moduleViews.single { it.type == type }.displayBounds)
        }
        val preview = session.moduleViews.single { it.type == ModuleType.PLAYER_PREVIEW }
        val before = session.moduleViews.filter { it.type != ModuleType.PLAYER_PREVIEW }.associate { it.type to it.displayBounds }
        assertTrue(session.mouseClicked(preview.displayBounds!!.left + 1, preview.displayBounds.top + 1, 0))
        assertTrue(session.mouseReleased(preview.displayBounds.left + 10, preview.displayBounds.top + 1, 0))
        assertEquals(preview.displayBounds.translated(9.0, 0.0), session.moduleViews.single { it.type == ModuleType.PLAYER_PREVIEW }.displayBounds)
        assertEquals(before, session.moduleViews.filter { it.type != ModuleType.PLAYER_PREVIEW }.associate { it.type to it.displayBounds })
    }

    @Test
    fun `inventory definitions are fixed-size singletons and overlay omits unavailable controls`() {
        assertEquals(listOf("inventory_main", "inventory_hotbar"), inventoryTypes.map { it.stableId })
        inventoryTypes.zip(listOf(ModuleSize(162, 54), ModuleSize(162, 18))).forEach { (type, size) ->
            assertTrue(type.singleton)
            assertEquals(size, type.defaultSize)
            assertEquals(size, type.minSize)
            assertEquals(size, type.maxSize)
        }
        assertEquals(defaultBackpackTypes, LayoutSession().moduleViews.map { it.type }.sortedBy { ModuleType.entries.indexOf(it) })
        assertEquals(defaultBackpackTypes,
            LayoutSession(availableTypes = ModuleType.entries).moduleViews.map { it.type }.sortedBy { ModuleType.entries.indexOf(it) })
        assertEquals(emptyList<ModuleView>(), LayoutSession(availableTypes = emptyList()).moduleViews)
        assertEquals(listOf(ModuleType.INVENTORY_MAIN), LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_MAIN)).moduleViews.map { it.type })
        assertTrue(LayoutSession(LayoutKind.SHARED_OVERLAY, inventoryTypes).moduleViews.isEmpty())
    }

    @Test
    fun `inventory backpack defaults to two independent centered modules with half-slot spacing`() {
        val session = inventorySession()
        val (main, hotbar) = session.moduleViews
        assertEquals(inventoryTypes, session.moduleViews.map { it.type })
        assertEquals(GridOffset(-9, -3), main.gridOffset)
        assertEquals(GridOffset(-9, 5), hotbar.gridOffset)
        assertEquals(LayoutAnchor.CENTER, main.anchor)
        assertEquals(LayoutAnchor.CENTER, hotbar.anchor)
        assertEquals(UiRect(319.0, 273.0, 162.0, 54.0), main.displayBounds)
        assertEquals(UiRect(319.0, 345.0, 162.0, 18.0), hotbar.displayBounds)
        assertEquals(5 * GRID_SIZE, hotbar.displayBounds!!.top - 600 / 2.0)
        assertEquals(2, session.visibleModuleViews.size)
        for (view in session.moduleViews) {
            assertFalse(session.mouseClicked(view.displayBounds!!.left + 1, view.displayBounds.top + 1, 0))
        }
    }

    @Test
    fun `inventory modules hide recover and remain unique even while hidden`() {
        val session = inventorySession()
        session.setMode(LayoutMode.EDIT)
        val main = session.moduleViews.first()
        val hotbar = session.moduleViews.last()
        assertFalse(session.canAdd(ModuleType.INVENTORY_MAIN))
        assertNull(session.addModule(ModuleType.INVENTORY_HOTBAR))
        assertTrue(session.hideModule(main.instanceId))
        assertTrue(session.hideModule(hotbar.instanceId))
        assertTrue(session.visibleModuleViews.isEmpty())
        assertFalse(session.canAdd(ModuleType.INVENTORY_MAIN))
        assertNull(session.addModule(ModuleType.INVENTORY_HOTBAR))
        assertTrue(session.recoverModule(main.instanceId))
        assertTrue(session.restoreModule(hotbar.instanceId))
        assertEquals(setOf(main.instanceId, hotbar.instanceId), session.visibleModuleViews.map { it.instanceId }.toSet())
        assertFalse(session.resizeModule(main.instanceId, 198, 62))
        assertFalse(session.resizeModule(hotbar.instanceId, 180, 44))
    }

    @Test
    fun `moving one module leaves the other unchanged and does not introduce inventory state`() {
        val session = inventorySession()
        session.setMode(LayoutMode.EDIT)
        val (main, hotbar) = session.moduleViews
        val bounds = main.displayBounds!!
        val hotbarBounds = hotbar.displayBounds
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 10, bounds.top + 1, 0))
        val moved = session.moduleViews.first()
        assertEquals(GridOffset(-8, -3), moved.gridOffset)
        assertEquals(bounds.translated(GRID_SIZE, 0.0), moved.displayBounds)
        assertEquals(hotbarBounds, session.moduleViews.last().displayBounds)
        session.setMode(LayoutMode.USE)
        assertFalse(session.mouseClicked(moved.displayBounds!!.left + 1, moved.displayBounds.top + 1, 0))
    }

    @Test
    fun `saved inventory positions and hidden state reopen unchanged and reset restores defaults`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("inventory-test"))
        val session = store.open(scope, LayoutKind.BACKPACK, inventoryTypes)
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        val (main, hotbar) = session.moduleViews
        assertTrue(session.hideModule(hotbar.instanceId))
        val bounds = main.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 10, bounds.top + 1, 0))
        assertTrue(store.saveIfChanged(session))

        val reopened = store.open(scope, LayoutKind.BACKPACK, inventoryTypes)
        reopened.resize(800, 600)
        assertEquals(session.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.isVisible) },
            reopened.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.isVisible) })
        assertEquals(listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR), reopened.moduleViews.map { it.type })
        reopened.setMode(LayoutMode.EDIT)
        assertTrue(reopened.resetToDefaultLayout())
        assertEquals(listOf(GridOffset(-9, -3), GridOffset(-9, 5)), reopened.moduleViews.map { it.gridOffset })
        assertEquals(2, reopened.visibleModuleViews.size)
        assertNotEquals(main.instanceId, reopened.moduleViews.first().instanceId)
    }

    @Test
    fun `an intentionally removed hotbar stays removed on reopening`() {
        val scope = LayoutEnvironment.singleplayer(directory.resolve("without-hotbar"))
        val store = LayoutStore(directory)
        val inventory = store.open(scope, LayoutKind.BACKPACK, inventoryTypes)
        inventory.resize(800, 600)
        inventory.setMode(LayoutMode.EDIT)
        assertTrue(inventory.removeModule(inventory.moduleViews.last().instanceId))
        assertTrue(store.saveIfChanged(inventory))

        val reopened = LayoutStore(directory).open(scope, LayoutKind.BACKPACK, inventoryTypes)
        assertEquals(listOf(ModuleType.INVENTORY_MAIN), reopened.moduleViews.map { it.type })
    }

    @Test
    fun `backpack controls remain visible unique and non-removable even after a layout replacement`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val controls = session.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }
        assertEquals(LayoutAnchor.TOP_LEFT, controls.anchor)
        assertEquals(UiRect(9.0, 9.0, 36.0, 36.0), controls.displayBounds)
        assertFalse(ModuleType.INVENTORY_CONTROLS in session.moduleTypes)

        session.setMode(LayoutMode.EDIT)
        assertFalse(session.hideModule(controls.instanceId))
        assertFalse(session.removeModule(controls.instanceId))
        assertNull(session.addModule(ModuleType.INVENTORY_CONTROLS))
        session.loadSaved(emptyList()) // A replacement cannot remove the settings entry point.
        assertEquals(listOf(ModuleType.INVENTORY_CONTROLS), session.moduleViews.map { it.type })
        assertTrue(session.moduleViews.single().isVisible)

        session.loadSaved(listOf(SavedModule(ModuleType.INVENTORY_CONTROLS.stableId,
            "inventory_controls-9", GridOffset(1, 1), LayoutAnchor.TOP_LEFT, ModuleType.INVENTORY_CONTROLS.defaultSize, true,
            variantId = ModuleType.INVENTORY_CONTROLS.defaultVariantId)))
        assertEquals("inventory_controls-9", session.moduleViews.single().instanceId)
        assertTrue(session.moduleViews.single().isVisible)
        assertFalse(session.savedModules().single().hidden)
        session.resetToDefaultLayout()
        assertEquals(1, session.moduleViews.count { it.type == ModuleType.INVENTORY_CONTROLS })
    }

    @Test
    fun `control module can be moved saved and recovered when a smaller window leaves it out of view`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("control-module"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        session.setMode(LayoutMode.EDIT)
        val controls = session.moduleViews.first()
        val bounds = controls.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 361, bounds.top + 1, 0))
        assertEquals(GridOffset(41, 1), session.moduleViews.first().gridOffset)
        assertTrue(store.saveIfChanged(session))
        val reopened = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(session.moduleViews.first().displayBounds, reopened.moduleViews.first().displayBounds)
        reopened.resize(320, 240)
        val recovered = reopened.moduleViews.first()
        assertEquals(ModuleType.INVENTORY_CONTROLS, recovered.type)
        assertTrue(recovered.displayBounds != null)
        assertTrue(recovered.displayBounds!!.right <= 320 && recovered.displayBounds.bottom <= 240)
        assertEquals(1, reopened.moduleViews.count { it.type == ModuleType.INVENTORY_CONTROLS })
        assertTrue(reopened.layoutRevision > 0)
    }

    @Test
    fun `overlay mandatory controls cannot be manually added`() {
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        overlay.setMode(LayoutMode.EDIT)
        assertFalse(ModuleType.INVENTORY_CONTROLS in overlay.moduleTypes)
        assertNull(overlay.addModule(ModuleType.INVENTORY_CONTROLS))
    }

    private fun inventorySession(): LayoutSession = LayoutSession(availableTypes = inventoryTypes).also { it.resize(800, 600) }
}
