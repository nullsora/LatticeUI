package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.protocol.commands.HostCommandPackets
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.actions.CarriedRequests
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.DynamicSlotExpansion
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.actions.HostCommandModel
import com.nullsora.latticeui.shared.actions.HostInventoryIntent
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.SourceAddress
import io.netty.buffer.Unpooled
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.ClickType
import java.util.concurrent.atomic.AtomicLong

/** Development-only cross-mod GameTest seam. It serializes production messages and
 * runs their real server handlers for an actual player/native Menu; no client or fake Slot. */
class DynamicInventoryTestHost(private val player: ServerPlayer) {
    private companion object { val openRequests = AtomicLong() }
    private val menu = player.containerMenu
    private val attach = CarriedContainerAccess.controller(player.inventoryMenu).lastHostAttach + 1
    private val host = HostCommands.bind(player, menu.containerId, attach).host.also { check(it > 0) }
    private val sequence get() = CarriedContainerAccess.controller(menu).lastIntentSequence + 1

    data class Result<R>(val result: CommandFinal<R>, val stock: HostStockReceipt?, val sequence: Long)

    fun stock(): CarriedStockSnapshot { check(player.containerMenu === menu); return carriedStockSnapshot(player) }

    fun open(source: SourceAddress): CarriedAccessModel.State {
        val packet = CarriedContainerPackets.Open(source, openRequests.incrementAndGet(), menu.containerId, stock().epoch, host)
        val request = roundTrip(CarriedContainerPackets.Open.CODEC, packet).model()
        val grant = CarriedRequests.openOnServer(player, request)
        return roundTrip(CarriedContainerPackets.State.CODEC, CarriedContainerPackets.State(grant)).model()
    }

    fun ready(grant: CarriedAccessModel.State): Boolean {
        val packet = CarriedContainerPackets.Ready(grant.token, grant.containerId, grant.epoch)
        return CarriedRequests.readyOnServer(player, roundTrip(CarriedContainerPackets.Ready.CODEC, packet).model())
    }

    fun close(grant: CarriedAccessModel.State, restore: Boolean = false) {
        val packet = CarriedContainerPackets.Close(grant.token, restore, grant.containerId, grant.epoch)
        CarriedRequests.closeOnServer(player, roundTrip(CarriedContainerPackets.Close.CODEC, packet).model())
    }

    fun restore(): CarriedAccessModel.SavedState {
        val packet = CarriedContainerPackets.SavedRestore(openRequests.incrementAndGet(), menu.containerId, stock().epoch, host)
        val request = roundTrip(CarriedContainerPackets.SavedRestore.CODEC, packet).model()
        val state = CarriedRequests.savedRestoreOnServer(player, request)
        return roundTrip(CarriedContainerPackets.SavedState.CODEC, CarriedContainerPackets.SavedState(state)).model()
    }

    fun ready(restored: CarriedAccessModel.SavedState, tokens: List<Long>): Boolean {
        val packet = CarriedContainerPackets.BatchReady(restored.requestId, tokens, restored.containerId, restored.epoch)
        return CarriedRequests.batchReadyOnServer(player, roundTrip(CarriedContainerPackets.BatchReady.CODEC, packet).model())
    }

    fun expand(moduleType: String, expanded: Boolean = true, beforeDispatch: () -> Unit = {}): Result<Unit> =
        command(DynamicSlotExpansion.ID, DynamicSlotExpansion.SCHEMA, DynamicSlotExpansion.encode(moduleType, expanded), beforeDispatch) { }

    fun <P : Any, R : Any> command(definition: CommandDefinition<P, R>, parameters: P): Result<R> =
        command(definition.id, definition.schemaVersion, definition.parameters.encode(parameters), decode = definition.reply::decode)

    fun capture(target: DynamicSlotTarget? = null, slot: Int = -999, button: Int = 0, type: ClickType = ClickType.PICKUP,
                collectionScope: List<Long> = emptyList(), dynamicCollectionScope: List<DynamicSlotGroupRef> = emptyList(),
                materialScope: List<Long> = emptyList()): HostInventoryIntent {
        val stock = stock()
        return HostInventoryIntent(menu.containerId, stock.epoch, stock.revision, sequence, stock.banks.map { it.token },
            slot, button, type, menu.stateId, collectionScope, target, dynamicCollectionScope, materialScope)
    }

    fun click(request: HostInventoryIntent): HostStockReceipt {
        val input = roundTrip(CarriedInteractionPackets.Intent.CODEC, CarriedInteractionPackets.Intent(request)).model()
        return roundTrip(CarriedInteractionPackets.Snapshot.CODEC,
            CarriedInteractionPackets.Snapshot(HostInventoryActions.intentOnServer(player, input))).model()
    }

    fun retire() = HostCommands.retire(player, attach, host)

    private fun <R> command(id: String, schema: Int, parameters: ByteArray, beforeDispatch: () -> Unit = {},
                            decode: (ByteArray) -> R): Result<R> {
        val stock = stock()
        val input = roundTrip(HostCommandPackets.Request.CODEC, HostCommandPackets.Request(
            HostCommandModel.Request(menu.containerId, host, stock.epoch, stock.revision, sequence, menu.stateId, id, schema, parameters)))
        beforeDispatch()
        val receipt = roundTrip(HostCommandPackets.Result.CODEC,
            HostCommandPackets.Result(HostCommands.execute(player, input.value))).value
        val result = when (val value = receipt.result) {
            is CommandFinal.Completed -> CommandFinal.Completed(decode(value.reply))
            is CommandFinal.Rejected -> value
        }
        return Result(result, receipt.stock, receipt.sequence)
    }

    private fun <T> roundTrip(codec: StreamCodec<RegistryFriendlyByteBuf, T>, value: T): T {
        val buffer = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess())
        return try {
            codec.encode(buffer, value)
            codec.decode(buffer).also { check(!buffer.isReadable) }
        } finally { buffer.release() }
    }
}
