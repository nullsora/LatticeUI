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
    override fun click(menu: AbstractContainerMenu, bank: Boolean, slot: Int, button: Int, type: net.minecraft.world.inventory.ClickType, player: Player) {
        if (bank) (menu as MenuSlotAccess).`latticeui$doClick`(slot, button, type, player) else menu.clicked(slot, button, type, player)
    }
    override fun moveToPlayer(menu: AbstractContainerMenu, player: Player, item: ItemStack) =
        ((if (menu is InventoryMenu) menu else player.inventoryMenu) as MenuSlotAccess).`latticeui$moveItemStackTo`(item, 9, 45, true)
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
