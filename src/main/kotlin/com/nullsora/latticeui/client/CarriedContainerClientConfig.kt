package com.nullsora.latticeui.client

import net.neoforged.neoforge.common.ModConfigSpec
import com.nullsora.latticeui.server.CarriedKind

/** Common-safe declaration: dedicated servers register no client-only classes. */
object CarriedContainerClientConfig {
    private val builder = ModConfigSpec.Builder()
    @JvmField val SHULKER_SHOW_TITLE_BY_DEFAULT: ModConfigSpec.BooleanValue = builder
        .comment("Show the source item's name on newly opened carried shulkers")
        .define("shulker.showTitleByDefault", true)
    @JvmField val ENDER_SHOW_TITLE_BY_DEFAULT: ModConfigSpec.BooleanValue = builder
        .comment("Show the fixed ender chest title on newly opened carried ender access")
        .define("ender.showTitleByDefault", true)
    @JvmField val SPEC: ModConfigSpec = builder.build()
    private fun defaultTitleOption(kind: CarriedKind) = if (kind == CarriedKind.ENDER) ENDER_SHOW_TITLE_BY_DEFAULT else SHULKER_SHOW_TITLE_BY_DEFAULT
    fun showTitleByDefault(kind: CarriedKind = CarriedKind.SHULKER): Boolean = if (SPEC.isLoaded) defaultTitleOption(kind).get() else true
    fun toggleDefaultTitle(kind: CarriedKind = CarriedKind.SHULKER) {
        if (SPEC.isLoaded) {
            val option = defaultTitleOption(kind)
            option.set(!option.get())
            SPEC.save()
        }
    }
}
