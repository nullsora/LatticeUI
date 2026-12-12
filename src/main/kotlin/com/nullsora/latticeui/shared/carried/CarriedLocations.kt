package com.nullsora.latticeui.shared.carried

import com.nullsora.latticeui.api.carried.CarriedLocationProvider
import com.nullsora.latticeui.api.carried.CarriedLocationProviders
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

internal object CarriedLocations {
    val PLAYER_MAIN get() = CarriedLocationProviders.PLAYER_MAIN
    private val offhand get() = CarriedLocationProviders.PLAYER_OFFHAND
    private val chest get() = CarriedLocationProviders.PLAYER_CHEST

    private val providers = listOf(
        NativeLocationProvider(PLAYER_MAIN, Inventory.INVENTORY_SIZE, 0, 0, Inventory.INVENTORY_SIZE) { it.items },
        NativeLocationProvider(offhand, 1, 40, 0, 1) { it.offhand },
        NativeLocationProvider(chest, 1, 38, 2, 4) { it.armor }
    ).associateByTo(linkedMapOf<ResourceLocation, CarriedLocationProvider>()) { it.domain }

    @JvmStatic fun playerMain(position: Int) = SourceAddress(PLAYER_MAIN, position)
    @JvmStatic fun playerOffhand() = SourceAddress(offhand, 0)
    @JvmStatic fun playerChest() = SourceAddress(chest, 0)

    @Synchronized fun register(provider: CarriedLocationProvider) {
        val domain = provider.domain
        require(domain.toString().length <= MAX_CARRIED_RESOURCE_LENGTH && domain !in providers) {
            "Invalid or duplicate carrying position domain $domain"
        }
        providers[domain] = provider
    }

    @Synchronized private fun provider(domain: ResourceLocation) = providers[domain]
    @Synchronized private fun providers() = providers.toMap()

    fun isKnown(address: SourceAddress): Boolean =
        address.validShape() && address.position >= 0 && safely { provider(address.domain)?.contains(address) } == true

    fun discover(player: Player): List<LocatedSource> = providers().flatMap { (domain, provider) ->
        safely {
            provider.positions(player).asSequence().take(MAX_DISCOVERED_PER_DOMAIN)
                .filter { it.domain == domain }.distinct().mapNotNull { resolve(player, it) }.toList()
        }.orEmpty()
    }

    fun resolve(player: Player, address: SourceAddress): LocatedSource? =
        if (!isKnown(address)) null else safely {
            provider(address.domain)?.resolve(player, address)?.let { LocatedSource(address, it) }
        }

    /** Only an explicit pending signal defers interpretation. Broken or missing
     * providers fail as unavailable once the normal qualification runs. */
    fun isAwaitingRestore(player: ServerPlayer, address: SourceAddress): Boolean =
        isKnown(address) && safely { provider(address.domain)?.isReadyForRestore(player, address) } == false

    fun addressOf(player: Player, slot: Slot): SourceAddress? = providers().firstNotNullOfOrNull { (domain, provider) ->
        safely {
            provider.addressOf(player, slot)?.takeIf { address ->
                address.domain == domain && isKnown(address) && resolve(player, address)?.stack === slot.item
            }
        }
    }

    fun watch(player: ServerPlayer, address: SourceAddress, stack: ItemStack, beforeChange: () -> Unit): AutoCloseable? =
        if (resolve(player, address)?.stack !== stack) null else safely {
            provider(address.domain)?.watch(player, address, stack, Runnable(beforeChange))
        }

    fun unwatch(watch: AutoCloseable?) { safely { watch?.close() } }

    fun swapAddress(player: Player, button: Int): SourceAddress? = when {
        Inventory.isHotbarSlot(button) -> playerMain(button)
        button == 40 -> playerOffhand()
        else -> null
    }?.takeIf { resolve(player, it) != null }

    fun markChanged(player: Player, address: SourceAddress, expected: ItemStack) {
        if (provider(address.domain) is NativeLocationProvider && resolve(player, address)?.stack === expected)
            player.inventory.setChanged()
    }

    private inline fun <T> safely(action: () -> T?): T? = try {
        action()
    } catch (failure: Throwable) {
        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
        null
    }

    private const val MAX_DISCOVERED_PER_DOMAIN = 1024
}

private class NativeLocationProvider(override val domain: ResourceLocation, private val count: Int,
    private val inventoryStart: Int, private val backingStart: Int, private val backingSize: Int,
    private val backing: (Inventory) -> NonNullList<ItemStack>)
    : CarriedLocationProvider {
    override fun contains(address: SourceAddress): Boolean =
        address.domain == domain && address.position in 0 until count && address.qualifier.isEmpty()

    private fun playerCells(player: Player): NonNullList<ItemStack>? = player.inventory.takeIf { it.player === player }
        ?.let(backing)?.takeIf {
            it.size == backingSize &&
                (player !is ServerPlayer || it.javaClass == NonNullList::class.java &&
                    (it as? GuardedCellList<*>)?.`latticeui$isGuarded`() == true)
        }

    override fun positions(player: Player): Iterable<SourceAddress> =
        if (playerCells(player) == null) emptyList() else List(count) { SourceAddress(domain, it) }

    override fun resolve(player: Player, address: SourceAddress): ItemStack? =
        if (contains(address)) playerCells(player)?.get(backingStart + address.position) else null

    override fun watch(player: ServerPlayer, address: SourceAddress, stack: ItemStack, beforeChange: Runnable): AutoCloseable? =
        // All proven native lists already dispatch to the authority before writing.
        if (resolve(player, address) === stack) AutoCloseable { } else null

    override fun addressOf(player: Player, slot: Slot): SourceAddress? {
        if (playerCells(player) == null) return null
        val inventory = player.inventory
        val direct = when (nativeView.get(slot.javaClass)) {
            NativeView.DIRECT -> slot.container === inventory
            NativeView.HANDLER -> when (val handler = (slot as SlotItemHandler).itemHandler) {
                is InvWrapper -> handler.javaClass == InvWrapper::class.java && handler.inv === inventory
                is PlayerMainInvWrapper -> inventoryStart == 0 &&
                    handler.javaClass == PlayerMainInvWrapper::class.java && handler.inventoryPlayer === inventory
                else -> false
            }
            NativeView.UNPROVEN -> false
        }
        if (!direct) return null
        return SourceAddress(domain, slot.containerSlot - inventoryStart).takeIf(::contains)
    }

    private enum class NativeView { DIRECT, HANDLER, UNPROVEN }

    companion object {
        // Inspect declaration owners only to rule out redirected accessors, not to unwrap data.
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
}
