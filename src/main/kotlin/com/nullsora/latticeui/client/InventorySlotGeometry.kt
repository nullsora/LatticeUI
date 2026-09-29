package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.MODULE_SLOT_SIZE
import com.nullsora.latticeui.layout.UiRect

internal data class CraftingArrow(val bounds: UiRect, val shape: List<UiRect>)

/** Slot backgrounds and native 16px item hit rectangles share the same 18px cells. */
internal object InventorySlotGeometry {
    const val CELL_X = 0
    const val CELL_Y = 0
    const val CELL_SIZE = MODULE_SLOT_SIZE

    fun cellLeft(column: Int): Int = CELL_X + column * CELL_SIZE
    fun cellTop(row: Int): Int = CELL_Y + row * CELL_SIZE

    /** Helm, chest, legs, boots retain menu order defined by their module's variant. */
    fun equipmentCell(variantId: String, index: Int): UiRect {
        val variant = ModuleType.INVENTORY_EQUIPMENT.variants.firstOrNull { it.stableId == variantId }
            ?: error("Unknown equipment variant: $variantId")
        val position = variant.slotOffsets.getOrNull(index)
            ?: error("Missing equipment cell $index for $variantId")
        return slotCell(position.x, position.y)
    }

    /** Menu order: result slot 0, followed by the four input slots 1–4. */
    fun craftingCells(variantId: String): List<UiRect> {
        val variant = ModuleType.INVENTORY_CRAFTING.variants.firstOrNull { it.stableId == variantId }
            ?: error("Unknown crafting variant: $variantId")
        return variant.slotOffsets.map { position -> slotCell(position.x, position.y) }
    }

    /** The arrow occupies the gap immediately before the result cell, never a native slot. */
    fun craftingArrow(variantId: String): CraftingArrow {
        val cells = craftingCells(variantId)
        val result = cells.first()
        val pointsRight = result.left >= cells.drop(1).maxOf { it.right }
        val left = result.left - if (pointsRight) CELL_SIZE else 0
        val top = result.top - if (pointsRight) 0 else CELL_SIZE
        val strokes = listOf(
            UiRect(2.0, 7.0, 9.0, 4.0),
            UiRect(9.0, 4.0, 3.0, 10.0),
            UiRect(12.0, 6.0, 3.0, 6.0),
            UiRect(15.0, 8.0, 2.0, 2.0),
        )
        val shape = strokes.map { stroke ->
            if (pointsRight) stroke.translated(left, top)
            else UiRect(left + stroke.top, top + stroke.left, stroke.height, stroke.width)
        }
        return CraftingArrow(UiRect(left, top, CELL_SIZE.toDouble(), CELL_SIZE.toDouble()), shape)
    }

    fun cell(column: Int, row: Int): UiRect = UiRect(
        cellLeft(column).toDouble(), cellTop(row).toDouble(),
        CELL_SIZE.toDouble(), CELL_SIZE.toDouble(),
    )

    private fun slotCell(x: Int, y: Int): UiRect = UiRect(
        x.toDouble(), y.toDouble(), CELL_SIZE.toDouble(), CELL_SIZE.toDouble(),
    )

    fun slot(origin: UiRect, column: Int, row: Int): UiRect = UiRect(
        origin.left + cellLeft(column) + 1, origin.top + cellTop(row) + 1, 16.0, 16.0,
    )

    fun slot(origin: UiRect, cell: UiRect): UiRect = UiRect(
        origin.left + cell.left + 1, origin.top + cell.top + 1, 16.0, 16.0,
    )
}
