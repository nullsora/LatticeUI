package com.nullsora.latticeui.shared.catalog

import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.ModuleGridSize

/** Two square footprints for the shared gear button. */
internal enum class ControlModuleLayout(id: String, side: Int, val buttonSize: Int) {
    ROOMY("roomy", 4, 24),
    COMPACT("compact", 2, 18);

    val variant = ModuleVariant(id, "screen.latticeui.manage.controls_variant.$id",
        FootprintSpec.Fixed(ModuleGridSize(side, side)), 0, emptyList())

    companion object {
        fun forVariant(id: String?): ControlModuleLayout = entries.single { it.variant.stableId == id }
    }
}
