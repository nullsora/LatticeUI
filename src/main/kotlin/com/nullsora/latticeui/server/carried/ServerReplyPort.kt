package com.nullsora.latticeui.server.carried


import com.nullsora.latticeui.shared.actions.ActionReply
import net.minecraft.server.level.ServerPlayer

/** Sending capability borrowed by authority and its action coordinator, not a transport implementation. */
internal interface ServerReplyPort {
    fun send(player: ServerPlayer, reply: ActionReply)
    companion object { lateinit var current: ServerReplyPort }
}
