package com.nullsora.latticeui.client

import net.neoforged.neoforge.common.ModConfigSpec

/** Common-safe declaration: dedicated servers register no client-only classes. */
object ShulkerClientConfig {
    private val builder = ModConfigSpec.Builder()
    @JvmField val SHOW_TITLE: ModConfigSpec.BooleanValue = builder
        .comment("Show the source item's name on newly opened carried shulkers")
        .define("shulker.showTitleByDefault", true)
    @JvmField val SPEC: ModConfigSpec = builder.build()
    fun showTitle(): Boolean = if (SPEC.isLoaded) SHOW_TITLE.get() else true
    fun toggleTitle() {
        if (SPEC.isLoaded) {
            SHOW_TITLE.set(!SHOW_TITLE.get())
            SPEC.save()
        }
    }
}
