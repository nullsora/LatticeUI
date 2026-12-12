package com.nullsora.latticeui.shared.carried

import net.minecraft.resources.ResourceLocation

/** A position relative to the current player, never a grant or an item identity. */
data class SourceAddress @JvmOverloads constructor(val domain: ResourceLocation, val position: Int, val qualifier: String = "")

const val MAX_SOURCE_QUALIFIER_LENGTH = 128

internal fun SourceAddress.validShape(): Boolean =
    domain.toString().length <= MAX_CARRIED_RESOURCE_LENGTH &&
        qualifier.length <= MAX_SOURCE_QUALIFIER_LENGTH &&
        qualifier.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.:/-" }
