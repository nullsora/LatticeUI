package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InventorySlotDisplayTest {
    private fun inventorySession() = LayoutSession(availableTypes = listOf(
        ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR,
    )).also { it.resize(801, 601) }

    @Test
    fun `the main inventory and hotbar retain real slot indices at fractional screen positions`() {
        val session = inventorySession()
        val display = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(319.5, 274.5, 16.0, 16.0), display.rect(9))
        assertEquals(UiRect(463.5, 310.5, 16.0, 16.0), display.rect(35))
        assertEquals(UiRect(319.5, 346.5, 16.0, 16.0), display.rect(36))
        assertEquals(UiRect(463.5, 346.5, 16.0, 16.0), display.rect(44))
        assertEquals(UiRect(8.0, 4.0, 18.0, 18.0), InventorySlotGeometry.cell(0, 0))
        assertEquals(UiRect(152.0, 40.0, 18.0, 18.0), InventorySlotGeometry.cell(8, 2))
        (0..8).forEach { assertNull(display.rect(it)) }
        assertNull(display.rect(45))

        session.setMode(LayoutMode.EDIT)
        val main = session.moduleViews.first().displayBounds!!
        assertTrue(session.mouseClicked(main.left + 1, main.top + 1, 0))
        assertTrue(session.mouseReleased(main.left + 10, main.top + 1, 0))
        val moved = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(328.5, 274.5, 16.0, 16.0), moved.rect(9))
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
        assertTrue(display.hits(36, 318.6, 345.6)) // Vanilla's one-pixel hit padding.
        assertFalse(display.hits(36, 318.49, 345.6))
        assertFalse(display.hits(36, 336.5, 346.5))
        assertFalse(display.hits(9, 319.5, 274.5))
    }
}
