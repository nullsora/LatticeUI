package com.nullsora.latticeui.client.actions.carried

import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import com.nullsora.latticeui.shared.actions.CarriedBankSnapshot


import com.nullsora.latticeui.client.actions.ClientHostCommands
import com.nullsora.latticeui.client.actions.ClientHostInteraction
import com.nullsora.latticeui.client.actions.HostOwnerIdentity
import com.nullsora.latticeui.client.actions.carried.CarriedRequestBarrier.Kind
import com.nullsora.latticeui.client.actions.carried.CarriedRequestBarrier.Request

import com.nullsora.latticeui.api.client.UiDiagnosticEvent
import com.nullsora.latticeui.api.client.ClientUiDiagnostics
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.menu.NativeMenuAccess as CarriedContainerAccess
import com.nullsora.latticeui.client.actions.carried.ClientBankMirror
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.actions.HostCommandModel as HostCommands
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.api.LayoutKind
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.minecraft.world.entity.player.Player
import com.nullsora.latticeui.client.actions.ClientActionTransport
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Sole owner of pending requests, grants, mirrors and exact closing barriers for both hosts. */
object CarriedContainerClientState {
    internal fun allowsAccessMode(client: Minecraft): Boolean =
        client.player?.isSpectator == false && client.gameMode?.playerMode?.isSurvival == true

    private class Owner(val view: CarriedHostView, val generation: Long) {
        val client = Minecraft.getInstance()
        val screen = view.screen
        val menu = view.menu
        val player = requireNotNull(client.player)
        val playerId = player.uuid
        val world = client.level
        val connection = client.connection?.connection
        val identity = HostOwnerIdentity(screen, menu, player, playerId, world, connection, generation)
        var ended = false
        private fun currentIdentity(): HostOwnerIdentity? = client.player?.let { current ->
            HostOwnerIdentity(client.screen ?: screen, current.containerMenu, current, current.uuid,
                client.level, client.connection?.connection, generation)
        }
        fun environmentValid(): Boolean = !ended && currentIdentity()?.let(identity::sameEnvironment) == true && connection?.isConnected == true &&
            player.isAlive && !player.isRemoved && allowsAccessMode(client)
        fun live(): Boolean = environmentValid() && client.screen === screen && currentIdentity()?.let(identity::sameHost) == true
    }
    private var generation = 0L
    private var owner: Owner? = null
    private val active = linkedMapOf<Long, CarriedAccessModel.State>()
    private val grantOwners = mutableMapOf<Long, Owner>()
    private data class PendingReady(val owner: Owner, val grant: CarriedAccessModel.State, val view: PreparedCarriedView)
    private var pendingReady: PendingReady? = null
    private data class Closing(val grant: CarriedAccessModel.State?, val owner: Owner?, var sentRestore: Boolean? = null)
    private val closing = mutableMapOf<Long, Closing>()
    private val requests = CarriedRequestBarrier<Owner>()
    private val requestSequence = AtomicLong(System.currentTimeMillis() * 1000)
    internal fun nextRequestId(): Long = requestSequence.incrementAndGet()
    val accesses: List<CarriedAccessModel.State> get() = active.values.filter { pendingReady?.grant !== it }
    val readyTokens: List<Long> get() = active.values.mapNotNull { if (pendingReady?.grant === it) null else it.token }
    fun readyTokens(containerId: Int): List<Long> = active.values.mapNotNull {
        if (it.containerId == containerId && pendingReady?.grant !== it) it.token else null
    }
    /** Presentation can exist while Ready stock is pending, without granting inventory input. */
    internal fun ownsPage(grant: CarriedAccessModel.State): Boolean = active[grant.token] === grant
    internal fun isReadyPage(grant: CarriedAccessModel.State): Boolean =
        ownsPage(grant) && pendingReady?.grant !== grant

    internal fun stockBindings(host: ClientHostInteraction, containerId: Int, epoch: Long): List<CarriedAccessModel.State> =
        active.values.filter { it.containerId == containerId && it.epoch == epoch && grantOwners[it.token]?.view?.interactions === host }
    private fun relevant(original: Owner?): Boolean = owner == null || original == null || original.connection === owner?.connection
    val awaitingClose: Boolean get() = closing.values.any { relevant(it.owner) }
    val awaitingOpen: Boolean get() = pendingReady?.owner?.let(::relevant) == true || requests.blocks(::relevant)
    val awaitingRestore: Boolean get() = requests.pending?.kind == Kind.SAVED
    val maySendVanillaClick: Boolean get() = active.isEmpty() && !awaitingClose && !awaitingOpen && !awaitingRestore

    /** awaitingOpen includes the catalog request itself. Only its sent, pre-reply interval
     * permits presentation-only focus; never relax the request barrier for inventory input. */
    internal fun awaitingSavedCatalog(view: CarriedHostView, id: Long): Boolean {
        val request = requests.lookup(id, Kind.SAVED) ?: return false
        val original = request.owner ?: return false
        return requests.pending === request && request.sent && !request.cancelled &&
            owner === original && original.view === view && original.live() && view.mayAccept(id, true) &&
            pendingReady == null && !awaitingClose && !cancellationPending(original) &&
            requests.requests.none { it !== request && relevant(it.owner) } &&
            !view.interactions.busy && !view.interactions.waitingStock
    }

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
        val retiredRequest = requests.pending?.takeIf { it.owner === original }
        retiredRequest?.let { retirePendingRequest(it.id) }
        // Remove a preferred candidate before the host captures displays or elects restore=true.
        pendingReady?.takeIf { it.owner === original }?.let {
            invalidated(it.grant.token)
            sendClose(it.grant, original)
        }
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
        ClientBankMirror.endClientHost(original.menu)
        original.view.interactions.close()
    }

    private fun cancellationPending(original: Owner): Boolean = restoreCancellation.awaiting(original.view.layoutScope, original.playerId, original.view.layoutKind)
    fun openRequested(id: Long): Boolean = !awaitingRestore && owner?.let { !cancellationPending(it) } != false && requestStarted(id, Kind.OPEN)
    internal fun ownOpen(id: Long, view: CarriedHostView) {
        if (owner?.view === view) requests.pending?.takeIf { it.id == id }?.owner = owner
    }
    internal fun openSharedRequested(id: Long, view: CarriedHostView): Boolean =
        owner?.let { it.view === view && !cancellationPending(it) } == true && requestStarted(id, Kind.OPEN)
    internal fun beginSavedRestore(id: Long, view: CarriedHostView): Boolean {
        val original = owner ?: return false
        if (original.view !== view || cancellationPending(original) || !requestStarted(id, Kind.SAVED)) return false
        ClientUiDiagnostics.event(view.screen, UiDiagnosticEvent.RESTORE_REQUEST)
        return true
    }
    private fun requestStarted(id: Long, kind: Kind): Boolean =
        !awaitingOpen && !awaitingClose && requests.start(id, kind, owner)
    internal fun retirePendingRequest(id: Long) {
        requests.retire(id)
        pendingReady?.takeIf { it.grant.requestId == id }?.let(::abandonPreferredOpen)
    }
    internal fun hostRequestSent(view: CarriedHostView?, id: Long): Boolean {
        val request = requests.pending?.takeIf { it.id == id && it.owner?.view === view && !it.cancelled && !it.sent } ?: return false
        request.sent = true
        if (request.kind == Kind.SAVED) request.owner?.view?.screen?.let { ClientUiDiagnostics.event(it, UiDiagnosticEvent.RESTORE_SENT) }
        return true
    }
    internal fun hostRequestDenied(view: CarriedHostView, id: Long) {
        val request = requests.pending?.takeIf { it.id == id && it.owner?.view === view } ?: return
        if (requests.resolveUnsent(request)) request.owner?.takeIf { it.live() }?.view?.reject(id)
    }

    private data class RestoreScope(val connection: Connection, val layout: LayoutScope, val playerId: UUID, val player: Player)
    private var restoreScope: RestoreScope? = null
    private var restoreDiscardNotice = false
    private fun currentCancellationEnvironment(identity: HostOwnerIdentity): Boolean {
        val client = Minecraft.getInstance()
        val player = client.player ?: return false
        val connection = client.connection?.connection ?: return false
        return connection.isConnected && player.isAlive && !player.isRemoved && identity.sameEnvironment(
            HostOwnerIdentity(identity.screen, player.containerMenu, player, player.uuid, client.level, connection, identity.generation))
    }
    private val restoreCancellation = RestoreCancellation(::nextRequestId, ::currentCancellationEnvironment) { identity, request ->
        // Recheck immediately before using the distributor: an old connection never sends
        // a cancellation through whichever connection happens to be current now.
        if (!currentCancellationEnvironment(identity)) false
        else try { ClientActionTransport.current.send(request); true }
        catch (failure: Exception) { LogUtils.getLogger().warn("Could not send {} restore cancellation {}", request.scope, request.requestId, failure); false }
    }
    internal fun cancelRestore(layout: LayoutScope?, view: CarriedHostView): Boolean {
        if (view.layoutScope != layout) return false
        val original = owner?.takeIf { it.view === view && it.player.containerMenu === it.menu && it.environmentValid() } ?: return false
        val identity = original.identity
        if (!currentCancellationEnvironment(identity)) return false
        requests.requests.filter { request ->
            request.owner?.let { it.view.layoutKind == view.layoutKind && it.view.layoutScope == layout && it.identity.sameEnvironment(identity) } == true
        }.forEach { it.cancelled = true }
        pendingReady?.takeIf { it.owner === original }?.let(::abandonPreferredOpen)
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
        restoreScope = current
        restoreDiscardNotice = false
        return discarded
    }
    internal fun matchesRestoreScope(layout: LayoutScope?): Boolean {
        val scope = restoreScope ?: return false
        val client = Minecraft.getInstance()
        return scope.layout == layout && scope.connection === client.connection?.connection && scope.player === client.player && scope.playerId == client.player?.uuid
    }
    /** Close barriers track only in-flight authority. Retained intent lives on the server,
     * not in a client queue that would block this same screen or schedule another open. */
    internal fun retirePage(grant: CarriedAccessModel.State, notifyServer: Boolean, restore: Boolean): Boolean {
        if (!ownsPage(grant)) return false
        val pending = pendingReady?.takeIf { it.grant === grant }
        val retain = if (notifyServer) {
            val original = grantOwners[grant.token] ?: return false
            val keep = restore && pending == null && matchesRestoreScope(original.view.layoutScope)
            if (!beginClosing(grant.token)) return false
            sendClose(grant, original, keep)
            keep
        } else {
            invalidated(grant.token)
            false
        }
        // Geometry may remove a tentative page even though the original Screen stays open.
        if (pending != null && owner === pending.owner && pending.owner.live()) pending.owner.view.reject(grant.requestId)
        return retain
    }
    private fun sendClose(grant: CarriedAccessModel.State, original: Owner, restore: Boolean = false) {
        // Never send a packet from an old connection through the new connection's distributor.
        if (original.connection !== original.client.connection?.connection || original.connection?.isConnected != true || grant.epoch <= 0) return
        val barrier = closing.getOrPut(grant.token) { Closing(grant, original) }
        if (barrier.sentRestore == restore) return
        barrier.sentRestore = restore
        ClientActionTransport.current.send(CarriedAccessModel.Close(grant.token, restore, grant.containerId, grant.epoch))
    }
    @JvmStatic fun checkLifecycle() {
        restoreCancellation.releaseInactive()
        owner?.let { if (!it.live()) endOwner(it, lifecycle = !it.environmentValid()) }
        val scope = restoreScope ?: return
        val client = Minecraft.getInstance()
        // Mode loss retires the host above, but the same player's environment and
        // outstanding close/cancellation barriers still belong to this connection.
        if (client.player !== scope.player || client.level == null || client.connection?.connection !== scope.connection ||
            scope.connection.isConnected != true || !scope.player.isAlive || scope.player.isRemoved) {
            if (awaitingRestore) restoreDiscardNotice = true
            resetForLifecycle()
        }
    }
    @JvmStatic fun connectionOpened(connection: Connection) {
        ClientHostCommands.reset()
        owner?.takeIf { it.connection !== connection }?.let { endOwner(it, lifecycle = true) }
        closing.entries.removeIf { it.value.owner?.connection !== connection }
        requests.discardAbandoned { it?.connection !== connection }
        if (restoreScope?.connection !== connection) {
            restoreDiscardNotice = awaitingRestore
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
        requests.discardAbandoned { it?.connection === connection }
        if (restoreScope?.connection === connection) {
            restoreDiscardNotice = awaitingRestore
            restoreScope = null
        }
    }
    fun beginClosing(closeToken: Long): Boolean {
        if (closeToken == 0L || closeToken in closing) return false
        closing[closeToken] = Closing(active[closeToken], grantOwners[closeToken])
        pendingReady?.takeIf { it.grant.token == closeToken }?.let { it.owner.view.interactions.awaitRetiredBankStock(it.grant) }
        invalidated(closeToken)
        return true
    }
    fun opened(state: CarriedAccessModel.State) {
        // A free bank number is not a distinct source. Recheck at commit rather than relying on
        // the earlier batch/open preflight, which may have seen a different set of active grants.
        check(mayActivateBatchGrant(state))
        active[state.token] = state
    }
    fun invalidated(token: Long) {
        val grant = active.remove(token)
        val original = grantOwners.remove(token)
        if (grant != null && original != null) {
            ClientBankMirror.removeClientBank(original.menu, grant.bankId, grant.token, grant.epoch)
            pendingReady?.takeIf { it.grant === grant }?.let {
                pendingReady = null
                try { it.view.rollback() }
                catch (failure: Exception) { LogUtils.getLogger().warn("Could not roll back carried presentation {}", token, failure) }
            }
        }
    }
    fun invalidated(state: CarriedAccessModel.State): Boolean {
        val grant = active[state.token] ?: return false
        if (state.requestId != 0L || state.status == 0 || grant.containerId != state.containerId ||
            grant.bankId != state.bankId || grant.epoch != state.epoch || grant.source != state.source) return false
        invalidated(state.token)
        return true
    }
    fun closed(closeToken: Long) { closing.remove(closeToken) }
    private fun currentReceiptConnection(connection: Connection?): Boolean = connection == null ||
        connection === Minecraft.getInstance().connection?.connection && connection.isConnected
    @JvmStatic @JvmOverloads fun acceptClosed(state: CarriedAccessModel.Closed, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val expected = closing[state.token] ?: return
        if (connection != null && expected.owner?.connection !== connection) return
        if (expected.grant != null && (state.containerId != expected.grant.containerId || state.epoch != expected.grant.epoch)) return
        closed(state.token)
    }

    internal fun mayActivateBatchGrant(state: CarriedAccessModel.State): Boolean =
        state.status == 0 && state.token > 0 && state.token !in closing && state.token !in active &&
            state.bankId in 0 until MAX_CARRIED_BANKS && state.validGrantSource() &&
            active.values.none { it.containerId == state.containerId && (it.bankId == state.bankId || it.source == state.source || it.kind == CarriedKind.ENDER && it.kind == state.kind) }

    /** One activation coordinator, with exact-owner final validation before the sole Ready. */
    private fun activateOpen(grant: CarriedAccessModel.State, request: Request<Owner>): Boolean {
        val original = request.owner ?: return false
        val view = original.view
        if (requests.pending !== request || request.cancelled || owner !== original || !original.live() || !view.mayAccept(request.id, false) || grant.epoch <= 0 ||
            grant.containerId != original.menu.containerId || !mayActivateBatchGrant(grant) ||
            !CarriedContainerAccess.hasNativeShape(original.menu) ||
            view.interactions.epoch != 0L && view.interactions.epoch != grant.epoch) return false
        val prepared = view.prepareOpen(grant) ?: return false
        var committed = false
        try {
            // The first confirmation changes epoch and clears an earlier epoch's mirrors.
            // Bind BEFORE constructing this accepted grant's independent Slots.
            ClientBankMirror.confirmClientHost(original.menu, grant.epoch)
            view.interactions.bind(grant.epoch)
            ClientBankMirror.setClientBank(original.menu, grant.bankId, grant.kind, grant.token)
            if (!ClientBankMirror.ensureSlots(original.menu)) return false
            if (!prepared.commit()) return false
            if (requests.pending !== request || request.cancelled || owner !== original || !original.live() || !view.mayAccept(request.id, false) || !prepared.visible() ||
                !CarriedContainerAccess.hasNativeShape(original.menu)) return false
            opened(grant)
            grantOwners[grant.token] = original
            if (prepared.settle != null) pendingReady = PendingReady(original, grant, prepared)
            committed = true
            return true
        } catch (failure: Exception) {
            LogUtils.getLogger().warn("Could not commit carried grant {} for owner {}", grant.token, original.generation, failure)
            return false
        } finally {
            if (!committed) {
                if (active[grant.token] === grant) invalidated(grant.token)
                ClientBankMirror.removeClientBank(original.menu, grant.bankId, grant.token, grant.epoch)
                try { prepared.rollback() }
                catch (failure: Exception) { LogUtils.getLogger().warn("Could not roll back carried presentation {}", grant.token, failure) }
            }
        }
    }
    private fun rejectGrant(grant: CarriedAccessModel.State, request: Request<Owner>) {
        if (grant.status == 0 && grant.token > 0 && grant.token !in active) request.owner?.let { original ->
            // A valid Open already began the server's managed stage. Even a layout failure
            // must wait for its Close stock and never fall back to vanilla prediction.
            if (owner === original && original.live() && mayActivateBatchGrant(grant) && grant.epoch > 0 && grant.containerId == original.menu.containerId &&
                CarriedContainerAccess.hasNativeShape(original.menu) &&
                (original.view.interactions.epoch == 0L || original.view.interactions.epoch == grant.epoch)) {
                ClientBankMirror.confirmClientHost(original.menu, grant.epoch)
                original.view.interactions.bind(grant.epoch)
            }
            sendClose(grant, original)
        }
    }
    @JvmStatic @JvmOverloads fun accept(state: CarriedAccessModel.State, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        if (state.requestId == 0L) {
            val original = grantOwners[state.token]
            val preferred = pendingReady?.takeIf { it.grant.token == state.token }
            if (invalidated(state)) {
                if (preferred == null) original?.view?.invalidated(state)
                else if (owner === preferred.owner && preferred.owner.live()) {
                    preferred.owner.view.interactions.awaitRetiredBankStock(preferred.grant)
                    preferred.owner.view.preferredOpenFailed(preferred.grant.copy(status = state.status))
                }
            }
            return
        }
        val expected = requests.lookup(state.requestId, Kind.OPEN) ?: return
        if (expected.owner?.let { connection != null && it.connection !== connection || state.containerId != it.menu.containerId } == true) return
        requests.settle(expected) {
            if (activateOpen(state, expected)) {
                val waitsForReadyStock = pendingReady?.grant === state
                ClientActionTransport.current.send(CarriedAccessModel.Ready(state.token, state.containerId, state.epoch))
                if (!waitsForReadyStock) expected.owner?.view?.resolvedOpen(state)
            } else {
                rejectGrant(state, expected)
                if (expected.owner === owner) expected.owner?.view?.denied(state)
                else expected.owner?.view?.reject(state.requestId)
            }
        }
    }

    /** Called inside the current owner's FIFO apply callback, after associated bank/player/cursor stock. */
    internal fun appliedStock(host: ClientHostInteraction, snapshot: HostStockReceipt) {
        val pending = pendingReady ?: return
        val (original, grant, prepared) = pending
        val stock = snapshot.stock
        if (owner !== original || host !== original.view.interactions || stock.owner != original.playerId ||
            stock.epoch != grant.epoch || snapshot.containerId != grant.containerId || !ownsPage(grant) ||
            grantOwners[grant.token] !== original ||
            stock.banks.none { it.matchesGrant(grant) }) return
        val stored = try {
            snapshot.status == 0 && original.live() && original.view.mayAccept(grant.requestId, false) &&
                CarriedContainerAccess.hasNativeShape(original.menu) && prepared.settle?.invoke() == true
        } catch (failure: Exception) {
            LogUtils.getLogger().warn("Could not settle carried presentation {}", grant.token, failure)
            false
        }
        if (pendingReady !== pending) return
        if (stored) {
            pendingReady = null
            original.view.resolvedOpen(grant)
        } else abandonPreferredOpen(pending)
    }

    private fun abandonPreferredOpen(pending: PendingReady) {
        if (pendingReady !== pending) return
        val (original, grant) = pending
        if (beginClosing(grant.token)) sendClose(grant, original, restore = false)
        if (owner === original && original.live()) original.view.preferredOpenFailed(grant)
    }
    @JvmStatic @JvmOverloads fun acceptRestoreCancelled(state: CarriedAccessModel.RestoreCancelled, connection: Connection? = null) {
        if (connection == null || !currentReceiptConnection(connection)) return
        restoreCancellation.accept(state, connection)
        // Preference-only receipt: never bind an epoch, settle stock or release requests.
    }

    @JvmStatic @JvmOverloads fun acceptSaved(state: CarriedAccessModel.SavedState, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val request = requests.lookup(state.requestId, Kind.SAVED) ?: return
        if (request.owner?.let { connection != null && it.connection !== connection || state.containerId != it.menu.containerId } == true) return
        requests.settle(request) { settleRestoreReply(state, request) }
    }

    private fun settleRestoreReply(state: CarriedAccessModel.SavedState, request: Request<Owner>) {
        val original = request.owner
        val diagnostic = original?.screen?.let { ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_REPLY, it) }
        try {
            val batch = CarriedRestoreBatch(state)
            val settlement = if (original != null && validSavedReply(state))
                activateRestore(original, request, state.epoch, batch) else null
            if (settlement != null && original != null) {
                // Omitted grants are cancelled by this single confirmation, including no-room batches.
                batch.confirmation(settlement)?.let(ClientActionTransport.current::send)
                when (settlement) {
                    is CarriedRestoreBatch.Settlement.Placed -> {
                        settlement.views.grants.forEach { ClientUiDiagnostics.event(original.screen, UiDiagnosticEvent.RESTORE_GRANT_COMMITTED) }
                        original.view.resolvedRestore(settlement.views)
                        ClientUiDiagnostics.event(original.screen, UiDiagnosticEvent.RESTORE_COMPLETE)
                    }
                    CarriedRestoreBatch.Settlement.Declined -> {
                        original.view.reject(state.requestId)
                        ClientUiDiagnostics.event(original.screen, UiDiagnosticEvent.RESTORE_REJECTED)
                    }
                }
            } else {
                original?.screen?.let { ClientUiDiagnostics.event(it, UiDiagnosticEvent.RESTORE_REJECTED) }
                batch.grants.forEach { rejectGrant(it, request) } // Vanished owner: only exact old grants.
                original?.view?.reject(state.requestId)
            }
        } finally { diagnostic?.close() }
    }

    private fun activateRestore(original: Owner, request: Request<Owner>, epoch: Long,
        batch: CarriedRestoreBatch): CarriedRestoreBatch.Settlement? {
        val view = original.view
        fun current() = requests.pending === request && !request.cancelled && owner === original && original.live() &&
            view.mayAccept(request.id, true) && CarriedContainerAccess.hasNativeShape(original.menu) &&
            (view.interactions.epoch == 0L || epoch == 0L || view.interactions.epoch == epoch)
        if (!current()) return null
        // Bind even if no modules fit: BatchReady(empty) still settles this managed stage's stock.
        if (epoch > 0) {
            ClientBankMirror.confirmClientHost(original.menu, epoch)
            view.interactions.bind(epoch)
        }
        try {
            return ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_GRANT, view.screen).use {
                batch.commit(batch.grants.filter(::mayActivateBatchGrant), ::current, view::prepareRestore, install = { grant ->
                    ClientBankMirror.setClientBank(original.menu, grant.bankId, grant.kind, grant.token)
                    opened(grant)
                    grantOwners[grant.token] = original
                }, discard = { grant ->
                    if (active[grant.token] === grant) invalidated(grant.token)
                    else ClientBankMirror.removeClientBank(original.menu, grant.bankId, grant.token, grant.epoch)
                })
            }
        } catch (failure: Exception) {
            LogUtils.getLogger().warn("Could not commit carried restore for owner {}", original.generation, failure)
            return if (current()) CarriedRestoreBatch.Settlement.Declined else null
        }
    }
    private fun validSavedReply(state: CarriedAccessModel.SavedState): Boolean {
        val results = state.results
        val successes = results.filter { it.status == 0 }
        return state.requestId > 0 && state.epoch >= 0 && (successes.isEmpty() || state.epoch > 0) && results.size <= MAX_CARRIED_BANKS &&
            results.map { it.source }.distinct().size == results.size && results.count { it.kind == CarriedKind.ENDER } <= 1 &&
            results.all { result ->
                when (result.status) {
                    // An uninstalled external provider can be absent on this client. Drop only its
                    // placement rather than declining the other freshly qualified catalog pages.
                    0 -> result.token > 0 && result.bankId in 0 until MAX_CARRIED_BANKS &&
                        (if (result.kind == CarriedKind.EXTENSION) result.descriptor != null
                        else result.descriptor == null && result.kind.allowsSource(result.source))
                    4 -> result.token == 0L && result.bankId == -1
                    else -> false
                }
            } &&
            successes.map { it.token }.distinct().size == successes.size && successes.map { it.bankId }.distinct().size == successes.size
    }
    @JvmStatic @JvmOverloads fun acceptSnapshot(snapshot: HostStockReceipt, connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val original = owner ?: return
        if (connection != null && original.connection !== connection) return
        if (original.live() && snapshot.containerId == original.menu.containerId) original.view.interactions.accept(snapshot)
    }
    @JvmStatic fun reset() {
        restoreCancellation.resetEnvironment()
        owner?.let { endOwner(it, lifecycle = true) }
        active.clear(); grantOwners.clear(); pendingReady = null; closing.clear(); requests.clear()
        restoreScope = null; restoreDiscardNotice = false
    }
    @JvmStatic @JvmOverloads fun resetForLifecycle(connection: Connection? = null) {
        if (!currentReceiptConnection(connection)) return
        val discarded = awaitingRestore
        reset()
        restoreDiscardNotice = discarded
    }
}

private fun CarriedAccessModel.State.validGrantSource(): Boolean =
    CarriedLocations.isKnown(source) && if (kind == CarriedKind.EXTENSION) descriptor != null
    else descriptor == null && kind.allowsSource(source)

internal fun CarriedBankSnapshot.matchesGrant(grant: CarriedAccessModel.State): Boolean =
    token == grant.token && bankId == grant.bankId && if (grant.kind == CarriedKind.EXTENSION) {
        val observed = extension
        items.isEmpty() && observed != null && observed.generation >= 0 && observed.descriptor.family == grant.descriptor?.family
    } else extension == null && items.size == CarriedContainerAccess.SLOT_COUNT
