package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.catalog.MODULE_SLOT_SIZE

/** One layout for both validation and projection. Only real storage indices enter the window. */
internal class CarriedGrid(size: ModuleSize) {
    val columns = ((size.width - TRACK) / CELL).coerceAtLeast(1)
    val rows = (size.height / CELL).coerceAtLeast(1)
    val fits = size.width >= CELL + TRACK && size.height >= MIN_HEIGHT

    fun maxRow(total: Int) = ((total + columns - 1) / columns - rows).coerceAtLeast(0)

    fun visible(total: Int, row: Int): IntRange {
        val first = row.coerceIn(0, maxRow(total)) * columns
        return first until minOf(total, first + rows * columns)
    }

    fun storage(area: UiRect) = area.copy(width = (columns * CELL).toDouble(), height = (rows * CELL).toDouble())

    fun button(area: UiRect, index: Int) = UiRect(area.right - TRACK, area.top + index * TRACK, TRACK.toDouble(), TRACK.toDouble())

    fun track(area: UiRect, buttons: Int) = UiRect(area.right - TRACK, area.top + buttons * TRACK,
        TRACK.toDouble(), area.height - buttons * TRACK)

    companion object {
        const val CELL = MODULE_SLOT_SIZE
        const val TRACK = 9
        const val MAX_BUTTONS = 4
        const val MIN_HEIGHT = MAX_BUTTONS * TRACK + CELL
    }
}

/** Outside the committed module: no storage cell moves when the pointer enters or leaves. */
internal data class CarriedUpgradeRail(val bounds: UiRect, val rows: Int, val columns: Int) {
    val capacity get() = rows * columns

    fun cell(index: Int) = UiRect(bounds.left + index / rows * PITCH + 7,
        bounds.top + index % rows * CarriedGrid.CELL, CarriedGrid.CELL.toDouble(), CarriedGrid.CELL.toDouble())

    companion object {
        private const val PITCH = CarriedGrid.CELL + 8 // switch and two edge pixels

        fun fit(area: UiRect, count: Int, viewport: UiRect, obstacles: List<UiRect>,
                moduleTop: Double = area.top): CarriedUpgradeRail? {
            if (count == 0) return null
            val rows = minOf(count, (area.height / CarriedGrid.CELL).toInt())
            if (rows == 0) return null
            fun fits(bounds: UiRect) = bounds.left >= viewport.left && bounds.right <= viewport.right &&
                bounds.top >= viewport.top && bounds.bottom <= viewport.bottom && obstacles.none(bounds::intersects)
            val columnsNeeded = (count + rows - 1) / rows
            for (columns in minOf(columnsNeeded, (viewport.width / PITCH).toInt()) downTo 1) {
                val width = (columns * PITCH).toDouble()
                for (left in listOf(area.left - width, area.right)) {
                    val bounds = UiRect(left, area.top, width, (rows * CarriedGrid.CELL).toDouble())
                    if (fits(bounds)) return CarriedUpgradeRail(bounds, rows, columns)
                }
            }
            // A shared container can leave a module flush between its protected body and the screen edge.
            val height = CarriedGrid.CELL.toDouble()
            for (columns in minOf(count, (area.width / PITCH).toInt()) downTo 1) {
                for (top in listOf(area.bottom, moduleTop - height)) {
                    val bounds = UiRect(area.left, top, (columns * PITCH).toDouble(), height)
                    if (fits(bounds)) return CarriedUpgradeRail(bounds, 1, columns)
                }
            }
            return null
        }
    }
}
