package com.nullsora.latticeui.shared.carried

import com.nullsora.latticeui.shared.menu.GuardedCellList
import net.minecraft.core.NonNullList
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.neoforged.neoforge.items.SlotItemHandler
import net.neoforged.neoforge.items.wrapper.InvWrapper
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper

/** A fresh view of one real cell; callers must resolve again before using it as proof. */
internal class LocatedSource(val address: SourceAddress, val stack: ItemStack)

/** Built-in providers are registered once, independently of menus and GUI aliases. */
internal object CarriedLocations {
    private val providers = listOf<CarriedLocationProvider>(PlayerMainLocationProvider).associateBy { it.domain }
    val PLAYER_MAIN: ResourceLocation get() = PlayerMainLocationProvider.domain

    @JvmStatic fun playerMain(position: Int): SourceAddress = SourceAddress(PLAYER_MAIN, position)

    fun isKnown(address: SourceAddress): Boolean = providers[address.domain]?.contains(address.position) == true

    fun discover(player: Player): List<LocatedSource> = providers.values.flatMap { it.discover(player) }

    fun resolve(player: Player, address: SourceAddress): LocatedSource? =
        providers[address.domain]?.resolve(player, address.position)

    fun addressOf(player: Player, slot: Slot): SourceAddress? =
        providers.values.firstNotNullOfOrNull { it.addressOf(player, slot) }

    fun swapAddress(player: Player, button: Int): SourceAddress? =
        providers.values.firstNotNullOfOrNull { it.swapAddress(player, button) }

    fun markChanged(player: Player, address: SourceAddress, expected: ItemStack) {
        providers[address.domain]?.markChanged(player, address.position, expected)
    }
}

private interface CarriedLocationProvider {
    val domain: ResourceLocation
    fun contains(position: Int): Boolean
    fun discover(player: Player): List<LocatedSource>
    fun resolve(player: Player, position: Int): LocatedSource?
    fun addressOf(player: Player, slot: Slot): SourceAddress?
    fun swapAddress(player: Player, button: Int): SourceAddress?
    fun markChanged(player: Player, position: Int, expected: ItemStack)
}

private object PlayerMainLocationProvider : CarriedLocationProvider {
    override val domain: ResourceLocation = ResourceLocation.fromNamespaceAndPath("latticeui", "player_main")

    override fun contains(position: Int): Boolean = position in 0 until Inventory.INVENTORY_SIZE

    private fun inventory(player: Player): Inventory? = player.inventory.takeIf {
        it.player === player && it.items.size == Inventory.INVENTORY_SIZE &&
            // Only this native storage is wired for synchronous replace/remove and count guards.
            (player !is ServerPlayer || it.items.javaClass == NonNullList::class.java &&
                (it.items as? GuardedCellList<*>)?.`latticeui$isGuarded`() == true)
    }

    private fun source(inventory: Inventory, position: Int): LocatedSource =
        LocatedSource(SourceAddress(domain, position), inventory.items[position])

    override fun discover(player: Player): List<LocatedSource> =
        inventory(player)?.let { inventory -> inventory.items.indices.map { source(inventory, it) } }.orEmpty()

    override fun resolve(player: Player, position: Int): LocatedSource? =
        if (contains(position)) inventory(player)?.let { source(it, position) } else null

    override fun addressOf(player: Player, slot: Slot): SourceAddress? {
        val inventory = inventory(player) ?: return null
        val direct = when (nativeView.get(slot.javaClass)) {
            NativeView.DIRECT -> slot.container === inventory
            NativeView.HANDLER -> when (val handler = (slot as SlotItemHandler).itemHandler) {
                is InvWrapper -> handler.javaClass == InvWrapper::class.java && handler.inv === inventory
                is PlayerMainInvWrapper -> handler.javaClass == PlayerMainInvWrapper::class.java && handler.inventoryPlayer === inventory
                else -> false
            }
            NativeView.UNPROVEN -> false
        }
        if (!direct) return null
        return slot.containerSlot.takeIf(::contains)?.let { SourceAddress(domain, it) }
    }

    override fun swapAddress(player: Player, button: Int): SourceAddress? =
        if (Inventory.isHotbarSlot(button) && inventory(player) != null) SourceAddress(domain, button) else null

    override fun markChanged(player: Player, position: Int, expected: ItemStack) {
        if (!contains(position)) return
        val inventory = inventory(player) ?: return
        if (inventory.items[position] === expected) inventory.setChanged()
    }

    private enum class NativeView { DIRECT, HANDLER, UNPROVEN }

    // Inspect declaration owners only to rule out redirected accessors, not to fetch or
    // unwrap inventory data. A view subclass may still override appearance/placement.
    private val nativeView = object : ClassValue<NativeView>() {
        override fun computeValue(type: Class<*>): NativeView {
            if (type.getMethod("getContainerSlot").declaringClass != Slot::class.java) return NativeView.UNPROVEN
            return when (type.getMethod("getItem").declaringClass) {
                Slot::class.java -> NativeView.DIRECT
                SlotItemHandler::class.java ->
                    if (type.getMethod("getItemHandler").declaringClass == SlotItemHandler::class.java) NativeView.HANDLER
                    else NativeView.UNPROVEN
                else -> NativeView.UNPROVEN
            }
        }
    }
}
