package com.nullsora.latticeui.server

import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import java.util.UUID

/** Independent server stock, never part of the host's vanilla remote slot table. */
data class CarriedStockSnapshot(val epoch: Long, val revision: Long, val cursor: ItemStack,
    val banks: List<CarriedBankSnapshot>, val playerInventory: List<ItemStack>, val owner: UUID)
data class CarriedBankSnapshot(val token: Long, val bankId: Int, val items: List<ItemStack>)

fun carriedStockSnapshot(player: ServerPlayer): CarriedStockSnapshot {
    CarriedContainerAccess.check(player)
    val menu = player.containerMenu
    val access = CarriedContainerAccess.controller(menu)
    val observed = CarriedStockSnapshot(access.epoch, access.revision, menu.carried.copy(),
        access.banks.values.mapNotNull { bank -> bank.session?.takeIf { it.ready }?.let {
            CarriedBankSnapshot(it.token, bank.bankId, (0 until 27).map { local -> bank.getItem(local).copy() })
        } }, (0 until 41).map { player.inventory.getItem(it).copy() }, player.uuid)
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
    }
