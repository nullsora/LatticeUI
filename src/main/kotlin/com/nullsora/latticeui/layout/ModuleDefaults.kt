package com.nullsora.latticeui.layout

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleSettings
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.supports

/** Creation preferences only. Canonical schema validation and saved-state loading never read this. */
data class ModuleInitialState(val variantId: String?, val size: ModuleSize, val anchor: LayoutAnchor,
    val gridOffset: GridOffset, val present: Boolean, val hidden: Boolean, val order: Int, val settings: ModuleSettings,
    val titleDisplay: ModuleTitleDisplay = ModuleTitleDisplay.ALWAYS)

class ModuleDefaults(values: Map<Pair<String, LayoutKind>, ModuleInitialState> = emptyMap()) {
    private val values = values.toMap()
    fun forModule(type: ModuleType, kind: LayoutKind): ModuleInitialState = values[type.definition.id to kind]
        ?.takeIf { type.supports(kind, it.variantId, it.size) && type.supports(it.titleDisplay) } ?: author(type, kind)

    companion object {
        val AUTHOR = ModuleDefaults()
        fun author(type: ModuleType, kind: LayoutKind): ModuleInitialState {
            val controls = type == ModuleType.INVENTORY_CONTROLS
            val offset = when (type) {
                ModuleType.INVENTORY_MAIN -> GridOffset(-9, -3)
                ModuleType.INVENTORY_HOTBAR -> GridOffset(-9, 5)
                ModuleType.INVENTORY_EQUIPMENT -> GridOffset(-14, -4)
                ModuleType.INVENTORY_OFFHAND -> GridOffset(-13, 6)
                ModuleType.PLAYER_PREVIEW -> GridOffset(11, -4)
                ModuleType.INVENTORY_CRAFTING -> GridOffset(0, -9)
                ModuleType.INVENTORY_CONTROLS -> GridOffset(1, 1)
                else -> GridOffset(0, 0)
            }
            val builtInOrder = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR,
                ModuleType.INVENTORY_EQUIPMENT, ModuleType.INVENTORY_OFFHAND, ModuleType.PLAYER_PREVIEW, ModuleType.INVENTORY_CRAFTING).indexOf(type)
            val variant = if (kind in type.allowedKinds) type.defaultVariantFor(kind) else type.defaultVariant
            return ModuleInitialState(variant.stableId, variant.size,
                if (controls) LayoutAnchor.TOP_LEFT else LayoutAnchor.CENTER, offset,
                kind in type.allowedKinds && !type.isCarried && (controls || kind == LayoutKind.BACKPACK && builtInOrder >= 0),
                false, if (builtInOrder >= 0) builtInOrder else 100, type.definition.settings.defaults, type.defaultTitleDisplay)
        }
    }
}
