package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedKind
import net.minecraft.client.Minecraft
import net.neoforged.neoforge.network.PacketDistributor

/** Receipt/authorization mirror only; client ItemStack copies are never authoritative. */
object CarriedContainerClientState {
    @JvmStatic var token = 0L
        private set
    @JvmStatic var sourceInventoryIndex = -1
        private set
    @JvmStatic var requestId = 0L
        private set
    @JvmStatic var status = 5
        private set
    var kind = CarriedKind.SHULKER
        private set
    private var closingToken = 0L
    private var pendingRequestId = 0L
    val maySendVanillaClick: Boolean get() = token == 0L && closingToken == 0L && pendingRequestId == 0L
    val awaitingClose: Boolean get() = closingToken != 0L
    val awaitingOpen: Boolean get() = pendingRequestId != 0L

    fun openRequested(id: Long): Boolean {
        if (!maySendVanillaClick || id == 0L) return false
        pendingRequestId = id
        return true
    }

    fun openResolved(id: Long) {
        if (id == pendingRequestId) pendingRequestId = 0L
    }

    /** Shared by successive inventory screens: a server State(0) is not the Close acknowledgement.
     * The ordered Closed reply follows any earlier tokened click and the actual Close handler. */
    fun beginClosing(closeToken: Long): Boolean {
        if (closeToken == 0L || closingToken == closeToken) return false
        closingToken = closeToken
        invalidated()
        return true
    }

    fun opened(state: CarriedContainerPackets.State) {
        check(!awaitingClose && state.status == 0 && state.token != 0L)
        requestId = state.requestId
        token = state.token
        sourceInventoryIndex = state.sourceInventoryIndex
        status = state.status
        kind = state.kind
    }

    fun invalidated() {
        token = 0L
        sourceInventoryIndex = -1
        status = 5
    }

    /** Only a reply for this exact Close can release a closing barrier. */
    fun closed(closeToken: Long) {
        if (closingToken == closeToken) closingToken = 0L
    }

    @JvmStatic fun acceptClosed(state: CarriedContainerPackets.Closed) {
        if (!awaitingClose || closingToken != state.token) return
        if (state.stillActive == 0L) {
            closed(state.token)
        } else if (beginClosing(state.stillActive)) {
            PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.stillActive))
        }
    }

    @JvmStatic fun accept(state: CarriedContainerPackets.State) {
        if (state.requestId != 0L) openResolved(state.requestId)
        val screen = Minecraft.getInstance().screen as? LatticeInventoryScreen
        if (screen == null) {
            // Without an active Lattice screen we never send Ready, so the server cannot
            // send appended slots or contents. Leave the client's native menu untouched.
            if (state.token != 0L && beginClosing(state.token))
                PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.token))
            if (state.requestId == 0L) invalidated()
            return
        }
        // State alone never causes a full snapshot. Prepare the local menu first; only after
        // on-screen activation may Ready authorize the server's 73-slot SetContent.
        if (state.status == 0 && state.token != 0L) {
            val menu = Minecraft.getInstance().player?.inventoryMenu
            if (menu == null || !CarriedContainerAccess.ensureSlots(menu)) {
                // Treat an incompatible client menu as a failed Open for both the per-screen
                // placement and the cross-screen input barrier, then wait for the Close ack.
                screen.acceptCarriedContainerState(state.copy(token = 0L, sourceInventoryIndex = -1, status = 4))
                if (beginClosing(state.token)) PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.token))
                return
            }
        }
        if (!screen.acceptCarriedContainerState(state)) {
            if (state.token != 0L && token != state.token) {
                if (token == 0L) {
                    if (beginClosing(state.token)) PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.token))
                } else {
                    // A different, already-authorized screen must not be invalidated by a late reply.
                    PacketDistributor.sendToServer(CarriedContainerPackets.Close(state.token))
                }
            }
            return
        }
        if (state.requestId == 0L) {
            invalidated()
        } else {
            Minecraft.getInstance().player?.inventoryMenu?.let { CarriedContainerAccess.setClientKind(it, state.kind) }
            opened(state)
            // The server may now attach real slots and send a 73-item full snapshot. Never
            // send Ready for a stale response, an incompatible menu, or a vanished screen.
            PacketDistributor.sendToServer(CarriedContainerPackets.Ready(state.token))
        }
    }

    @JvmStatic fun reset() {
        invalidated()
        closingToken = 0L
        pendingRequestId = 0L
        requestId = 0
    }
}
