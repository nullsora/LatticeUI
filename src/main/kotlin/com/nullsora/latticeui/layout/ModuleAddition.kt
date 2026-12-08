package com.nullsora.latticeui.layout

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.shared.catalog.ModuleType

/** Committed presentation only: no capability, settings, contents or tab membership. */
internal data class ModulePresentation(
    val type: ModuleType,
    val position: CarriedContainerPosition,
    val size: ModuleSize,
    val variantId: String,
    val titleDisplay: ModuleTitleDisplay,
)

/** Disk-free verdict for a manual add, using the current layout and creation defaults. */
internal sealed interface ModuleAddition {
    data class Ready(val presentation: ModulePresentation, val initialSize: ModuleSize) : ModuleAddition {
        val offset: GridOffset get() = presentation.position.gridOffset
        val size: ModuleSize get() = presentation.size
    }

    sealed interface Blocked : ModuleAddition
    data class NoSpace(val minimum: ModuleSize) : Blocked

    enum class AlreadyPresent : Blocked { EXPANDED, NEEDS_RECOVERY }

    enum class Unavailable : Blocked {
        SESSION_CLOSED, UNSUPPORTED, TYPE_UNAVAILABLE, LAYOUT_FULL,
    }
}
