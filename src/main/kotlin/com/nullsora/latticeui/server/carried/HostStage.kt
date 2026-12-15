package com.nullsora.latticeui.server.carried

import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.ServerGamePacketListenerImpl
import net.minecraft.world.inventory.AbstractContainerMenu

/** Borrowed action-stage facts used by source authority; the coordinator owns the binding. */
internal interface HostStage {
    val lifetime: com.nullsora.latticeui.api.server.commands.ServerHostLifetime
    val epoch: Long
    val attach: Long
    val player: ServerPlayer
    val menu: AbstractContainerMenu
    val connection: ServerGamePacketListenerImpl
    val executing: Boolean
}

/** S2's shared action state, composed by the Menu session. This declaration depends on
 * native owner facts, not authority/transport implementations. Native operationDepth,
 * authorization and Intent dispatch remain separate capabilities of their existing owners. */
internal class HostActionState(private val host: () -> HostStage?, private val epoch: () -> Long) {
    var sequence = 0L
        private set
    private var active: Completion? = null
    private val settlements = mutableListOf<() -> Unit>()
    fun afterAction(release: () -> Unit) {
        if (executing) settlements += release else release()
    }
    val executing get() = active != null
    private var generation = 0L

    fun reset() { sequence = 0; generation++ }

    /** Called at each path's existing consumption point. Even refused correction work is
     * guarded; neither an exception nor an uncertain native effect can replay a consumed S. */
    fun <T : Any> dispatch(player: ServerPlayer, menu: AbstractContainerMenu, requested: Long,
        outOfOrder: (Completion) -> T, action: (Completion) -> T): T? {
        if (executing) return null
        val completion = Completion(player, menu)
        active = completion
        try {
            if (requested <= 0 || requested != sequence + 1) return outOfOrder(completion)
            sequence = requested
            return action(completion)
        } finally {
            active = null
            if (settlements.isNotEmpty()) settlements.toList().also { settlements.clear() }.forEach { it() }
        }
    }

    inner class Completion internal constructor(private val player: ServerPlayer, private val menu: AbstractContainerMenu) {
        private val connection = player.connection
        private val originalHost = host()
        private val originalEpoch = epoch()
        private val originalGeneration = generation
        private var settled = false
        private fun owns() = active === this && player.containerMenu === menu && player.connection === connection &&
            !player.hasDisconnected() && host() === originalHost && generation == originalGeneration &&
            (originalEpoch == 0L || epoch() == originalEpoch)

        /** One association to the original Menu/H and, when managed, E. Recheck after native
         * full: a synchronizer callback can itself replace/retire the host with the same ID. */
        fun <T> associate(snapshot: () -> T): T? {
            if (settled) return null
            settled = true
            if (!owns()) return null
            val result = snapshot()
            return if (owns()) result else null
        }
    }
}
