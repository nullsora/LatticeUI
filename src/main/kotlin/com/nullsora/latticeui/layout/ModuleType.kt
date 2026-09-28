package com.nullsora.latticeui.layout

/** A named module arrangement, independent of its footprint (two variants may share a size). */
data class ModuleVariant(
    val stableId: String,
    val titleTranslationKey: String,
    val size: ModuleSize,
    /** Ordered local cells for the native slots owned by this module; unrelated variants may omit them. */
    val slotCells: List<ModuleSlotCell> = emptyList(),
)

data class ModuleSlotCell(val column: Int, val row: Int)

private fun equipmentCells(columns: Int): List<ModuleSlotCell> =
    List(4) { index -> ModuleSlotCell(index % columns, index / columns) }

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
    val variants: List<ModuleVariant> = emptyList(),
    /** Explicit layout contexts; this release has only backpack module definitions. */
    val allowedKinds: Set<LayoutKind> = setOf(LayoutKind.BACKPACK),
) {
    INVENTORY_MAIN(
        stableId = "inventory_main",
        titleTranslationKey = "screen.latticeui.module.inventory_main",
        addTranslationKey = "screen.latticeui.manage.add_inventory_main",
        singleton = true,
        minSize = ModuleSize(162, 54),
        maxSize = ModuleSize(162, 54),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(162, 54),
    ),
    INVENTORY_HOTBAR(
        stableId = "inventory_hotbar",
        titleTranslationKey = "screen.latticeui.module.inventory_hotbar",
        addTranslationKey = "screen.latticeui.manage.add_inventory_hotbar",
        singleton = true,
        minSize = ModuleSize(162, 18),
        maxSize = ModuleSize(162, 18),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(162, 18),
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
    INVENTORY_EQUIPMENT(
        stableId = "inventory_equipment",
        titleTranslationKey = "screen.latticeui.module.inventory_equipment",
        addTranslationKey = "screen.latticeui.manage.add_inventory_equipment",
        singleton = true,
        minSize = ModuleSize(18, 18),
        maxSize = ModuleSize(72, 72),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(18, 72),
        variants = listOf(
            ModuleVariant("vertical", "screen.latticeui.manage.equipment_variant.vertical", ModuleSize(18, 72), equipmentCells(1)),
            ModuleVariant("horizontal", "screen.latticeui.manage.equipment_variant.horizontal", ModuleSize(72, 18), equipmentCells(4)),
            ModuleVariant("square", "screen.latticeui.manage.equipment_variant.square", ModuleSize(36, 36), equipmentCells(2)),
        ),
    ),
    INVENTORY_OFFHAND(
        stableId = "inventory_offhand",
        titleTranslationKey = "screen.latticeui.module.inventory_offhand",
        addTranslationKey = "screen.latticeui.manage.add_inventory_offhand",
        singleton = true,
        minSize = ModuleSize(18, 18),
        maxSize = ModuleSize(18, 18),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(18, 18),
    ),
    PLAYER_PREVIEW(
        stableId = "player_preview",
        titleTranslationKey = "screen.latticeui.module.player_preview",
        addTranslationKey = "screen.latticeui.manage.add_player_preview",
        singleton = true,
        minSize = ModuleSize(72, 72),
        maxSize = ModuleSize(72, 72),
        sizeStep = ModuleSize(9, 9),
        defaultSize = ModuleSize(72, 72),
    ),

    ;

    val defaultVariantId: String?
        get() = variants.firstOrNull()?.stableId
}

internal fun ModuleType.supports(variantId: String?, size: ModuleSize): Boolean =
    if (variants.isNotEmpty()) variants.any { it.stableId == variantId && it.size == size }
    else variantId == null && supports(size)

internal fun ModuleType.supports(size: ModuleSize): Boolean =
    (variants.isEmpty() || variants.any { it.size == size }) &&
        size.width in minSize.width..maxSize.width &&
        size.height in minSize.height..maxSize.height &&
        (variants.isNotEmpty() || (size.width - minSize.width) % sizeStep.width == 0 &&
            (size.height - minSize.height) % sizeStep.height == 0)
