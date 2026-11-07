package com.nullsora.latticeui.client.actions


import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState

import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.actions.HostCommandModel
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection

internal object ClientHostCommands {
    private var connection: Connection? = null
    private var request = 0L
    private var capabilities: Map<String, HostCommandModel.Capability>? = null
    fun reset(closed: Connection? = null) {
        if (closed != null && closed !== connection) return
        connection = null; request = 0; capabilities = null
    }
    fun query() {
        val listener = Minecraft.getInstance().connection ?: return
        val current = listener.connection
        if (connection === current && request != 0L) return
        connection = current; capabilities = null
        if (!ClientActionTransport.current.supports(HostCommandModel.CatalogQuery(0))) return
        request = CarriedContainerClientState.nextRequestId()
        ClientActionTransport.current.send(HostCommandModel.CatalogQuery(request))
    }
    fun accept(catalog: HostCommandModel.Catalog, incoming: Connection) {
        if (incoming !== connection || incoming !== Minecraft.getInstance().connection?.connection || catalog.request != request) return
        capabilities = catalog.commands.associateBy { it.id }
    }
    fun availability(definition: CommandDefinition<*, *>, kind: LayoutKind): CommandAvailability {
        query()
        val entry = capabilities?.get(definition.id) ?: return CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
        return if (entry.module != definition.moduleType || entry.schema != definition.schemaVersion ||
            entry.inputBytes != definition.parameters.maximumBytes || entry.outputBytes != definition.reply.maximumBytes)
            CommandAvailability.Unavailable(CommandRejection.PROTOCOL_MISMATCH)
        else if (kind !in entry.hosts || kind !in definition.hosts) CommandAvailability.Unavailable(CommandRejection.UNAUTHORIZED)
        else CommandAvailability.Available
    }
}
