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

    data class Close(val token: Long, val restore: Boolean = false) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Close>(id("shulker_close"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Close> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token); buf.writeBoolean(value.restore) },
                { buf -> Close(buf.readLong(), buf.readBoolean()) })
        }
        override fun type() = TYPE
    }

    data class Restore(val previousToken: Long, val requestId: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Restore>(id("shulker_restore"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Restore> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.previousToken); buf.writeLong(value.requestId) },
                { buf -> Restore(buf.readLong(), buf.readLong()) })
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
    data class Closed(val token: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Closed>(id("shulker_closed"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Closed> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token) },
                { buf -> Closed(buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Authorizes the entire menu, including implicit drag/collect scans, against the exact Ready set. */
    data class Click(val tokens: List<Long>, val slot: Int, val button: Int, val action: ClickType) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Click>(id("shulker_click"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Click> = StreamCodec.of(
                { buf, value ->
                    require(value.tokens.size <= CarriedContainerAccess.SOURCE_SLOT_COUNT)
                    buf.writeVarInt(value.tokens.size); value.tokens.forEach(buf::writeLong); buf.writeVarInt(value.slot)
                    buf.writeVarInt(value.button); buf.writeEnum(value.action)
                },
                { buf ->
                    val count = buf.readVarInt()
                    require(count in 0..CarriedContainerAccess.SOURCE_SLOT_COUNT)
                    Click(List(count) { buf.readLong() }, buf.readVarInt(), buf.readVarInt(), buf.readEnum(ClickType::class.java))
                })
        }
        override fun type() = TYPE
    }

    /** requestId=0 is server invalidation; status 0=opened, 1=disabled, 2=illegal source,
     * 3=duplicate source/already-open ender, 4=unavailable/stale (also spectator), 5=closed,
     * 6=unmaterialized container loot: must be placed and opened normally first,
     * 7=ender source enrolled in a cancelled drag: retain cursor and drag again.
     * Invalidation carries the revoked token, never a sibling token. */
    data class State(val requestId: Long, val token: Long, val sourceInventoryIndex: Int, val status: Int,
                      val kind: CarriedKind = CarriedKind.SHULKER, val bankId: Int = -1) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<State>(id("shulker_state"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, State> = StreamCodec.of(
                { buf, value ->
                    buf.writeLong(value.requestId); buf.writeLong(value.token)
                    buf.writeVarInt(value.sourceInventoryIndex); buf.writeVarInt(value.status)
                    buf.writeEnum(value.kind); buf.writeVarInt(value.bankId)
                },
                { buf -> State(buf.readLong(), buf.readLong(), buf.readVarInt(), buf.readVarInt(), buf.readEnum(CarriedKind::class.java), buf.readVarInt()) })
        }
        override fun type() = TYPE
    }

    /** Same server operation for a network Open and for real-player GameTests; no client inventory input. */
    fun openOnServer(player: ServerPlayer, request: Open): State {
        val controller = CarriedContainerAccess.controller(player.inventoryMenu)
        val fresh = request.requestId > controller.lastRequestId
        if (fresh) controller.lastRequestId = request.requestId
        if (fresh) CarriedContainerAccess.supersedeRestoreSource(player, request.sourceInventoryIndex)
        val accesses = CarriedContainerAccess.accesses(player)
        val kind = if (request.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT)
            CarriedKind.of(player.inventory.getItem(request.sourceInventoryIndex)) else null
        var status = when {
            !fresh -> 4
            kind != null && !kind.enabled() -> 1
            player.isSpectator -> 4
            player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.stillValid(player) -> 4
            kind == null -> 2
            kind == CarriedKind.SHULKER && CarriedContainerAccess.hasUnmaterializedLoot(player.inventory.getItem(request.sourceInventoryIndex)) -> 6
            accesses.any { it.sourceInventoryIndex == request.sourceInventoryIndex || kind == CarriedKind.ENDER && it.kind == kind } -> 3
            else -> 0
        }
        val token = if (status == 0) CarriedContainerAccess.prepareOpen(player, request.sourceInventoryIndex) else 0L
        if (status == 0 && token == 0L) status = 4
        val opened = CarriedContainerAccess.accesses(player).firstOrNull { it.token == token }
        return State(request.requestId, token, opened?.sourceInventoryIndex ?: -1, status,
            kind ?: CarriedKind.SHULKER, opened?.bankId ?: -1)
    }

    /** The first Ready confirms the table; every bank independently controls its visible contents. */
    fun readyOnServer(player: ServerPlayer, ready: Ready): Boolean {
        if (!CarriedContainerAccess.ready(player, ready.token)) return false
        player.inventoryMenu.broadcastFullState()
        return true
    }

    fun closeOnServer(player: ServerPlayer, request: Close): Closed {
        CarriedContainerAccess.close(player, request.token, request.restore)
        return Closed(request.token)
    }

    fun restoreOnServer(player: ServerPlayer, request: Restore): State {
        val controller = CarriedContainerAccess.controller(player.inventoryMenu)
        val fresh = request.requestId > controller.lastRequestId
        if (fresh) controller.lastRequestId = request.requestId
        val token = if (fresh) CarriedContainerAccess.prepareRestore(player, request.previousToken) else 0L
        val opened = CarriedContainerAccess.accesses(player).firstOrNull { it.token == token }
        return State(request.requestId, token, opened?.sourceInventoryIndex ?: -1, if (token > 0) 0 else 4,
            opened?.kind ?: CarriedKind.SHULKER, opened?.bankId ?: -1)
    }

    @JvmStatic fun register(event: RegisterPayloadHandlersEvent) {
        val registrar = event.registrar("4")
        registrar.playToServer(Open.TYPE, Open.CODEC) { request, context ->
            val player = context.player() as ServerPlayer
            context.reply(openOnServer(player, request))
        }
        registrar.playToServer(Ready.TYPE, Ready.CODEC) { ready, context ->
            readyOnServer(context.player() as ServerPlayer, ready)
        }
        registrar.playToServer(Close.TYPE, Close.CODEC) { request, context ->
            context.reply(closeOnServer(context.player() as ServerPlayer, request))
        }
        registrar.playToServer(Restore.TYPE, Restore.CODEC) { request, context ->
            context.reply(restoreOnServer(context.player() as ServerPlayer, request))
        }
        registrar.playToServer(Click.TYPE, Click.CODEC) { request, context ->
            val player = context.player() as ServerPlayer
            if (!CarriedContainerAccess.click(player, request.tokens, request.slot, request.button, request.action))
                player.inventoryMenu.broadcastFullState()
        }
        registrar.playToClient(State.TYPE, State.CODEC) { state, _ -> CarriedContainerClientState.accept(state) }
        registrar.playToClient(Closed.TYPE, Closed.CODEC) { state, _ -> CarriedContainerClientState.acceptClosed(state) }
    }
}
