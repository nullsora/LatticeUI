package com.nullsora.latticeui.server

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.carried.CarriedContainerClientState
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack
import net.neoforged.neoforge.network.registration.PayloadRegistrar

/** Serial authoritative intents for both managed hosts. No virtual address enters native client prediction. */
object CarriedInteractionPackets {
    private fun id(name: String) = ResourceLocation.fromNamespaceAndPath(LatticeUI.MODID, name)
    data class Intent(val containerId: Int, val epoch: Long, val revision: Long, val sequence: Long,
        val tokens: List<Long>, val slot: Int, val button: Int, val action: ClickType, val nativeStateId: Int = 0) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Intent>(id("shared_intent"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Intent> = StreamCodec.of(
                { b, v ->
                    require(v.tokens.size <= 36)
                    b.writeVarInt(v.containerId); b.writeLong(v.epoch); b.writeLong(v.revision); b.writeLong(v.sequence)
                    b.writeVarInt(v.tokens.size); v.tokens.forEach(b::writeLong); b.writeVarInt(v.slot); b.writeVarInt(v.button); b.writeEnum(v.action); b.writeVarInt(v.nativeStateId)
                },
                { b ->
                    val host = b.readVarInt(); val epoch = b.readLong(); val revision = b.readLong(); val seq = b.readLong()
                    val count = b.readVarInt(); require(count in 0..36)
                    Intent(host, epoch, revision, seq, List(count) { b.readLong() }, b.readVarInt(), b.readVarInt(), b.readEnum(ClickType::class.java), b.readVarInt())
                })
        }
    }
    data class Snapshot(val containerId: Int, val sequence: Long, val status: Int, val nativeStateId: Int,
        val stock: CarriedStockSnapshot) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Snapshot>(id("shared_snapshot"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Snapshot> = StreamCodec.of(
                { b, v ->
                    require(v.stock.banks.size <= 36 && v.stock.playerInventory.size == 41)
                    b.writeVarInt(v.containerId); b.writeLong(v.sequence); b.writeVarInt(v.status); b.writeVarInt(v.nativeStateId)
                    b.writeLong(v.stock.epoch); b.writeLong(v.stock.revision); ItemStack.OPTIONAL_STREAM_CODEC.encode(b, v.stock.cursor)
                    b.writeUUID(v.stock.owner)
                    v.stock.playerInventory.forEach { ItemStack.OPTIONAL_STREAM_CODEC.encode(b, it) }
                    b.writeVarInt(v.stock.banks.size)
                    v.stock.banks.forEach { bank ->
                        require(bank.items.size == 27); b.writeLong(bank.token); b.writeVarInt(bank.bankId)
                        bank.items.forEach { ItemStack.OPTIONAL_STREAM_CODEC.encode(b, it) }
                    }
                },
                { b ->
                    val host = b.readVarInt(); val seq = b.readLong(); val status = b.readVarInt(); val native = b.readVarInt()
                    val epoch = b.readLong(); val revision = b.readLong(); val cursor = ItemStack.OPTIONAL_STREAM_CODEC.decode(b)
                    val owner = b.readUUID(); val playerInventory = List(41) { ItemStack.OPTIONAL_STREAM_CODEC.decode(b) }
                    val count = b.readVarInt(); require(count in 0..36)
                    val banks = List(count) {
                        val token = b.readLong(); val bank = b.readVarInt(); require(token > 0 && bank in 0..35)
                        CarriedBankSnapshot(token, bank, List(27) { ItemStack.OPTIONAL_STREAM_CODEC.decode(b) })
                    }
                    require(banks.map { it.token }.distinct().size == count && banks.map { it.bankId }.distinct().size == count)
                    Snapshot(host, seq, status, native, CarriedStockSnapshot(epoch, revision, cursor, banks, playerInventory, owner))
                })
        }
    }
    fun intentOnServer(player: ServerPlayer, intent: Intent): Snapshot {
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        // Do not observe, broadcast or consume sequence on a different owner/stage.
        if (!CarriedContainerAccess.acceptsEpoch(player, intent.containerId, intent.epoch) || access.operationDepth != 0 || access.commandHost?.executing == true)
            return rejected(player, intent)
        carriedStockSnapshot(player) // External stock is refreshed before validating its version.
        var status = 4
        var consumed = false
        if (intent.sequence > 0 && intent.sequence == access.lastIntentSequence + 1) {
            consumed = true
            access.lastIntentSequence = intent.sequence // No retry after any result/unknown callback side effect.
            if (intent.revision == access.revision && intent.nativeStateId == menu.stateId) {
                access.intentDispatch = true
                try {
                    status = if (intent.slot >= CarriedContainerAccess.nativeSlotCount(menu) &&
                        !CarriedContainerAccess.hasStandardClickPolicy(menu) && intent.action in listOf(ClickType.PICKUP_ALL, ClickType.QUICK_CRAFT)) 8
                    else if (CarriedContainerAccess.click(player, intent.tokens, intent.slot, intent.button, intent.action, intent.containerId)) 0 else 4
                } catch (failure: Throwable) {
                    (menu as com.nullsora.latticeui.mixin.MenuSlotAccess).`latticeui$resetQuickCraft`()
                    if (player.containerMenu === menu && access.epoch == intent.epoch)
                        commit(player, intent.sequence, 4)?.let { receipt ->
                            if (!player.hasDisconnected() && player.connection.hasChannel(Snapshot.TYPE)) player.connection.send(receipt)
                        }
                    throw failure
                } finally {
                    access.intentDispatch = false
                }
            }
        }
        if (consumed && status != 0) (menu as com.nullsora.latticeui.mixin.MenuSlotAccess).`latticeui$resetQuickCraft`()
        // A native callback may close/switch hosts; never associate its old command with
        // a newly managed menu merely because that new menu uses the same container ID.
        if (player.containerMenu !== menu || access.epoch != intent.epoch) return rejected(player, intent)
        return commit(player, intent.sequence, status) ?: rejected(player, intent)
    }

    // No associated native full exists for an unqualified request. Never let this empty
    // denial claim the client's current state and overwrite its inventory/cursor.
    private fun rejected(player: ServerPlayer, intent: Intent) = Snapshot(intent.containerId, intent.sequence, 4, -1,
        CarriedStockSnapshot(intent.epoch, intent.revision, ItemStack.EMPTY, emptyList(), List(41) { ItemStack.EMPTY }, player.uuid))

    fun sendSnapshot(player: ServerPlayer, onlyChanged: Boolean = false) {
        if (player.hasDisconnected()) return
        synchronizeOnServer(player, onlyChanged)?.let { receipt ->
            if (player.connection.hasChannel(Snapshot.TYPE)) player.connection.send(receipt)
        }
    }
    /** Same synchronization boundary used by ticks and Ready/Close; reads never send recursively. */
    fun synchronizeOnServer(player: ServerPlayer, onlyChanged: Boolean = false): Snapshot? {
        return commit(player, null, 0, onlyChanged)
    }

    /** One owner for native full + associated custom stock. Observation itself never sends. */
    private fun commit(player: ServerPlayer, sequence: Long?, status: Int, onlyChanged: Boolean = false): Snapshot? {
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        if (!CarriedContainerAccess.acceptsEpoch(player, menu.containerId, access.epoch) ||
            access.operationDepth != 0 || sequence == null && !access.stockEstablished) return null
        // A qualified Intent needs an associated native correction even before the first
        // Ready. Its independent stock is still empty; unsolicited pending ticks stay silent.
        val stock = carriedStockSnapshot(player)
        if (onlyChanged && stock.revision == access.sentStockRevision) return null
        menu.broadcastFullState() // Associated vanilla contents/cursor precede the custom receipt on the same connection.
        access.sentStockRevision = stock.revision
        CarriedContainerAccess.flushInvalidations(player)
        return Snapshot(menu.containerId, sequence ?: access.lastIntentSequence, status, menu.stateId, stock)
    }
    fun register(registrar: PayloadRegistrar) {
        registrar.playToServer(Intent.TYPE, Intent.CODEC) { request, context ->
            context.reply(intentOnServer(context.player() as ServerPlayer, request))
        }
        registrar.playToClient(Snapshot.TYPE, Snapshot.CODEC) { snapshot, context -> CarriedContainerClientState.acceptSnapshot(snapshot, context.connection()) }
    }
}
