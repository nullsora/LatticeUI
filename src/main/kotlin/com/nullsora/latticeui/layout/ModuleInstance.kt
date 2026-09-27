package com.nullsora.latticeui.layout

internal class ModuleInstance(
    val instanceId: String,
    val instanceNumber: Int,
    val type: ModuleType,
    var gridOffset: GridOffset,
    var size: ModuleSize = type.defaultSize,
    var variantId: String? = type.defaultVariantId,
    var anchor: LayoutAnchor = LayoutAnchor.CENTER,
    var hidden: Boolean = false,
)

internal fun createModuleInstance(
    type: ModuleType,
    instanceId: String,
    instanceNumber: Int,
    gridOffset: GridOffset,
): ModuleInstance = ModuleInstance(instanceId, instanceNumber, type, gridOffset)

internal fun createModulePreview(type: ModuleType): ModuleInstance =
    createModuleInstance(type, instanceId = "preview", instanceNumber = 0, gridOffset = GridOffset(0, 0))
