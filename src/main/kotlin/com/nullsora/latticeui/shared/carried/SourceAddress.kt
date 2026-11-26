package com.nullsora.latticeui.shared.carried

import net.minecraft.resources.ResourceLocation

/** A position relative to the current player, never a grant or an item identity. */
data class SourceAddress(val domain: ResourceLocation, val position: Int)
