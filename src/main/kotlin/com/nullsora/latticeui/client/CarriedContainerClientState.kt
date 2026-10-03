package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.LayoutScope
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.neoforged.neoforge.network.PacketDistributor

internal data class CarriedContainerRestoreIntent(val previousToken: Long, val presentation: CarriedContainerPresentation)

/** Receipt/authorization mirror only; client ItemStack copies are never authoritative. */
object CarriedContainerClientState {
    private val active = linkedMapOf<Long, CarriedContainerPackets.State>()
    val accesses: List<CarriedContainerPackets.State> get() = active.values.toList()
    val readyTokens: List<Long> get() = active.keys.toList()
    private val closingTokens = mutableSetOf<Long>()
    private var pendingRequestId = 0L
    private var pendingRequestIsBatch = false
    private val restoreQueue = ArrayDeque<CarriedContainerRestoreIntent>()
    private data class RestoreScope(val connection: Connection, val layout: LayoutScope)
    private var restoreScope: RestoreScope? = null
    private var restoreDiscardNotice = false
    val awaitingRestore: Boolean get() = restoreQueue.isNotEmpty() || pendingRequestIsBatch
    val maySendVanillaClick: Boolean get() = active.isEmpty() && !awaitingClose && !awaitingOpen && !awaitingRestore
    val awaitingClose: Boolean get() = closingTokens.isNotEmpty()
    val awaitingOpen: Boolean get() = pendingRequestId != 0L

    fun openRequested(id: Long): Boolean {
        if (awaitingRestore) return false
        return requestStarted(id)
    }

    internal fun beginRestoreBatch(id: Long): List<CarriedContainerRestoreIntent>? {
        // Keep the whole queue until every original Close and earlier request has resolved.
        if (restoreQueue.isEmpty() || !requestStarted(id)) return null
        pendingRequestIsBatch = true
        return restoreQueue.toList().also { restoreQueue.clear() }
    }

    private fun requestStarted(id: Long): Boolean {
        if (awaitingOpen || awaitingClose || id == 0L) return false
        pendingRequestId = id
        return true
    }

    fun openResolved(id: Long) {
        if (id != pendingRequestId) return
        pendingRequestId = 0L
        pendingRequestIsBatch = false
    }

    /** Screen-independent history contains no placement owner and never crosses a disk boundary. */
    internal fun enterLayoutScope(layout: LayoutScope?): Boolean {
        val client = Minecraft.getInstance()
        val connection = client.connection?.connection
        val current = if (layout != null && connection != null) RestoreScope(connection, layout) else null
        val discarded = restoreDiscardNotice || restoreScope != current && awaitingRestore
        if (restoreScope != current) discardRestoreIntents()
        restoreScope = current
        restoreDiscardNotice = false
        return discarded
    }

    internal fun matchesRestoreScope(layout: LayoutScope?): Boolean {
        val scope = restoreScope ?: return false
        val client = Minecraft.getInstance()
        return scope.layout == layout && scope.connection === client.connection?.connection
    }

    internal fun retainForRestore(token: Long, presentation: CarriedContainerPresentation): Boolean {
        if (restoreQueue.size >= CarriedContainerAccess.SOURCE_SLOT_COUNT || token !in active ||
            !matchesRestoreScope(restoreScope?.layout) || !beginClosing(token)) return false
        restoreQueue.addLast(CarriedContainerRestoreIntent(token, presentation))
        PacketDistributor.sendToServer(CarriedContainerPackets.Close(token, restore = true))
        return true
    }

    internal fun closeWithoutRestore(token: Long) {
        val connection = Minecraft.getInstance().connection?.connection
        if (connection?.isConnected == true && beginClosing(token))
            PacketDistributor.sendToServer(CarriedContainerPackets.Close(token))
        else invalidated(token)
    }

    internal fun discardRestoreIntents() {
        val tokens = restoreQueue.map { it.previousToken }
        restoreQueue.clear()
        val connection = Minecraft.getInstance().connection?.connection
        if (connection !== restoreScope?.connection || connection?.isConnected != true) return
        tokens.forEach { token ->
            // A Close(true) may still be awaiting its ack. This explicit cancellation must reach
            // the server anyway; its old-token reply cannot invalidate any new bank occupant.
            beginClosing(token)
            PacketDistributor.sendToServer(CarriedContainerPackets.Close(token))
        }
        // In-flight requests keep their barrier until their receipt arrives. Their old Screen
        // has dropped its presentation, so a late success is closed, never authorized invisibly.
    }

    @JvmStatic fun checkLifecycle() {
        if (restoreScope == null) return
        val client = Minecraft.getInstance()
        val player = client.player
        if (player == null || !player.isAlive || player.isRemoved || player.isSpectator ||
            client.gameMode?.hasInfiniteItems() != false || !matchesRestoreScope(restoreScope?.layout)) {
            if (awaitingRestore) restoreDiscardNotice = true
            discardRestoreIntents()
            restoreScope = null
        }
    }

    /** Shared by successive inventory screens: a server State(0) is not the Close acknowledgement.
     * The ordered Closed reply follows any earlier tokened click and the actual Close handler. */
    fun beginClosing(closeToken: Long): Boolean {
        if (closeToken == 0L || !closingTokens.add(closeToken)) return false
        invalidated(closeToken)
        return true
    }

    fun opened(state: CarriedContainerPackets.State) {
        check(state.status == 0 && state.token != 0L && state.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT)
        check(state.token !in closingTokens && active.values.none { it.bankId == state.bankId })
        active[state.token] = state
    }

    fun invalidated(token: Long) { active.remove(token) }

    /** Only a reply for this exact Close can release a closing barrier. */
    fun closed(closeToken: Long) {
        closingTokens.remove(closeToken)
    }

    @JvmStatic fun acceptClosed(state: CarriedContainerPackets.Closed) {
        closed(state.token)
    }

    internal fun mayActivateBatchGrant(state: CarriedContainerPackets.State): Boolean =
        state.status == 0 && state.token > 0 && state.token !in closingTokens && state.token !in active &&
            state.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            state.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            active.values.none { it.bankId == state.bankId || it.sourceInventoryIndex == state.sourceInventoryIndex }

    /** One main-thread receipt: attach the table once, activate in original order, then Ready once. */
    @JvmStatic fun acceptBatch(state: CarriedContainerPackets.BatchState) {
        val expected = pendingRequestIsBatch && state.requestId == pendingRequestId
        val client = Minecraft.getInstance()
        val screen = client.screen as? LatticeInventoryScreen
        if (!expected || screen == null || !screen.mayAcceptCarriedContainerBatch(state.requestId)) {
            if (expected) {
                screen?.rejectCarriedContainerBatch(state.requestId)
                openResolved(state.requestId)
            }
            // A duplicate of an already active batch must never close its visible tokens.
            closeBatchGrants(state)
            return
        }
        val menu = client.player?.inventoryMenu
        val accepted = if (!screen.matchesCarriedContainerBatch(state) || menu == null ||
            state.results.any { it.status == 0 } && !CarriedContainerAccess.ensureSlots(menu)) {
            // Clear BOTH owners on an owned but unusable reply, so input cannot be stranded.
            screen.rejectCarriedContainerBatch(state.requestId)
            emptyList()
        } else screen.acceptCarriedContainerBatch(state)
        accepted.forEach { grant ->
            CarriedContainerAccess.setClientBank(menu!!, grant.bankId, grant.kind, grant.token)
            opened(grant)
        }
        closeBatchGrants(state)
        // Even an all-failed owned batch consumes its one Ready phase, with no full snapshot.
        // Stale/vanished-screen replies above never send Ready or touch a newer batch phase.
        PacketDistributor.sendToServer(CarriedContainerPackets.BatchReady(state.requestId, accepted.map { it.token }))
        openResolved(state.requestId)
    }

    private fun closeBatchGrants(state: CarriedContainerPackets.BatchState) {
        state.results.filter { it.status == 0 && it.token > 0 && it.token !in active }
            .forEach { closeWithoutRestore(it.token) }
    }

    @JvmStatic fun accept(state: CarriedContainerPackets.State) {
        if (state.requestId == 0L) {
            (Minecraft.getInstance().screen as? LatticeInventoryScreen)?.acceptCarriedContainerState(state)
            invalidated(state.token)
            return
        }
        val expected = !pendingRequestIsBatch && state.requestId == pendingRequestId
        if (expected) openResolved(state.requestId)
        val screen = Minecraft.getInstance().screen as? LatticeInventoryScreen
        if (screen == null || !expected || !screen.mayAcceptCarriedContainerState(state.requestId)) {
            // Without an active Lattice screen we never send Ready, so the server cannot
            // send appended slots or contents. Leave the client's native menu untouched.
            if (state.status == 0 && state.token != 0L && state.token !in active) closeWithoutRestore(state.token)
            return
        }
        // State alone never causes a full snapshot. Prepare the local menu first; only after
        // on-screen activation may Ready confirm the full source-sized table and this bank's contents.
        if (state.status == 0 && state.token != 0L) {
            val menu = Minecraft.getInstance().player?.inventoryMenu
            if (menu == null || state.bankId !in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT ||
                active.values.any { it.bankId == state.bankId } || !CarriedContainerAccess.ensureSlots(menu)) {
                // Treat an incompatible client menu as a failed Open for both the per-screen
                // placement and the cross-screen input barrier, then wait for the Close ack.
                screen.acceptCarriedContainerState(state.copy(token = 0L, sourceInventoryIndex = -1, status = 4))
                closeWithoutRestore(state.token)
                return
            }
        }
        if (!screen.acceptCarriedContainerState(state)) {
            if (state.status == 0 && state.token != 0L && state.token !in active) closeWithoutRestore(state.token)
            return
        }
        Minecraft.getInstance().player?.inventoryMenu?.let { CarriedContainerAccess.setClientBank(it, state.bankId, state.kind, state.token) }
        opened(state)
        // The first Ready permits the full table; subsequent Ready packets authorize only
        // their bank. Never send one for a stale response, incompatible menu or vanished screen.
        PacketDistributor.sendToServer(CarriedContainerPackets.Ready(state.token))
    }

    @JvmStatic fun reset() {
        active.clear()
        closingTokens.clear()
        pendingRequestId = 0L
        pendingRequestIsBatch = false
        restoreQueue.clear()
        restoreScope = null
        restoreDiscardNotice = false
    }
}
