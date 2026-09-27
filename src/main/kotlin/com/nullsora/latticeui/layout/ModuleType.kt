package com.nullsora.latticeui.layout

/**
 * Module definitions are deliberately separate from layout instances. A singleton definition may
 * have at most one instance, while ordinary definitions may be added more than once.
 */
enum class ModuleType(
    val stableId: String,
    val titleTranslationKey: String,
    val addTranslationKey: String,
    val singleton: Boolean,
    val minSize: ModuleSize,
    val maxSize: ModuleSize,
    val sizeStep: ModuleSize,
    val defaultSize: ModuleSize,
) {
    INVENTORY_MAIN(
        stableId = "inventory_main",
        titleTranslationKey = "screen.latticeui.module.inventory_main",
        addTranslationKey = "screen.latticeui.manage.add_inventory_main",
        singleton = true,
        minSize = ModuleSize(180, 62),
        maxSize = ModuleSize(180, 62),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(180, 62),
    ),
    INVENTORY_HOTBAR(
        stableId = "inventory_hotbar",
        titleTranslationKey = "screen.latticeui.module.inventory_hotbar",
        addTranslationKey = "screen.latticeui.manage.add_inventory_hotbar",
        singleton = true,
        minSize = ModuleSize(180, 26),
        maxSize = ModuleSize(180, 26),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(180, 26),
    ),
    INVENTORY_CONTROLS(
        stableId = "inventory_controls",
        titleTranslationKey = "screen.latticeui.module.inventory_controls",
        addTranslationKey = "screen.latticeui.module.inventory_controls",
        singleton = true,
        minSize = ModuleSize(32, 60),
        maxSize = ModuleSize(32, 60),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(32, 60),
    ),
}

internal fun ModuleType.supports(size: ModuleSize): Boolean =
    size.width in minSize.width..maxSize.width &&
        size.height in minSize.height..maxSize.height &&
        (size.width - minSize.width) % sizeStep.width == 0 &&
        (size.height - minSize.height) % sizeStep.height == 0
