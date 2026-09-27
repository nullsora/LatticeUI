package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleSize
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
    fun `center anchored armor and offhand slot hits share main grid phase at odd viewport widths`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val display = InventorySlotDisplay(session.visibleModuleViews)
        val main = display.rect(9)!!
        assertEquals(UiRect(319.5, 274.5, 16.0, 16.0), main)
        assertEquals(UiRect(274.5, 265.5, 16.0, 16.0), display.rect(5))
        assertEquals(UiRect(274.5, 319.5, 16.0, 16.0), display.rect(8))
        assertEquals(UiRect(283.5, 355.5, 16.0, 16.0), display.rect(45))
        for (slot in listOf(5, 6, 7, 8, 45)) {
            assertEquals(0.0, kotlin.math.abs((display.rect(slot)!!.left - main.left) % 9.0), "menu slot $slot x phase")
        }
    }

    @Test
    fun `native slot cells leave eight pixels left and ten right across equipment variants`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val offhand = session.moduleViews.single { it.type == ModuleType.INVENTORY_OFFHAND }
        assertEquals(36, offhand.size.width)
        assertEquals(8.0, InventorySlotGeometry.cell(0, 0).left)
        assertEquals(10.0, offhand.size.width - InventorySlotGeometry.cell(0, 0).right)
        for ((variantId, width) in listOf("vertical" to 36, "horizontal" to 90, "square" to 54)) {
            val variant = equipment.type.variants.single { it.stableId == variantId }
            assertEquals(width, variant.size.width, "$variantId width")
            val cells = (0..3).map { InventorySlotGeometry.equipmentCell(variantId, it) }
            assertEquals(8.0, cells.minOf { it.left }, "$variantId left padding")
            assertEquals(10.0, variant.size.width - cells.maxOf { it.right }, "$variantId right padding")
        }
    }

    @Test
    fun `equipment variant definitions own the ordered four native slot cells`() {
        val expected = mapOf(
            "vertical" to listOf(0 to 0, 0 to 1, 0 to 2, 0 to 3),
            "horizontal" to listOf(0 to 0, 1 to 0, 2 to 0, 3 to 0),
            "square" to listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1),
        )
        for (variant in ModuleType.INVENTORY_EQUIPMENT.variants) {
            val positions = expected.getValue(variant.stableId)
            assertEquals(positions.map { (column, row) -> InventorySlotGeometry.cell(column, row) },
                variant.slotCells.map { InventorySlotGeometry.cell(it.column, it.row) })
            positions.forEachIndexed { index, (column, row) ->
                assertEquals(InventorySlotGeometry.cell(column, row),
                    InventorySlotGeometry.equipmentCell(variant.stableId, index))
            }
        }
    }

    @Test
    fun `equipment cells use explicit variant ID even if two views have the same footprint`() {
        val armor = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val horizontal = InventorySlotDisplay(listOf(armor.copy(variantId = "horizontal", size = ModuleSize(36, 80))))
        val square = InventorySlotDisplay(listOf(armor.copy(variantId = "square", size = ModuleSize(36, 80))))
        assertEquals(armor.size, ModuleSize(36, 80))
        assertEquals(armor.displayBounds!!.left + 63, horizontal.rect(8)!!.left)
        assertEquals(armor.displayBounds.left + 27, square.rect(8)!!.left)
        assertEquals(armor.displayBounds.top + 23, square.rect(8)!!.top)
    }

    @Test
    fun `equipment and offhand use native menu indices while player preview has no slots`() {
        val session = LayoutSession().also { it.resize(801, 601) }
        val display = InventorySlotDisplay(session.visibleModuleViews)
        assertEquals(UiRect(274.5, 265.5, 16.0, 16.0), display.rect(5))
        assertEquals(UiRect(274.5, 319.5, 16.0, 16.0), display.rect(8))
        assertEquals(UiRect(283.5, 355.5, 16.0, 16.0), display.rect(45))
        (0..4).forEach { assertNull(display.rect(it)) }
        assertTrue(display.hits(45, 288.0, 355.0))

        session.setMode(LayoutMode.EDIT)
        val armor = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        assertTrue(session.setVariant(armor.instanceId, "horizontal"))
        val horizontal = InventorySlotDisplay(session.visibleModuleViews)
        val horizontalBounds = session.moduleViews.single { it.instanceId == armor.instanceId }.displayBounds!!
        assertEquals(UiRect(horizontalBounds.left + 9, horizontalBounds.top + 5, 16.0, 16.0), horizontal.rect(5))
        assertEquals(UiRect(horizontalBounds.left + 63, horizontalBounds.top + 5, 16.0, 16.0), horizontal.rect(8))
        assertTrue(session.setVariant(armor.instanceId, "square"))
        val square = InventorySlotDisplay(session.visibleModuleViews)
        val squareBounds = session.moduleViews.single { it.instanceId == armor.instanceId }.displayBounds!!
        assertEquals(UiRect(squareBounds.left + 27, squareBounds.top + 5, 16.0, 16.0), square.rect(6))
        assertEquals(UiRect(squareBounds.left + 9, squareBounds.top + 23, 16.0, 16.0), square.rect(7))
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
