package com.nullsora.latticeui.client.session.scope

/** Keeps the requested transfer endpoint separate from the ServerData inherited from the old server. */
internal class TransferLayoutEndpoints<T : Any> {
    private var pendingEndpoint: String? = null
    private var previousConnection: T? = null
    private var transferredConnection: T? = null
    private var transferredEndpoint: String? = null

    fun connecting(transferEndpoint: String?) {
        pendingEndpoint = transferEndpoint
        if (transferEndpoint == null) {
            previousConnection = null
        }
        transferredConnection = null
        transferredEndpoint = null
    }

    fun loggedIn(connection: T) {
        if (pendingEndpoint != null) {
            transferredConnection = connection
            transferredEndpoint = pendingEndpoint
        } else if (connection !== transferredConnection) {
            // Re-entering play on the same connection is not a new multiplayer endpoint.
            transferredConnection = null
            transferredEndpoint = null
        }
        pendingEndpoint = null
        previousConnection = null
    }

    fun loggedOut(connection: T?) {
        if (connection != null) {
            previousConnection = connection
        }
        pendingEndpoint = null
        transferredConnection = null
        transferredEndpoint = null
    }

    fun endpointFor(activeConnection: T?, serverDataEndpoint: String?): String? {
        if (activeConnection == null) {
            return null
        }
        if (activeConnection === transferredConnection && transferredEndpoint != null) {
            return transferredEndpoint
        }
        // The client may already have the new connection before LoggingIn has fired.
        return if (pendingEndpoint != null && activeConnection !== previousConnection) pendingEndpoint else serverDataEndpoint
    }
}
