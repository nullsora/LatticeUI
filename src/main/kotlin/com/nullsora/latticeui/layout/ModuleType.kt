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
    EXAMPLE_COUNTER(
        stableId = "example_counter",
        titleTranslationKey = "screen.latticeui.module.example_counter",
        addTranslationKey = "screen.latticeui.manage.add_counter",
        singleton = true,
        minSize = ModuleSize(180, 100),
        maxSize = ModuleSize(288, 172),
        sizeStep = ModuleSize(18, 18),
        defaultSize = ModuleSize(180, 100),
    ),
    EXAMPLE_CARD(
        stableId = "example_card",
        titleTranslationKey = "screen.latticeui.module.example_card",
        addTranslationKey = "screen.latticeui.manage.add_card",
        singleton = false,
        minSize = ModuleSize(108, 56),
        maxSize = ModuleSize(108, 56),
        sizeStep = ModuleSize(18, 18),
        defaultSize = ModuleSize(108, 56),
    ),
    INVENTORY_MAIN(
        stableId = "inventory_main",
        titleTranslationKey = "screen.latticeui.module.inventory_main",
        addTranslationKey = "screen.latticeui.manage.add_inventory_main",
        singleton = true,
        minSize = ModuleSize(180, 76),
        maxSize = ModuleSize(180, 76),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(180, 76),
    ),
    INVENTORY_HOTBAR(
        stableId = "inventory_hotbar",
        titleTranslationKey = "screen.latticeui.module.inventory_hotbar",
        addTranslationKey = "screen.latticeui.manage.add_inventory_hotbar",
        singleton = true,
        minSize = ModuleSize(180, 40),
        maxSize = ModuleSize(180, 40),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(180, 40),
    ),
}

internal fun ModuleType.supports(size: ModuleSize): Boolean =
    size.width in minSize.width..maxSize.width &&
        size.height in minSize.height..maxSize.height &&
        (size.width - minSize.width) % sizeStep.width == 0 &&
        (size.height - minSize.height) % sizeStep.height == 0
