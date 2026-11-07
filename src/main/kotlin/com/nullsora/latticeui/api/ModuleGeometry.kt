package com.nullsora.latticeui.api

import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.ModuleSize

/** Registration-time footprint in layout-grid units, shared by both directory consumers. */
data class ModuleGridSize(val widthUnits: Int, val heightUnits: Int) {
    init { require(widthUnits > 0 && heightUnits > 0) }
    fun toPixels() = ModuleSize(Math.multiplyExact(widthUnits, GRID_SIZE.toInt()),
        Math.multiplyExact(heightUnits, GRID_SIZE.toInt()))
}
