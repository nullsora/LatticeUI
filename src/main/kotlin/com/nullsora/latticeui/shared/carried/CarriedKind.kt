package com.nullsora.latticeui.shared.carried

import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.ShulkerBoxBlock

/** Shared source recognition only. Server configuration and authority remain server-owned. */
enum class CarriedKind {
    SHULKER, ENDER, EXTENSION;

    internal fun allowsSource(address: SourceAddress): Boolean = when (this) {
        SHULKER, ENDER -> address.domain == CarriedLocations.PLAYER_MAIN
        EXTENSION -> false
    }

    internal fun acceptsSource(address: SourceAddress, stack: ItemStack): Boolean =
        allowsSource(address) && of(stack) == this &&
            (this == ENDER || stack.count == 1 && !hasUnmaterializedLoot(stack))

    companion object {
        @JvmStatic fun isShulker(stack: ItemStack): Boolean =
            (stack.item as? BlockItem)?.block is ShulkerBoxBlock

        @JvmStatic fun hasUnmaterializedLoot(stack: ItemStack): Boolean = stack.has(DataComponents.CONTAINER_LOOT)

        fun of(stack: ItemStack): CarriedKind? = when {
            stack.isEmpty -> null
            isShulker(stack) -> SHULKER
            stack.`is`(Items.ENDER_CHEST) -> ENDER
            else -> null
        }
    }
}

enum class RestoreScope { BACKPACK, SHARED_OVERLAY }
