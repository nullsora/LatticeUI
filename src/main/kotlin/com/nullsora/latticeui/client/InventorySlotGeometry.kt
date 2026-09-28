package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect

/** Slot backgrounds and native 16px item hit rectangles share the same 18px cells. */
internal object InventorySlotGeometry {
    const val CELL_X = 0
    const val CELL_Y = 0
    const val CELL_SIZE = 18

    fun cellLeft(column: Int): Int = CELL_X + column * CELL_SIZE
    fun cellTop(row: Int): Int = CELL_Y + row * CELL_SIZE

    /** Helm, chest, legs, boots retain menu order defined by their module's variant. */
    fun equipmentCell(variantId: String, index: Int): UiRect {
        val variant = ModuleType.INVENTORY_EQUIPMENT.variants.firstOrNull { it.stableId == variantId }
            ?: error("Unknown equipment variant: $variantId")
        val position = variant.slotCells.getOrNull(index)
            ?: error("Missing equipment cell $index for $variantId")
        return cell(position.column, position.row)
    }

    fun cell(column: Int, row: Int): UiRect = UiRect(
        cellLeft(column).toDouble(), cellTop(row).toDouble(),
        CELL_SIZE.toDouble(), CELL_SIZE.toDouble(),
    )

    fun slot(origin: UiRect, column: Int, row: Int): UiRect = UiRect(
        origin.left + cellLeft(column) + 1, origin.top + cellTop(row) + 1, 16.0, 16.0,
    )

    fun slot(origin: UiRect, cell: UiRect): UiRect = UiRect(
        origin.left + cell.left + 1, origin.top + cell.top + 1, 16.0, 16.0,
    )
}
