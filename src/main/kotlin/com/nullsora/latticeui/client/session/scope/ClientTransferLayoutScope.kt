package com.nullsora.latticeui.client.session.scope

import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.Connection

/** Client-only lifecycle bridge; never changes the server list or the connection's ServerData. */
object ClientTransferLayoutScope {
    private val endpoints = TransferLayoutEndpoints<Connection>()

    @JvmStatic
    fun connecting(requestedAddress: ServerAddress, transfer: Boolean) {
        // Called after Minecraft.disconnect(), so its LoggingOut cannot discard this transfer.
        endpoints.connecting(if (transfer) requestedAddress.toString() else null)
    }

    @JvmStatic
    fun loggedIn(connection: Connection) {
        endpoints.loggedIn(connection)
    }

    @JvmStatic
    fun loggedOut(connection: Connection?) {
        endpoints.loggedOut(connection)
    }

    @JvmStatic
    fun endpointFor(connection: Connection?, serverDataEndpoint: String?): String? =
        endpoints.endpointFor(connection, serverDataEndpoint)
}
