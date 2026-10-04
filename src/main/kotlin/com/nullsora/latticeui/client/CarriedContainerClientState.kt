package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.LayoutScope
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.neoforged.neoforge.network.PacketDistributor
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal data class CarriedContainerRestoreIntent(val previousToken: Long, val presentation: CarriedContainerPresentation)

/** Receipt/authorization mirror only; client ItemStack copies are never authoritative. */
object CarriedContainerClientState {
    private val active = linkedMapOf<Long, CarriedContainerPackets.State>()
    val accesses: List<CarriedContainerPackets.State> get() = active.values.toList()
    val readyTokens: List<Long> get() = active.keys.toList()
    fun readyTokens(containerId: Int): List<Long> = active.values.filter { it.containerId == containerId }.map { it.token }
    private val closingTokens = mutableSetOf<Long>()
    private var pendingRequestId = 0L
    private enum class RequestKind { OPEN, SAVED }
    private var pendingRequestKind: RequestKind? = null
    private var pendingScreen: LatticeInventoryScreen? = null
    private var pendingChest: ChestCarriedContainerOverlay? = null
    private val ownedMenus = mutableMapOf<Long, AbstractContainerMenu>()
    private val chestHosts = mutableMapOf<Long, ChestCarriedContainerOverlay>()
    private val requestSequence = AtomicLong(System.currentTimeMillis() * 1000)
    internal fun nextRequestId(): Long = requestSequence.incrementAndGet()
    private val restoreQueue = ArrayDeque<CarriedContainerRestoreIntent>()
    private data class RestoreScope(val connection: Connection, val layout: LayoutScope, val playerId: UUID, val player: Player)
    private var restoreScope: RestoreScope? = null
    private var restoreDiscardNotice = false
    val awaitingRestore: Boolean get() = restoreQueue.isNotEmpty() || pendingRequestKind == RequestKind.SAVED
    val maySendVanillaClick: Boolean get() = active.isEmpty() && !awaitingClose && !awaitingOpen && !awaitingRestore
    val awaitingClose: Boolean get() = closingTokens.isNotEmpty()
    val awaitingOpen: Boolean get() = pendingRequestId != 0L

    private class NativeInputFrame(val containerId: Int, val mayRetireSource: Boolean) {
        val retiredTokens = linkedSetOf<Long>()
    }
    private var nativeInputFrame: NativeInputFrame? = null

    /** One original native callback. Source Close packets and gesture cleanup belong to its finally. */
    fun <T> withNativeInput(containerId: Int, finishSourceMove: (Long) -> Unit, input: () -> T): T {
        val previous = nativeInputFrame
        val frame = NativeInputFrame(containerId, previous == null && !awaitingOpen && !awaitingClose)
        nativeInputFrame = frame
        try {
            return input()
        } finally {
            if (nativeInputFrame === frame) nativeInputFrame = previous
            frame.retiredTokens.forEach(finishSourceMove)
        }
    }

    /** Revoke authorization now; emit Close only after the rest of this same native callback. */
    fun sourceMovedWithinInput(containerId: Int, token: Long): Boolean {
        val frame = nativeInputFrame ?: return false
        if (!frame.mayRetireSource || frame.containerId != containerId || active[token]?.containerId != containerId ||
            !beginClosing(token)) return false
        frame.retiredTokens += token
        return true
    }

    /** A continuation is never another gesture, another menu, an appended slot or an old token click. */
    fun mayContinueNativeClick(containerId: Int, slot: Int, nativeSlotCount: Int): Boolean {
        val frame = nativeInputFrame ?: return false
        return frame.mayRetireSource && frame.containerId == containerId && frame.retiredTokens.isNotEmpty() &&
            closingTokens.all { it in frame.retiredTokens } && active.values.none { it.containerId == containerId } &&
            !awaitingOpen && (slot in 0 until nativeSlotCount || slot == -999)
    }

    fun openRequested(id: Long): Boolean {
        if (awaitingRestore) return false
        if (!requestStarted(id)) return false
        pendingRequestKind = RequestKind.OPEN
        return true
    }

    internal fun beginSavedRestore(id: Long, screen: LatticeInventoryScreen): Boolean {
        // Keep the whole queue until every original Close and earlier request has resolved.
        if (!requestStarted(id)) return false
        pendingRequestKind = RequestKind.SAVED
        pendingScreen = screen
        restoreQueue.clear() // The server catalog, not old client tokens, chooses the batch.
        return true
    }

    internal fun ownOpen(id: Long, screen: LatticeInventoryScreen) {
        if (pendingRequestId == id && pendingRequestKind == RequestKind.OPEN) pendingScreen = screen
    }

    internal fun openChestRequested(id: Long, host: ChestCarriedContainerOverlay): Boolean {
        // Inventory restoration history stays queued; it is not this transient menu's authority.
        if (!requestStarted(id)) return false
        pendingRequestKind = RequestKind.OPEN
        pendingChest = host
        return true
    }

    private fun requestStarted(id: Long): Boolean {
        if (awaitingOpen || awaitingClose || id <= 0L) return false
        pendingRequestId = id
        return true
    }

    fun openResolved(id: Long) {
        if (id != pendingRequestId) return
        pendingRequestId = 0L
        pendingRequestKind = null
        pendingScreen = null
        pendingChest = null
    }

    /** Screen-independent history contains no placement owner and never crosses a disk boundary. */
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
        return scope.layout == layout && scope.connection === client.connection?.connection &&
            scope.player === client.player && scope.playerId == client.player?.uuid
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
        ChestCarriedContainerOverlay.checkLifecycle()
        if (restoreScope == null) return
        val client = Minecraft.getInstance()
        val player = client.player
        if (player == null || !player.isAlive || player.isRemoved || player.isSpectator ||
            client.gameMode?.hasInfiniteItems() != false || !matchesRestoreScope(restoreScope?.layout)) {
            if (awaitingRestore) restoreDiscardNotice = true
            resetForLifecycle()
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
        check(state.token !in closingTokens && state.token !in active &&
            active.values.none { it.containerId == state.containerId && it.bankId == state.bankId })
        active[state.token] = state
    }

    fun invalidated(token: Long) {
        active.remove(token)
        ownedMenus.remove(token)
        chestHosts.remove(token)
    }

    /** A delayed receipt for another host/bank never revokes a current occupant. */
    fun invalidated(state: CarriedContainerPackets.State): Boolean {
        val original = active[state.token] ?: return false
        if (state.requestId != 0L || state.status == 0 || original.containerId != state.containerId || original.bankId != state.bankId) return false
        invalidated(state.token)
        return true
    }

    /** Only a reply for this exact Close can release a closing barrier. */
    fun closed(closeToken: Long) {
        closingTokens.remove(closeToken)
    }

    @JvmStatic fun acceptClosed(state: CarriedContainerPackets.Closed) {
        closed(state.token)
    }

    /** One owned main-thread receipt, all bindings/mirrors before the sole batch confirmation. */
    @JvmStatic fun acceptSaved(state: CarriedContainerPackets.SavedState) {
        val expected = pendingRequestKind == RequestKind.SAVED && state.requestId == pendingRequestId
        val screen = if (expected) pendingScreen else null
        if (screen == null || !screen.mayAcceptSavedRestore(state.requestId)) {
            if (expected) {
                screen?.rejectCarriedContainerRequest(state.requestId)
                openResolved(state.requestId)
            }
            closeSavedGrants(state)
            return // Vanished/closed Screen: never Ready, even an empty one.
        }
        val menu = Minecraft.getInstance().player?.inventoryMenu
        val accepted = if (!validSavedReply(state) || menu == null ||
            state.results.any { it.status == 0 } && !CarriedContainerAccess.ensureSlots(menu)) {
            screen.rejectCarriedContainerRequest(state.requestId)
            emptyList()
        } else screen.acceptSavedRestore(state)
        accepted.forEach { grant ->
            CarriedContainerAccess.setClientBank(menu!!, grant.bankId, grant.kind, grant.token)
            ownedMenus[grant.token] = menu
            opened(grant)
        }
        closeSavedGrants(state)
        PacketDistributor.sendToServer(CarriedContainerPackets.BatchReady(state.requestId, accepted.map { it.token }))
        openResolved(state.requestId)
    }

    private fun validSavedReply(state: CarriedContainerPackets.SavedState): Boolean {
        val results = state.results
        val successes = results.filter { it.status == 0 }
        return state.requestId > 0 && results.size <= CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            results.map { it.sourceInventoryIndex }.distinct().size == results.size &&
            results.count { it.kind == com.nullsora.latticeui.server.CarriedKind.ENDER } <= 1 &&
            results.all { it.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
                if (it.status == 0) it.token > 0 && it.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT
                else it.status == 4 && it.token == 0L && it.bankId == -1 } &&
            successes.map { it.token }.distinct().size == successes.size &&
            successes.map { it.bankId }.distinct().size == successes.size
    }

    private fun closeSavedGrants(state: CarriedContainerPackets.SavedState) {
        state.results.filter { it.status == 0 && it.token > 0 && it.token !in active }
            .forEach { closeWithoutRestore(it.token) }
    }

    internal fun mayActivateBatchGrant(state: CarriedContainerPackets.State): Boolean =
        state.status == 0 && state.token > 0 && state.token !in closingTokens && state.token !in active &&
            state.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            state.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            active.values.none { it.containerId == state.containerId &&
                (it.bankId == state.bankId || it.sourceInventoryIndex == state.sourceInventoryIndex) }

    /** Legacy replies cannot activate anything; the live GUI also uses the saved server catalog. */
    @JvmStatic fun acceptBatch(state: CarriedContainerPackets.BatchState) {
        closeBatchGrants(state)
    }

    private fun closeBatchGrants(state: CarriedContainerPackets.BatchState) {
        state.results.filter { it.status == 0 && it.token > 0 && it.token !in active }
            .forEach { closeWithoutRestore(it.token) }
    }

    @JvmStatic fun accept(state: CarriedContainerPackets.State) {
        if (state.requestId == 0L) {
            val menu = ownedMenus[state.token]
            val chest = chestHosts[state.token]
            if (!invalidated(state)) return
            if (chest != null) chest.invalidated(state)
            else if (state.containerId == 0)
                (Minecraft.getInstance().screen as? LatticeInventoryScreen)?.acceptCarriedContainerState(state)
            if (menu != null && active.values.none { ownedMenus[it.token] === menu && it.bankId == state.bankId })
                CarriedContainerAccess.setClientBank(menu, state.bankId, null)
            ownedMenus.remove(state.token)
            chestHosts.remove(state.token)
            return
        }
        val expected = pendingRequestKind == RequestKind.OPEN && state.requestId == pendingRequestId
        val chest = if (expected) pendingChest else null
        if (chest != null) {
            acceptChest(state, chest)
            return
        }
        val screen = if (expected) pendingScreen else null
        if (screen == null || !expected || state.containerId != 0 || !screen.mayAcceptCarriedContainerState(state.requestId)) {
            if (expected) {
                screen?.rejectCarriedContainerRequest(state.requestId)
                openResolved(state.requestId)
            }
            // Without an active Lattice screen we never send Ready, so the server cannot
            // send appended slots or contents. Leave the client's native menu untouched.
            if (state.status == 0 && state.token != 0L && state.token !in active) closeWithoutRestore(state.token)
            return
        }
        openResolved(state.requestId)
        // State alone never causes a full snapshot. Prepare the local menu first; only after
        // on-screen activation may Ready confirm the full source-sized table and this bank's contents.
        if (state.status == 0 && state.token != 0L) {
            val menu = Minecraft.getInstance().player?.inventoryMenu
            if (menu == null || !mayActivateBatchGrant(state) || !CarriedContainerAccess.ensureSlots(menu)) {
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
        Minecraft.getInstance().player?.inventoryMenu?.let {
            CarriedContainerAccess.setClientBank(it, state.bankId, state.kind, state.token)
            ownedMenus[state.token] = it
        }
        opened(state)
        // The first Ready permits the full table; subsequent Ready packets authorize only
        // their bank. Never send one for a stale response, incompatible menu or vanished screen.
        PacketDistributor.sendToServer(CarriedContainerPackets.Ready(state.token))
    }

    private fun acceptChest(state: CarriedContainerPackets.State, host: ChestCarriedContainerOverlay) {
        if (!host.mayAccept(state) || state.status == 0 && (!mayActivateBatchGrant(state) || state.bankId != 0 ||
                state.kind != com.nullsora.latticeui.server.CarriedKind.SHULKER)) {
            host.rejectRequest(state.requestId)
            openResolved(state.requestId)
            if (state.status == 0 && state.token > 0 && state.token !in active) closeWithoutRestore(state.token)
            return
        }
        val accepted = host.acceptState(state)
        openResolved(state.requestId)
        if (!accepted) {
            if (state.status == 0 && state.token > 0 && state.token !in active) closeWithoutRestore(state.token)
            return
        }
        // Exact live host, visible placement and complete 27-slot mirror precede the only Ready.
        CarriedContainerAccess.setClientBank(host.menu, 0, state.kind, state.token)
        ownedMenus[state.token] = host.menu
        chestHosts[state.token] = host
        opened(state)
        PacketDistributor.sendToServer(CarriedContainerPackets.Ready(state.token))
    }

    @JvmStatic fun reset() {
        ChestCarriedContainerOverlay.reset()
        pendingScreen?.rejectCarriedContainerRequest(pendingRequestId)
        active.clear()
        closingTokens.clear()
        pendingRequestId = 0L
        pendingRequestKind = null
        pendingScreen = null
        pendingChest = null
        ownedMenus.clear()
        chestHosts.clear()
        nativeInputFrame = null
        restoreQueue.clear()
        restoreScope = null
        restoreDiscardNotice = false
    }

    /** Death/disconnect revoke mirrors and receipt barriers, never cancel durable server intent. */
    @JvmStatic fun resetForLifecycle() {
        (Minecraft.getInstance().screen as? LatticeInventoryScreen)?.revokeForLifecycle()
        reset()
    }
}
