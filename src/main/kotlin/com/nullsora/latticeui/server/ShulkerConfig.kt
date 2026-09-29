package com.nullsora.latticeui.server

import net.neoforged.neoforge.common.ModConfigSpec

object ShulkerConfig {
    private val builder = ModConfigSpec.Builder()
    @JvmField val ENABLED: ModConfigSpec.BooleanValue = builder
        .comment("Allow access to carried shulker boxes from the inventory")
        .define("carriedShulkerAccess", true)
    @JvmField val SPEC: ModConfigSpec = builder.build()
}
