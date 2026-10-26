package com.nullsora.latticeui.layout

import com.nullsora.latticeui.api.*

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
class ModuleType private constructor(
    val stableId: String,
    val titleTranslationKey: String,
    val addTranslationKey: String,
    val singleton: Boolean,
    val minGridSize: ModuleGridSize,
    val maxGridSize: ModuleGridSize,
    val stepGridSize: ModuleGridSize,
    val defaultGridSize: ModuleGridSize,
    variants: List<ModuleVariant> = emptyList(),
    private val nativeSlotCount: Int = 0,
    /** Explicit layout contexts; native player inventory views remain backpack-only. */
    allowedKinds: Set<LayoutKind> = setOf(LayoutKind.BACKPACK),
    private val externalDefinition: ModuleDefinition? = null,
) {
    val variants: List<ModuleVariant> = java.util.Collections.unmodifiableList(ArrayList(variants))
    val allowedKinds: Set<LayoutKind> = java.util.Collections.unmodifiableSet(LinkedHashSet(allowedKinds))

    companion object {
    val INVENTORY_MAIN = ModuleType(
        stableId = "inventory_main",
        titleTranslationKey = "screen.latticeui.module.inventory_main",
        addTranslationKey = "screen.latticeui.manage.add_inventory_main",
        singleton = true,
        minGridSize = ModuleGridSize(18, 6),
        maxGridSize = ModuleGridSize(18, 6),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(18, 6),
    )
    val INVENTORY_HOTBAR = ModuleType(
        stableId = "inventory_hotbar",
        titleTranslationKey = "screen.latticeui.module.inventory_hotbar",
        addTranslationKey = "screen.latticeui.manage.add_inventory_hotbar",
        singleton = true,
        minGridSize = ModuleGridSize(18, 2),
        maxGridSize = ModuleGridSize(18, 2),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(18, 2),
    )
    val INVENTORY_CONTROLS = ModuleType(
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
    )
    val INVENTORY_EQUIPMENT = ModuleType(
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
    )
    val INVENTORY_OFFHAND = ModuleType(
        stableId = "inventory_offhand",
        titleTranslationKey = "screen.latticeui.module.inventory_offhand",
        addTranslationKey = "screen.latticeui.manage.add_inventory_offhand",
        singleton = true,
        minGridSize = ModuleGridSize(2, 2),
        maxGridSize = ModuleGridSize(2, 2),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(2, 2),
    )
    val PLAYER_PREVIEW = ModuleType(
        stableId = "player_preview",
        titleTranslationKey = "screen.latticeui.module.player_preview",
        addTranslationKey = "screen.latticeui.manage.add_player_preview",
        singleton = true,
        minGridSize = ModuleGridSize(6, 8),
        maxGridSize = ModuleGridSize(6, 8),
        stepGridSize = ModuleGridSize(1, 1),
        defaultGridSize = ModuleGridSize(6, 8),
    )
    val INVENTORY_CRAFTING = ModuleType(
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
    )
    val CARRIED_SHULKER = ModuleType(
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
    )

    val CARRIED_ENDER = ModuleType(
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
    )

    /** Built-ins only, retained for existing inventory implementations; not the registration catalog. */
    val entries: List<ModuleType> = java.util.Collections.unmodifiableList(listOf(INVENTORY_MAIN, INVENTORY_HOTBAR,
        INVENTORY_CONTROLS, INVENTORY_EQUIPMENT, INVENTORY_OFFHAND, PLAYER_PREVIEW, INVENTORY_CRAFTING,
        CARRIED_SHULKER, CARRIED_ENDER))

    internal fun fromDefinition(definition: ModuleDefinition): ModuleType {
        require(definition.id.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) && definition.id.length <= 96)
        require(definition.titleTranslationKey.length in 1..256 && definition.contexts.isNotEmpty())
        val variants = (definition.footprint as? FootprintSpec.Variants)?.variants.orEmpty()
        val range = definition.footprint as? FootprintSpec.Resizable
        require(range != null || variants.size in 1..64)
        require(variants.map { it.id }.distinct().size == variants.size)
        require(variants.all { it.id.matches(Regex("[a-z0-9_.-]{1,64}")) && it.titleTranslationKey.length in 1..256 })
        val minimum = range?.minimum ?: ModuleGridSize(variants.minOf { it.size.widthUnits }, variants.minOf { it.size.heightUnits })
        val maximum = range?.maximum ?: ModuleGridSize(variants.maxOf { it.size.widthUnits }, variants.maxOf { it.size.heightUnits })
        val step = range?.step ?: ModuleGridSize(1, 1)
        val default = range?.default ?: variants.first().size
        val sizes = listOf(minimum, maximum, step, default) + variants.map { it.size }
        require(sizes.all { it.widthUnits in 1..455 && it.heightUnits in 1..455 })
        require(minimum.widthUnits <= maximum.widthUnits && minimum.heightUnits <= maximum.heightUnits)
        require(default.widthUnits in minimum.widthUnits..maximum.widthUnits && default.heightUnits in minimum.heightUnits..maximum.heightUnits)
        require((default.widthUnits - minimum.widthUnits) % step.widthUnits == 0 && (default.heightUnits - minimum.heightUnits) % step.heightUnits == 0)
        return ModuleType(definition.id, definition.titleTranslationKey, definition.titleTranslationKey,
            definition.instances == InstancePolicy.SINGLE, minimum, maximum, step, default,
            variants.map { ModuleVariant(it.id, it.titleTranslationKey, it.size, 0, emptyList()) },
            allowedKinds = definition.contexts, externalDefinition = definition)
    }
    }

    val definition: ModuleDefinition by lazy {
        externalDefinition ?: ModuleDefinition("latticeui:$stableId", titleTranslationKey, allowedKinds,
            if (singleton) InstancePolicy.SINGLE else InstancePolicy.MULTIPLE,
            if (variants.isEmpty()) FootprintSpec.Resizable(minGridSize, maxGridSize, stepGridSize, defaultGridSize)
            else FootprintSpec.Variants(variants.map { DisplayVariant(it.stableId, it.titleTranslationKey, it.gridSize) }))
    }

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
