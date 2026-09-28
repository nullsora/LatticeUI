package com.nullsora.latticeui.layout

/** Registration-time footprint in layout-grid units; persisted and rendered sizes remain GUI pixels. */
data class ModuleGridSize(val widthUnits: Int, val heightUnits: Int) {
    init {
        require(widthUnits > 0 && heightUnits > 0)
    }

    fun toPixels(): ModuleSize = ModuleSize(Math.multiplyExact(widthUnits, GRID_SIZE.toInt()),
        Math.multiplyExact(heightUnits, GRID_SIZE.toInt()))
}

/** A named module arrangement, independent of its footprint (two variants may share a size). */
data class ModuleVariant(
    val stableId: String,
    val titleTranslationKey: String,
    val gridSize: ModuleGridSize,
    /** Ordered local slot positions; equipment uses 18px units, crafting uses 9px half-grid units. */
    val slotCells: List<ModuleSlotCell> = emptyList(),
) {
    val size: ModuleSize = gridSize.toPixels()
}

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
    val minGridSize: ModuleGridSize,
    val maxGridSize: ModuleGridSize,
    val stepGridSize: ModuleGridSize,
    val defaultGridSize: ModuleGridSize,
    val variants: List<ModuleVariant> = emptyList(),
    /** Explicit layout contexts; this release has only backpack module definitions. */
    val allowedKinds: Set<LayoutKind> = setOf(LayoutKind.BACKPACK),
) {
    INVENTORY_MAIN(
        stableId = "inventory_main",
        titleTranslationKey = "screen.latticeui.module.inventory_main",
        addTranslationKey = "screen.latticeui.manage.add_inventory_main",
        singleton = true,
        minGridSize = ModuleGridSize(18, 6),
        maxGridSize = ModuleGridSize(18, 6),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(18, 6),
    ),
    INVENTORY_HOTBAR(
        stableId = "inventory_hotbar",
        titleTranslationKey = "screen.latticeui.module.inventory_hotbar",
        addTranslationKey = "screen.latticeui.manage.add_inventory_hotbar",
        singleton = true,
        minGridSize = ModuleGridSize(18, 2),
        maxGridSize = ModuleGridSize(18, 2),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(18, 2),
    ),
    INVENTORY_CONTROLS(
        stableId = "inventory_controls",
        titleTranslationKey = "screen.latticeui.module.inventory_controls",
        addTranslationKey = "screen.latticeui.module.inventory_controls",
        singleton = true,
        minGridSize = ModuleGridSize(4, 7),
        maxGridSize = ModuleGridSize(4, 7),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(4, 7),
    ),
    INVENTORY_EQUIPMENT(
        stableId = "inventory_equipment",
        titleTranslationKey = "screen.latticeui.module.inventory_equipment",
        addTranslationKey = "screen.latticeui.manage.add_inventory_equipment",
        singleton = true,
        minGridSize = ModuleGridSize(2, 2),
        maxGridSize = ModuleGridSize(8, 8),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(2, 8),
        variants = listOf(
            ModuleVariant("vertical", "screen.latticeui.manage.equipment_variant.vertical", ModuleGridSize(2, 8), equipmentCells(1)),
            ModuleVariant("horizontal", "screen.latticeui.manage.equipment_variant.horizontal", ModuleGridSize(8, 2), equipmentCells(4)),
            ModuleVariant("square", "screen.latticeui.manage.equipment_variant.square", ModuleGridSize(4, 4), equipmentCells(2)),
        ),
    ),
    INVENTORY_OFFHAND(
        stableId = "inventory_offhand",
        titleTranslationKey = "screen.latticeui.module.inventory_offhand",
        addTranslationKey = "screen.latticeui.manage.add_inventory_offhand",
        singleton = true,
        minGridSize = ModuleGridSize(2, 2),
        maxGridSize = ModuleGridSize(2, 2),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(2, 2),
    ),
    PLAYER_PREVIEW(
        stableId = "player_preview",
        titleTranslationKey = "screen.latticeui.module.player_preview",
        addTranslationKey = "screen.latticeui.manage.add_player_preview",
        singleton = true,
        minGridSize = ModuleGridSize(6, 8),
        maxGridSize = ModuleGridSize(6, 8),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(6, 8),
    ),
    INVENTORY_CRAFTING(
        stableId = "inventory_crafting",
        titleTranslationKey = "screen.latticeui.module.inventory_crafting",
        addTranslationKey = "screen.latticeui.manage.add_inventory_crafting",
        singleton = true,
        minGridSize = ModuleGridSize(4, 4),
        maxGridSize = ModuleGridSize(8, 8),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(8, 4),
        variants = listOf(
            ModuleVariant("horizontal", "screen.latticeui.manage.crafting_variant.horizontal", ModuleGridSize(8, 4),
                listOf(ModuleSlotCell(6, 1), ModuleSlotCell(0, 0), ModuleSlotCell(2, 0),
                    ModuleSlotCell(0, 2), ModuleSlotCell(2, 2))),
            ModuleVariant("vertical", "screen.latticeui.manage.crafting_variant.vertical", ModuleGridSize(4, 8),
                listOf(ModuleSlotCell(1, 6), ModuleSlotCell(0, 0), ModuleSlotCell(2, 0),
                    ModuleSlotCell(0, 2), ModuleSlotCell(2, 2))),
        ),
    ),

    ;

    val minSize: ModuleSize = minGridSize.toPixels()
    val maxSize: ModuleSize = maxGridSize.toPixels()
    val sizeStep: ModuleSize = stepGridSize.toPixels()
    val defaultSize: ModuleSize = defaultGridSize.toPixels()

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
