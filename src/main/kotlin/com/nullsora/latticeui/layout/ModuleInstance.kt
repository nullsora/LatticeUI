package com.nullsora.latticeui.layout
import com.nullsora.latticeui.shared.catalog.ModuleType

import com.nullsora.latticeui.api.ModuleSettings
import com.nullsora.latticeui.api.ModuleTitleDisplay

internal class ModuleInstance(
    val instanceId: String,
    val instanceNumber: Int,
    val type: ModuleType,
    var gridOffset: GridOffset,
    var size: ModuleSize = type.defaultSize,
    var variantId: String? = type.defaultVariantId,
    var anchor: LayoutAnchor = LayoutAnchor.CENTER,
    var hidden: Boolean = false,
    var settings: ModuleSettings = type.definition.settings.defaults,
    var settingsRevision: Long = 0,
    var titleDisplay: ModuleTitleDisplay = type.defaultTitleDisplay,
) {
    /** Runtime-only lifetime identity; never restored by an edit/transfer checkpoint. */
    var visibilityToken: Any = Any()
}

internal fun createModuleInstance(
    type: ModuleType,
    instanceId: String,
    instanceNumber: Int,
    gridOffset: GridOffset,
): ModuleInstance = ModuleInstance(instanceId, instanceNumber, type, gridOffset)

internal fun createModulePreview(type: ModuleType): ModuleInstance =
    createModuleInstance(type, instanceId = "preview", instanceNumber = 0, gridOffset = GridOffset(0, 0))
