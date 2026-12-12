package com.nullsora.latticeui.api.carried

import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** A player-relative domain, not a container capability. A server provider must install
 * synchronous before-write/removal/structure guards before returning any live sources.
 * Resolve the actual backing stack reference, never a copy or a client-supplied object.
 * contains validates durable address shape, not whether a player currently has the cell.
 * positions and addressOf are discovery helpers; they grant no access. For native
 * save/clone handoff, resolution and watch may be requested while an old owner's cells
 * still exist but the player is no longer eligible for live access. */
interface CarriedLocationProvider {
    val domain: ResourceLocation
    fun contains(address: SourceAddress): Boolean
    fun resolve(player: Player, address: SourceAddress): ItemStack?
    fun positions(player: Player): Iterable<SourceAddress> = emptyList()
    fun addressOf(player: Player, slot: Slot): SourceAddress? = null

    /** Pure observation of a controlled native load/clone. False means the real
     * deserialized backing has an explicit initialization/rebuild pending, not that
     * a playable slot is empty, absent, inactive or permanently unsupported. Before
     * returning true, the provider must not expose a mutable substitute for that
     * backing. LatticeUI discards still-pending entries at player join/respawn or the
     * first player tick; this is not an indefinitely retried Open. */
    fun isReadyForRestore(player: ServerPlayer, address: SourceAddress): Boolean = true

    /** The callback must run before any replacement, relocation or invalidation of
     * this real cell, even if a later write restores its former value. Null denies
     * server authority. Close only removes this subscription, with no inventory effects. */
    fun watch(player: ServerPlayer, address: SourceAddress, stack: ItemStack,
        beforeChange: Runnable): AutoCloseable? = null
}

object CarriedLocationProviders {
    val PLAYER_MAIN: ResourceLocation = ResourceLocation.fromNamespaceAndPath("latticeui", "player_main")
    val PLAYER_OFFHAND: ResourceLocation = ResourceLocation.fromNamespaceAndPath("latticeui", "player_offhand")
    val PLAYER_CHEST: ResourceLocation = ResourceLocation.fromNamespaceAndPath("latticeui", "player_chest")

    fun register(provider: CarriedLocationProvider) = CarriedLocations.register(provider)
}
