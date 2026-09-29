package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.ShulkerPackets
import net.minecraft.client.Minecraft
import net.neoforged.neoforge.network.PacketDistributor

/** Receipt/authorization mirror only; client ItemStack copies are never authoritative. */
object ShulkerClientState {
    @JvmStatic var token = 0L
        private set
    @JvmStatic var source = -1
        private set
    @JvmStatic var requestId = 0L
        private set
    @JvmStatic var status = 5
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

    fun opened(state: ShulkerPackets.State) {
        check(!awaitingClose && state.status == 0 && state.token != 0L)
        requestId = state.requestId
        token = state.token
        source = state.source
        status = state.status
    }

    fun invalidated() {
        token = 0L
        source = -1
        status = 5
    }

    /** Only a reply for this exact Close can release a closing barrier. */
    fun closed(closeToken: Long) {
        if (closingToken == closeToken) closingToken = 0L
    }

    @JvmStatic fun acceptClosed(state: ShulkerPackets.Closed) {
        if (!awaitingClose || closingToken != state.token) return
        if (state.stillActive == 0L) {
            closed(state.token)
        } else if (beginClosing(state.stillActive)) {
            PacketDistributor.sendToServer(ShulkerPackets.Close(state.stillActive))
        }
    }

    @JvmStatic fun accept(state: ShulkerPackets.State) {
        if (state.requestId != 0L) openResolved(state.requestId)
        val screen = Minecraft.getInstance().screen as? LatticeInventoryScreen
        if (screen == null) {
            if (state.token != 0L && beginClosing(state.token))
                PacketDistributor.sendToServer(ShulkerPackets.Close(state.token))
            if (state.requestId == 0L) invalidated()
            return
        }
        if (!screen.acceptShulkerState(state)) {
            if (state.token != 0L && token != state.token) {
                if (token == 0L) {
                    if (beginClosing(state.token)) PacketDistributor.sendToServer(ShulkerPackets.Close(state.token))
                } else {
                    // A different, already-authorized screen must not be invalidated by a late reply.
                    PacketDistributor.sendToServer(ShulkerPackets.Close(state.token))
                }
            }
            return
        }
        if (state.requestId == 0L) invalidated() else opened(state)
    }

    @JvmStatic fun reset() {
        invalidated()
        closingToken = 0L
        pendingRequestId = 0L
        requestId = 0
    }
}
