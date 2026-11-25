package com.nullsora.latticeui.shared.catalog

import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleGridSize

internal enum class ControlAction { EDIT, MANAGEMENT, VANILLA_INVENTORY }

/** Built-in control arrangements in presentation order: action count, density, then vertical before horizontal. */
internal enum class ControlModuleLayout(
    id: String, width: Int, height: Int, val horizontal: Boolean, val compact: Boolean,
    val actions: List<ControlAction> = listOf(ControlAction.EDIT, ControlAction.MANAGEMENT),
    val contexts: Set<LayoutKind> = LayoutKind.entries.toSet(),
) {
    STANDARD_VERTICAL("standard_vertical", 4, 7, false, false),
    STANDARD_HORIZONTAL("standard_horizontal", 7, 4, true, false),
    COMPACT_VERTICAL("compact_vertical", 2, 4, false, true),
    COMPACT_HORIZONTAL("compact_horizontal", 4, 2, true, true),
    STANDARD_VERTICAL_THREE("standard_vertical_three", 4, 10, false, false,
        listOf(ControlAction.EDIT, ControlAction.MANAGEMENT, ControlAction.VANILLA_INVENTORY), setOf(LayoutKind.BACKPACK)),
    STANDARD_HORIZONTAL_THREE("standard_horizontal_three", 10, 4, true, false,
        listOf(ControlAction.EDIT, ControlAction.MANAGEMENT, ControlAction.VANILLA_INVENTORY), setOf(LayoutKind.BACKPACK)),
    COMPACT_VERTICAL_THREE("compact_vertical_three", 2, 6, false, true,
        listOf(ControlAction.EDIT, ControlAction.MANAGEMENT, ControlAction.VANILLA_INVENTORY), setOf(LayoutKind.BACKPACK)),
    COMPACT_HORIZONTAL_THREE("compact_horizontal_three", 6, 2, true, true,
        listOf(ControlAction.EDIT, ControlAction.MANAGEMENT, ControlAction.VANILLA_INVENTORY), setOf(LayoutKind.BACKPACK));

    val variant = ModuleVariant(id, "screen.latticeui.manage.controls_variant.$id",
        FootprintSpec.Fixed(ModuleGridSize(width, height)), 0, emptyList(), contexts)
    val buttonSize get() = if (compact) 18 else 24

    companion object {
        fun forVariant(id: String?, kind: LayoutKind = LayoutKind.BACKPACK): ControlModuleLayout =
            entries.single { it.variant.stableId == id && kind in it.contexts }
    }
}
