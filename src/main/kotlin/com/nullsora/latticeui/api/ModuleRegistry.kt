package com.nullsora.latticeui.api

import com.nullsora.latticeui.shared.catalog.ModuleType
import java.util.Collections

enum class ModuleRegistrationFailure { DUPLICATE_ID, INVALID_DEFINITION, FROZEN }
sealed interface ModuleRegistrationResult {
    data class Registered(val type: ModuleType) : ModuleRegistrationResult
    data class Rejected(val reason: ModuleRegistrationFailure) : ModuleRegistrationResult
}

/** A frozen catalog; injected catalogs never mutate the production catalog. */
class ModuleRegistry private constructor(types: List<ModuleType>) {
    val types: List<ModuleType> = Collections.unmodifiableList(ArrayList(types))
    fun find(id: String): ModuleType? = types.firstOrNull { it.definition.id == id }

    class Builder(includeBuiltIns: Boolean = true) {
        private val types = if (includeBuiltIns) ModuleType.entries.toMutableList() else mutableListOf()
        private var frozen: ModuleRegistry? = null

        /** Registration-time lookup must not freeze other providers out of the directory. */
        @Synchronized fun find(id: String): ModuleType? = types.firstOrNull { it.definition.id == id }

        @Synchronized fun register(definition: ModuleDefinition): ModuleRegistrationResult {
            if (frozen != null) return ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.FROZEN)
            if (types.any { it.definition.id == definition.id }) return ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.DUPLICATE_ID)
            val type = try { ModuleType.fromDefinition(definition) } catch (_: IllegalArgumentException) {
                return ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.INVALID_DEFINITION)
            }
            types += type
            return ModuleRegistrationResult.Registered(type)
        }

        @Synchronized fun freeze(): ModuleRegistry = frozen ?: ModuleRegistry(types).also { frozen = it }
    }
}

/** Register before opening any layout. First snapshot freezes the production directory. */
object ModuleRegistries {
    private val production = ModuleRegistry.Builder()
    fun register(definition: ModuleDefinition): ModuleRegistrationResult = production.register(definition)
    fun find(id: String): ModuleType? = production.find(id)
    fun snapshot(): ModuleRegistry = production.freeze()
}
