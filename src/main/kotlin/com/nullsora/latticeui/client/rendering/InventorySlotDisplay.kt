package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.world.inventory.Slot

/** Per-screen display coordinates; never mutates the menu's Slots or their inventory indices. */
internal class InventorySlotDisplay(private val modules: List<ModuleView>, firstSlots: Map<String, Int> = emptyMap()) {
    private class DisplaySlot(val owner: String, val rect: UiRect)
    private val slots: Map<Int, DisplaySlot> = buildMap {
        modules.forEach { module ->
            val origin = module.contentBounds ?: return@forEach
            fun place(index: Int, rect: UiRect) { put(index, DisplaySlot(module.instanceId, rect)) }
            when (module.type) {
                ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR -> {
                    val start = if (module.type == ModuleType.INVENTORY_MAIN) 9 else 36
                    val count = if (module.type == ModuleType.INVENTORY_MAIN) 27 else 9
                    for (index in 0 until count) {
                        place(start + index, InventorySlotGeometry.slot(origin, index % 9, index / 9))
                    }
                }
                ModuleType.INVENTORY_EQUIPMENT -> {
                    val variantId = requireNotNull(module.variantId)
                    for (index in 0 until 4) {
                        place(5 + index, InventorySlotGeometry.slot(origin, InventorySlotGeometry.equipmentCell(variantId, index)))
                    }
                }
                ModuleType.INVENTORY_OFFHAND -> place(45, InventorySlotGeometry.slot(origin, InventorySlotGeometry.cell(0, 0)))
                ModuleType.INVENTORY_CRAFTING -> {
                    InventorySlotGeometry.craftingCells(requireNotNull(module.variantId)).forEachIndexed { index, cell ->
                        place(index, InventorySlotGeometry.slot(origin, cell))
                    }
                }
                ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER -> {
                    val firstSlot = firstSlots[module.instanceId] ?: return@forEach
                    val variant = module.type.variants.single { it.stableId == module.variantId }
                    variant.slotOffsets.forEachIndexed { index, offset ->
                        place(firstSlot + index, InventorySlotGeometry.slot(origin,
                            UiRect(offset.x.toDouble(), offset.y.toDouble(), 18.0, 18.0)))
                    }
                }
                else -> Unit
            }
        }
    }

    fun rect(index: Int): UiRect? = slots[index]?.rect
    fun owner(index: Int): String? = slots[index]?.owner
    val visibleSlotIndices: Set<Int> get() = slots.keys

    private fun windowAt(x: Double, y: Double) = modules.lastOrNull { it.displayBounds?.contains(x, y) == true }?.instanceId

    fun activeSlotAt(nativeSlots: List<Slot>, x: Double, y: Double, window: String? = windowAt(x, y)): Slot? =
        nativeSlots.firstOrNull { it.isActive && hits(it.index, x, y, window) }

    /** The host can supply a live winner after a stack-only activation, without moving any Slot. */
    fun hits(index: Int, mouseX: Double, mouseY: Double, window: String? = windowAt(mouseX, mouseY)): Boolean = slots[index]?.let {
        val rect = it.rect
        it.owner == window && mouseX >= rect.left - 1 && mouseX < rect.right + 1 &&
            mouseY >= rect.top - 1 && mouseY < rect.bottom + 1
    } ?: false
}
