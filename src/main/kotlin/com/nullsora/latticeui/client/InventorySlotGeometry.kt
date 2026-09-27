package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.UiRect

/** Slot backgrounds and native 16px item hit rectangles share the same 18px cells. */
internal object InventorySlotGeometry {
    const val CELL_X = 8
    const val CELL_Y = 4
    const val CELL_SIZE = 18

    fun cellLeft(column: Int): Int = CELL_X + column * CELL_SIZE
    fun cellTop(row: Int): Int = CELL_Y + row * CELL_SIZE

    fun cell(column: Int, row: Int): UiRect = UiRect(
        cellLeft(column).toDouble(), cellTop(row).toDouble(),
        CELL_SIZE.toDouble(), CELL_SIZE.toDouble(),
    )

    fun slot(origin: UiRect, column: Int, row: Int): UiRect = UiRect(
        origin.left + cellLeft(column) + 1, origin.top + cellTop(row) + 1, 16.0, 16.0,
    )
}
