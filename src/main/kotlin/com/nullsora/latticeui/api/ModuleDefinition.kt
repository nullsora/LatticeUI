package com.nullsora.latticeui.api

import java.util.Collections

enum class InstancePolicy { SINGLE, MULTIPLE }

enum class ModuleTitleDisplay(val id: String) {
    ALWAYS("always"),
    ON_HOVER("on_hover"),
}

/** Legal content sizes in grid units; a permanently displayed title adds a separate grid row. */
sealed interface FootprintSpec {
    data class Resizable(
        val minimum: ModuleGridSize,
        val maximum: ModuleGridSize,
        val step: ModuleGridSize,
        val default: ModuleGridSize,
    ) : FootprintSpec

    data class Fixed(val size: ModuleGridSize) : FootprintSpec
}

/** Display variants deliberately have no native slot count or source-access capabilities. */
data class DisplayVariant(val id: String, val titleTranslationKey: String, val footprint: FootprintSpec,
    val contexts: Set<LayoutKind> = LayoutKind.entries.toSet())

/** Variant pickers preserve declaration order within each layout; pin the default by ID when reordering. */
class ModuleDefinition(
    val id: String,
    val titleTranslationKey: String,
    contexts: Set<LayoutKind>,
    val instances: InstancePolicy,
    variants: List<DisplayVariant>,
    val defaultVariantId: String = variants.firstOrNull()?.id.orEmpty(),
    val settings: SettingsSchema = SettingsSchema.EMPTY,
    val supportsHoverTitle: Boolean = false,
    val defaultTitleDisplay: ModuleTitleDisplay = ModuleTitleDisplay.ALWAYS,
    /** A source-only layout module, never manually added or included in layout sharing. */
    val carried: Boolean = false,
) {
    val contexts: Set<LayoutKind> = Collections.unmodifiableSet(LinkedHashSet(contexts))
    val variants: List<DisplayVariant> = Collections.unmodifiableList(variants.map {
        it.copy(contexts = Collections.unmodifiableSet(LinkedHashSet(it.contexts)))
    })
    val namespace: String get() = id.substringBefore(':')
    val moduleTabTranslationKey: String get() = "screen.$namespace.module_tab"
}
