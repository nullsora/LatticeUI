package com.nullsora.latticeui.server

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.CarriedContainerClientState
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.ClickType
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent

/** All requests execute on the server thread; no payload includes a client-supplied inventory stack. */
object CarriedContainerPackets {
    // Wire IDs and the user key ID retain their original names; internal APIs are container-generic.
    private fun id(name: String) = ResourceLocation.fromNamespaceAndPath(LatticeUI.MODID, name)

    data class Open(val sourceInventoryIndex: Int, val requestId: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Open>(id("shulker_open"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Open> = StreamCodec.of(
                { buf, value -> buf.writeVarInt(value.sourceInventoryIndex); buf.writeLong(value.requestId) },
                { buf -> Open(buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    data class Close(val token: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Close>(id("shulker_close"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Close> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token) }, { buf -> Close(buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Client confirms the slot table AND the on-screen module were created successfully. */
    data class Ready(val token: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Ready>(id("shulker_ready"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Ready> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token) }, { buf -> Ready(buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Reply after Close is processed, not when the client's local view is merely hidden. */
    data class Closed(val token: Long, val stillActive: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Closed>(id("shulker_closed"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Closed> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token); buf.writeLong(value.stillActive) },
                { buf -> Closed(buf.readLong(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** During access every menu click (also base slots, drag and double-click) uses this token. */
    data class Click(val token: Long, val slot: Int, val button: Int, val action: ClickType) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Click>(id("shulker_click"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Click> = StreamCodec.of(
                { buf, value ->
                    buf.writeLong(value.token); buf.writeVarInt(value.slot)
                    buf.writeVarInt(value.button); buf.writeEnum(value.action)
                },
                { buf -> Click(buf.readLong(), buf.readVarInt(), buf.readVarInt(), buf.readEnum(ClickType::class.java)) })
        }
        override fun type() = TYPE
    }

    /** requestId=0 is server invalidation; status 0=opened, 1=disabled, 2=illegal source,
     * 3=already open, 4=unavailable/stale (also spectator), 5=closed,
     * 6=unmaterialized container loot: must be placed and opened normally first,
     * 7=ender source enrolled in a cancelled drag: retain cursor and drag again. */
    data class State(val requestId: Long, val token: Long, val sourceInventoryIndex: Int, val status: Int,
                     val kind: CarriedKind = CarriedKind.SHULKER) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<State>(id("shulker_state"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, State> = StreamCodec.of(
                { buf, value ->
                    buf.writeLong(value.requestId); buf.writeLong(value.token)
                    buf.writeVarInt(value.sourceInventoryIndex); buf.writeVarInt(value.status)
                    buf.writeEnum(value.kind)
                },
                { buf -> State(buf.readLong(), buf.readLong(), buf.readVarInt(), buf.readVarInt(), buf.readEnum(CarriedKind::class.java)) })
        }
        override fun type() = TYPE
    }

    /** Same server operation for a network Open and for real-player GameTests; no client inventory input. */
    fun openOnServer(player: ServerPlayer, request: Open): State {
        val bank = (player.inventoryMenu as CarriedContainerSlots).`latticeui$carriedInventory`()
        val fresh = request.requestId > bank.lastRequestId
        if (fresh) bank.lastRequestId = request.requestId
        val kind = if (request.sourceInventoryIndex in 0..35) CarriedKind.of(player.inventory.getItem(request.sourceInventoryIndex)) else null
        var status = when {
            !fresh -> 4
            kind != null && !kind.enabled() -> 1
            player.isSpectator -> 4
            CarriedContainerAccess.token(player) != 0L -> 3
            player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.stillValid(player) -> 4
            kind == null -> 2
            kind == CarriedKind.SHULKER && CarriedContainerAccess.hasUnmaterializedLoot(player.inventory.getItem(request.sourceInventoryIndex)) -> 6
            else -> 0
        }
        if (status == 0 && CarriedContainerAccess.prepareOpen(player, request.sourceInventoryIndex) == 0L) status = 4
        return State(request.requestId, CarriedContainerAccess.token(player), CarriedContainerAccess.sourceInventoryIndex(player), status,
            CarriedContainerAccess.kind(player) ?: kind ?: CarriedKind.SHULKER)
    }

    /** Only after Ready may a full 73-slot snapshot leave the server. */
    fun readyOnServer(player: ServerPlayer, ready: Ready): Boolean {
        if (!CarriedContainerAccess.ready(player, ready.token)) return false
        player.inventoryMenu.broadcastFullState()
        return true
    }

    @JvmStatic fun register(event: RegisterPayloadHandlersEvent) {
        val registrar = event.registrar("1")
        registrar.playToServer(Open.TYPE, Open.CODEC) { request, context ->
            val player = context.player() as ServerPlayer
            context.reply(openOnServer(player, request))
        }
        registrar.playToServer(Ready.TYPE, Ready.CODEC) { ready, context ->
            readyOnServer(context.player() as ServerPlayer, ready)
        }
        registrar.playToServer(Close.TYPE, Close.CODEC) { request, context ->
            val player = context.player() as ServerPlayer
            CarriedContainerAccess.close(player, request.token)
            context.reply(Closed(request.token, CarriedContainerAccess.token(player)))
        }
        registrar.playToServer(Click.TYPE, Click.CODEC) { request, context ->
            val player = context.player() as ServerPlayer
            if (!CarriedContainerAccess.click(player, request.token, request.slot, request.button, request.action))
                player.inventoryMenu.broadcastFullState()
        }
        registrar.playToClient(State.TYPE, State.CODEC) { state, _ -> CarriedContainerClientState.accept(state) }
        registrar.playToClient(Closed.TYPE, Closed.CODEC) { state, _ -> CarriedContainerClientState.acceptClosed(state) }
    }
}
