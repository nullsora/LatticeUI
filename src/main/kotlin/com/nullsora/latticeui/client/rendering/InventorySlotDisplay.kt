package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.world.inventory.Slot

/** Per-screen display coordinates; never mutates the menu's Slots or their inventory indices. */
internal class InventorySlotDisplay(modules: List<ModuleView>, firstSlots: Map<String, Int> = emptyMap()) {
    private val slots: Map<Int, UiRect> = buildMap {
        modules.forEach { module ->
            val origin = module.contentBounds ?: return@forEach
            when (module.type) {
                ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR -> {
                    val start = if (module.type == ModuleType.INVENTORY_MAIN) 9 else 36
                    val count = if (module.type == ModuleType.INVENTORY_MAIN) 27 else 9
                    for (index in 0 until count) {
                        put(start + index, InventorySlotGeometry.slot(origin, index % 9, index / 9))
                    }
                }
                ModuleType.INVENTORY_EQUIPMENT -> {
                    val variantId = requireNotNull(module.variantId)
                    for (index in 0 until 4) {
                        put(5 + index, InventorySlotGeometry.slot(origin, InventorySlotGeometry.equipmentCell(variantId, index)))
                    }
                }
                ModuleType.INVENTORY_OFFHAND -> put(45, InventorySlotGeometry.slot(origin, InventorySlotGeometry.cell(0, 0)))
                ModuleType.INVENTORY_CRAFTING -> {
                    InventorySlotGeometry.craftingCells(requireNotNull(module.variantId)).forEachIndexed { index, cell ->
                        put(index, InventorySlotGeometry.slot(origin, cell))
                    }
                }
                ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER -> {
                    val firstSlot = firstSlots[module.instanceId] ?: return@forEach
                    val variant = module.type.variants.single { it.stableId == module.variantId }
                    variant.slotOffsets.forEachIndexed { index, offset ->
                        put(firstSlot + index, InventorySlotGeometry.slot(origin,
                            UiRect(offset.x.toDouble(), offset.y.toDouble(), 18.0, 18.0)))
                    }
                }
                else -> Unit
            }
        }
    }

    fun rect(index: Int): UiRect? = slots[index]
    val visibleSlotIndices: Set<Int> get() = slots.keys

    fun activeSlotAt(nativeSlots: List<Slot>, x: Double, y: Double): Slot? =
        nativeSlots.firstOrNull { it.isActive && hits(it.index, x, y) }

    /** Match vanilla's one-pixel padded slot hover region, using the same fractional origin as drawing. */
    fun hits(index: Int, mouseX: Double, mouseY: Double): Boolean = slots[index]?.let { rect ->
        mouseX >= rect.left - 1 && mouseX < rect.right + 1 &&
            mouseY >= rect.top - 1 && mouseY < rect.bottom + 1
    } ?: false
}
