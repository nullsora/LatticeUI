package com.nullsora.latticeui.server

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.SharedOverlayHost
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.item.ItemStack
import net.neoforged.neoforge.network.registration.PayloadRegistrar

/** Serial authoritative public-host intents. No virtual address enters native client prediction. */
object SharedOverlayPackets {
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
        val stock: SharedOverlaySnapshot) : CustomPacketPayload {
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
                        SharedOverlayBankSnapshot(token, bank, List(27) { ItemStack.OPTIONAL_STREAM_CODEC.decode(b) })
                    }
                    require(banks.map { it.token }.distinct().size == count && banks.map { it.bankId }.distinct().size == count)
                    Snapshot(host, seq, status, native, SharedOverlaySnapshot(epoch, revision, cursor, banks, playerInventory, owner))
                })
        }
    }
    fun intentOnServer(player: ServerPlayer, intent: Intent): Snapshot {
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        sharedOverlaySnapshot(player)
        var status = 4
        var consumed = false
        if (menu !is InventoryMenu && intent.containerId == menu.containerId && intent.epoch == access.epoch &&
            intent.sequence > 0 && intent.sequence == access.lastIntentSequence + 1) {
            consumed = true
            access.lastIntentSequence = intent.sequence // No retry after any result/unknown callback side effect.
            if (intent.revision == access.revision && intent.nativeStateId == menu.stateId) {
                status = if (intent.slot >= CarriedContainerAccess.nativeSlotCount(menu) &&
                    !CarriedContainerAccess.hasStandardClickPolicy(menu) && intent.action in listOf(ClickType.PICKUP_ALL, ClickType.QUICK_CRAFT)) {
                    (menu as com.nullsora.latticeui.mixin.MenuSlotAccess).`latticeui$resetQuickCraft`()
                    8
                }
                else if (CarriedContainerAccess.click(player, intent.tokens, intent.slot, intent.button, intent.action, intent.containerId)) 0 else 4
            }
        }
        if (consumed && status != 0) (menu as com.nullsora.latticeui.mixin.MenuSlotAccess).`latticeui$resetQuickCraft`()
        menu.broadcastFullState()
        val stock = sharedOverlaySnapshot(player)
        access.sentStockRevision = stock.revision
        // A late request for another epoch cannot masquerade as the current host's in-flight
        // reply and cancel its gesture. Same-epoch duplicates retain their original sequence.
        return Snapshot(intent.containerId, intent.sequence, status, menu.stateId,
            if (intent.epoch == access.epoch) stock else stock.copy(epoch = intent.epoch, cursor = ItemStack.EMPTY, banks = emptyList()))
    }
    fun sendSnapshot(player: ServerPlayer, onlyChanged: Boolean = false) {
        if (player.hasDisconnected() || !player.connection.hasChannel(Snapshot.TYPE)) return
        synchronizeOnServer(player, onlyChanged)?.let(player.connection::send)
    }
    /** Same synchronization boundary used by ticks and Ready/Close; reads never send recursively. */
    fun synchronizeOnServer(player: ServerPlayer, onlyChanged: Boolean = false): Snapshot? {
        if (player.containerMenu is InventoryMenu) return null
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        if (!access.tableConfirmed || access.operationDepth != 0 || access.banks.any { it.session?.ready == false }) return null
        val stock = sharedOverlaySnapshot(player)
        if (onlyChanged && stock.revision == access.sentStockRevision) return null
        menu.broadcastFullState() // Associated vanilla contents/cursor precede the custom receipt on the same connection.
        access.sentStockRevision = stock.revision
        return Snapshot(menu.containerId, access.lastIntentSequence, 0, menu.stateId, stock)
    }
    fun register(registrar: PayloadRegistrar) {
        registrar.playToServer(Intent.TYPE, Intent.CODEC) { request, context ->
            context.reply(intentOnServer(context.player() as ServerPlayer, request))
        }
        registrar.playToClient(Snapshot.TYPE, Snapshot.CODEC) { snapshot, _ -> SharedOverlayHost.acceptSnapshot(snapshot) }
    }
}
