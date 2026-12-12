package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.carried.CARRIED_DYNAMIC_PREFIX
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Project canonical addresses onto the current native views; aliases may have different geometry. */
internal fun AbstractContainerMenu.carriedSourceViews(player: Player, sources: Set<SourceAddress>,
    dynamic: Iterable<Slot> = emptyList()): Sequence<Slot> =
    if (sources.isEmpty()) emptySequence() else (slots.asSequence() + dynamic.asSequence()).filter {
        carriedSourceAddress(player, it)?.let(sources::contains) == true
    }

/** Menu index selects a native click target, never a source identity. */
internal fun AbstractContainerMenu.carriedAddressAt(player: Player, index: Int): SourceAddress? =
    slots.getOrNull(index)?.let { CarriedLocations.addressOf(player, it) }

internal fun carriedSourceAddress(player: Player, slot: Slot): SourceAddress? =
    if (slot is ClientDynamicSlot) slot.source?.takeIf { address ->
        !slot.target.moduleType.startsWith(CARRIED_DYNAMIC_PREFIX) &&
            CarriedLocations.resolve(player, address)?.let { ItemStack.matches(it.stack, slot.item) } == true
    } else CarriedLocations.addressOf(player, slot)

internal data class CarriedSourceCandidate(val kind: CarriedKind, val type: ModuleType, val family: ResourceLocation? = null)

internal fun LayoutSession.carriedSourceCandidate(address: SourceAddress, stack: ItemStack): CarriedSourceCandidate? =
    when (CarriedKind.of(stack)) {
        CarriedKind.SHULKER -> CarriedSourceCandidate(CarriedKind.SHULKER, ModuleType.CARRIED_SHULKER)
        CarriedKind.ENDER -> CarriedSourceCandidate(CarriedKind.ENDER, ModuleType.CARRIED_ENDER)
        else -> ClientCarriedContainers.candidate(address, stack)?.let { binding ->
            carriedType(binding.moduleType)?.let { CarriedSourceCandidate(CarriedKind.EXTENSION, it, binding.family) }
        }
    }
