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

    class Variants(variants: List<DisplayVariant>) : FootprintSpec {
        val variants: List<DisplayVariant> = Collections.unmodifiableList(ArrayList(variants))
    }
}

/** Display variants deliberately have no native slot count or source-access capabilities. */
data class DisplayVariant(val id: String, val titleTranslationKey: String, val size: ModuleGridSize)

class ModuleDefinition(
    val id: String,
    val titleTranslationKey: String,
    contexts: Set<LayoutKind>,
    val instances: InstancePolicy,
    val footprint: FootprintSpec,
    val settings: SettingsSchema = SettingsSchema.EMPTY,
) {
    val contexts: Set<LayoutKind> = Collections.unmodifiableSet(LinkedHashSet(contexts))
}
