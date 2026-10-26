package com.nullsora.latticeui.client.carried

import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.server.HostCommandPackets
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.neoforged.neoforge.network.PacketDistributor

internal object ClientHostCommands {
    private var connection: Connection? = null
    private var request = 0L
    private var capabilities: Map<String, HostCommandPackets.Capability>? = null
    fun reset(closed: Connection? = null) {
        if (closed != null && closed !== connection) return
        connection = null; request = 0; capabilities = null
    }
    fun query() {
        val listener = Minecraft.getInstance().connection ?: return
        val current = listener.connection
        if (connection === current && request != 0L) return
        connection = current; capabilities = null
        if (!listener.hasChannel(HostCommandPackets.CatalogQuery.TYPE)) return
        request = CarriedContainerClientState.nextRequestId()
        PacketDistributor.sendToServer(HostCommandPackets.CatalogQuery(request))
    }
    fun accept(catalog: HostCommandPackets.Catalog, incoming: Connection) {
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
