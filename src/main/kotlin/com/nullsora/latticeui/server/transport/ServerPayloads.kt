package com.nullsora.latticeui.server.transport


import com.nullsora.latticeui.server.carried.ServerReplyPort
import com.nullsora.latticeui.shared.actions.ActionReply
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import net.minecraft.server.level.ServerPlayer

/** Optional-channel sending only; native full is committed by the action owner first. */
internal object ServerPayloads : ServerReplyPort {
    @JvmStatic fun install() { ServerReplyPort.current = this }
    override fun send(player: ServerPlayer, reply: ActionReply) {
        val payload = when (reply) {
            is HostStockReceipt -> CarriedInteractionPackets.Snapshot(reply)
            is CarriedAccessModel.State -> CarriedContainerPackets.State(reply)
            is CarriedAccessModel.CreativeBaseline -> CarriedContainerPackets.CreativeBaseline(reply.slots)
            else -> error("Unsupported unsolicited server reply: ${reply.javaClass.name}")
        }
        if (!player.hasDisconnected() && player.connection.hasChannel(payload.type())) player.connection.send(payload)
    }
}
