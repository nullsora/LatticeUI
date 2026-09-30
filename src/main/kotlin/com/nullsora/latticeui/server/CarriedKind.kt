package com.nullsora.latticeui.server

import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** A source grants access, but only SHULKER stores the accessed contents in that source. */
enum class CarriedKind {
    SHULKER, ENDER;

    fun enabled(): Boolean = when (this) {
        SHULKER -> CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
        ENDER -> CarriedContainerConfig.ENDER_ACCESS_ENABLED.get()
    }

    companion object {
        fun of(stack: ItemStack): CarriedKind? = when {
            stack.isEmpty -> null
            CarriedContainerAccess.isShulker(stack) -> SHULKER
            stack.`is`(Items.ENDER_CHEST) -> ENDER
            else -> null
        }
    }
}
