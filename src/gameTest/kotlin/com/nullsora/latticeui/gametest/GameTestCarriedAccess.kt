package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.api.client.commands.HostCommandPort

import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.server.actions.CarriedRequests
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.shared.actions.HostCommandModel
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.client.actions.HostActionQueue
import com.nullsora.latticeui.client.actions.HostActionSession
import com.nullsora.latticeui.client.actions.HostAction
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.protocol.commands.HostCommandPackets
import net.minecraft.network.RegistryFriendlyByteBuf
import io.netty.buffer.Unpooled
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents

/** Thin production-handler adapter; never predicts or reimplements inventory operations. */
internal object GameTestCarriedAccess {
    fun inventoryIntent(player: ServerPlayer, request: CarriedInteractionPackets.Intent): CarriedInteractionPackets.Snapshot =
        CarriedInteractionPackets.Snapshot(HostInventoryActions.intentOnServer(player, request.model()))

    fun box(vararg contents: Pair<Int, ItemStack>): ItemStack = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        contents.forEach { (index, stack) -> items[index] = stack }
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    fun box(count: Int): ItemStack = box(0 to ItemStack(Items.APPLE, count))

    fun item(menu: AbstractContainerMenu, address: Int): ItemStack =
        CarriedContainerAccess.interactionSlot(menu, address)?.item ?: ItemStack.EMPTY

    fun stockItem(player: ServerPlayer, address: Int): ItemStack {
        val local = address - CarriedContainerAccess.nativeSlotCount(player.containerMenu)
        require(local >= 0)
        return carriedStockSnapshot(player).banks.singleOrNull { it.bankId == local / 27 }?.items?.get(local % 27) ?: ItemStack.EMPTY
    }

    fun openOnServer(player: ServerPlayer, request: CarriedContainerPackets.Open): CarriedContainerPackets.State =
        CarriedContainerPackets.State(CarriedRequests.openOnServer(player, request.model()))

    fun savedRestoreOnServer(player: ServerPlayer, request: CarriedContainerPackets.SavedRestore): CarriedContainerPackets.SavedState =
        CarriedContainerPackets.SavedState(CarriedRequests.savedRestoreOnServer(player, request.model()))

    fun cancelRestoreOnServer(player: ServerPlayer, request: CarriedContainerPackets.CancelRestore): CarriedContainerPackets.RestoreCancelled =
        CarriedContainerPackets.RestoreCancelled(CarriedRequests.cancelRestoreOnServer(player, request.model()))

    /** Capture a qualification for a NEW request, never upgrade a frozen foreign/stale payload. */
    fun host(player: ServerPlayer): Long = CarriedContainerAccess.controller(player.containerMenu).commandHost?.epoch
        ?: HostCommands.bind(player, player.containerMenu.containerId,
            CarriedContainerAccess.controller(player.inventoryMenu).lastHostAttach + 1).host

    fun openReadyOnServer(player: ServerPlayer, source: Int, requestId: Long): CarriedContainerAccess.Access {
        val grant = openOnServer(player, source, requestId)
        check(grant.status == 0 && grant.token > 0 && grant.source == mainSource(source)) {
            "Current qualified host must prepare the real source"
        }
        check(readyOnServer(player, grant.token)) { "Production Ready must establish its associated stock" }
        return CarriedContainerAccess.accesses(player).single { it.token == grant.token }
    }

    // Convenience construction for a NEW current-host request. Payload overloads above
    // and below forward unchanged, including deliberate foreign/stale qualifications.
    fun openOnServer(player: ServerPlayer, source: Int, requestId: Long, containerId: Int = player.containerMenu.containerId,
                     epoch: Long = carriedStockSnapshot(player).epoch) =
        openOnServer(player, CarriedContainerPackets.Open(mainSource(source), requestId, containerId, epoch, host(player)))

    fun savedRestoreOnServer(player: ServerPlayer, requestId: Long, containerId: Int = player.containerMenu.containerId,
                             epoch: Long = carriedStockSnapshot(player).epoch) =
        savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(requestId, containerId, epoch, host(player)))

    fun intent(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType?, containerId: Int = 0): Boolean {
        if (type == null) return false
        return receipt(player, tokens, slot, button, type, containerId).status == 0
    }

    fun receipt(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType, containerId: Int = 0): CarriedInteractionPackets.Snapshot {
        val menu = player.containerMenu
        val stock = carriedStockSnapshot(player)
        return inventoryIntent(player, CarriedInteractionPackets.Intent(containerId, stock.epoch,
            stock.revision, CarriedContainerAccess.controller(menu).lastIntentSequence + 1,
            tokens.toList(), slot, button, type, menu.stateId,
            collectionScope = if (type == ClickType.PICKUP_ALL) tokens.toList() else emptyList()))
    }

    fun readyOnServer(player: ServerPlayer, request: CarriedContainerPackets.Ready): Boolean =
        CarriedRequests.readyOnServer(player, request.model())

    fun closeOnServer(player: ServerPlayer, request: CarriedContainerPackets.Close): CarriedContainerPackets.Closed =
        CarriedContainerPackets.Closed(CarriedRequests.closeOnServer(player, request.model()))

    fun batchReadyOnServer(player: ServerPlayer, request: CarriedContainerPackets.BatchReady): Boolean =
        CarriedRequests.batchReadyOnServer(player, request.model())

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
        private val menu = player.containerMenu
        private var nativeStateId = menu.stateId
        var stock = carriedStockSnapshot(player)
            private set
        val receipts = mutableListOf<CarriedInteractionPackets.Snapshot>()
        private val pending = ArrayDeque<CarriedInteractionPackets.Snapshot>()
        private val sequenceBase = CarriedContainerAccess.controller(menu).lastIntentSequence
        private val actions = HostActionSession({ nativeStateId }, { command ->
            val click = command.intent as? HostAction.Click ?: error("Expected an inventory click")
            val intent = click.toIntent(command, menu.containerId, CarriedContainerAccess.nativeSlotCount(menu), stock.banks.map { it.token })
            val receipt = inventoryIntent(player, CarriedInteractionPackets.Intent(intent.copy(sequence = sequenceBase + intent.sequence)))
            receipts += receipt
            pending += receipt
        }, {})
        val session get() = actions.fifo

        init {
            session.bind(stock.epoch)
            actions.receiveStock(HostActionQueue.Receipt(stock.epoch, stock.revision, 0, player.containerMenu.stateId, 0)) {}
        }

        fun submit(slot: Int, button: Int, type: ClickType, collectionScope: () -> List<Long> = { stock.banks.map { it.token } }) =
            actions.submitClick(stock.banks.map { it.token }, slot, button, type, collectionScope)

        fun acknowledge(): CarriedInteractionPackets.Snapshot {
            val receipt = pending.removeFirst()
            // Explicit delivery of the captured native correction, not a fresh server-state
            // read that could silently qualify queued input after an unrelated mutation.
            nativeStateId = receipt.nativeStateId
            check(actions.receiveStock(HostActionQueue.Receipt(receipt.stock.epoch, receipt.stock.revision,
                receipt.sequence - sequenceBase, receipt.nativeStateId, receipt.status)) { stock = receipt.stock })
            return receipt
        }
    }

    /** Same production input seam, real click handler, explicitly withheld native/stock receipts. */
    class CommandFifo(private val player: ServerPlayer) {
        private val menu = player.containerMenu
        private var nativeStateId = menu.stateId
        var stock = carriedStockSnapshot(player); private set
        private val pending = ArrayDeque<() -> Unit>()
        private val host = host(player)
        private val actions: HostActionSession = HostActionSession({ nativeStateId }, { command ->
            when (val action = command.intent) {
                is HostAction.Click -> {
                    val receipt = inventoryIntent(player, CarriedInteractionPackets.Intent(menu.containerId,
                        command.epoch, command.revision, command.sequence, action.tokens, action.slot, action.button, action.type, command.nativeStateId))
                    pending += {
                        nativeStateId = receipt.nativeStateId
                        check(actions.receiveStock(HostActionQueue.Receipt(receipt.stock.epoch, receipt.stock.revision,
                            receipt.sequence, receipt.nativeStateId, receipt.status)) { stock = receipt.stock })
                    }
                }
                is HostAction.Semantic -> {
                    val requestBuffer = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess())
                    val request = try {
                        HostCommandPackets.Request.CODEC.encode(requestBuffer, HostCommandPackets.Request(HostCommandModel.Request(menu.containerId, host,
                            stock.epoch, command.revision, command.sequence, command.nativeStateId, action.id, action.schema, action.parameters)))
                        HostCommandPackets.Request.CODEC.decode(requestBuffer).value.also { check(!requestBuffer.isReadable) }
                    } finally { requestBuffer.release() }
                    val replyBuffer = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess())
                    val receipt = try {
                        HostCommandPackets.Result.CODEC.encode(replyBuffer, HostCommandPackets.Result(HostCommands.execute(player, request)))
                        HostCommandPackets.Result.CODEC.decode(replyBuffer).value.also { check(!replyBuffer.isReadable) }
                    } finally { replyBuffer.release() }
                    val associatedNative = menu.stateId
                    pending += {
                        val snapshot = receipt.stock
                        nativeStateId = snapshot?.nativeStateId ?: associatedNative
                        check(actions.receiveSemantic(HostActionQueue.Receipt(snapshot?.stock?.epoch ?: host, snapshot?.stock?.revision ?: 0,
                            receipt.sequence, nativeStateId, snapshot?.status ?: 0), receipt.result) {
                            if (snapshot != null) stock = snapshot.stock
                        })
                    }
                }
            }
        }, {})
        val session: HostActionQueue<HostAction> get() = actions.fifo
        val lastSequence: Long get() = CarriedContainerAccess.controller(menu).lastIntentSequence
        val commands: HostCommandPort = actions.port("latticeui:inventory_controls", { true }, { CommandAvailability.Available })
        init {
            check(host > 0)
            session.bind(stock.epoch.takeIf { it > 0 } ?: host, stockRequired = stock.epoch > 0)
            if (stock.epoch > 0) session.receive(HostActionQueue.Receipt(stock.epoch, stock.revision, 0, nativeStateId, 0)) {}
        }
        fun click(slot: Int) = session.submit(HostAction.Click(stock.banks.map { it.token }, slot, 0, ClickType.PICKUP))
        fun acknowledge() = pending.removeFirst().invoke()
        fun promote() {
            val receipt = HostInventoryActions.synchronizeOnServer(player) ?: error("Managed promotion requires associated stock")
            session.promote(receipt.stock.epoch)
            check(actions.receiveStock(HostActionQueue.Receipt(receipt.stock.epoch, receipt.stock.revision,
                receipt.sequence, receipt.nativeStateId, receipt.status)) {
                stock = receipt.stock
                nativeStateId = receipt.nativeStateId
            })
        }
    }
}
