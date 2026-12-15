package com.nullsora.latticeui.api.commands

import com.nullsora.latticeui.api.LayoutKind
import net.minecraft.resources.ResourceLocation
import java.util.Collections

class CommandDefinition<P : Any, R : Any>(
    val id: String,
    val moduleType: String,
    val schemaVersion: Int,
    val parameters: CommandCodec<P>,
    val reply: CommandCodec<R>,
    hosts: Set<LayoutKind>,
    /** May initialize a visible inventory view from tick. Never use for a stock mutation. */
    val viewBinding: Boolean = false,
) {
    val hosts: Set<LayoutKind> = Collections.unmodifiableSet(LinkedHashSet(hosts))
    init {
        require(id.toByteArray(Charsets.UTF_8).size <= 128 && ResourceLocation.tryParse(id) != null && ':' in id)
        require(moduleType.isNotBlank() && moduleType.toByteArray(Charsets.UTF_8).size <= 128)
        require(schemaVersion > 0 && hosts.isNotEmpty())
    }
}

enum class CommandRejection {
    UNAVAILABLE, PROTOCOL_MISMATCH, HOST_RETIRED, HOST_BUSY, INVALID_PARAMETERS,
    UNAUTHORIZED, TARGET_MISSING, STALE_TARGET, OUT_OF_ORDER, REFRESH_REQUIRED,
}
sealed interface CommandAvailability {
    data object Available : CommandAvailability
    data class Unavailable(val reason: CommandRejection) : CommandAvailability
}
sealed interface CommandFinal<out R> {
    data class Completed<R>(val reply: R) : CommandFinal<R>
    /** A failed callback can have already changed the game. Never automatically retry it. */
    data class Rejected(val reason: CommandRejection, val mayHaveApplied: Boolean = false) : CommandFinal<Nothing> {
        val refreshRequired: Boolean get() = mayHaveApplied || reason == CommandRejection.REFRESH_REQUIRED
    }
}
