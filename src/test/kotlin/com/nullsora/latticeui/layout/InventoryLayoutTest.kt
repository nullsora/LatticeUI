package com.nullsora.latticeui.layout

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

    private val inventoryTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR)

    @Test
    fun `inventory definitions are fixed-size singletons and P1 examples keep their own default`() {
        assertEquals(listOf("inventory_main", "inventory_hotbar"), inventoryTypes.map { it.stableId })
        inventoryTypes.zip(listOf(ModuleSize(180, 76), ModuleSize(180, 40))).forEach { (type, size) ->
            assertTrue(type.singleton)
            assertEquals(size, type.defaultSize)
            assertEquals(size, type.minSize)
            assertEquals(size, type.maxSize)
        }
        assertEquals(listOf(ModuleType.EXAMPLE_COUNTER), LayoutSession().moduleViews.map { it.type })
        assertEquals(listOf(ModuleType.EXAMPLE_COUNTER), LayoutSession(availableTypes = ModuleType.entries).moduleViews.map { it.type })
        assertEquals(emptyList<ModuleView>(), LayoutSession(availableTypes = listOf(ModuleType.EXAMPLE_CARD)).moduleViews)
        assertEquals(listOf(ModuleType.INVENTORY_MAIN), LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_MAIN)).moduleViews.map { it.type })
        assertTrue(LayoutSession(LayoutKind.SHARED_OVERLAY, inventoryTypes).moduleViews.isEmpty())
    }

    @Test
    fun `inventory backpack defaults to two independent centered modules with half-slot spacing`() {
        val session = inventorySession()
        val (main, hotbar) = session.moduleViews
        assertEquals(inventoryTypes, session.moduleViews.map { it.type })
        assertEquals(GridOffset(0, 0), main.gridOffset)
        assertEquals(GridOffset(0, 7), hotbar.gridOffset)
        assertEquals(LayoutAnchor.CENTER, main.anchor)
        assertEquals(LayoutAnchor.CENTER, hotbar.anchor)
        assertEquals(UiRect(310.0, 262.0, 180.0, 76.0), main.displayBounds)
        assertEquals(UiRect(310.0, 343.0, 180.0, 40.0), hotbar.displayBounds)
        assertEquals(7 * GRID_SIZE, hotbar.displayBounds!!.top - (600 - 40) / 2.0)
        assertEquals(2, session.visibleModuleViews.size)
        for (view in session.moduleViews) {
            assertNull(view.actionBounds)
            assertNull(view.counterCount)
            assertFalse(view.isActionPressed)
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
        assertFalse(session.resizeModule(main.instanceId, 198, 76))
        assertFalse(session.resizeModule(hotbar.instanceId, 180, 58))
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
        assertEquals(GridOffset(1, 0), moved.gridOffset)
        assertEquals(bounds.translated(GRID_SIZE, 0.0), moved.displayBounds)
        assertEquals(hotbarBounds, session.moduleViews.last().displayBounds)
        session.setMode(LayoutMode.USE)
        assertFalse(session.mouseClicked(moved.displayBounds!!.left + 1, moved.displayBounds.top + 1, 0))
        assertEquals(listOf(null, null), session.moduleViews.map { it.counterCount })
    }

    @Test
    fun `saved inventory positions and hidden state reopen unchanged and reset restores defaults`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("inventory-test"))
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
        assertEquals(listOf(GridOffset(0, 0), GridOffset(0, 7)), reopened.moduleViews.map { it.gridOffset })
        assertEquals(2, reopened.visibleModuleViews.size)
        assertNotEquals(main.instanceId, reopened.moduleViews.first().instanceId)
    }

    @Test
    fun `an intentionally removed hotbar stays removed on reopening`() {
        val scope = LayoutScope.singleplayer(directory.resolve("without-hotbar"))
        val store = LayoutStore(directory)
        val inventory = store.open(scope, LayoutKind.BACKPACK, inventoryTypes)
        inventory.resize(800, 600)
        inventory.setMode(LayoutMode.EDIT)
        assertTrue(inventory.removeModule(inventory.moduleViews.last().instanceId))
        assertTrue(store.saveIfChanged(inventory))

        val reopened = LayoutStore(directory).open(scope, LayoutKind.BACKPACK, inventoryTypes)
        assertEquals(listOf(ModuleType.INVENTORY_MAIN), reopened.moduleViews.map { it.type })
    }

    private fun inventorySession(): LayoutSession = LayoutSession(availableTypes = inventoryTypes).also { it.resize(800, 600) }
}
