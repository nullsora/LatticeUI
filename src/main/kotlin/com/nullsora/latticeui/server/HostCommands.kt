package com.nullsora.latticeui.server

import com.nullsora.latticeui.api.server.commands.ServerCommands
import com.nullsora.latticeui.api.server.commands.ServerCommandContext

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.InstancePolicy
import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.shared.actions.DynamicSlotExpansion
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.actions.validDynamicSlotKey
import com.nullsora.latticeui.shared.actions.HostCommandModel.Bound
import com.nullsora.latticeui.shared.actions.HostCommandModel.Request
import com.nullsora.latticeui.shared.actions.HostCommandModel.Result
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.server.actions.HostActionBinding
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.InventoryMenu
import java.util.concurrent.atomic.AtomicLong

/** Qualification only. No bank, Slot or second execution queue is allocated here. */
internal object HostCommands {
    private val epochs = AtomicLong()
    private fun live(player: ServerPlayer, menu: AbstractContainerMenu): Boolean {
        val lifecycle = CarriedContainerAccess.controller(player.inventoryMenu).restoreIntents
        return lifecycle?.let { !it.loading && !it.retired } != false &&
            player.server.playerList.getPlayer(player.uuid) === player && !player.hasDisconnected() &&
            player.isAlive && !player.isRemoved && CarriedContainerAccess.allowsAccessMode(player) && player.containerMenu === menu &&
            CarriedContainerAccess.supportsMenu(menu) && !CarriedContainerAccess.controller(menu).closed &&
            menu.stillValid(player) && CarriedContainerAccess.hasNativeShape(menu) && player.containerMenu === menu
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

    fun acceptsHostRequest(player: ServerPlayer, containerId: Int, epoch: Long, host: Long): Boolean =
        matches(player, containerId, host) && CarriedContainerAccess.acceptsAccessRequest(player, containerId, epoch)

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
        val binding = HostActionBinding(epochs.incrementAndGet(), attach, player, menu, access.actions)
        if (access.menuLifetime == null) access.menuLifetime = com.nullsora.latticeui.api.server.commands.ServerHostLifetime()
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
        val expansion = request.id == DynamicSlotExpansion.ID
        val moduleType = ServerCommands.moduleType(request.id)
        val dynamicModule = moduleType?.takeIf { ServerModuleSlots.find(it) != null }
        val carriedModule = moduleType?.let { ModuleRegistries.find(it)?.definition?.carried } == true
        val standard = CarriedContainerAccess.hasStandardClickPolicy(menu)
        val readOnlyPreview = ServerCommands.isReadOnlyPreview(request.id, request.schema)
        if (!supportsCommands(menu) && !expansion && !(standard && (dynamicModule != null || carriedModule)))
            return reject(CommandRejection.UNAUTHORIZED)
        val expands = if (expansion && request.schema == DynamicSlotExpansion.SCHEMA)
            try { DynamicSlotExpansion.decode(request.parameters) } catch (_: IllegalArgumentException) { null }
            catch (_: java.io.IOException) { null }
        else null
        return access.actions.dispatch(player, menu, request.sequence, { reject(CommandRejection.OUT_OF_ORDER) }) { completion ->
            var result: CommandFinal<ByteArray> = try {
                // Collapse cannot grant stock access; don't leave a hidden group enrolled
                // because an external inventory write raced presentation teardown.
                val collapsing = expands?.second == false
                val stock = if (access.epoch > 0 && !collapsing) carriedStockSnapshot(player) else null
                if (access.commandHost !== binding || !live(player, menu)) CommandFinal.Rejected(CommandRejection.HOST_RETIRED)
                else if (expansion && !standard) CommandFinal.Rejected(CommandRejection.UNAVAILABLE)
                else if (request.epoch != access.epoch || readOnlyPreview && request.nativeStateId != menu.stateId || stock != null &&
                    (request.revision != stock.revision || request.nativeStateId != menu.stateId))
                    CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED)
                else if (request.parameters.size > CommandCodec.MAX_BYTES) CommandFinal.Rejected(CommandRejection.INVALID_PARAMETERS)
                else {
                    val host = if (menu is InventoryMenu) LayoutKind.BACKPACK else LayoutKind.SHARED_OVERLAY
                    if (expansion) expandInventory(player, menu, host, request, expands)
                    else {
                        val inventory = dynamicModule?.let { module ->
                            access.dynamic.commandInventory(module) {
                                access.commandHost === binding && binding.connection === player.connection && live(player, menu)
                            }
                        }
                        if (dynamicModule != null && inventory == null) CommandFinal.Rejected(CommandRejection.UNAVAILABLE)
                        else {
                            var commandCurrent = true
                            var carriedOperation = false
                            val loans = linkedMapOf<CarriedContainerAccess.BankSession, List<CarriedContainerAccess.RestoreTicket>>()
                            try {
                                val context = ServerCommandContext(player, menu, host, inventory) { family, token, generation ->
                                    CarriedContainerAccess.commandCarriedInventory(player, menu, family, token, generation, {
                                        commandCurrent && access.commandHost === binding && binding.connection === player.connection && live(player, menu)
                                    }) { session ->
                                        // Revocation is immediate; keep the physical identity reserved until
                                        // the borrowed command's last upstream callback has finished.
                                        if (!carriedOperation) {
                                            CarriedContainerAccess.beginOperation(menu)
                                            carriedOperation = true
                                        }
                                        loans.getOrPut(session) { CarriedContainerAccess.extensionTickets(session) }
                                    }
                                }
                                ServerCommands.execute(request.id, request.schema, context, request.parameters)
                            } finally {
                                commandCurrent = false
                                try {
                                    inventory?.end()
                                    loans.forEach { (session, tickets) -> CarriedContainerAccess.refreshExtensionTickets(session, tickets) }
                                } finally {
                                    if (carriedOperation) CarriedContainerAccess.endOperation(menu)
                                }
                            }
                        }
                    }
                }
            } catch (failure: Throwable) { failed(request, failure) }
            val associated = try {
                completion.associate {
                    if (!live(player, menu)) null
                    else associateResult(player, menu, request, result, readOnlyPreview)
                }
            } catch (failure: Throwable) { result = failed(request, failure); null }
            Result(request.host, request.sequence, result, associated)
        } ?: reject(CommandRejection.HOST_BUSY)
    }

    private fun associateResult(player: ServerPlayer, menu: AbstractContainerMenu, request: Request,
                                result: CommandFinal<ByteArray>, readOnlyPreview: Boolean): HostStockReceipt? {
        val access = CarriedContainerAccess.controller(menu)
        val readOnly = readOnlyPreview &&
            (result as? CommandFinal.Rejected)?.refreshRequired != true &&
            menu.stateId == request.nativeStateId && access.epoch == request.epoch
        // Exact read-only preview acknowledges the same stock in the FIFO. Don't force a
        // vanilla full/state-ID bump which would itself invalidate the preview's ticket.
        if (readOnly) {
            if (access.epoch == 0L) return null
            val stock = carriedStockSnapshot(player)
            if (player.containerMenu === menu && CarriedContainerAccess.acceptsEpoch(player, menu.containerId, stock.epoch) &&
                stock.revision == request.revision && menu.stateId == request.nativeStateId)
                return HostStockReceipt(menu.containerId, request.sequence, 0, menu.stateId, stock)
        }
        if (player.containerMenu !== menu) return null
        if (access.epoch > 0) return HostInventoryActions.associateCommandOnServer(player, request.sequence)
        CarriedContainerAccess.nativeInventory.fullState(menu)
        return null
    }

    private fun expandInventory(player: ServerPlayer, menu: AbstractContainerMenu, host: LayoutKind,
                                request: Request, expansion: Pair<String, Boolean>?): CommandFinal<ByteArray> {
        if (request.schema != DynamicSlotExpansion.SCHEMA) return CommandFinal.Rejected(CommandRejection.PROTOCOL_MISMATCH)
        val (module, expand) = expansion ?: return CommandFinal.Rejected(CommandRejection.INVALID_PARAMETERS)
        if (!validDynamicSlotKey(module)) return CommandFinal.Rejected(CommandRejection.INVALID_PARAMETERS)
        val definition = ModuleRegistries.find(module)?.definition ?: return CommandFinal.Rejected(CommandRejection.UNAVAILABLE)
        val provider = ServerModuleSlots.find(module) ?: return CommandFinal.Rejected(CommandRejection.UNAVAILABLE)
        if (definition.instances != InstancePolicy.SINGLE && !ServerModuleSlots.cursorOnly(provider) || host !in definition.contexts)
            return CommandFinal.Rejected(CommandRejection.UNAUTHORIZED)
        if (expand) {
            if (request.nativeStateId != menu.stateId) return CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED)
            if (!CarriedContainerAccess.expandDynamicSlots(player, menu, host, module, provider))
                return CommandFinal.Rejected(CommandRejection.UNAVAILABLE)
        } else CarriedContainerAccess.collapseDynamicSlots(menu, module)
        return CommandFinal.Completed(byteArrayOf())
    }

    private fun failed(request: Request, failure: Throwable): CommandFinal.Rejected {
        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
        LatticeUI.LOGGER.error("Command {} failed; effects may already have occurred", request.id, failure)
        return CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true)
    }
}
