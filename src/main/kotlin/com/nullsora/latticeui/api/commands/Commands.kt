package com.nullsora.latticeui.api.commands

import com.nullsora.latticeui.layout.LayoutKind
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import java.util.Collections

class CommandDefinition<P : Any, R : Any>(
    val id: String,
    val moduleType: String,
    val schemaVersion: Int,
    val parameters: CommandCodec<P>,
    val reply: CommandCodec<R>,
    hosts: Set<LayoutKind>,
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
/** Only a local correlation key. Publicly constructible for independent port adapters/tests;
 * no API accepts it as authority, and it never exposes the wire sequence or host epoch. */
class CommandRequestId
sealed interface CommandSubmission {
    data class Queued(val requestId: CommandRequestId) : CommandSubmission
    data class LocalRejected(val reason: CommandRejection) : CommandSubmission
}
sealed interface CommandFinal<out R> {
    data class Completed<R>(val reply: R) : CommandFinal<R>
    /** A failed callback can have already changed the game. Never automatically retry it. */
    data class Rejected(val reason: CommandRejection, val mayHaveApplied: Boolean = false) : CommandFinal<Nothing> {
        val refreshRequired: Boolean get() = mayHaveApplied || reason == CommandRejection.REFRESH_REQUIRED
    }
}
interface HostCommandPort {
    fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>): CommandAvailability
    fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
                               result: (CommandFinal<R>) -> Unit): CommandSubmission
}
class ServerCommandContext internal constructor(val sender: ServerPlayer, val menu: AbstractContainerMenu, val host: LayoutKind)
fun interface ServerCommandHandler<P : Any, R : Any> {
    /** Re-resolve the real target, check permissions and expected target revision BEFORE mutation. */
    fun execute(context: ServerCommandContext, parameters: P): CommandFinal<R>
}
