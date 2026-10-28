package com.nullsora.latticeui.api

import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.ModuleGridSize
import java.util.Collections

enum class InstancePolicy { SINGLE, MULTIPLE }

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
data class DisplayVariant(val id: String, val titleTranslationKey: String, val footprint: FootprintSpec)

class ModuleDefinition(
    val id: String,
    val titleTranslationKey: String,
    contexts: Set<LayoutKind>,
    val instances: InstancePolicy,
    variants: List<DisplayVariant>,
    val defaultVariantId: String = variants.firstOrNull()?.id.orEmpty(),
    val settings: SettingsSchema = SettingsSchema.EMPTY,
) {
    val contexts: Set<LayoutKind> = Collections.unmodifiableSet(LinkedHashSet(contexts))
    val variants: List<DisplayVariant> = Collections.unmodifiableList(ArrayList(variants))
    val namespace: String get() = id.substringBefore(':')
    val moduleTabTranslationKey: String get() = "screen.$namespace.module_tab"
}
