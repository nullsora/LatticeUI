package com.nullsora.latticeui.shared.catalog
import com.nullsora.latticeui.layout.ModuleSize

import com.nullsora.latticeui.api.*

internal const val MODULE_SLOT_SIZE = 18

/** A named module arrangement, independent of its footprint (two variants may share a size). */
data class ModuleVariant(
    val stableId: String,
    val titleTranslationKey: String,
    val footprint: FootprintSpec,
    val expectedSlotCount: Int,
    /** Ordered 18x18 slot positions in module-local GUI logical pixels. */
    val slotOffsets: List<ModuleSlotOffset>,
    val contexts: Set<LayoutKind> = LayoutKind.entries.toSet(),
) {
    val gridSize: ModuleGridSize get() = when (val rule = footprint) {
        is FootprintSpec.Fixed -> rule.size
        is FootprintSpec.Resizable -> rule.default
    }
    val minGridSize: ModuleGridSize get() = when (val rule = footprint) {
        is FootprintSpec.Fixed -> rule.size
        is FootprintSpec.Resizable -> rule.minimum
    }
    val maxGridSize: ModuleGridSize get() = when (val rule = footprint) {
        is FootprintSpec.Fixed -> rule.size
        is FootprintSpec.Resizable -> rule.maximum
    }
    val stepGridSize: ModuleGridSize get() = when (val rule = footprint) {
        is FootprintSpec.Fixed -> ModuleGridSize(1, 1)
        is FootprintSpec.Resizable -> rule.step
    }
    val size: ModuleSize = gridSize.toPixels()
    val minSize: ModuleSize get() = minGridSize.toPixels()
    val maxSize: ModuleSize get() = maxGridSize.toPixels()
    val sizeStep: ModuleSize get() = stepGridSize.toPixels()

    init {
        require(expectedSlotCount >= 0 && slotOffsets.size == expectedSlotCount &&
            (expectedSlotCount == 0 || footprint is FootprintSpec.Fixed)) {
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
    variants: List<ModuleVariant>,
    private val nativeSlotCount: Int = 0,
    /** Explicit layout contexts; native player inventory views remain backpack-only. */
    allowedKinds: Set<LayoutKind> = setOf(LayoutKind.BACKPACK),
    private val externalDefinition: ModuleDefinition? = null,
    val defaultVariantId: String = variants.single().stableId,
    val supportsHoverTitle: Boolean = true,
    val defaultTitleDisplay: ModuleTitleDisplay = ModuleTitleDisplay.ON_HOVER,
    val isCarried: Boolean = false,
) {
    val variants: List<ModuleVariant> = java.util.Collections.unmodifiableList(variants.map {
        it.copy(contexts = java.util.Collections.unmodifiableSet(LinkedHashSet(it.contexts)))
    })
    val allowedKinds: Set<LayoutKind> = java.util.Collections.unmodifiableSet(LinkedHashSet(allowedKinds))

    companion object {
    val INVENTORY_MAIN = ModuleType(
        stableId = "inventory_main",
        titleTranslationKey = "screen.latticeui.module.inventory_main",
        addTranslationKey = "screen.latticeui.manage.add_inventory_main",
        singleton = true,
        variants = listOf(ModuleVariant("default", "screen.latticeui.module.inventory_main", FootprintSpec.Fixed(ModuleGridSize(18, 6)), 0, emptyList())),
    )
    val INVENTORY_HOTBAR = ModuleType(
        stableId = "inventory_hotbar",
        titleTranslationKey = "screen.latticeui.module.inventory_hotbar",
        addTranslationKey = "screen.latticeui.manage.add_inventory_hotbar",
        singleton = true,
        variants = listOf(ModuleVariant("default", "screen.latticeui.module.inventory_hotbar", FootprintSpec.Fixed(ModuleGridSize(18, 2)), 0, emptyList())),
    )
    val INVENTORY_CONTROLS = ModuleType(
        stableId = "inventory_controls",
        allowedKinds = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        titleTranslationKey = "screen.latticeui.module.inventory_controls",
        addTranslationKey = "screen.latticeui.module.inventory_controls",
        singleton = true,
        variants = ControlModuleLayout.entries.map { it.variant },
        defaultVariantId = ControlModuleLayout.ROOMY.variant.stableId,
    )
    val INVENTORY_EQUIPMENT = ModuleType(
        stableId = "inventory_equipment",
        titleTranslationKey = "screen.latticeui.module.inventory_equipment",
        addTranslationKey = "screen.latticeui.manage.add_inventory_equipment",
        singleton = true,
        nativeSlotCount = 4,
        variants = listOf(
            ModuleVariant("vertical", "screen.latticeui.manage.equipment_variant.vertical", FootprintSpec.Fixed(ModuleGridSize(2, 8)), 4,
                listOf(ModuleSlotOffset(0, 0), ModuleSlotOffset(0, 18), ModuleSlotOffset(0, 36), ModuleSlotOffset(0, 54))),
            ModuleVariant("horizontal", "screen.latticeui.manage.equipment_variant.horizontal", FootprintSpec.Fixed(ModuleGridSize(8, 2)), 4,
                listOf(ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0), ModuleSlotOffset(36, 0), ModuleSlotOffset(54, 0))),
            ModuleVariant("square", "screen.latticeui.manage.equipment_variant.square", FootprintSpec.Fixed(ModuleGridSize(4, 4)), 4,
                listOf(ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0), ModuleSlotOffset(0, 18), ModuleSlotOffset(18, 18))),
        ),
        defaultVariantId = "vertical",
    )
    val INVENTORY_OFFHAND = ModuleType(
        stableId = "inventory_offhand",
        titleTranslationKey = "screen.latticeui.module.inventory_offhand",
        addTranslationKey = "screen.latticeui.manage.add_inventory_offhand",
        singleton = true,
        variants = listOf(ModuleVariant("default", "screen.latticeui.module.inventory_offhand", FootprintSpec.Fixed(ModuleGridSize(2, 2)), 0, emptyList())),
    )
    val PLAYER_PREVIEW = ModuleType(
        stableId = "player_preview",
        titleTranslationKey = "screen.latticeui.module.player_preview",
        addTranslationKey = "screen.latticeui.manage.add_player_preview",
        singleton = true,
        variants = listOf(ModuleVariant("default", "screen.latticeui.module.player_preview", FootprintSpec.Fixed(ModuleGridSize(6, 8)), 0, emptyList())),
    )
    val INVENTORY_CRAFTING = ModuleType(
        stableId = "inventory_crafting",
        titleTranslationKey = "screen.latticeui.module.inventory_crafting",
        addTranslationKey = "screen.latticeui.manage.add_inventory_crafting",
        singleton = true,
        nativeSlotCount = 5,
        variants = listOf(
            ModuleVariant("vertical", "screen.latticeui.manage.crafting_variant.vertical", FootprintSpec.Fixed(ModuleGridSize(4, 8)), 5,
                listOf(ModuleSlotOffset(9, 54), ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0),
                    ModuleSlotOffset(0, 18), ModuleSlotOffset(18, 18))),
            ModuleVariant("horizontal", "screen.latticeui.manage.crafting_variant.horizontal", FootprintSpec.Fixed(ModuleGridSize(8, 4)), 5,
                listOf(ModuleSlotOffset(54, 9), ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0),
                    ModuleSlotOffset(0, 18), ModuleSlotOffset(18, 18))),
        ),
        defaultVariantId = "horizontal",
    )
    val CARRIED_SHULKER = ModuleType(
        stableId = "carried_shulker",
        allowedKinds = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        titleTranslationKey = "screen.latticeui.module.carried_shulker",
        addTranslationKey = "screen.latticeui.module.carried_shulker",
        singleton = false,
        nativeSlotCount = 27,
        variants = listOf(
            ModuleVariant("default", "screen.latticeui.module.carried_shulker", FootprintSpec.Fixed(ModuleGridSize(18, 6)), 27,
                (0 until 27).map { ModuleSlotOffset(it % 9 * 18, it / 9 * 18) }),
        ),
        defaultTitleDisplay = ModuleTitleDisplay.ALWAYS,
        isCarried = true,
    )

    val CARRIED_ENDER = ModuleType(
        stableId = "carried_ender",
        allowedKinds = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        titleTranslationKey = "screen.latticeui.module.carried_ender",
        addTranslationKey = "screen.latticeui.module.carried_ender",
        singleton = true,
        nativeSlotCount = 27,
        variants = CARRIED_SHULKER.variants.map { it.copy(titleTranslationKey = "screen.latticeui.module.carried_ender") },
        defaultTitleDisplay = ModuleTitleDisplay.ALWAYS,
        isCarried = true,
    )

    /** Built-ins only, retained for existing inventory implementations; not the registration catalog. */
    val entries: List<ModuleType> = java.util.Collections.unmodifiableList(listOf(INVENTORY_MAIN, INVENTORY_HOTBAR,
        INVENTORY_CONTROLS, INVENTORY_EQUIPMENT, INVENTORY_OFFHAND, PLAYER_PREVIEW, INVENTORY_CRAFTING,
        CARRIED_SHULKER, CARRIED_ENDER))

    internal fun fromDefinition(definition: ModuleDefinition): ModuleType {
        require(definition.id.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) && definition.id.length <= 96)
        require(definition.titleTranslationKey.length in 1..256 && definition.contexts.isNotEmpty())
        val variants = definition.variants
        require(variants.size in 1..64 && variants.any { it.id == definition.defaultVariantId })
        require(variants.map { it.id }.distinct().size == variants.size)
        require(variants.all { it.id.matches(Regex("[a-z0-9_.-]{1,64}")) && it.titleTranslationKey.length in 1..256 })
        variants.forEach { variant ->
            require(variant.contexts.isNotEmpty() && variant.contexts.any { it in definition.contexts })
            when (val rule = variant.footprint) {
                is FootprintSpec.Fixed -> require(rule.size.widthUnits in 1..455 && rule.size.heightUnits in 1..455)
                is FootprintSpec.Resizable -> {
                    val (minimum, maximum, step, default) = rule
                    require(listOf(minimum, maximum, step, default).all { it.widthUnits in 1..455 && it.heightUnits in 1..455 })
                    require(minimum.widthUnits <= maximum.widthUnits && minimum.heightUnits <= maximum.heightUnits)
                    require(default.widthUnits in minimum.widthUnits..maximum.widthUnits && default.heightUnits in minimum.heightUnits..maximum.heightUnits)
                    require((default.widthUnits - minimum.widthUnits) % step.widthUnits == 0 && (default.heightUnits - minimum.heightUnits) % step.heightUnits == 0)
                }
            }
        }
        return ModuleType(definition.id, definition.titleTranslationKey, definition.titleTranslationKey,
            definition.instances == InstancePolicy.SINGLE,
            variants.map { ModuleVariant(it.id, it.titleTranslationKey, it.footprint, 0, emptyList(), it.contexts.toSet()) },
            allowedKinds = definition.contexts, externalDefinition = definition, defaultVariantId = definition.defaultVariantId,
             supportsHoverTitle = definition.supportsHoverTitle, defaultTitleDisplay = definition.defaultTitleDisplay,
             isCarried = definition.carried)
    }
    }

    val definition: ModuleDefinition by lazy {
        externalDefinition ?: ModuleDefinition("latticeui:$stableId", titleTranslationKey, allowedKinds,
            if (singleton) InstancePolicy.SINGLE else InstancePolicy.MULTIPLE,
            variants.map { DisplayVariant(it.stableId, it.titleTranslationKey, it.footprint, it.contexts) }, defaultVariantId,
             supportsHoverTitle = supportsHoverTitle, defaultTitleDisplay = defaultTitleDisplay, carried = isCarried)
    }

    init {
        require(variants.any { it.stableId == defaultVariantId }) { "Unknown default variant $defaultVariantId for $stableId" }
        require(supports(defaultTitleDisplay)) { "Unsupported default title display for $stableId" }
        require(allowedKinds.all { kind -> variants.any { kind in it.contexts } })
        require(variants.all { it.expectedSlotCount == nativeSlotCount }) {
            "Variants for $stableId must declare $nativeSlotCount native slots"
        }
    }

    val namespace: String get() = definition.namespace
    internal val isCarriedExtension get() = isCarried && externalDefinition != null
    val moduleTabTranslationKey: String get() = definition.moduleTabTranslationKey
    val defaultVariant: ModuleVariant get() = variants.single { it.stableId == defaultVariantId }
    /** Both variant pickers use declaration order after filtering the current layout. */
    fun variantsFor(kind: LayoutKind): List<ModuleVariant> =
        if (kind in allowedKinds) variants.filter { kind in it.contexts } else emptyList()
    fun defaultVariantFor(kind: LayoutKind): ModuleVariant = variantsFor(kind).let { available ->
        available.firstOrNull { it.stableId == defaultVariantId } ?: available.first()
    }
    /** Default-variant summaries only; current-instance constraints live on its selected variant. */
    val minGridSize: ModuleGridSize get() = defaultVariant.minGridSize
    val maxGridSize: ModuleGridSize get() = defaultVariant.maxGridSize
    val stepGridSize: ModuleGridSize get() = defaultVariant.stepGridSize
    val defaultGridSize: ModuleGridSize get() = defaultVariant.gridSize
    val minSize: ModuleSize = minGridSize.toPixels()
    val maxSize: ModuleSize = maxGridSize.toPixels()
    val sizeStep: ModuleSize = stepGridSize.toPixels()
    val defaultSize: ModuleSize = defaultGridSize.toPixels()

    internal fun supports(titleDisplay: ModuleTitleDisplay): Boolean =
        titleDisplay == ModuleTitleDisplay.ALWAYS || supportsHoverTitle
}

internal fun ModuleType.supports(kind: LayoutKind, variantId: String?, size: ModuleSize): Boolean =
    variantsFor(kind).any { it.stableId == variantId && it.supports(size) }

internal fun ModuleVariant.supports(size: ModuleSize): Boolean =
        size.width in minSize.width..maxSize.width &&
        size.height in minSize.height..maxSize.height &&
        (size.width - minSize.width) % sizeStep.width == 0 &&
        (size.height - minSize.height) % sizeStep.height == 0

/** Preserve legal sizes; otherwise clamp each axis and snap down from the target minimum. */
internal fun ModuleVariant.sizeForSwitch(current: ModuleSize): ModuleSize {
    fun axis(value: Int, minimum: Int, maximum: Int, step: Int): Int =
        minimum + (value.coerceIn(minimum, maximum) - minimum) / step * step
    return ModuleSize(axis(current.width, minSize.width, maxSize.width, sizeStep.width),
        axis(current.height, minSize.height, maxSize.height, sizeStep.height))
}
