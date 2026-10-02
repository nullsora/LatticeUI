package com.nullsora.latticeui.server

import net.neoforged.neoforge.common.ModConfigSpec

object CarriedContainerConfig {
    private val builder = ModConfigSpec.Builder()
    @JvmField val SHULKER_ACCESS_ENABLED: ModConfigSpec.BooleanValue = builder
        .comment("Allow access to carried shulker boxes from the inventory")
        .translation("latticeui.configuration.carriedShulkerAccess")
        .define("carriedShulkerAccess", true)
    @JvmField val ENDER_ACCESS_ENABLED: ModConfigSpec.BooleanValue = builder
        .comment("Allow access to the player's ender inventory from a carried ender chest")
        .translation("latticeui.configuration.carriedEnderAccess")
        .define("carriedEnderAccess", true)
    @JvmField val SPEC: ModConfigSpec = builder.build()
}
