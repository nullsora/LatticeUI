package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerAccess
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.InventoryMenu

/** The count consumed by vanilla's INVENTORY-tab player-slot wrapping loop. */
object CreativeInventorySlotSelection {
    @JvmStatic fun slotCountForInventoryTab(menu: AbstractContainerMenu, vanillaSize: Int): Int =
        if (menu is InventoryMenu && vanillaSize == menu.slots.size && CarriedContainerAccess.hasAttachedSlots(menu))
            CarriedContainerAccess.FIRST_SLOT else vanillaSize
}
