package com.nullsora.latticeui.client.actions
import com.nullsora.latticeui.api.client.commands.CommandSubmission
import com.nullsora.latticeui.api.client.commands.CommandRequestId
import com.nullsora.latticeui.api.client.commands.HostCommandPort

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.shared.actions.HostInventoryIntent
import net.minecraft.world.inventory.ClickType

internal sealed interface HostAction {
    data class Click(val tokens: List<Long>, val slot: Int, val button: Int, val type: ClickType,
                     val collectionScope: List<Long> = emptyList()) : HostAction {
        fun toIntent(command: HostActionQueue.Command<*>, containerId: Int, nativeSlotCount: Int, currentReady: List<Long>): HostInventoryIntent {
            // For native targets only, earlier actions may already have closed a captured
            // access. This adjusts the ready context, never the captured donor scope.
            val ready = if (slot < nativeSlotCount) tokens.filter { it in currentReady } else tokens
            return HostInventoryIntent(containerId, command.epoch, command.revision, command.sequence,
                ready, slot, button, type, command.nativeStateId, collectionScope)
        }
    }
    class Semantic(val id: String, val schema: Int, val parameters: ByteArray,
                   val complete: (CommandFinal<ByteArray>) -> Unit) : HostAction
}

/** Both the real client and server GameTest transport use this production input seam. */
internal class HostActionSession(
    nativeState: () -> Int,
    send: (HostActionQueue.Command<HostAction>) -> Unit,
    cancelGesture: () -> Unit,
) {
    private var active: HostActionQueue.Command<HostAction>? = null
    val semanticInFlight get() = active?.intent as? HostAction.Semantic
    val activeSequence get() = active?.sequence
    val fifo = HostActionQueue(nativeState, { command -> active = command; send(command) }) {
        active = null
        cancelSemantics(CommandRejection.REFRESH_REQUIRED)
        cancelGesture()
    }
    private val pending = mutableSetOf<HostAction.Semantic>()
    fun cancelSemantics(reason: CommandRejection) { pending.toList().forEach { it.complete(CommandFinal.Rejected(reason)) } }
    fun close() { fifo.close(); active = null; cancelSemantics(CommandRejection.HOST_RETIRED) }
    fun submitClick(tokens: List<Long>, slot: Int, button: Int, type: ClickType, collectionScope: () -> List<Long>) {
        fifo.submit(HostAction.Click(tokens, slot, button, type,
            if (type == ClickType.PICKUP_ALL) collectionScope().toList() else emptyList()))
    }
    fun receiveStock(receipt: HostActionQueue.Receipt, apply: (Boolean) -> Unit): Boolean =
        if (semanticInFlight != null) false else fifo.receive(receipt) { active = null; apply(it) }

    fun receiveSemantic(receipt: HostActionQueue.Receipt, result: CommandFinal<ByteArray>, apply: (Boolean) -> Unit): Boolean {
        val action = semanticInFlight ?: return false
        if (receipt.sequence != activeSequence) return false
        return fifo.receive(receipt) { active = null; apply(it); action.complete(result) }
    }
    fun port(moduleType: String, live: () -> Boolean,
             available: (CommandDefinition<*, *>) -> CommandAvailability,
             beforeQueue: () -> Boolean = { true }): HostCommandPort = object : HostCommandPort {
        private var receiverFailed = false
        override fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>): CommandAvailability =
            if (!live() || fifo.isClosed) CommandAvailability.Unavailable(CommandRejection.HOST_RETIRED)
            else if (receiverFailed) CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
            else if (command.moduleType != moduleType) CommandAvailability.Unavailable(CommandRejection.UNAUTHORIZED)
            else available(command)

        override fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
                                              result: (CommandFinal<R>) -> Unit): CommandSubmission {
            val availability = availability(command)
            if (availability is CommandAvailability.Unavailable) return CommandSubmission.LocalRejected(availability.reason)
            if (pending.size >= 32) return CommandSubmission.LocalRejected(CommandRejection.HOST_BUSY)
            val bytes = try { command.parameters.encode(parameters) } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                if (failure !is Exception) receiverFailed = true
                return CommandSubmission.LocalRejected(CommandRejection.INVALID_PARAMETERS)
            }
            if (!beforeQueue()) return CommandSubmission.LocalRejected(CommandRejection.HOST_BUSY)
            lateinit var action: HostAction.Semantic
            action = HostAction.Semantic(command.id, command.schemaVersion, bytes) { final ->
                if (!pending.remove(action)) return@Semantic
                if (live() && !receiverFailed) {
                    val decoded = when (final) {
                        is CommandFinal.Completed -> try { CommandFinal.Completed(command.reply.decode(final.reply)) }
                            catch (failure: Throwable) {
                                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                                receiverFailed = true
                                LatticeUI.LOGGER.error("Command {} reply could not be decoded; this port is disabled", command.id, failure)
                                CommandFinal.Rejected(CommandRejection.PROTOCOL_MISMATCH, true)
                            }
                        is CommandFinal.Rejected -> final
                    }
                    try { result(decoded) } catch (failure: Throwable) {
                        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                        receiverFailed = true
                        LatticeUI.LOGGER.error("Command {} receiver failed; this port is disabled", command.id, failure)
                    }
                }
            }
            pending += action
            // A semantic input must not jump ahead of an earlier complete native callback.
            fifo.semanticInput {
                if (action in pending) {
                    if (live()) fifo.submit(action) else action.complete(CommandFinal.Rejected(CommandRejection.HOST_RETIRED))
                }
            }
            return CommandSubmission.Queued(CommandRequestId())
        }
    }
}
