package com.nullsora.latticeui.client.actions.carried


import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.client.actions.HostOwnerIdentity
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.RestoreScope
import java.util.UUID

/** Layout-qualified preference cancellation, independent of inventory epochs/FIFO. */
internal class RestoreCancellation(
    private val nextRequest: () -> Long,
    private val maySend: (HostOwnerIdentity) -> Boolean,
    private val send: (HostOwnerIdentity, CarriedAccessModel.CancelRestore) -> Boolean,
) {
    private data class Scope(val layout: LayoutScope?, val playerId: UUID, val kind: LayoutKind)
    private data class Request(var identity: HostOwnerIdentity?, val id: Long, val retries: Int, var sent: Boolean = false, var rejected: Boolean = false)
    private val pending = mutableMapOf<Scope, Request>()
    fun cancel(layout: LayoutScope?, identity: HostOwnerIdentity, kind: LayoutKind) {
        if (!maySend(identity)) return
        issue(Scope(layout, identity.playerId, kind), identity, 0)
    }
    private fun issue(scope: Scope, identity: HostOwnerIdentity, retries: Int) {
        val request = Request(identity, nextRequest(), retries)
        pending[scope] = request
        if (maySend(identity)) request.sent = send(identity, CarriedAccessModel.CancelRestore(request.id, RestoreScope.valueOf(scope.kind.name)))
    }
    fun awaiting(layout: LayoutScope?, playerId: UUID, kind: LayoutKind) = Scope(layout, playerId, kind) in pending
    /** Preserve only the scope/player marker, not a retired client's objects. */
    fun connectionClosed(connection: Any?) {
        if (connection == null) return
        pending.values.forEach { if (it.identity?.connection === connection) it.identity = null }
    }
    fun resetEnvironment() { pending.values.forEach { it.identity = null } }
    fun releaseInactive() { pending.values.forEach { request -> request.identity?.let { if (!maySend(it)) request.identity = null } } }
    /** New host only: at most one rejection retry per owner environment. */
    fun resume(layout: LayoutScope?, identity: HostOwnerIdentity, kind: LayoutKind) {
        val scope = Scope(layout, identity.playerId, kind)
        val request = pending[scope] ?: return
        if (!maySend(identity)) return
        val previous = request.identity
        if (previous == null || !previous.sameEnvironment(identity) ||
            !previous.sameHost(identity) && (!request.sent || request.rejected)) issue(scope, identity, 0)
    }
    fun accept(receipt: CarriedAccessModel.RestoreCancelled, connection: Any?) {
        if (connection == null) return
        val entry = pending.entries.firstOrNull { it.value.id == receipt.requestId && it.key.kind.name == receipt.scope.name &&
            it.value.identity?.connection === connection } ?: return
        val request = entry.value
        val identity = request.identity ?: return
        if (!request.sent || !maySend(identity)) return
        if (receipt.accepted) pending.remove(entry.key, request)
        else { request.rejected = true; if (request.retries == 0) issue(entry.key, identity, 1) }
    }
}
