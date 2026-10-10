package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedInteractionPackets
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.client.CarriedInteractionSession
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack

/** Thin production-handler adapter; never predicts or reimplements inventory operations. */
internal object GameTestCarriedAccess {
    fun item(menu: AbstractContainerMenu, address: Int): ItemStack =
        CarriedContainerAccess.interactionSlot(menu, address)?.item ?: ItemStack.EMPTY

    fun stockItem(player: ServerPlayer, address: Int): ItemStack {
        val local = address - CarriedContainerAccess.nativeSlotCount(player.containerMenu)
        require(local >= 0)
        return carriedStockSnapshot(player).banks.singleOrNull { it.bankId == local / 27 }?.items?.get(local % 27) ?: ItemStack.EMPTY
    }

    fun openOnServer(player: ServerPlayer, request: CarriedContainerPackets.Open): CarriedContainerPackets.State =
        CarriedContainerPackets.openOnServer(player, request)

    fun restoreOnServer(player: ServerPlayer, request: CarriedContainerPackets.Restore): CarriedContainerPackets.State =
        CarriedContainerPackets.restoreOnServer(player, request)

    fun batchRestoreOnServer(player: ServerPlayer, request: CarriedContainerPackets.BatchRestore): CarriedContainerPackets.BatchState =
        CarriedContainerPackets.batchRestoreOnServer(player, request)

    fun savedRestoreOnServer(player: ServerPlayer, request: CarriedContainerPackets.SavedRestore): CarriedContainerPackets.SavedState =
        CarriedContainerPackets.savedRestoreOnServer(player, request)

    // Convenience construction for a NEW current-host request. Payload overloads above
    // and below forward unchanged, including deliberate foreign/stale qualifications.
    fun openOnServer(player: ServerPlayer, source: Int, requestId: Long, containerId: Int = player.containerMenu.containerId,
                     epoch: Long = carriedStockSnapshot(player).epoch) =
        openOnServer(player, CarriedContainerPackets.Open(source, requestId, containerId, epoch))

    fun restoreOnServer(player: ServerPlayer, token: Long, requestId: Long, containerId: Int = player.containerMenu.containerId,
                        epoch: Long = carriedStockSnapshot(player).epoch) =
        restoreOnServer(player, CarriedContainerPackets.Restore(token, requestId, containerId, epoch))

    fun batchRestoreOnServer(player: ServerPlayer, tokens: List<Long>, requestId: Long, containerId: Int = player.containerMenu.containerId,
                             epoch: Long = carriedStockSnapshot(player).epoch) =
        batchRestoreOnServer(player, CarriedContainerPackets.BatchRestore(tokens.toList(), requestId, containerId, epoch))

    fun savedRestoreOnServer(player: ServerPlayer, requestId: Long, containerId: Int = player.containerMenu.containerId,
                             epoch: Long = carriedStockSnapshot(player).epoch) =
        savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(requestId, containerId, epoch))

    fun intent(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType?, containerId: Int = 0): Boolean {
        if (type == null) return false
        return receipt(player, tokens, slot, button, type, containerId).status == 0
    }

    fun receipt(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType, containerId: Int = 0): CarriedInteractionPackets.Snapshot {
        val menu = player.containerMenu
        val stock = carriedStockSnapshot(player)
        return CarriedInteractionPackets.intentOnServer(player, CarriedInteractionPackets.Intent(containerId, stock.epoch,
            stock.revision, CarriedContainerAccess.controller(menu).lastIntentSequence + 1,
            tokens.toList(), slot, button, type, menu.stateId))
    }

    fun readyOnServer(player: ServerPlayer, request: CarriedContainerPackets.Ready): Boolean =
        CarriedContainerPackets.readyOnServer(player, request)

    fun closeOnServer(player: ServerPlayer, request: CarriedContainerPackets.Close): CarriedContainerPackets.Closed =
        CarriedContainerPackets.closeOnServer(player, request)

    fun batchReadyOnServer(player: ServerPlayer, request: CarriedContainerPackets.BatchReady): Boolean =
        CarriedContainerPackets.batchReadyOnServer(player, request)

    fun readyOnServer(player: ServerPlayer, token: Long, containerId: Int = player.containerMenu.containerId,
                      epoch: Long = carriedStockSnapshot(player).epoch) =
        readyOnServer(player, CarriedContainerPackets.Ready(token, containerId, epoch))

    fun closeOnServer(player: ServerPlayer, token: Long, restore: Boolean = false, containerId: Int = player.containerMenu.containerId,
                      epoch: Long = carriedStockSnapshot(player).epoch) =
        closeOnServer(player, CarriedContainerPackets.Close(token, restore, containerId, epoch))

    fun batchReadyOnServer(player: ServerPlayer, requestId: Long, tokens: List<Long>, containerId: Int = player.containerMenu.containerId,
                           epoch: Long = carriedStockSnapshot(player).epoch) =
        batchReadyOnServer(player, CarriedContainerPackets.BatchReady(requestId, tokens.toList(), containerId, epoch))

    /** Runs the real handler through the production FIFO, delaying receipts explicitly.
     * This is a server-side transport adapter, not a client Screen/network test. */
    class Fifo(private val player: ServerPlayer) {
        data class Action(val slot: Int, val button: Int, val type: ClickType, val tokens: List<Long>)
        private val menu = player.containerMenu
        private var nativeStateId = menu.stateId
        var stock = carriedStockSnapshot(player)
            private set
        val receipts = mutableListOf<CarriedInteractionPackets.Snapshot>()
        private val pending = ArrayDeque<CarriedInteractionPackets.Snapshot>()
        private val sequenceBase = CarriedContainerAccess.controller(menu).lastIntentSequence
        val session = CarriedInteractionSession<Action>({ nativeStateId }, { command ->
            val receipt = CarriedInteractionPackets.intentOnServer(player, CarriedInteractionPackets.Intent(menu.containerId,
                command.epoch, command.revision, sequenceBase + command.sequence, command.intent.tokens, command.intent.slot,
                command.intent.button, command.intent.type, command.nativeStateId))
            receipts += receipt
            pending += receipt
        }, {})

        init {
            session.bind(stock.epoch)
            session.receive(CarriedInteractionSession.Receipt(stock.epoch, stock.revision, 0, player.containerMenu.stateId, 0)) {}
        }

        fun submit(slot: Int, button: Int, type: ClickType) = session.submit(Action(slot, button, type, stock.banks.map { it.token }))

        fun acknowledge(): CarriedInteractionPackets.Snapshot {
            val receipt = pending.removeFirst()
            // Explicit delivery of the captured native correction, not a fresh server-state
            // read that could silently qualify queued input after an unrelated mutation.
            nativeStateId = receipt.nativeStateId
            check(session.receive(CarriedInteractionSession.Receipt(receipt.stock.epoch, receipt.stock.revision,
                receipt.sequence - sequenceBase, receipt.nativeStateId, receipt.status)) { stock = receipt.stock })
            return receipt
        }
    }
}
