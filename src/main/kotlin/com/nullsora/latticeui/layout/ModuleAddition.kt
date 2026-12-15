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
) {
    fun preference() = DisplayPreference(position, size, variantId, titleDisplay)
}

/** Independent of a live module definition, including while its extension is unavailable. */
internal data class DisplayPreference(
    val position: CarriedContainerPosition,
    val size: ModuleSize,
    val variantId: String,
    val titleDisplay: ModuleTitleDisplay,
) {
    fun forType(type: ModuleType) = ModulePresentation(type, position, size, variantId, titleDisplay)
}

internal typealias PositionPools = Map<String, List<DisplayPreference>>

internal fun positionCapacity(typeId: String) = if (typeId == ModuleType.CARRIED_ENDER.stableId) 1 else 16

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
