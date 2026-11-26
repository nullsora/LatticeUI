package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot

/** Project canonical addresses onto the current native views; aliases may have different geometry. */
internal fun AbstractContainerMenu.carriedSourceViews(player: Player, sources: Set<SourceAddress>): Sequence<Slot> =
    if (sources.isEmpty()) emptySequence() else slots.asSequence().filter {
        CarriedLocations.addressOf(player, it)?.let(sources::contains) == true
    }

/** Menu index selects a native click target, never a source identity. */
internal fun AbstractContainerMenu.carriedAddressAt(player: Player, index: Int): SourceAddress? =
    slots.getOrNull(index)?.let { CarriedLocations.addressOf(player, it) }
