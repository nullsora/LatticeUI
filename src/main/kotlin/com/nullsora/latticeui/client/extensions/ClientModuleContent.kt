package com.nullsora.latticeui.client.extensions
import com.nullsora.latticeui.client.extensions.settings.settingsPort
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.shared.catalog.ModuleType

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.layout.*
import net.minecraft.network.chat.Component

/** Extension registration, availability-to-layout binding and provider lifetime. Player
 * surface arbitration is supplied by the interaction adapter, never rediscovered here. */
internal class ClientModuleContent(
    private val session: LayoutSession,
    private val kind: LayoutKind,
    private val definitions: ModuleRegistry,
    private val clients: ClientModuleRegistry,
    store: LayoutStore?,
    commandPort: (String, () -> Boolean) -> HostCommandPort,
    live: () -> Boolean,
    pointerOwner: (Double, Double) -> UiSurface?,
    inputAllowed: () -> Boolean,
    nativePage: (Runnable) -> PageOpenResult,
    inventoryHost: ClientModuleInventoryHost? = null,
    cursorHeld: () -> Boolean = { false },
    hoverHost: () -> ModuleInventoryHoverHost? = { null },
    keepContentInEdit: () -> Boolean = { false },
) : AutoCloseable {
    val runtime = ClientModuleRuntime(session, kind, clients, { store?.settingsPort(session, it) }, commandPort,
        live, pointerOwner, { ids ->
            val types = definitions.types.filter { kind in it.allowedKinds &&
                (it in ModuleType.entries || managesCarried(it) || it.definition.id in ids) }
            if (store != null) store.refreshAvailableTypes(session, types)
            else session.refreshAvailableTypes(types) { record ->
                val type = types.firstOrNull { it.definition.id == record.typeId }
                val validation = type?.definition?.settings?.validate(type.definition.settings.version, record.settings?.values ?: emptyMap<String, Any>())
                if (validation is SettingsValidation.Valid) record.copy(settings = validation.settings) else null
            }
        }, inputAllowed, nativePage, inventoryHost, cursorHeld, hoverHost, keepContentInEdit)
    init { ClientModuleDispatcher.attach(runtime) }

    fun availabilitySnapshot(): Map<ModuleType, ModuleAvailability> {
        val cached = runtime.availabilitySnapshot()
        val states = linkedMapOf<ModuleType, ModuleAvailability>()
        definitions.types.filter { kind in it.allowedKinds }.forEach { type ->
            states[type] = cached[type] ?: when {
                 type in ModuleType.entries || managesCarried(type) -> ModuleAvailability.Available
                clients.find(type.definition.id) == null -> ModuleAvailability.Unavailable(
                    Component.translatableWithFallback("screen.latticeui.module.client_missing",
                        "No client display provider is registered. A client integration must register one before this module can be displayed."))
                else -> ModuleAvailability.Waiting(Component.translatableWithFallback("screen.latticeui.module.client_waiting",
                    "Waiting for the client availability cache to be updated."))
            }
        }
        return java.util.Collections.unmodifiableMap(states)
    }
    override fun close() { ClientModuleDispatcher.detach(runtime); runtime.close() }

    companion object {
        private val failedInitialAvailability = mutableSetOf<String>()
        private fun managesCarried(type: ModuleType): Boolean =
            type.isCarried && ClientCarriedContainers.registeredModule(type.definition.id)

        fun availableTypes(definitions: ModuleRegistry, clients: ClientModuleRegistry, kind: LayoutKind): List<ModuleType> =
            definitions.types.filter { type ->
                if (kind !in type.allowedKinds) return@filter false
                if (type in ModuleType.entries || managesCarried(type)) return@filter true
                val source = clients.find(type.definition.id)?.availability ?: return@filter false
                try { source.read(kind) == ModuleAvailability.Available }
                catch (failure: Throwable) {
                    if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                    if (failedInitialAvailability.add(type.definition.id)) com.mojang.logging.LogUtils.getLogger().warn(
                        "LatticeUI omitted module {} after its initial availability read failed", type.definition.id, failure)
                    false
                }
            }
    }
}
