package com.nullsora.latticeui.api.client.commands

import com.nullsora.latticeui.api.commands.CommandAvailability
import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection

/** Local correlation only; never authority, a wire sequence or a host epoch. */
class CommandRequestId

sealed interface CommandSubmission {
    data class Queued(val requestId: CommandRequestId) : CommandSubmission
    data class LocalRejected(val reason: CommandRejection) : CommandSubmission
}

interface HostCommandPort {
    fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>): CommandAvailability
    fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
        result: (CommandFinal<R>) -> Unit): CommandSubmission
}
