package com.nullsora.latticeui.server.carried


import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.menu.MenuBank
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.Container
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemContainerContents

/** Authority owns qualification/finishing; this borrowed capability performs native effects. */
interface NativeInventoryPort {
    fun backing(player: ServerPlayer, kind: CarriedKind, contents: ItemContainerContents): Container
    fun slots(bank: MenuBank, kind: () -> CarriedKind?, usable: () -> Boolean, first: Int): List<Slot>
    fun guardSlotTable(menu: AbstractContainerMenu, beforeChange: () -> Unit): Boolean
    fun resetQuickCraft(menu: AbstractContainerMenu)
    fun finishRemovedCursor(menu: AbstractContainerMenu, player: ServerPlayer)
    fun returnToPlayer(player: ServerPlayer, stack: ItemStack)
    fun click(menu: AbstractContainerMenu, bank: Boolean, slot: Int, button: Int, type: ClickType, player: Player)
    fun moveToPlayer(menu: AbstractContainerMenu, player: Player, item: ItemStack): Boolean
    fun moveDynamicToPlayer(menu: AbstractContainerMenu, player: Player, slot: Slot): ItemStack
    fun fullState(menu: AbstractContainerMenu)
    fun contents(bank: Container): ItemContainerContents
    fun writeContents(source: ItemStack, contents: ItemContainerContents)
    fun markSourceChanged(player: ServerPlayer, source: SourceAddress, stack: ItemStack)
    fun archive(player: ServerPlayer): CompoundTag
}
