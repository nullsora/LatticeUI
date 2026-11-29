package com.nullsora.latticeui.server

import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.CarriedBankSnapshot
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock

fun carriedStockSnapshot(player: ServerPlayer): CarriedStockSnapshot {
    CarriedContainerAccess.check(player)
    val menu = player.containerMenu
    val access = CarriedContainerAccess.controller(menu)
    val cursor = menu.carried.copy()
    val dynamicStock = CarriedContainerAccess.observeDynamicSlots(player, menu, access, cursor)
    val observed = CarriedStockSnapshot(access.epoch, access.revision, cursor,
        access.banks.values.mapNotNull { bank -> bank.session?.takeIf { it.ready }?.let {
            CarriedBankSnapshot(it.token, bank.bankId, (0 until 27).map { local -> bank.getItem(local).copy() })
        } }, (0 until 41).map { player.inventory.getItem(it).copy() }, player.uuid,
        dynamicStock)
    // Reading and revision refresh are deliberately side-effect-free with respect to packets.
    // External ender writes do not pass through our bank; observe them BEFORE intent validation.
    val previous = access.observedStock
    if (previous != null && previous.revision == access.revision && !sameStock(previous, observed)) access.revision++
    return observed.copy(revision = access.revision).also { access.observedStock = it }
}

private fun sameStock(a: CarriedStockSnapshot, b: CarriedStockSnapshot): Boolean =
    ItemStack.matches(a.cursor, b.cursor) && a.owner == b.owner && a.playerInventory.size == b.playerInventory.size &&
        a.playerInventory.indices.all { ItemStack.matches(a.playerInventory[it], b.playerInventory[it]) } && a.banks.size == b.banks.size && a.banks.indices.all { index ->
        val left = a.banks[index]; val right = b.banks[index]
        left.token == right.token && left.bankId == right.bankId && left.items.indices.all { ItemStack.matches(left.items[it], right.items[it]) }
    } && sameDynamicStock(a.dynamicGroups, b.dynamicGroups)

private fun sameDynamicStock(a: List<DynamicSlotGroupStock>, b: List<DynamicSlotGroupStock>) =
    a.size == b.size && a.indices.all { index ->
        val left = a[index]; val right = b[index]
        left.moduleType == right.moduleType && left.generation == right.generation && left.metadata.contentEquals(right.metadata) &&
            left.slots.size == right.slots.size && left.slots.indices.all { cell ->
                val x = left.slots[cell]; val y = right.slots[cell]
                ItemStack.matches(x.item, y.item) && x.key == y.key && x.maxStackSize == y.maxStackSize && x.active == y.active &&
                    x.mayPickup == y.mayPickup && x.mayPlaceCursor == y.mayPlaceCursor && x.cursorLimit == y.cursorLimit &&
                    x.inventoryGroup == y.inventoryGroup && x.cellGroup == y.cellGroup
            }
    }
