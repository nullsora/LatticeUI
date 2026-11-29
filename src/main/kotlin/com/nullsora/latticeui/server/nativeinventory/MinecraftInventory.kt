package com.nullsora.latticeui.server.nativeinventory


import com.nullsora.latticeui.server.carried.NativeInventoryPort
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.menu.GuardedCellList
import com.nullsora.latticeui.shared.menu.MenuBank
import com.nullsora.latticeui.mixin.MenuSlotAccess
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.Container
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.ShulkerBoxSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemContainerContents

/** Real Menu/Slot algorithms and backing; no authority, token, FIFO or second cursor. */
object MinecraftInventory : NativeInventoryPort {
    override fun backing(player: ServerPlayer, kind: CarriedKind, contents: ItemContainerContents): Container =
        if (kind == CarriedKind.ENDER) player.enderChestInventory else SimpleContainer(27).also { inventory ->
            for (i in 0 until minOf(27, contents.slots)) inventory.setItem(i, contents.getStackInSlot(i).copy())
        }
    override fun slots(bank: MenuBank, kind: () -> CarriedKind?, usable: () -> Boolean, first: Int) = List(27) { local ->
        object : ShulkerBoxSlot(bank, local, 8 + local % 9 * 18, 18 + local / 9 * 18) {
            override fun mayPlace(stack: ItemStack) = usable() && (kind() == CarriedKind.ENDER || super.mayPlace(stack))
            override fun mayPickup(player: Player) = usable() && super.mayPickup(player)
        }.also { it.index = first + local }
    }
    @Suppress("UNCHECKED_CAST")
    override fun guardSlotTable(menu: AbstractContainerMenu, beforeChange: () -> Unit): Boolean {
        val table = menu.slots as? GuardedCellList<Slot> ?: return false
        if (table.`latticeui$isGuarded`()) return false
        table.`latticeui$guard` { _, _ -> beforeChange() }
        return true
    }
    override fun resetQuickCraft(menu: AbstractContainerMenu) = (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
    override fun finishRemovedCursor(menu: AbstractContainerMenu, player: ServerPlayer) {
        val cursor = menu.carried
        if (cursor.isEmpty) return
        // Only the old menu still holds this cursor. Detach before a drop/inventory event
        // can reenter close, and keep vanilla's live/disconnected return behavior.
        menu.carried = ItemStack.EMPTY
        returnToPlayer(player, cursor)
    }
    override fun returnToPlayer(player: ServerPlayer, stack: ItemStack) {
        if (player.isAlive && !player.hasDisconnected()) player.inventory.placeItemBackInInventory(stack)
        else player.drop(stack, false)
    }
    override fun click(menu: AbstractContainerMenu, bank: Boolean, slot: Int, button: Int, type: net.minecraft.world.inventory.ClickType, player: Player) {
        if (bank) (menu as MenuSlotAccess).`latticeui$doClick`(slot, button, type, player) else menu.clicked(slot, button, type, player)
    }
    override fun moveToPlayer(menu: AbstractContainerMenu, player: Player, item: ItemStack) =
        ((if (menu is InventoryMenu) menu else player.inventoryMenu) as MenuSlotAccess).`latticeui$moveItemStackTo`(item, 9, 45, true)

    override fun moveDynamicToPlayer(menu: AbstractContainerMenu, player: Player, slot: Slot): ItemStack {
        val original = slot.item
        if (original.isEmpty) return ItemStack.EMPTY
        val inventory = player.inventoryMenu
        // Estimate one native pass (compatible merges, then first legal empty cell).
        // Extraction must go through the Slot instead of mutating getItem() in place:
        // handler-backed Slots may return a defensive copy or require a real extraction.
        var remaining = original.count
        if (original.isStackable) for (index in 44 downTo 9) {
            val destination = inventory.slots[index]
            val current = destination.item
            if (!current.isEmpty && ItemStack.isSameItemSameComponents(original, current))
                remaining -= (destination.getMaxStackSize(current) - current.count).coerceIn(0, remaining)
            if (remaining == 0) break
        }
        if (remaining > 0) for (index in 44 downTo 9) {
            val destination = inventory.slots[index]
            if (!destination.hasItem() && destination.mayPlace(original)) {
                remaining -= destination.getMaxStackSize(original).coerceIn(0, remaining)
                break
            }
        }
        val count = original.count - remaining
        if (count <= 0) return ItemStack.EMPTY
        val before = original.copy()
        val extracted = slot.tryRemove(original.count, count, player).orElse(ItemStack.EMPTY)
        if (extracted.isEmpty) return ItemStack.EMPTY
        val moving = extracted.copy()
        moveToPlayer(menu, player, moving)
        // A real extraction callback could fill the previously observed player capacity.
        // Never lose the already-removed items; use vanilla inventory overflow handling.
        if (!moving.isEmpty) player.inventory.placeItemBackInInventory(moving)
        slot.onTake(player, extracted)
        return before
    }
    override fun fullState(menu: AbstractContainerMenu) = menu.broadcastFullState()
    override fun contents(bank: Container): ItemContainerContents =
        ItemContainerContents.fromItems(NonNullList.withSize(27, ItemStack.EMPTY).also { items ->
            for (i in 0 until 27) items[i] = bank.getItem(i).copy()
        })
    override fun writeContents(source: ItemStack, contents: ItemContainerContents) { source.set(DataComponents.CONTAINER, contents) }
    override fun markSourceChanged(player: ServerPlayer, source: SourceAddress, stack: ItemStack) =
        CarriedLocations.markChanged(player, source, stack)
    override fun archive(player: ServerPlayer) = player.persistentData
}
