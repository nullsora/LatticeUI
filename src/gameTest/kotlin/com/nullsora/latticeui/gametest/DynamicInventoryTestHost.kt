package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.protocol.commands.HostCommandPackets
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.DynamicSlotExpansion
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.actions.HostCommandModel
import com.nullsora.latticeui.shared.actions.HostInventoryIntent
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import io.netty.buffer.Unpooled
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.ClickType

/** Development-only cross-mod GameTest seam. It serializes production messages and
 * runs their real server handlers for an actual player/native Menu; no client or fake Slot. */
class DynamicInventoryTestHost(private val player: ServerPlayer) {
    private val menu = player.containerMenu
    private val attach = CarriedContainerAccess.controller(player.inventoryMenu).lastHostAttach + 1
    private val host = HostCommands.bind(player, menu.containerId, attach).host.also { check(it > 0) }
    private val sequence get() = CarriedContainerAccess.controller(menu).lastIntentSequence + 1

    data class Result<R>(val result: CommandFinal<R>, val stock: HostStockReceipt?, val sequence: Long)

    fun stock(): CarriedStockSnapshot { check(player.containerMenu === menu); return carriedStockSnapshot(player) }

    fun expand(moduleType: String, expanded: Boolean = true, beforeDispatch: () -> Unit = {}): Result<Unit> =
        command(DynamicSlotExpansion.ID, DynamicSlotExpansion.SCHEMA, DynamicSlotExpansion.encode(moduleType, expanded), beforeDispatch) { }

    fun <P : Any, R : Any> command(definition: CommandDefinition<P, R>, parameters: P): Result<R> =
        command(definition.id, definition.schemaVersion, definition.parameters.encode(parameters), decode = definition.reply::decode)

    fun capture(target: DynamicSlotTarget? = null, slot: Int = -999, button: Int = 0, type: ClickType = ClickType.PICKUP,
                collectionScope: List<Long> = emptyList(), dynamicCollectionScope: List<DynamicSlotGroupRef> = emptyList()): HostInventoryIntent {
        val stock = stock()
        return HostInventoryIntent(menu.containerId, stock.epoch, stock.revision, sequence, stock.banks.map { it.token },
            slot, button, type, menu.stateId, collectionScope, target, dynamicCollectionScope)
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
