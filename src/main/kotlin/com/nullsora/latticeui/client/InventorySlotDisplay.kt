package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect

/** Per-screen display coordinates; never mutates the menu's Slots or their inventory indices. */
internal class InventorySlotDisplay(modules: List<ModuleView>) {
    private val slots: Map<Int, UiRect> = buildMap {
        modules.forEach { module ->
            val origin = module.displayBounds ?: return@forEach
            val (start, count) = when (module.type) {
                ModuleType.INVENTORY_MAIN -> 9 to 27
                ModuleType.INVENTORY_HOTBAR -> 36 to 9
                else -> return@forEach
            }
            for (index in 0 until count) {
                put(start + index, UiRect(origin.left + 9 + 18 * (index % 9),
                    origin.top + 19 + 18 * (index / 9), 16.0, 16.0))
            }
        }
    }

    fun rect(index: Int): UiRect? = slots[index]

    /** Match vanilla's one-pixel padded slot hover region, using the same fractional origin as drawing. */
    fun hits(index: Int, mouseX: Double, mouseY: Double): Boolean = slots[index]?.let { rect ->
        mouseX >= rect.left - 1 && mouseX < rect.right + 1 &&
            mouseY >= rect.top - 1 && mouseY < rect.bottom + 1
    } ?: false
}
