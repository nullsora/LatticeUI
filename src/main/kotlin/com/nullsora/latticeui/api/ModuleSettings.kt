package com.nullsora.latticeui.api

import java.util.Collections

enum class SettingSharing { SHARED_DISPLAY, LOCAL_DISPLAY }

/** Declarative scalar keys only: providers cannot inject a parser or validator into file loading. */
sealed class SettingKey<T : Any>(val id: String, val defaultValue: T, val sharing: SettingSharing) {
    init { require(id.matches(Regex("[a-z][a-z0-9_]{0,63}"))) }
    internal abstract fun accepts(value: Any): Boolean
}

class StringSetting(id: String, defaultValue: String, val maxLength: Int, sharing: SettingSharing) :
    SettingKey<String>(id, defaultValue, sharing) {
    init { require(maxLength in 1..4096 && accepts(defaultValue)) }
    override fun accepts(value: Any): Boolean = value is String && value.length <= maxLength
}

class BooleanSetting(id: String, defaultValue: Boolean, sharing: SettingSharing) :
    SettingKey<Boolean>(id, defaultValue, sharing) {
    override fun accepts(value: Any): Boolean = value is Boolean
}

class IntSetting(id: String, defaultValue: Int, val minimum: Int, val maximum: Int, sharing: SettingSharing) :
    SettingKey<Int>(id, defaultValue, sharing) {
    init { require(minimum <= maximum && accepts(defaultValue)) }
    override fun accepts(value: Any): Boolean = value is Int && value in minimum..maximum
}

class DecimalSetting(id: String, defaultValue: Double, val minimum: Double, val maximum: Double, sharing: SettingSharing) :
    SettingKey<Double>(id, defaultValue, sharing) {
    init { require(minimum.isFinite() && maximum.isFinite() && minimum <= maximum && accepts(defaultValue)) }
    override fun accepts(value: Any): Boolean = value is Double && value.isFinite() && value in minimum..maximum
}

class EnumSetting(id: String, defaultValue: String, choices: Set<String>, sharing: SettingSharing) :
    SettingKey<String>(id, defaultValue, sharing) {
    val choices: Set<String> = Collections.unmodifiableSet(LinkedHashSet(choices))
    init { require(this.choices.size in 1..64 && this.choices.all { it.length in 1..128 } && accepts(defaultValue)) }
    override fun accepts(value: Any): Boolean = value is String && value in choices
}

enum class SettingsFailure { UNKNOWN_KEY, INVALID_VALUE, UNSUPPORTED_SCHEMA, TOO_LARGE, STALE_INSTANCE, READ_ONLY, SAVE_FAILED, WRONG_THREAD }
data class SettingsError(val reason: SettingsFailure, val field: String? = null)

sealed interface SettingsValidation {
    data class Valid(val settings: ModuleSettings) : SettingsValidation
    data class Invalid(val error: SettingsError) : SettingsValidation
}

class SettingsSchema(val version: Int, keys: List<SettingKey<*>>) {
    val keys: List<SettingKey<*>> = Collections.unmodifiableList(ArrayList(keys))
    init {
        require(version > 0 && keys.size <= 32 && keys.map { it.id }.distinct().size == keys.size)
        require(keys.all { it.accepts(it.defaultValue) })
        require(validate(version, emptyMap<String, Any>()) is SettingsValidation.Valid) { "Defaults exceed settings limit" }
    }

    val defaults: ModuleSettings get() = (validate(version, emptyMap<String, Any>()) as SettingsValidation.Valid).settings

    /** Missing declared fields receive defaults; undeclared fields are never retained. */
    fun validate(version: Int, values: Map<String, *>): SettingsValidation {
        if (version != this.version) return SettingsValidation.Invalid(SettingsError(SettingsFailure.UNSUPPORTED_SCHEMA))
        values.keys.firstOrNull { id -> keys.none { it.id == id } }?.let {
            return SettingsValidation.Invalid(SettingsError(SettingsFailure.UNKNOWN_KEY, it))
        }
        val clean = linkedMapOf<String, Any>()
        for (key in keys) {
            val value = if (values.containsKey(key.id)) values[key.id] else key.defaultValue
            if (value == null || !key.accepts(value)) return SettingsValidation.Invalid(SettingsError(SettingsFailure.INVALID_VALUE, key.id))
            clean[key.id] = value
        }
        if (clean.entries.sumOf { (id, value) -> id.toByteArray(Charsets.UTF_8).size + value.toString().toByteArray(Charsets.UTF_8).size } > 16 * 1024) {
            return SettingsValidation.Invalid(SettingsError(SettingsFailure.TOO_LARGE))
        }
        return SettingsValidation.Valid(ModuleSettings(this, clean))
    }

    companion object { val EMPTY = SettingsSchema(1, emptyList()) }
}

/** Immutable scalar snapshot. No arbitrary JSON, runtime references, inventory or authority. */
class ModuleSettings internal constructor(internal val schema: SettingsSchema, values: Map<String, Any>) {
    internal val values: Map<String, Any> = Collections.unmodifiableMap(LinkedHashMap(values))
    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: SettingKey<T>): T {
        require(schema.keys.any { it === key }) { "Key is not declared by this schema" }
        return values.getValue(key.id) as T
    }
    override fun equals(other: Any?): Boolean = other is ModuleSettings && schema === other.schema && values == other.values
    override fun hashCode(): Int = 31 * System.identityHashCode(schema) + values.hashCode()
}

data class ModuleSettingsSnapshot(val settings: ModuleSettings, val revision: Long)

sealed interface SettingsCommitResult {
    data class Applied(val snapshot: ModuleSettingsSnapshot) : SettingsCommitResult
    data class Unchanged(val snapshot: ModuleSettingsSnapshot) : SettingsCommitResult
    data class Rejected(val error: SettingsError) : SettingsCommitResult
}

/**
 * Bound by the core to one live instance and the creating host thread.
 * Off-thread snapshot returns null; submit rejects with WRONG_THREAD before reading live state or doing IO.
 * No file path, persist callback or geometry mutation is exposed.
 */
interface ModuleSettingsPort {
    fun snapshot(): ModuleSettingsSnapshot?
    fun submit(expectedRevision: Long, schemaVersion: Int, values: Map<String, *>): SettingsCommitResult
}
