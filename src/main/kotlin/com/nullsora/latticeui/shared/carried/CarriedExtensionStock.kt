package com.nullsora.latticeui.shared.carried

import com.nullsora.latticeui.shared.actions.DynamicSlotStock
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import net.minecraft.resources.ResourceLocation

/** Logical source family and compatible presentation identifier. Neither is authorization. */
data class CarriedDescriptor(val family: ResourceLocation, val presentation: ResourceLocation)

enum class CarriedSlotRole { STORAGE, UPGRADE }

data class CarriedSlotStock(val slot: DynamicSlotStock, val role: CarriedSlotRole)

data class CarriedExtensionStock(val descriptor: CarriedDescriptor, val generation: Long,
    val slots: List<CarriedSlotStock>, val metadata: ByteArray) {
    /** Use with HostInventoryIntent.slot = -999, never with a viewport/display index. */
    fun target(token: Long, key: String): DynamicSlotTarget = DynamicSlotTarget(carriedDynamicGroup(token), generation, key)
}

internal const val CARRIED_DYNAMIC_PREFIX = "latticeui:carried/"
internal fun carriedDynamicGroup(token: Long) = "$CARRIED_DYNAMIC_PREFIX$token"
const val MAX_CARRIED_BANKS = 48
const val MAX_CARRIED_EXTENSION_SLOTS = 256
internal const val MAX_CARRIED_RESOURCE_LENGTH = 128
