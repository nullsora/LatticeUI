package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import net.minecraft.client.Minecraft
import net.neoforged.neoforge.network.PacketDistributor

/** Receipt/authorization mirror only; client ItemStack copies are never authoritative. */
object CarriedContainerClientState {
    private val active = linkedMapOf<Long, CarriedContainerPackets.State>()
    val accesses: List<CarriedContainerPackets.State> get() = active.values.toList()
    val readyTokens: List<Long> get() = active.keys.toList()
    private val closingTokens = mutableSetOf<Long>()
    private var pendingRequestId = 0L
    val maySendVanillaClick: Boolean get() = active.isEmpty() && !awaitingClose && !awaitingOpen
    val awaitingClose: Boolean get() = closingTokens.isNotEmpty()
    val awaitingOpen: Boolean get() = pendingRequestId != 0L

    fun openRequested(id: Long): Boolean {
        if (awaitingOpen || awaitingClose || id == 0L) return false
        pendingRequestId = id
        return true
    }

    fun openResolved(id: Long) {
        if (id == pendingRequestId) pendingRequestId = 0L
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

    @JvmStatic fun accept(state: CarriedContainerPackets.State) {
        if (state.requestId == 0L) {
            (Minecraft.getInstance().screen as? LatticeInventoryScreen)?.acceptCarriedContainerState(state)
            invalidated(state.token)
            return
        }
        val expected = state.requestId == pendingRequestId
        if (expected) openResolved(state.requestId)
        val screen = Minecraft.getInstance().screen as? LatticeInventoryScreen
        if (screen == null || !expected) {
            // Without an active Lattice screen we never send Ready, so the server cannot
            // send appended slots or contents. Leave the client's native menu untouched.
            if (state.status == 0 && state.token != 0L && state.token !in active && beginClosing(state.token))
                PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.token))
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
                if (beginClosing(state.token)) PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.token))
                return
            }
        }
        if (!screen.acceptCarriedContainerState(state)) {
            if (state.status == 0 && state.token != 0L && state.token !in active && beginClosing(state.token))
                PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.token))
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
    }
}
