package com.nullsora.latticeui.api.server.commands

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.server.inventory.ServerCommandModuleInventory
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu

class ServerCommandContext internal constructor(val sender: ServerPlayer, val menu: AbstractContainerMenu, val host: LayoutKind,
    val moduleInventory: ServerCommandModuleInventory? = null)

fun interface ServerCommandHandler<P : Any, R : Any> {
    /** Re-resolve the real target, check permissions and expected revision BEFORE mutation. */
    fun execute(context: ServerCommandContext, parameters: P): CommandFinal<R>
}
