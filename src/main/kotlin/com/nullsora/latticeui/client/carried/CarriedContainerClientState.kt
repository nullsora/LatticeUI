package com.nullsora.latticeui.client.carried

import com.nullsora.latticeui.client.host.LatticeInventoryScreen
import com.nullsora.latticeui.client.host.SharedOverlayHost
import com.nullsora.latticeui.client.host.UiDiagnosticEvent
import com.nullsora.latticeui.api.client.ClientUiDiagnostics
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedKind
import com.nullsora.latticeui.server.CarriedInteractionPackets
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.api.commands.HostCommandPort
import com.nullsora.latticeui.layout.LayoutScope
import com.nullsora.latticeui.layout.LayoutKind
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.minecraft.world.entity.player.Player
import net.neoforged.neoforge.network.PacketDistributor
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Sole owner of pending requests, grants, mirrors and exact closing barriers for both hosts. */
object CarriedContainerClientState {
    private class Owner(val view: CarriedHostView, val generation: Long) {
        val client = Minecraft.getInstance()
        val screen = view.screen
        val menu = view.menu
        val player = requireNotNull(client.player)
        val playerId = player.uuid
        val world = client.level
        val connection = client.connection?.connection
        val identity = CarriedOwnerIdentity(screen, menu, player, playerId, world, connection, generation)
        var ended = false
        private fun currentIdentity(): CarriedOwnerIdentity? = client.player?.let { current ->
            CarriedOwnerIdentity(client.screen ?: screen, current.containerMenu, current, current.uuid,
                client.level, client.connection?.connection, generation)
        }
        fun environmentValid(): Boolean = !ended && currentIdentity()?.let(identity::sameEnvironment) == true && connection?.isConnected == true &&
            player.isAlive && !player.isRemoved && !player.isSpectator && client.gameMode?.hasInfiniteItems() == false
        fun live(): Boolean = environmentValid() && client.screen === screen && currentIdentity()?.let(identity::sameHost) == true
    }
    private var generation = 0L
    private var owner: Owner? = null
    private val active = linkedMapOf<Long, CarriedContainerPackets.State>()
    private val grantOwners = mutableMapOf<Long, Owner>()
    private data class Closing(val grant: CarriedContainerPackets.State?, val owner: Owner?, var sentRestore: Boolean? = null)
    private val closing = mutableMapOf<Long, Closing>()
    private enum class RequestKind { OPEN, SAVED }
    private data class Pending(val id: Long, var kind: RequestKind, var owner: Owner?, var cancelled: Boolean = false, var sent: Boolean = false)
    private var pending: Pending? = null
    // Abandoned requests have no input barrier. Retain their connection identity for late grants.
    private val abandoned = mutableMapOf<Long, Pending>()
    private val requestSequence = AtomicLong(System.currentTimeMillis() * 1000)
    internal fun nextRequestId(): Long = requestSequence.incrementAndGet()
    val accesses: List<CarriedContainerPackets.State> get() = active.values.toList()
    val readyTokens: List<Long> get() = active.keys.toList()
    fun readyTokens(containerId: Int): List<Long> = active.values.filter { it.containerId == containerId }.map { it.token }
    private fun relevant(original: Owner?): Boolean = owner == null || original == null || original.connection === owner?.connection
    val awaitingClose: Boolean get() = closing.values.any { relevant(it.owner) }
    val awaitingOpen: Boolean get() = pending != null || abandoned.values.any { relevant(it.owner) }
    val awaitingRestore: Boolean get() = restoreQueue.any { it.owner.view.layoutKind == owner?.view?.layoutKind } || pending?.kind == RequestKind.SAVED
    val maySendVanillaClick: Boolean get() = active.isEmpty() && !awaitingClose && !awaitingOpen && !awaitingRestore

    internal fun attach(view: CarriedHostView) {
        if (owner?.view === view) return
        owner?.let { endOwner(it, lifecycle = !it.environmentValid()) }
        owner = Owner(view, ++generation)
    }
    internal fun commandPort(view: CarriedHostView, moduleType: String, instanceLive: () -> Boolean): HostCommandPort =
        view.interactions.commandPort(moduleType, view.layoutKind) {
            owner?.let { it.view === view && it.live() } == true && instanceLive() && view.maySubmitCommand()
        }
    internal fun acceptCommandBinding(bound: HostCommands.Bound, connection: Connection) {
        owner?.takeIf { it.connection === connection && it.live() }?.view?.interactions?.acceptBinding(bound)
    }
    internal fun acceptCommandResult(result: HostCommands.Result, connection: Connection) {
        owner?.takeIf { it.connection === connection && it.live() }?.view?.interactions?.acceptResult(result)
    }

    /** Old Screen.dispose cannot end an InventoryMenu epoch now owned by a new Screen. */
    internal fun detach(view: CarriedHostView) {
        val original = owner?.takeIf { it.view === view } ?: return
        endOwner(original, lifecycle = !original.environmentValid())
    }

    private fun endOwner(original: Owner, lifecycle: Boolean) {
        if (owner !== original || original.ended) return
        original.ended = true
        owner = null // Unbind before any reentrant presentation callback.
        val retiredRequest = pending?.takeIf { it.owner === original }
        retiredRequest?.let { retirePendingRequest(it.id) }
        // Let the host capture committed displays and retain only actually displayed grants
        // before revoking any remaining authority. The owner is already unbound for reentrancy.
        val grants = active.values.filter { grantOwners[it.token] === original }
        original.view.lifecycleEnded(lifecycle)
        retiredRequest?.let { original.view.reject(it.id) }
        grants.forEach { grant ->
            invalidated(grant.token)
            // A host may have sent restore=true, or removed its local presentation only.
            // Preserve the former; the latter still owes an exact server Close barrier.
            if (!lifecycle && grant.token !in closing) sendClose(grant, original)
        }
        CarriedContainerAccess.endClientHost(original.menu)
        original.view.interactions.close()
    }

    private fun cancellationPending(original: Owner): Boolean = restoreCancellation.awaiting(original.view.layoutScope, original.playerId, original.view.layoutKind)
    fun openRequested(id: Long): Boolean = !awaitingRestore && owner?.let { !cancellationPending(it) } != false && requestStarted(id, RequestKind.OPEN)
    internal fun ownOpen(id: Long, screen: LatticeInventoryScreen) {
        if (pending?.id == id && owner?.view === screen.carriedView) pending?.owner = owner
    }
    internal fun openSharedRequested(id: Long, host: SharedOverlayHost): Boolean =
        owner?.let { it.view === host.carriedView && !cancellationPending(it) } == true && requestStarted(id, RequestKind.OPEN)
    internal fun beginSavedRestore(id: Long, screen: LatticeInventoryScreen): Boolean = beginSavedRestore(id, screen.carriedView)
    internal fun beginSavedRestore(id: Long, view: CarriedHostView): Boolean {
        val original = owner ?: return false
        if (original.view !== view || cancellationPending(original) || !requestStarted(id, RequestKind.SAVED)) return false
        restoreQueue.removeAll { it.owner.view.layoutKind == view.layoutKind }
        ClientUiDiagnostics.event(view.screen, UiDiagnosticEvent.RESTORE_REQUEST)
        return true
    }
    private fun requestStarted(id: Long, kind: RequestKind): Boolean {
        if (awaitingOpen || awaitingClose || id <= 0L) return false
        pending = Pending(id, kind, owner)
        return true
    }
    fun openResolved(id: Long) { if (pending?.id == id) pending = null }
    internal fun retirePendingRequest(id: Long) {
        val request = pending?.takeIf { it.id == id } ?: return
        pending = null
        if (request.sent) abandoned[id] = request
    }
    internal fun hostRequestSent(view: CarriedHostView?, id: Long): Boolean {
        val request = pending?.takeIf { it.id == id && it.owner?.view === view && !it.cancelled } ?: return false
        request.sent = true
        if (request.kind == RequestKind.SAVED) request.owner?.view?.screen?.let { ClientUiDiagnostics.event(it, UiDiagnosticEvent.RESTORE_SENT) }
        return true
    }
    internal fun hostRequestDenied(view: CarriedHostView, id: Long) {
        val request = pending?.takeIf { it.id == id && it.owner?.view === view } ?: return
        pending = null
        request.owner?.takeIf { it.live() }?.view?.reject(id)
    }

    private data class RestoreGrant(val grant: CarriedContainerPackets.State, val owner: Owner)
    private val restoreQueue = ArrayDeque<RestoreGrant>()
    private data class RestoreScope(val connection: Connection, val layout: LayoutScope, val playerId: UUID, val player: Player)
    private var restoreScope: RestoreScope? = null
    private var restoreDiscardNotice = false
    private fun currentCancellationEnvironment(identity: CarriedOwnerIdentity): Boolean {
        val client = Minecraft.getInstance()
        val player = client.player ?: return false
        val connection = client.connection?.connection ?: return false
        return connection.isConnected && player.isAlive && !player.isRemoved && identity.sameEnvironment(
            CarriedOwnerIdentity(identity.screen, player.containerMenu, player, player.uuid, client.level, connection, identity.generation))
    }
    private val restoreCancellation = RestoreCancellation(::nextRequestId, ::currentCancellationEnvironment) { identity, request ->
        // Recheck immediately before using the distributor: an old connection never sends
        // a cancellation through whichever connection happens to be current now.
        if (!currentCancellationEnvironment(identity)) false
        else try { PacketDistributor.sendToServer(request); true }
        catch (failure: Exception) { LogUtils.getLogger().warn("Could not send {} restore cancellation {}", request.scope, request.requestId, failure); false }
    }
    internal fun cancelRestore(layout: LayoutScope?, view: CarriedHostView): Boolean {
        if (view.layoutScope != layout) return false
        val original = owner?.takeIf { it.view === view && it.player.containerMenu === it.menu && it.environmentValid() } ?: return false
        val identity = original.identity
        if (!currentCancellationEnvironment(identity)) return false
        (listOfNotNull(pending) + abandoned.values).filter { request ->
            request.owner?.let { it.view.layoutKind == view.layoutKind && it.view.layoutScope == layout && it.identity.sameEnvironment(identity) } == true
        }.forEach { it.cancelled = true }
        restoreQueue.removeAll { it.owner.view.layoutKind == view.layoutKind && it.owner.view.layoutScope == layout && it.owner.identity.sameEnvironment(identity) }
        restoreCancellation.cancel(layout, identity, view.layoutKind)
        return true
    }
    internal fun awaitingRestoreCancellation(layout: LayoutScope?, playerId: UUID, kind: LayoutKind): Boolean = restoreCancellation.awaiting(layout, playerId, kind)
    internal fun resumeRestoreCancellation(layout: LayoutScope?, view: CarriedHostView) {
        if (view.layoutScope != layout) return
        owner?.takeIf { it.view === view && it.player.containerMenu === it.menu && it.environmentValid() }
            ?.let { restoreCancellation.resume(layout, it.identity, view.layoutKind) }
    }
    internal fun enterLayoutScope(layout: LayoutScope?): Boolean {
        val client = Minecraft.getInstance()
        val connection = client.connection?.connection
        val player = client.player
        val current = if (layout != null && connection != null && player != null) RestoreScope(connection, layout, player.uuid, player) else null
        val discarded = restoreDiscardNotice || restoreScope != current && awaitingRestore
        if (restoreScope != null && restoreScope != current) reset()
        if (restoreScope != current) restoreQueue.clear()
        restoreScope = current
        restoreDiscardNotice = false
        return discarded
    }
    internal fun matchesRestoreScope(layout: LayoutScope?): Boolean {
        val scope = restoreScope ?: return false
        val client = Minecraft.getInstance()
        return scope.layout == layout && scope.connection === client.connection?.connection && scope.player === client.player && scope.playerId == client.player?.uuid
    }
    internal fun retainForRestore(token: Long): Boolean {
        val grant = active[token] ?: return false
        val original = grantOwners[token] ?: return false
        if (restoreQueue.count { it.owner.view.layoutKind == original.view.layoutKind } >= CarriedContainerAccess.SOURCE_SLOT_COUNT ||
            !matchesRestoreScope(restoreScope?.layout) || !beginClosing(token)) return false
        restoreQueue.addLast(RestoreGrant(grant, original))
        sendClose(grant, original, restore = true)
        return true
    }
    internal fun closeWithoutRestore(token: Long) {
        val grant = active[token] ?: return
        val original = grantOwners[token]
        if (beginClosing(token) && original != null) sendClose(grant, original)
    }
    private fun sendClose(grant: CarriedContainerPackets.State, original: Owner, restore: Boolean = false) {
        // Never send a packet from an old connection through the new connection's distributor.
        if (original.connection !== original.client.connection?.connection || original.connection?.isConnected != true || grant.epoch <= 0) return
        val barrier = closing.getOrPut(grant.token) { Closing(grant, original) }
        if (barrier.sentRestore == restore) return
        barrier.sentRestore = restore
        PacketDistributor.sendToServer(CarriedContainerPackets.Close(grant.token, restore, grant.containerId, grant.epoch))
    }
    internal fun discardRestoreIntents() {
        val grants = restoreQueue.filter { it.owner.view.layoutKind == owner?.view?.layoutKind }
        restoreQueue.removeAll(grants.toSet())
        grants.forEach { sendClose(it.grant, it.owner) }
    }

    @JvmStatic fun checkLifecycle() {
        restoreCancellation.releaseInactive()
        owner?.let { if (!it.live()) endOwner(it, lifecycle = !it.environmentValid()) }
        val scope = restoreScope ?: return
        val client = Minecraft.getInstance()
        if (client.player !== scope.player || client.level == null || client.connection?.connection !== scope.connection ||
            scope.connection.isConnected != true || !scope.player.isAlive || scope.player.isRemoved || scope.player.isSpectator || client.gameMode?.hasInfiniteItems() != false) {
            if (awaitingRestore) restoreDiscardNotice = true
            resetForLifecycle()
        }
    }
    @JvmStatic fun connectionOpened(connection: Connection) {
        ClientHostCommands.reset()
        owner?.takeIf { it.connection !== connection }?.let { endOwner(it, lifecycle = true) }
        closing.entries.removeIf { it.value.owner?.connection !== connection }
        abandoned.entries.removeIf { it.value.owner?.connection !== connection }
        if (restoreScope?.connection !== connection) {
            restoreDiscardNotice = awaitingRestore
            restoreQueue.clear()
            restoreScope = null
        }
    }
    @JvmStatic fun connectionClosed(connection: Connection?) {
        // NeoForge also emits LoggingOut before any connection/player exists. It carries
        // no owner identity, so it must not match null/retired barriers or a live new host.
        if (connection == null) return
        ClientHostCommands.reset(connection)
        restoreCancellation.connectionClosed(connection)
        // An old connection's delayed logout cannot clear a newly attached host/barrier.
        owner?.takeIf { it.connection === connection }?.let { endOwner(it, lifecycle = true) }
        closing.entries.removeIf { it.value.owner?.connection === connection }
        abandoned.entries.removeIf { it.value.owner?.connection === connection }
        if (restoreScope?.connection === connection) {
            restoreDiscardNotice = awaitingRestore
            restoreQueue.clear()
            restoreScope = null
        }
    }
    fun beginClosing(closeToken: Long): Boolean {
        if (closeToken == 0L || closeToken in closing) return false
        closing[closeToken] = Closing(active[closeToken], grantOwners[closeToken])
        invalidated(closeToken)
        return true
    }
    fun opened(state: CarriedContainerPackets.State) {
        check(state.status == 0 && state.token > 0 && state.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT)
        check(state.token !in closing && state.token !in active && active.values.none { it.containerId == state.containerId && it.bankId == state.bankId })
        active[state.token] = state
    }
    fun invalidated(token: Long) {
        val grant = active.remove(token)
        val original = grantOwners.remove(token)
        if (grant != null && original != null) CarriedContainerAccess.setClientBank(original.menu, grant.bankId, null)
    }
    fun invalidated(state: CarriedContainerPackets.State): Boolean {
        val grant = active[state.token] ?: return false
        if (state.requestId != 0L || state.status == 0 || grant.containerId != state.containerId || grant.bankId != state.bankId || grant.epoch != state.epoch) return false
        invalidated(state.token)
        return true
    }
    fun closed(closeToken: Long) { closing.remove(closeToken) }
    private fun currentReceiptConnection(connection: Connection?): Boolean = connection == null ||
        connection === Minecraft.getInstance().connection?.connection && connection.isConnected
    @JvmStatic @JvmOverloads fun acceptClosed(state: CarriedContainerPackets.Closed, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val expected = closing[state.token] ?: return
        if (connection != null && expected.owner?.connection !== connection) return
        if (expected.grant != null && (state.containerId != expected.grant.containerId || state.epoch != expected.grant.epoch)) return
        closed(state.token)
    }

    internal fun mayActivateBatchGrant(state: CarriedContainerPackets.State): Boolean =
        state.status == 0 && state.token > 0 && state.token !in closing && state.token !in active &&
            state.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT && state.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            active.values.none { it.containerId == state.containerId && (it.bankId == state.bankId || it.sourceInventoryIndex == state.sourceInventoryIndex || it.kind == CarriedKind.ENDER && it.kind == state.kind) }

    /** One activation coordinator, with exact-owner final validation before the sole Ready. */
    private fun activate(grant: CarriedContainerPackets.State, request: Pending, restoring: Boolean): Boolean {
        val original = request.owner ?: return false
        val view = original.view
        if (request.cancelled || owner !== original || !original.live() || !view.mayAccept(request.id, restoring) || grant.epoch <= 0 ||
            grant.containerId != original.menu.containerId || !mayActivateBatchGrant(grant) ||
            !CarriedContainerAccess.hasNativeShape(original.menu) ||
            view.interactions.epoch != 0L && view.interactions.epoch != grant.epoch) return false
        val prepared = view.prepare(grant, restoring) ?: return false
        var committed = false
        try {
            // The first confirmation changes epoch and clears an earlier epoch's mirrors.
            // Bind BEFORE constructing this accepted grant's independent Slots.
            CarriedContainerAccess.confirmClientHost(original.menu, grant.epoch)
            view.interactions.bind(grant.epoch)
            CarriedContainerAccess.setClientBank(original.menu, grant.bankId, grant.kind, grant.token)
            if (!CarriedContainerAccess.ensureSlots(original.menu)) return false
            val diagnostic = if (restoring) ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_GRANT, view.screen) else null
            val activated = try { prepared.commit() } finally { diagnostic?.close() }
            if (!activated) return false
            if (restoring) ClientUiDiagnostics.event(view.screen, UiDiagnosticEvent.RESTORE_GRANT_COMMITTED)
            if (request.cancelled || owner !== original || !original.live() || !prepared.visible() ||
                !CarriedContainerAccess.hasNativeShape(original.menu)) return false
            opened(grant)
            grantOwners[grant.token] = original
            committed = true
            return true
        } catch (failure: Exception) {
            LogUtils.getLogger().warn("Could not commit carried grant {} for owner {}", grant.token, original.generation, failure)
            return false
        } finally {
            if (!committed) {
                invalidated(grant.token)
                if (active.values.none { it.bankId == grant.bankId && grantOwners[it.token]?.menu === original.menu })
                    CarriedContainerAccess.setClientBank(original.menu, grant.bankId, null)
                try { prepared.rollback() }
                catch (failure: Exception) { LogUtils.getLogger().warn("Could not roll back carried presentation {}", grant.token, failure) }
            }
        }
    }
    private fun takeRequest(id: Long): Pending? = pending?.takeIf { it.id == id } ?: abandoned.remove(id)
    private fun rejectGrant(grant: CarriedContainerPackets.State, request: Pending?) {
        if (grant.status == 0 && grant.token > 0 && grant.token !in active) request?.owner?.let { original ->
            // A valid Open already began the server's managed stage. Even a layout failure
            // must wait for its Close stock and never fall back to vanilla prediction.
            if (owner === original && original.live() && mayActivateBatchGrant(grant) && grant.epoch > 0 && grant.containerId == original.menu.containerId &&
                CarriedContainerAccess.hasNativeShape(original.menu) &&
                (original.view.interactions.epoch == 0L || original.view.interactions.epoch == grant.epoch)) {
                CarriedContainerAccess.confirmClientHost(original.menu, grant.epoch)
                original.view.interactions.bind(grant.epoch)
            }
            sendClose(grant, original)
        }
    }
    @JvmStatic @JvmOverloads fun accept(state: CarriedContainerPackets.State, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        if (state.requestId == 0L) {
            val original = grantOwners[state.token]
            if (invalidated(state)) original?.view?.invalidated(state)
            return
        }
        val expected = pending?.takeIf { it.id == state.requestId } ?: abandoned[state.requestId]
        if (expected?.kind != RequestKind.OPEN) return
        if (expected.owner?.let { connection != null && it.connection !== connection || state.containerId != it.menu.containerId } == true) return
        val request = takeRequest(state.requestId)
        val accepted = request?.kind == RequestKind.OPEN && activate(state, request, restoring = false)
        if (!accepted && request?.owner === owner) request?.owner?.view?.denied(state)
        else request?.owner?.view?.reject(state.requestId) // Also resolves the adapter's request on success.
        openResolved(state.requestId)
        if (accepted) PacketDistributor.sendToServer(CarriedContainerPackets.Ready(state.token, state.containerId, state.epoch))
        else rejectGrant(state, request)
    }
    @JvmStatic @JvmOverloads fun acceptRestoreCancelled(state: CarriedContainerPackets.RestoreCancelled, connection: Connection? = null) {
        if (connection == null || !currentReceiptConnection(connection)) return
        restoreCancellation.accept(state, connection)
        // Preference-only receipt: never bind an epoch, settle stock or release requests.
    }

    @JvmStatic @JvmOverloads fun acceptSaved(state: CarriedContainerPackets.SavedState, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val expected = pending?.takeIf { it.id == state.requestId } ?: abandoned[state.requestId]
        if (expected?.kind != RequestKind.SAVED) return
        if (expected.owner?.let { connection != null && it.connection !== connection || state.containerId != it.menu.containerId } == true) return
        val diagnostic = expected.owner?.view?.screen?.let { ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_REPLY, it) }
        try {
        val request = takeRequest(state.requestId)
        val original = request?.owner
        val accepted = mutableListOf<CarriedContainerPackets.State>()
        val valid = request?.kind == RequestKind.SAVED && !request.cancelled && validSavedReply(state) && original != null &&
            owner === original && original.live() && original.view.mayAccept(state.requestId, true) &&
            CarriedContainerAccess.hasNativeShape(original.menu) &&
            (original.view.interactions.epoch == 0L || state.epoch == 0L || original.view.interactions.epoch == state.epoch)
        val grants = state.results.map { result ->
            CarriedContainerPackets.State(state.requestId, result.token, result.sourceInventoryIndex, result.status,
                result.kind, result.bankId, state.containerId, state.epoch)
        }
        // The server owns omitted-token cancellation. Bind the batch's managed stage even
        // when geometry accepts no banks; do not emit a Close/full per omitted sibling.
        if (valid && state.epoch > 0) {
            CarriedContainerAccess.confirmClientHost(original.menu, state.epoch)
            original.view.interactions.bind(state.epoch)
        }
        grants.forEach { grant ->
            if (valid && activate(grant, request, restoring = true)) accepted += grant
        }
        if (valid && !request.cancelled && owner === original && original.live() && original.view.mayAccept(state.requestId, true)) {
            original.view.resolvedRestore(accepted)
            ClientUiDiagnostics.event(original.view.screen, UiDiagnosticEvent.RESTORE_COMPLETE)
            if (state.epoch > 0) PacketDistributor.sendToServer(CarriedContainerPackets.BatchReady(state.requestId, accepted.map { it.token }, original.menu.containerId, state.epoch))
        } else {
            original?.view?.screen?.let { ClientUiDiagnostics.event(it, UiDiagnosticEvent.RESTORE_REJECTED) }
            original?.view?.reject(state.requestId)
            grants.forEach { rejectGrant(it, request) } // Vanished owner: only exact old grants.
        }
        openResolved(state.requestId)
        } finally { diagnostic?.close() }
    }
    private fun validSavedReply(state: CarriedContainerPackets.SavedState): Boolean {
        val results = state.results
        val successes = results.filter { it.status == 0 }
        return state.requestId > 0 && (successes.isEmpty() || state.epoch > 0) && results.size <= CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            results.map { it.sourceInventoryIndex }.distinct().size == results.size && results.count { it.kind == CarriedKind.ENDER } <= 1 &&
            results.all { it.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
                if (it.status == 0) it.token > 0 && it.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT else it.status == 4 && it.token == 0L && it.bankId == -1 } &&
            successes.map { it.token }.distinct().size == successes.size && successes.map { it.bankId }.distinct().size == successes.size
    }
    @JvmStatic @JvmOverloads fun acceptSnapshot(snapshot: CarriedInteractionPackets.Snapshot, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val original = owner ?: return
        if (connection != null && original.connection !== connection) return
        if (original.live() && snapshot.containerId == original.menu.containerId) original.view.interactions.accept(snapshot)
    }
    @JvmStatic fun reset() {
        restoreCancellation.resetEnvironment()
        owner?.let { endOwner(it, lifecycle = true) }
        active.clear(); grantOwners.clear(); closing.clear(); pending = null; abandoned.clear()
        restoreQueue.clear(); restoreScope = null; restoreDiscardNotice = false
    }
    @JvmStatic @JvmOverloads fun resetForLifecycle(connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val discarded = awaitingRestore
        reset()
        restoreDiscardNotice = discarded
    }
}
