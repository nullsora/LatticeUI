package com.nullsora.latticeui.api.server.commands

import com.nullsora.latticeui.api.commands.*

import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.actions.DynamicSlotExpansion

/** Registration does NOT snapshot/freeze the module directory during other mods' setup. */
object ServerCommands {
    private class Entry<P : Any, R : Any>(val definition: CommandDefinition<P, R>, val handler: ServerCommandHandler<P, R>,
        val readOnlyPreview: Boolean) {
        fun execute(context: ServerCommandContext, bytes: ByteArray): CommandFinal<ByteArray> {
            val parameters = try { definition.parameters.decode(bytes) } catch (_: Exception) {
                return CommandFinal.Rejected(CommandRejection.INVALID_PARAMETERS)
            }
            return when (val result = handler.execute(context, parameters)) {
                is CommandFinal.Completed -> CommandFinal.Completed(definition.reply.encode(result.reply))
                is CommandFinal.Rejected -> result
            }
        }
    }
    private val entries = linkedMapOf<String, Entry<*, *>>()

    fun <P : Any, R : Any> register(definition: CommandDefinition<P, R>, handler: ServerCommandHandler<P, R>) =
        register(definition, handler, readOnlyPreview = false)

    internal fun <P : Any, R : Any> registerPreview(definition: CommandDefinition<P, R>, handler: ServerCommandHandler<P, R>) =
        register(definition, handler, readOnlyPreview = true)

    @Synchronized private fun <P : Any, R : Any> register(definition: CommandDefinition<P, R>, handler: ServerCommandHandler<P, R>,
        readOnlyPreview: Boolean) {
        require(definition.id != DynamicSlotExpansion.ID) { "Reserved host command ${definition.id}" }
        require(definition.id !in entries) { "Duplicate command ${definition.id}" }
        require(entries.size < 128) { "Command catalog is full" }
        entries[definition.id] = Entry(definition, handler, readOnlyPreview)
    }

    @Synchronized internal fun isReadOnlyPreview(id: String, schema: Int): Boolean =
        entries[id]?.let { it.readOnlyPreview && it.definition.schemaVersion == schema } == true

    @Synchronized internal fun moduleType(id: String): String? = entries[id]?.definition?.moduleType

    internal fun definitions(): List<CommandDefinition<*, *>> = synchronized(this) {
        val modules = ModuleRegistries.snapshot()
        entries.values.map { it.definition }.filter { definition ->
            modules.find(definition.moduleType)?.definition?.contexts?.containsAll(definition.hosts) == true
        }
    }

    internal fun execute(id: String, schema: Int, context: ServerCommandContext, bytes: ByteArray): CommandFinal<ByteArray> {
        val entry = synchronized(this) { entries[id] } ?: return CommandFinal.Rejected(CommandRejection.UNAVAILABLE)
        if (entry.definition.schemaVersion != schema) return CommandFinal.Rejected(CommandRejection.PROTOCOL_MISMATCH)
        if (context.host !in entry.definition.hosts || entry.definition !in definitions())
            return CommandFinal.Rejected(CommandRejection.UNAUTHORIZED)
        return entry.execute(context, bytes)
    }
}
