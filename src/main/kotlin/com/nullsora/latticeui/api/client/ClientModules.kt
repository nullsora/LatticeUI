package com.nullsora.latticeui.api.client

import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.InstancePolicy
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import java.util.Collections

/** Lightweight type availability, readable before creating any instance or querying an index. */
interface ClientModuleAvailability {
    /** Core dispatcher calls once per shared client token, even with every instance asleep. Never render. */
    fun advanceTick(clientTick: Long) {}
    fun read(kind: LayoutKind): ModuleAvailability
    /** Publish changes on the client thread; closing detaches the listener. */
    fun listen(changed: Runnable): AutoCloseable

    companion object {
        @JvmField val ALWAYS_AVAILABLE: ClientModuleAvailability = object : ClientModuleAvailability {
            override fun read(kind: LayoutKind): ModuleAvailability = ModuleAvailability.Available
            override fun listen(changed: Runnable): AutoCloseable = AutoCloseable {}
        }
    }
}

sealed interface ModuleAvailability {
    data object Available : ModuleAvailability
    data class Waiting(val reason: Component) : ModuleAvailability
    data class Unavailable(val reason: Component) : ModuleAvailability
}

/** Live ARGB multiplier for a module's backing and decorative rim, including edit previews.
 * Publish on the client thread before rendering. May be shared by types using the same theme. */
class ModuleFrameTint(var argb: Int = -1)

class ClientModuleRegistration internal constructor(
    val type: ModuleType,
    val factory: ClientModuleFactory,
    val availability: ClientModuleAvailability,
    val skin: ResourceLocation?,
    variantSkins: Map<String, ResourceLocation>,
    val inventory: Boolean,
    val cursorOnly: Boolean = false,
    val frameTint: ModuleFrameTint? = null,
    /** Item registry ID; available even when a saved window has never been expanded. */
    val taskbarIcon: ResourceLocation? = null,
) {
    val variantSkins: Map<String, ResourceLocation> = Collections.unmodifiableMap(LinkedHashMap(variantSkins))
    fun skinFor(variant: String?): ResourceLocation? = variantSkins[variant] ?: skin
}

enum class ClientModuleRegistrationFailure { DUPLICATE_ID, MISSING_DEFINITION, INVALID_VARIANT, INVALID_INVENTORY, FROZEN }
sealed interface ClientModuleRegistrationResult {
    data class Registered(val registration: ClientModuleRegistration) : ClientModuleRegistrationResult
    data class Rejected(val reason: ClientModuleRegistrationFailure) : ClientModuleRegistrationResult
}

/** Frozen factories, not frozen availability. Injected directories do not mutate production. */
class ClientModuleRegistry private constructor(entries: List<ClientModuleRegistration>) {
    val entries: List<ClientModuleRegistration> = Collections.unmodifiableList(ArrayList(entries))
    fun find(typeId: String): ClientModuleRegistration? = entries.firstOrNull { it.type.stableId == typeId }

    class Builder(private val findDefinition: (String) -> ModuleType?) {
        constructor(registry: ModuleRegistry) : this(registry::find)

        private val entries = mutableListOf<ClientModuleRegistration>()
        private var frozen: ClientModuleRegistry? = null

        @Synchronized fun register(
            typeId: String,
            factory: ClientModuleFactory,
            availability: ClientModuleAvailability = ClientModuleAvailability.ALWAYS_AVAILABLE,
            skin: ResourceLocation? = null,
            variantSkins: Map<String, ResourceLocation> = emptyMap(),
            inventory: Boolean = false,
            cursorOnly: Boolean = false,
            frameTint: ModuleFrameTint? = null,
            taskbarIcon: ResourceLocation? = null,
        ): ClientModuleRegistrationResult {
            if (frozen != null) return ClientModuleRegistrationResult.Rejected(ClientModuleRegistrationFailure.FROZEN)
            if (entries.any { it.type.definition.id == typeId }) {
                return ClientModuleRegistrationResult.Rejected(ClientModuleRegistrationFailure.DUPLICATE_ID)
            }
            val type = findDefinition(typeId)
                ?: return ClientModuleRegistrationResult.Rejected(ClientModuleRegistrationFailure.MISSING_DEFINITION)
            if (variantSkins.keys.any { key -> type.variants.none { it.stableId == key } })
                return ClientModuleRegistrationResult.Rejected(ClientModuleRegistrationFailure.INVALID_VARIANT)
            if (inventory && (cursorOnly || type.definition.instances != InstancePolicy.SINGLE))
                return ClientModuleRegistrationResult.Rejected(ClientModuleRegistrationFailure.INVALID_INVENTORY)
            val entry = ClientModuleRegistration(type, factory, availability, skin, variantSkins, inventory, cursorOnly, frameTint, taskbarIcon)
            entries += entry
            return ClientModuleRegistrationResult.Registered(entry)
        }

        @Synchronized fun freeze(): ClientModuleRegistry = frozen ?: ClientModuleRegistry(entries).also { frozen = it }
    }
}

/** Call only from client-side constructor/setup. Registration does not freeze common definitions. */
object ClientModules {
    private val production = ClientModuleRegistry.Builder(ModuleRegistries::find)

    @JvmStatic @JvmOverloads fun register(
        typeId: String,
        factory: ClientModuleFactory,
        availability: ClientModuleAvailability = ClientModuleAvailability.ALWAYS_AVAILABLE,
        skin: ResourceLocation? = null,
        variantSkins: Map<String, ResourceLocation> = emptyMap(),
        inventory: Boolean = false,
        cursorOnly: Boolean = false,
        frameTint: ModuleFrameTint? = null,
        taskbarIcon: ResourceLocation? = null,
    ): ClientModuleRegistrationResult = production.register(typeId, factory, availability, skin, variantSkins, inventory, cursorOnly, frameTint, taskbarIcon)

    /** First actual client layout opening freezes both directories after provider setup. */
    @JvmStatic fun snapshot(): ClientModuleRegistry {
        ModuleRegistries.snapshot()
        return production.freeze()
    }
}
