package com.nullsora.latticeui.server.actions

import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import com.nullsora.latticeui.server.carried.HostStage
import com.nullsora.latticeui.server.carried.HostActionState

/** Exact native host qualification. Banks may join this stage without resetting its sequence. */
internal class HostActionBinding(override val epoch: Long, override val attach: Long, override val player: ServerPlayer,
    override val menu: AbstractContainerMenu, private val actions: HostActionState) : HostStage {
    override val connection = player.connection
    override val lifetime = com.nullsora.latticeui.api.server.commands.ServerHostLifetime()
    override val executing get() = actions.executing
}
