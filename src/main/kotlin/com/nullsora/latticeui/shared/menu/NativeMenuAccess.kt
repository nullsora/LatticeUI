package com.nullsora.latticeui.shared.menu

import net.minecraft.world.Container
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import net.neoforged.neoforge.items.SlotItemHandler
import net.neoforged.neoforge.items.wrapper.InvWrapper
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper

/** Menu-owned carrier only. The server's authority and the client's mirror have different
 * implementations and lifetimes; neither is constructed by this shared carrier. */
class MenuState {
    internal var nativeSlots: List<Slot>? = null
    internal var nativeCoordinates: List<Triple<Int, Int, Int>>? = null
    internal var projection: MenuProjection? = null
    internal var authority: Any? = null
    internal var clientMirror: Any? = null
}

/** Read-only endpoint projection. Its concrete owner retains typed banks and its own epoch. */
interface MenuProjection {
    val epoch: Long
    val banks: Map<Int, MenuBank>
    fun dynamicSlot(index: Int): Slot? = null
}

interface MenuBank : Container {
    val slots: List<Slot>
    val visible: Boolean
    val stockIdentity: Any
}

/** Endpoint slot views use a shared container marker and physical cell for native gesture deduplication. */
internal interface ProjectedStockCell

/** Reads the actual Menu/Slot table. It never authorizes a host or applies stock. */
object NativeMenuAccess {
    const val VANILLA_INVENTORY_SLOT_COUNT = 46
    const val SLOT_COUNT = 27
    const val SOURCE_SLOT_COUNT = Inventory.INVENTORY_SIZE
    internal fun state(menu: AbstractContainerMenu): MenuState = (menu as CarriedContainerSlots).`latticeui$carriedAccess`()
    @JvmStatic fun supportsMenu(menu: AbstractContainerMenu) = menu is CarriedContainerSlots
    @JvmStatic fun ownsInteractions(menu: AbstractContainerMenu) = supportsMenu(menu) && (state(menu).projection?.epoch ?: 0) > 0
    @JvmStatic fun nativeSlotCount(menu: AbstractContainerMenu) = state(menu).nativeSlots?.size ?: menu.slots.size
    @JvmStatic fun pinNativeSlots(menu: AbstractContainerMenu) {
        if (!supportsMenu(menu)) return
        val state = state(menu)
        if (state.nativeSlots == null) state.nativeSlots = menu.slots.toList().also {
            state.nativeCoordinates = it.map { slot -> Triple(slot.index, slot.x, slot.y) }
        }
    }
    @JvmStatic fun hasNativeShape(menu: AbstractContainerMenu): Boolean {
        if (!supportsMenu(menu)) return false
        pinNativeSlots(menu)
        val state = state(menu)
        val original = state.nativeSlots ?: return false
        return (menu !is InventoryMenu || original.size == VANILLA_INVENTORY_SLOT_COUNT) && menu.slots.size == original.size && original.indices.all {
            menu.slots[it] === original[it] && Triple(original[it].index, original[it].x, original[it].y) == state.nativeCoordinates!![it]
        }
    }
    @JvmStatic fun interactionSlot(menu: AbstractContainerMenu, index: Int): Slot? =
        if (index < 0) null else if (index < nativeSlotCount(menu)) menu.slots.getOrNull(index)
        else state(menu).projection?.let { projection ->
            projection.dynamicSlot(index) ?: projection.banks[(index - nativeSlotCount(menu)) / SLOT_COUNT]
                ?.takeIf { it.visible }?.slots?.getOrNull((index - nativeSlotCount(menu)) % SLOT_COUNT)
        }
    @JvmStatic fun externalSlots(menu: AbstractContainerMenu): List<Slot> =
        state(menu).projection?.banks?.values.orEmpty().filter { it.visible }.flatMap { it.slots }
    @JvmStatic fun hasStandardClickPolicy(menu: AbstractContainerMenu): Boolean =
        menu.javaClass.getMethod("clicked", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, ClickType::class.java, Player::class.java)
            .declaringClass == AbstractContainerMenu::class.java
    @JvmStatic fun supportsCommands(menu: AbstractContainerMenu) = menu is InventoryMenu ||
        menu.javaClass.packageName == "net.minecraft.world.inventory" && hasStandardClickPolicy(menu)
    private fun stockIdentity(slot: Slot): Any {
        if (slot is ProjectedStockCell) return slot.container
        return when (slot.javaClass.getMethod("getItem").declaringClass) {
            SlotItemHandler::class.java -> when (val handler = (slot as SlotItemHandler).itemHandler) {
                is InvWrapper -> if (handler.javaClass == InvWrapper::class.java) handler.inv else handler
                is PlayerMainInvWrapper -> if (handler.javaClass == PlayerMainInvWrapper::class.java) handler.inventoryPlayer else handler
                else -> handler
            }
            Slot::class.java -> (slot.container as? MenuBank)?.stockIdentity ?: slot.container
            else -> slot
        }
    }
    @JvmStatic fun sameStockCell(a: Slot, b: Slot) = stockIdentity(a) === stockIdentity(b) && a.containerSlot == b.containerSlot
}
