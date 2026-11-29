package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands
import com.nullsora.latticeui.api.server.recipe.RecipeFillTarget
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialSource
import com.nullsora.latticeui.api.server.recipe.ServerRecipeFills
import net.minecraft.world.inventory.InventoryMenu

internal object InventoryRecipeFill {
    @JvmStatic fun install() {
        ServerRecipeFills.register(RecipeFillCommands.INVENTORY) { context ->
            val menu = context.menu as? InventoryMenu ?: return@register null
            if (context.sender.inventoryMenu !== menu) return@register null
            // Preserve the native recipe pool's inventory-index order (hotbar, then main).
            val playerSlots = (InventoryMenu.USE_ROW_SLOT_START until InventoryMenu.USE_ROW_SLOT_END) +
                (InventoryMenu.INV_SLOT_START until InventoryMenu.INV_SLOT_END)
            val materials = playerSlots.map { RecipeMaterialCell(menu.getSlot(it)) }
            object : RecipeFillTarget {
                override val generation = 0L // InventoryMenu identity and its pinned Slot table are host-owned.
                override val width = 2
                override val height = 2
                override val inputs = (InventoryMenu.CRAFT_SLOT_START until InventoryMenu.CRAFT_SLOT_END)
                    .map { RecipeMaterialCell(menu.getSlot(it)) }
                override val originalMaterials = listOf(RecipeMaterialSource { materials })
                override val returns = materials
            }
        }
    }
}
