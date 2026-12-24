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
    var minimizedOrder: Long = 0,
    var settings: ModuleSettings = type.definition.settings.defaults,
    var settingsRevision: Long = 0,
    var titleDisplay: ModuleTitleDisplay = type.defaultTitleDisplay,
    val initialStack: Int? = null,
    val initiallyPinned: Boolean = false,
) {
    val isMinimized: Boolean get() = minimizedOrder > 0

    /** The outgoing lifetime knows why it ended, even if a failed save restores the layout
     * before the runtime observes it. Checkpoints never restore this capability. */
    class VisibilityToken {
        var retiredByMinimize = false
    }
    var visibilityToken = VisibilityToken()
        private set

    fun retireVisibility(temporarilyHidden: Boolean = false) {
        visibilityToken.retiredByMinimize = isMinimized || temporarilyHidden
        visibilityToken = VisibilityToken()
    }
}

internal fun createModuleInstance(
    type: ModuleType,
    instanceId: String,
    instanceNumber: Int,
    gridOffset: GridOffset,
    record: SavedModule? = null,
): ModuleInstance = ModuleInstance(instanceId, instanceNumber, type, gridOffset,
    initialStack = record?.initialStack, initiallyPinned = record?.alwaysOnTop == true)

internal fun createModulePreview(type: ModuleType): ModuleInstance =
    createModuleInstance(type, instanceId = "preview", instanceNumber = 0, gridOffset = GridOffset(0, 0))
