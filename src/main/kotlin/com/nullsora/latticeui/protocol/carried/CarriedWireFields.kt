package com.nullsora.latticeui.protocol.carried

import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_RESOURCE_LENGTH
import com.nullsora.latticeui.shared.carried.MAX_SOURCE_QUALIFIER_LENGTH
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.carried.validShape
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.resources.ResourceLocation

internal fun RegistryFriendlyByteBuf.writeCarriedResource(value: ResourceLocation) {
    writeUtf(value.toString(), MAX_CARRIED_RESOURCE_LENGTH)
}

internal fun RegistryFriendlyByteBuf.readCarriedResource(): ResourceLocation =
    readUtf(MAX_CARRIED_RESOURCE_LENGTH).let { text -> ResourceLocation.parse(text).also { require(it.toString() == text) } }

internal fun RegistryFriendlyByteBuf.writeSource(value: SourceAddress) {
    require(value.validShape())
    writeCarriedResource(value.domain)
    writeVarInt(value.position)
    writeUtf(value.qualifier, MAX_SOURCE_QUALIFIER_LENGTH)
}

internal fun RegistryFriendlyByteBuf.readSource(): SourceAddress =
    SourceAddress(readCarriedResource(), readVarInt(), readUtf(MAX_SOURCE_QUALIFIER_LENGTH)).also { require(it.validShape()) }

internal fun RegistryFriendlyByteBuf.writeCarriedDescriptor(value: CarriedDescriptor) {
    writeCarriedResource(value.family)
    writeCarriedResource(value.presentation)
}

internal fun RegistryFriendlyByteBuf.readCarriedDescriptor() = CarriedDescriptor(readCarriedResource(), readCarriedResource())

internal fun RegistryFriendlyByteBuf.writeOptionalDescriptor(value: CarriedDescriptor?) {
    writeBoolean(value != null)
    if (value != null) writeCarriedDescriptor(value)
}

internal fun RegistryFriendlyByteBuf.readOptionalDescriptor() = if (readBoolean()) readCarriedDescriptor() else null
