package com.nullsora.latticeui.api.client

import com.nullsora.latticeui.client.rendering.InventorySlotGeometry
import com.nullsora.latticeui.client.rendering.LatticeModuleRenderer
import com.nullsora.latticeui.client.rendering.TextureQuad
import com.nullsora.latticeui.client.rendering.craftingArrowQuad
import com.nullsora.latticeui.client.rendering.inventorySlotBackgroundQuads
import com.nullsora.latticeui.layout.UiRect

/** Reusable module-local artwork only. Does not create slots or confer inventory input.
 * For real slots use ModuleSlotAppearance.standardBackground instead. */
class ModuleSlotSheet private constructor(private val quads: List<TextureQuad>) {
    fun render(frame: ModuleRenderFrame) = LatticeModuleRenderer.renderSlotSheet(frame.gui, quads)

    companion object {
        const val PITCH = InventorySlotGeometry.CELL_SIZE

        private fun cell(x: Int, y: Int) = UiRect(x.toDouble(), y.toDouble(), PITCH.toDouble(), PITCH.toDouble())

        /** Top-left of the first 18×18 background, one pixel before the icon. Cache until resized. */
        fun grid(x: Int, y: Int, columns: Int, rows: Int): ModuleSlotSheet {
            require(columns > 0 && rows > 0)
            val cells = List(Math.multiplyExact(columns, rows)) { i ->
                cell(x + i % columns * PITCH, y + i / columns * PITCH)
            }
            return ModuleSlotSheet(inventorySlotBackgroundQuads(cells))
        }

        fun craftingArrow(x: Int, y: Int, pointsDown: Boolean = false) =
            ModuleSlotSheet(listOf(craftingArrowQuad(cell(x, y), pointsDown)))
    }
}
