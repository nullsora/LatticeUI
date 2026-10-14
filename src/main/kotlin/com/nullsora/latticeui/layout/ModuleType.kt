package com.nullsora.latticeui.layout

internal const val MODULE_SLOT_SIZE = 18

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
    val expectedSlotCount: Int,
    /** Ordered 18x18 slot positions in module-local GUI logical pixels. */
    val slotOffsets: List<ModuleSlotOffset>,
) {
    val size: ModuleSize = gridSize.toPixels()

    init {
        require(expectedSlotCount >= 0 && slotOffsets.size == expectedSlotCount) {
            "Variant $stableId needs $expectedSlotCount slot offsets"
        }
        require(slotOffsets.all { it.x >= 0 && it.y >= 0 &&
            it.x.toLong() + MODULE_SLOT_SIZE <= size.width && it.y.toLong() + MODULE_SLOT_SIZE <= size.height }) {
            "Variant $stableId has a slot outside its footprint"
        }
    }
}

data class ModuleSlotOffset(val x: Int, val y: Int)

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
    private val nativeSlotCount: Int = 0,
    /** Explicit layout contexts; native player inventory views remain backpack-only. */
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
        allowedKinds = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        titleTranslationKey = "screen.latticeui.module.inventory_controls",
        addTranslationKey = "screen.latticeui.module.inventory_controls",
        singleton = true,
        minGridSize = ModuleGridSize(2, 2),
        maxGridSize = ModuleGridSize(7, 7),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(4, 7),
        variants = listOf(
            ModuleVariant("standard_vertical", "screen.latticeui.manage.controls_variant.standard_vertical", ModuleGridSize(4, 7), 0, emptyList()),
            ModuleVariant("standard_horizontal", "screen.latticeui.manage.controls_variant.standard_horizontal", ModuleGridSize(7, 4), 0, emptyList()),
            ModuleVariant("compact_horizontal", "screen.latticeui.manage.controls_variant.compact_horizontal", ModuleGridSize(4, 2), 0, emptyList()),
            ModuleVariant("compact_vertical", "screen.latticeui.manage.controls_variant.compact_vertical", ModuleGridSize(2, 4), 0, emptyList()),
        ),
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
        nativeSlotCount = 4,
        variants = listOf(
            ModuleVariant("vertical", "screen.latticeui.manage.equipment_variant.vertical", ModuleGridSize(2, 8), 4,
                listOf(ModuleSlotOffset(0, 0), ModuleSlotOffset(0, 18), ModuleSlotOffset(0, 36), ModuleSlotOffset(0, 54))),
            ModuleVariant("horizontal", "screen.latticeui.manage.equipment_variant.horizontal", ModuleGridSize(8, 2), 4,
                listOf(ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0), ModuleSlotOffset(36, 0), ModuleSlotOffset(54, 0))),
            ModuleVariant("square", "screen.latticeui.manage.equipment_variant.square", ModuleGridSize(4, 4), 4,
                listOf(ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0), ModuleSlotOffset(0, 18), ModuleSlotOffset(18, 18))),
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
        nativeSlotCount = 5,
        variants = listOf(
            ModuleVariant("horizontal", "screen.latticeui.manage.crafting_variant.horizontal", ModuleGridSize(8, 4), 5,
                listOf(ModuleSlotOffset(54, 9), ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0),
                    ModuleSlotOffset(0, 18), ModuleSlotOffset(18, 18))),
            ModuleVariant("vertical", "screen.latticeui.manage.crafting_variant.vertical", ModuleGridSize(4, 8), 5,
                listOf(ModuleSlotOffset(9, 54), ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0),
                    ModuleSlotOffset(0, 18), ModuleSlotOffset(18, 18))),
        ),
    ),
    CARRIED_SHULKER(
        stableId = "carried_shulker",
        allowedKinds = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        titleTranslationKey = "screen.latticeui.module.carried_shulker",
        addTranslationKey = "screen.latticeui.module.carried_shulker",
        singleton = false,
        minGridSize = ModuleGridSize(18, 6),
        maxGridSize = ModuleGridSize(18, 7),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(18, 7),
        nativeSlotCount = 27,
        variants = listOf(
            ModuleVariant("titled", "screen.latticeui.carried_container.titled", ModuleGridSize(18, 7), 27,
                (0 until 27).map { ModuleSlotOffset(it % 9 * 18, it / 9 * 18 + 9) }),
            ModuleVariant("untitled", "screen.latticeui.carried_container.untitled", ModuleGridSize(18, 6), 27,
                (0 until 27).map { ModuleSlotOffset(it % 9 * 18, it / 9 * 18) }),
        ),
    ),

    CARRIED_ENDER(
        stableId = "carried_ender",
        allowedKinds = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        titleTranslationKey = "screen.latticeui.module.carried_ender",
        addTranslationKey = "screen.latticeui.module.carried_ender",
        singleton = true,
        minGridSize = ModuleGridSize(18, 6),
        maxGridSize = ModuleGridSize(18, 7),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(18, 7),
        nativeSlotCount = 27,
        variants = CARRIED_SHULKER.variants,
    ),
    ;

    init {
        require(variants.all { it.expectedSlotCount == nativeSlotCount }) {
            "Variants for $stableId must declare $nativeSlotCount native slots"
        }
    }

    val minSize: ModuleSize = minGridSize.toPixels()
    val maxSize: ModuleSize = maxGridSize.toPixels()
    val sizeStep: ModuleSize = stepGridSize.toPixels()
    val defaultSize: ModuleSize = defaultGridSize.toPixels()

    val defaultVariantId: String?
        get() = variants.firstOrNull()?.stableId

    val isCarried: Boolean get() = this == CARRIED_SHULKER || this == CARRIED_ENDER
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
