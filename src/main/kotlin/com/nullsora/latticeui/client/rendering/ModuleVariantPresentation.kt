package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.shared.catalog.ModuleVariant
import com.nullsora.latticeui.shared.catalog.sizeForSwitch
import net.minecraft.network.chat.Component

/** Presentation only: layout storage, collision and inventory geometry remain in GUI pixels. */
internal object ModuleVariantPresentation {
    fun label(variant: ModuleVariant, committedSize: ModuleSize): Component {
        val size = variant.sizeForSwitch(committedSize)
        return Component.translatable("screen.latticeui.inplace.variant_size", Component.translatable(variant.titleTranslationKey),
            size.width / GRID_SIZE.toInt(), size.height / GRID_SIZE.toInt())
    }

    fun footprintHint(variant: ModuleVariant): Component =
        if (variant.footprint is FootprintSpec.Fixed) Component.translatable("latticeui.configuration.defaults.size_fixed",
            variant.minGridSize.widthUnits, variant.minGridSize.heightUnits)
        else Component.translatable("latticeui.configuration.defaults.size_range",
            variant.minGridSize.widthUnits, variant.maxGridSize.widthUnits,
            variant.minGridSize.heightUnits, variant.maxGridSize.heightUnits,
            variant.stepGridSize.widthUnits, variant.stepGridSize.heightUnits)
}
