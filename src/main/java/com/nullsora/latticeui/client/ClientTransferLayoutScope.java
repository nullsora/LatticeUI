package com.nullsora.latticeui.client;

import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.Connection;

/** Client-only lifecycle bridge; never changes the server list or the connection's ServerData. */
public final class ClientTransferLayoutScope {
    private static final TransferLayoutEndpoints<Connection> ENDPOINTS = new TransferLayoutEndpoints<>();

    private ClientTransferLayoutScope() {
    }

    public static void connecting(ServerAddress requestedAddress, boolean transfer) {
        // Called after Minecraft.disconnect(), so its LoggingOut cannot discard this transfer.
        ENDPOINTS.connecting(transfer ? requestedAddress.toString() : null);
    }

    static void loggedIn(Connection connection) {
        ENDPOINTS.loggedIn(connection);
    }

    static void loggedOut(Connection connection) {
        ENDPOINTS.loggedOut(connection);
    }

    static String endpointFor(Connection connection, String serverDataEndpoint) {
        return ENDPOINTS.endpointFor(connection, serverDataEndpoint);
    }
}
