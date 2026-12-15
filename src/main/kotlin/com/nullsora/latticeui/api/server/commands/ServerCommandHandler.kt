package com.nullsora.latticeui.api.server.commands

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.server.inventory.ServerCommandModuleInventory
import com.nullsora.latticeui.api.server.carried.ServerCarriedCommandAccess
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.mojang.logging.LogUtils
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu

class ServerCommandContext internal constructor(val sender: ServerPlayer, val menu: AbstractContainerMenu, val host: LayoutKind,
    val moduleInventory: ServerCommandModuleInventory? = null,
    private val carried: ((ResourceLocation, Long, Long) -> ServerCarriedCommandAccess?)? = null) {
    val lifetime: ServerHostLifetime? = CarriedContainerAccess.controller(menu).commandHost?.lifetime
    /** Close settlement only. A native child page ends [lifetime] and all command
     * authority, but its parent Menu can remain open across a fresh qualification. */
    val menuLifetime: ServerHostLifetime? = CarriedContainerAccess.controller(menu).menuLifetime
    /** Resolve only a current, ready access of this FIFO-qualified command's sender. */
    fun carriedInventory(family: ResourceLocation, token: Long, generation: Long): ServerCarriedCommandAccess? =
        carried?.invoke(family, token, generation)
}

/** An observed lifetime, never an access grant. Release display subscriptions on
 * command retirement; settle shared inventory only on normal native Menu closure. */
class ServerHostLifetime internal constructor() {
    private val releases = mutableListOf<(Boolean) -> Unit>()
    var current = true
        private set

    fun onRetire(release: (normalClose: Boolean) -> Unit) {
        check(current)
        releases += release
    }

    internal fun retire(normal: Boolean): () -> Unit {
        current = false
        return {
            for (release in releases) try {
                release(normal)
            } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                LogUtils.getLogger().error("Failed to release a module host", failure)
            }
            releases.clear()
        }
    }
}

fun interface ServerCommandHandler<P : Any, R : Any> {
    /** Re-resolve the real target, check permissions and expected revision BEFORE mutation. */
    fun execute(context: ServerCommandContext, parameters: P): CommandFinal<R>
}
