package com.nullsora.latticeui.client;

/** Keeps the requested transfer endpoint separate from the ServerData inherited from the old server. */
final class TransferLayoutEndpoints<T> {
    private String pendingEndpoint;
    private T previousConnection;
    private T transferredConnection;
    private String transferredEndpoint;

    void connecting(String transferEndpoint) {
        pendingEndpoint = transferEndpoint;
        if (transferEndpoint == null) {
            previousConnection = null;
        }
        transferredConnection = null;
        transferredEndpoint = null;
    }

    void loggedIn(T connection) {
        if (pendingEndpoint != null) {
            transferredConnection = connection;
            transferredEndpoint = pendingEndpoint;
        } else if (connection != transferredConnection) {
            // Re-entering play on the same connection is not a new multiplayer endpoint.
            transferredConnection = null;
            transferredEndpoint = null;
        }
        pendingEndpoint = null;
        previousConnection = null;
    }

    void loggedOut(T connection) {
        if (connection != null) {
            previousConnection = connection;
        }
        pendingEndpoint = null;
        transferredConnection = null;
        transferredEndpoint = null;
    }

    String endpointFor(T activeConnection, String serverDataEndpoint) {
        if (activeConnection == null) {
            return null;
        }
        if (activeConnection == transferredConnection && transferredEndpoint != null) {
            return transferredEndpoint;
        }
        // The client may already have the new connection before LoggingIn has fired.
        return pendingEndpoint != null && activeConnection != previousConnection ? pendingEndpoint : serverDataEndpoint;
    }
}
