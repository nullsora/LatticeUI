package com.nullsora.latticeui.client

import net.neoforged.neoforge.common.ModConfigSpec
import com.nullsora.latticeui.server.CarriedKind

/** Common-safe declaration: dedicated servers register no client-only classes. */
object ShulkerClientConfig {
    private val builder = ModConfigSpec.Builder()
    @JvmField val SHOW_TITLE: ModConfigSpec.BooleanValue = builder
        .comment("Show the source item's name on newly opened carried shulkers")
        .define("shulker.showTitleByDefault", true)
    @JvmField val ENDER_SHOW_TITLE: ModConfigSpec.BooleanValue = builder
        .comment("Show the fixed ender chest title on newly opened carried ender access")
        .define("ender.showTitleByDefault", true)
    @JvmField val SPEC: ModConfigSpec = builder.build()
    private fun titleOption(kind: CarriedKind) = if (kind == CarriedKind.ENDER) ENDER_SHOW_TITLE else SHOW_TITLE
    fun showTitle(kind: CarriedKind = CarriedKind.SHULKER): Boolean = if (SPEC.isLoaded) titleOption(kind).get() else true
    fun toggleTitle(kind: CarriedKind = CarriedKind.SHULKER) {
        if (SPEC.isLoaded) {
            val option = titleOption(kind)
            option.set(!option.get())
            SPEC.save()
        }
    }
}
