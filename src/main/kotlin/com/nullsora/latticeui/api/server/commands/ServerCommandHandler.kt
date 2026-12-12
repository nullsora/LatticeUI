package com.nullsora.latticeui.api.server.commands

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.server.inventory.ServerCommandModuleInventory
import com.nullsora.latticeui.api.server.carried.ServerCarriedCommandAccess
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu

class ServerCommandContext internal constructor(val sender: ServerPlayer, val menu: AbstractContainerMenu, val host: LayoutKind,
    val moduleInventory: ServerCommandModuleInventory? = null,
    private val carried: ((ResourceLocation, Long, Long) -> ServerCarriedCommandAccess?)? = null) {
    /** Resolve only a current, ready access of this FIFO-qualified command's sender. */
    fun carriedInventory(family: ResourceLocation, token: Long, generation: Long): ServerCarriedCommandAccess? =
        carried?.invoke(family, token, generation)
}

fun interface ServerCommandHandler<P : Any, R : Any> {
    /** Re-resolve the real target, check permissions and expected revision BEFORE mutation. */
    fun execute(context: ServerCommandContext, parameters: P): CommandFinal<R>
}
