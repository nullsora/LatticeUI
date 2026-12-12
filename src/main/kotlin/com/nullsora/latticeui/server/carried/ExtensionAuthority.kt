package com.nullsora.latticeui.server.carried

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.server.carried.ServerCarriedContainerProvider
import com.nullsora.latticeui.api.server.carried.ServerCarriedContainerView
import com.nullsora.latticeui.api.server.carried.ServerCarriedContainers
import com.nullsora.latticeui.api.server.carried.ServerCarriedSource
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.shared.actions.validDynamicSlotKey
import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.shared.carried.CarriedSlotRole
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_EXTENSION_SLOTS
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_RESOURCE_LENGTH
import net.minecraft.resources.ResourceLocation
import java.util.IdentityHashMap

internal class ExtensionAuthority(val descriptor: CarriedDescriptor, private val provider: ServerCarriedContainerProvider) {
    fun eligible(source: ServerCarriedSource): Boolean =
        source.isCurrent() && observe(descriptor.family) { provider.presentation(source)?.isBounded() == true } == true &&
            source.isCurrent()

    fun prepare(source: ServerCarriedSource): Boolean = source.isCurrent() &&
        observe(descriptor.family) { provider.prepare(source) } == true && source.isCurrent()

    /** Outer null means observation failed, not that the upstream ID was unassigned. */
    data class Identity(val value: Any?)

    fun identity(source: ServerCarriedSource): Identity? =
        if (!source.isCurrent()) null else observe(descriptor.family) { Identity(provider.inventoryIdentity(source)) }
            ?.takeIf { source.isCurrent() }

    fun view(source: ServerCarriedSource): ServerCarriedContainerView? =
        if (!source.isCurrent()) null else observe(descriptor.family) {
            provider.view(source)?.takeIf { view ->
                val wrappers = IdentityHashMap<Any, Unit>()
                val keys = hashSetOf<String>()
                view.descriptor.isBounded() && view.slots.size <= MAX_CARRIED_EXTENSION_SLOTS &&
                    view.metadata.size <= ServerModuleSlots.MAX_METADATA_BYTES &&
                    view.slots.all {
                        validDynamicSlotKey(it.entry.key) && keys.add(it.entry.key) &&
                            wrappers.put(it.entry.slot, Unit) == null &&
                            (it.role == CarriedSlotRole.STORAGE || !it.suppliesMaterials)
                    } && source.isCurrent()
            }
        }

    companion object {
        fun qualify(source: ServerCarriedSource, expectedFamily: ResourceLocation? = null): ExtensionAuthority? {
            if (!source.isCurrent() || source.stack.isEmpty) return null
            val providers = ServerCarriedContainers.providers()
            return providers.entries.asSequence().filter { (family, _) -> expectedFamily == null || family == expectedFamily }
                .mapNotNull { (family, provider) ->
                    observe(family) { provider.presentation(source) }?.takeIf { it.isBounded() }?.let {
                        ExtensionAuthority(CarriedDescriptor(family, it), provider)
                    }
                }.take(2).toList().singleOrNull()?.takeIf { source.isCurrent() }
        }

        private fun ResourceLocation.isBounded() = toString().length <= MAX_CARRIED_RESOURCE_LENGTH

        private val warned = mutableSetOf<ResourceLocation>()
        private fun <T> observe(family: ResourceLocation, block: () -> T): T? = try {
            block()
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            if (warned.add(family)) LatticeUI.LOGGER.warn("Carried container family {} could not provide a valid view", family, failure)
            null
        }
    }
}
