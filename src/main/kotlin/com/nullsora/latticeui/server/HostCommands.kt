package com.nullsora.latticeui.server

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.layout.LayoutKind
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.InventoryMenu
import java.util.concurrent.atomic.AtomicLong

/** Qualification only. No bank, Slot or second execution queue is allocated here. */
internal object HostCommands {
    private val epochs = AtomicLong()
    class Binding(val epoch: Long, val attach: Long, val player: ServerPlayer, val menu: AbstractContainerMenu) {
        val connection = player.connection
        var executing = false
    }
    data class Bound(val attach: Long, val host: Long, val sequence: Long)
    data class Request(val containerId: Int, val host: Long, val epoch: Long, val revision: Long,
                       val sequence: Long, val nativeStateId: Int, val id: String, val schema: Int, val parameters: ByteArray)
    data class Result(val host: Long, val sequence: Long, val result: CommandFinal<ByteArray>,
                      val stock: CarriedInteractionPackets.Snapshot?)

    private fun live(player: ServerPlayer, menu: AbstractContainerMenu): Boolean {
        val lifecycle = CarriedContainerAccess.controller(player.inventoryMenu).restoreIntents
        return lifecycle?.let { !it.loading && !it.retired } != false &&
            player.server.playerList.getPlayer(player.uuid) === player && !player.hasDisconnected() &&
            player.isAlive && !player.isRemoved && !player.isSpectator && player.containerMenu === menu &&
            CarriedContainerAccess.supportsMenu(menu) && !CarriedContainerAccess.controller(menu).closed &&
            menu.stillValid(player) && CarriedContainerAccess.hasNativeShape(menu)
    }

    fun supportsCommands(menu: AbstractContainerMenu): Boolean = menu is InventoryMenu ||
        menu.javaClass.packageName == "net.minecraft.world.inventory" && CarriedContainerAccess.hasStandardClickPolicy(menu)

    fun matches(player: ServerPlayer, containerId: Int, host: Long): Boolean {
        val menu = player.containerMenu
        val binding = CarriedContainerAccess.controller(menu).commandHost ?: return false
        return host > 0 && host == binding.epoch && containerId == menu.containerId && binding.menu === menu &&
            binding.player === player && binding.connection === player.connection && !binding.executing &&
            CarriedContainerAccess.controller(menu).operationDepth == 0 && live(player, menu)
    }

    fun bind(player: ServerPlayer, containerId: Int, attach: Long): Bound {
        val menu = player.containerMenu
        if (attach <= 0 || menu.containerId != containerId) return Bound(attach, 0, 0)
        // A foreign opener can replace the Menu before Post tick. Never overwrite the only
        // transient-host reference while its old banks/source registrations remain alive.
        CarriedContainerAccess.check(player)
        if (!live(player, menu)) return Bound(attach, 0, 0)
        val access = CarriedContainerAccess.controller(menu)
        val owner = CarriedContainerAccess.controller(player.inventoryMenu)
        access.commandHost?.let { existing ->
            return if (existing.attach == attach && existing.player === player && existing.connection === player.connection)
                Bound(attach, existing.epoch, access.lastIntentSequence) else Bound(attach, 0, 0)
        }
        if (attach <= owner.lastHostAttach) return Bound(attach, 0, 0)
        owner.lastHostAttach = attach
        val binding = Binding(epochs.incrementAndGet(), attach, player, menu)
        access.commandHost = binding
        if (menu !is InventoryMenu) owner.transientHost = menu
        return Bound(attach, binding.epoch, access.lastIntentSequence)
    }

    fun retire(player: ServerPlayer, attach: Long, host: Long) {
        val inventory = CarriedContainerAccess.controller(player.inventoryMenu)
        inventory.lastHostAttach = maxOf(inventory.lastHostAttach, attach)
        val menu = player.containerMenu
        val binding = CarriedContainerAccess.controller(menu).commandHost ?: return
        if (binding.player === player && binding.attach == attach && (host == 0L || host == binding.epoch)) {
            CarriedContainerAccess.retireClientHost(player, menu)
        }
    }

    fun execute(player: ServerPlayer, request: Request): Result {
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        val binding = access.commandHost
        fun reject(reason: CommandRejection) = Result(request.host, request.sequence, CommandFinal.Rejected(reason), null)
        if (binding == null || request.host <= 0 || binding.epoch != request.host || binding.player !== player ||
            binding.connection !== player.connection || binding.menu !== menu || request.containerId != menu.containerId || !live(player, menu))
            return reject(CommandRejection.HOST_RETIRED)
        if (binding.executing || access.operationDepth != 0) return reject(CommandRejection.HOST_BUSY)
        if (!supportsCommands(menu)) return reject(CommandRejection.UNAUTHORIZED)
        if (request.sequence <= 0 || request.sequence != access.lastIntentSequence + 1) return reject(CommandRejection.OUT_OF_ORDER)
        access.lastIntentSequence = request.sequence // Never retry a callback with unknown side effects.
        binding.executing = true
        try {
            var result: CommandFinal<ByteArray> = try {
                val stock = if (access.epoch > 0) carriedStockSnapshot(player) else null
                if (request.epoch != access.epoch || stock != null &&
                    (request.revision != stock.revision || request.nativeStateId != menu.stateId))
                    CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED)
                else if (request.parameters.size > CommandCodec.MAX_BYTES) CommandFinal.Rejected(CommandRejection.INVALID_PARAMETERS)
                else ServerCommands.execute(request.id, request.schema, ServerCommandContext(player, menu,
                    if (menu is InventoryMenu) LayoutKind.BACKPACK else LayoutKind.SHARED_OVERLAY), request.parameters)
            } catch (failure: Throwable) { failed(request, failure) }
            val associated = try {
                if (player.containerMenu === menu && access.commandHost === binding && live(player, menu)) {
                    if (access.epoch > 0) CarriedInteractionPackets.synchronizeOnServer(player)
                    else { menu.broadcastFullState(); null }
                } else null
            } catch (failure: Throwable) { result = failed(request, failure); null }
            return Result(request.host, request.sequence, result, associated)
        } finally { binding.executing = false }
    }

    private fun failed(request: Request, failure: Throwable): CommandFinal.Rejected {
        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
        LatticeUI.LOGGER.error("Command {} failed; effects may already have occurred", request.id, failure)
        return CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true)
    }
}
