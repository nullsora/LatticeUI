package com.nullsora.latticeui.server

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.CarriedContainerClientState
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.InventoryMenu
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent

/** All requests execute on the server thread; no payload includes a client-supplied inventory stack. */
object CarriedContainerPackets {
    // Wire IDs and the user key ID retain their original names; internal APIs are container-generic.
    private fun id(name: String) = ResourceLocation.fromNamespaceAndPath(LatticeUI.MODID, name)

    data class Open @JvmOverloads constructor(val sourceInventoryIndex: Int, val requestId: Long, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Open>(id("shulker_open"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Open> = StreamCodec.of(
                { buf, value -> buf.writeVarInt(value.sourceInventoryIndex); buf.writeLong(value.requestId); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch) },
                { buf -> Open(buf.readVarInt(), buf.readLong(), buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    data class Close(val token: Long, val restore: Boolean = false, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Close>(id("shulker_close"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Close> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token); buf.writeBoolean(value.restore); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch) },
                { buf -> Close(buf.readLong(), buf.readBoolean(), buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    data class Restore(val previousToken: Long, val requestId: Long, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Restore>(id("shulker_restore"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Restore> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.previousToken); buf.writeLong(value.requestId); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch) },
                { buf -> Restore(buf.readLong(), buf.readLong(), buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Client confirms the slot table AND the on-screen module were created successfully. */
    data class Ready(val token: Long, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Ready>(id("shulker_ready"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Ready> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch) },
                { buf -> Ready(buf.readLong(), buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Reply after Close is processed, not when the client's local view is merely hidden. */
    data class Closed(val token: Long, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Closed>(id("shulker_closed"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Closed> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch) },
                { buf -> Closed(buf.readLong(), buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** requestId=0 is server invalidation; status 0=opened, 1=disabled, 2=illegal source,
     * 3=duplicate source/already-open ender, 4=unavailable/stale (also spectator), 5=closed,
     * 6=unmaterialized container loot: must be placed and opened normally first,
     * 7=ender source enrolled in a cancelled drag: retain cursor and drag again.
     * Invalidation carries the revoked token, never a sibling token. */
    data class State @JvmOverloads constructor(val requestId: Long, val token: Long, val sourceInventoryIndex: Int, val status: Int,
                      val kind: CarriedKind = CarriedKind.SHULKER, val bankId: Int = -1, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<State>(id("shulker_state"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, State> = StreamCodec.of(
                { buf, value ->
                    buf.writeLong(value.requestId); buf.writeLong(value.token)
                    buf.writeVarInt(value.sourceInventoryIndex); buf.writeVarInt(value.status)
                    buf.writeEnum(value.kind); buf.writeVarInt(value.bankId); buf.writeVarInt(value.containerId)
                    buf.writeLong(value.epoch)
                },
                { buf -> State(buf.readLong(), buf.readLong(), buf.readVarInt(), buf.readVarInt(), buf.readEnum(CarriedKind::class.java), buf.readVarInt(), buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Same server operation for a network Open and for real-player GameTests; no client inventory input. */
    fun openOnServer(player: ServerPlayer, request: Open): State {
        val menu = player.containerMenu
        val matchingHost = CarriedContainerAccess.acceptsHostRequest(player, request.containerId, request.epoch)
        val fresh = matchingHost && CarriedContainerAccess.acceptRequest(player, request.requestId)
        if (fresh && matchingHost) CarriedContainerAccess.cancelRestoreBatch(menu)
        if (fresh && matchingHost) CarriedContainerAccess.supersedeRestoreSource(player, request.sourceInventoryIndex)
        val accesses = CarriedContainerAccess.accesses(player)
        val kind = if (request.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT)
            CarriedKind.of(player.inventory.getItem(request.sourceInventoryIndex)) else null
        var status = when {
            !fresh -> 4
            kind != null && !kind.enabled() -> 1
            player.isSpectator -> 4
            !matchingHost -> 4
            kind == null -> 2
            kind == CarriedKind.SHULKER && CarriedContainerAccess.hasUnmaterializedLoot(player.inventory.getItem(request.sourceInventoryIndex)) -> 6
            accesses.any { it.sourceInventoryIndex == request.sourceInventoryIndex || kind == CarriedKind.ENDER && it.kind == kind } -> 3
            else -> 0
        }
        val token = if (status == 0) CarriedContainerAccess.prepareOpen(player, request.sourceInventoryIndex) else 0L
        if (status == 0 && token == 0L) status = 4
        val opened = CarriedContainerAccess.accesses(player).firstOrNull { it.token == token }
        return State(request.requestId, token, opened?.sourceInventoryIndex ?: -1, status,
            kind ?: CarriedKind.SHULKER, opened?.bankId ?: -1, request.containerId,
            if (opened != null) CarriedContainerAccess.controller(menu).epoch else 0)
    }

    /** The first Ready confirms the table; every bank independently controls its visible contents. */
    fun readyOnServer(player: ServerPlayer, ready: Ready): Boolean {
        if (!CarriedContainerAccess.acceptsEpoch(player, ready.containerId, ready.epoch) ||
            !CarriedContainerAccess.hasPendingToken(player, ready.token)) return false
        val accepted = CarriedContainerAccess.ready(player, ready.token)
        CarriedInteractionPackets.sendSnapshot(player)
        return accepted
    }

    fun closeOnServer(player: ServerPlayer, request: Close): Closed {
        if (CarriedContainerAccess.acceptsEpoch(player, request.containerId, request.epoch) &&
            CarriedContainerAccess.hasToken(player, request.token)) {
            CarriedContainerAccess.close(player, request.token, request.restore)
            CarriedInteractionPackets.sendSnapshot(player)
        } else if (!request.restore) {
            // Preference cancellation has its own original-grant qualification and must
            // never revoke a reused bank or synchronize an unrelated current host.
            CarriedContainerAccess.cancelRetainedIntent(player, request.token, request.containerId, request.epoch)
        }
        return Closed(request.token, request.containerId, request.epoch)
    }

    fun restoreOnServer(player: ServerPlayer, request: Restore): State {
        val fresh = player.containerMenu === player.inventoryMenu &&
            CarriedContainerAccess.acceptsHostRequest(player, request.containerId, request.epoch) &&
            CarriedContainerAccess.acceptRequest(player, request.requestId)
        if (fresh) CarriedContainerAccess.cancelRestoreBatch(player.inventoryMenu)
        val token = if (fresh) CarriedContainerAccess.prepareRestore(player, request.previousToken) else 0L
        val opened = CarriedContainerAccess.accesses(player).firstOrNull { it.token == token }
        return State(request.requestId, token, opened?.sourceInventoryIndex ?: -1, if (token > 0) 0 else 4,
            opened?.kind ?: CarriedKind.SHULKER, opened?.bankId ?: -1, player.inventoryMenu.containerId,
            if (opened != null) CarriedContainerAccess.controller(player.inventoryMenu).epoch else 0)
    }

    private fun validBatchTokens(tokens: List<Long>, allowEmpty: Boolean): Boolean =
        tokens.size in (if (allowEmpty) 0 else 1)..CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            tokens.all { it > 0 } && tokens.toSet().size == tokens.size

    private fun validBatchResults(results: List<BatchRestoreResult>): Boolean {
        if (results.size > CarriedContainerAccess.SOURCE_SLOT_COUNT ||
            !validBatchTokens(results.map { it.previousToken }, true)) return false
        val successes = results.filter { it.status == 0 }
        return results.all {
            if (it.status == 0) it.token > 0 && it.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
                it.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT
            else it.status == 4 && it.token == 0L && it.sourceInventoryIndex == -1 && it.bankId == -1
        } && successes.map { it.token }.toSet().size == successes.size &&
            successes.map { it.bankId }.toSet().size == successes.size &&
            successes.map { it.sourceInventoryIndex }.toSet().size == successes.size
    }

    data class BatchRestore(val previousTokens: List<Long>, val requestId: Long, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<BatchRestore>(id("container_batch_restore"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, BatchRestore> = StreamCodec.of(
                { buf, value ->
                    require(value.requestId > 0 && validBatchTokens(value.previousTokens, false))
                    buf.writeLong(value.requestId); buf.writeVarInt(value.previousTokens.size)
                    value.previousTokens.forEach(buf::writeLong)
                    buf.writeVarInt(value.containerId); buf.writeLong(value.epoch)
                },
                { buf ->
                    val requestId = buf.readLong()
                    val count = buf.readVarInt()
                    require(requestId > 0 && count in 1..CarriedContainerAccess.SOURCE_SLOT_COUNT)
                    val tokens = List(count) { buf.readLong() }
                    require(validBatchTokens(tokens, false))
                    BatchRestore(tokens, requestId, buf.readVarInt(), buf.readLong())
                })
        }
        override fun type() = TYPE
    }

    data class BatchRestoreResult(val previousToken: Long, val token: Long, val sourceInventoryIndex: Int,
                                  val status: Int, val kind: CarriedKind, val bankId: Int)
    data class BatchState(val requestId: Long, val results: List<BatchRestoreResult>, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<BatchState>(id("container_batch_state"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, BatchState> = StreamCodec.of(
                { buf, value ->
                    require(value.requestId > 0 && validBatchResults(value.results))
                    buf.writeLong(value.requestId); buf.writeVarInt(value.results.size)
                    value.results.forEach {
                        buf.writeLong(it.previousToken); buf.writeLong(it.token); buf.writeVarInt(it.sourceInventoryIndex)
                        buf.writeVarInt(it.status); buf.writeEnum(it.kind); buf.writeVarInt(it.bankId)
                    }
                    buf.writeLong(value.epoch)
                },
                { buf ->
                    val requestId = buf.readLong()
                    val count = buf.readVarInt()
                    require(requestId > 0 && count in 0..CarriedContainerAccess.SOURCE_SLOT_COUNT)
                    val results = List(count) {
                        BatchRestoreResult(buf.readLong(), buf.readLong(), buf.readVarInt(), buf.readVarInt(),
                            buf.readEnum(CarriedKind::class.java), buf.readVarInt())
                    }
                    require(validBatchResults(results))
                    BatchState(requestId, results, buf.readLong())
                })
        }
        override fun type() = TYPE
    }

    /** Exactly one phase per batch; the empty list explicitly cancels every reserved bank. */
    data class BatchReady(val requestId: Long, val tokens: List<Long>, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<BatchReady>(id("container_batch_ready"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, BatchReady> = StreamCodec.of(
                { buf, value ->
                    require(value.requestId > 0 && validBatchTokens(value.tokens, true))
                    buf.writeLong(value.requestId); buf.writeVarInt(value.tokens.size); value.tokens.forEach(buf::writeLong)
                    buf.writeVarInt(value.containerId); buf.writeLong(value.epoch)
                },
                { buf ->
                    val requestId = buf.readLong()
                    val count = buf.readVarInt()
                    require(requestId > 0 && count in 0..CarriedContainerAccess.SOURCE_SLOT_COUNT)
                    val tokens = List(count) { buf.readLong() }
                    require(validBatchTokens(tokens, true))
                    BatchReady(requestId, tokens, buf.readVarInt(), buf.readLong())
                })
        }
        override fun type() = TYPE
    }

    fun batchRestoreOnServer(player: ServerPlayer, request: BatchRestore): BatchState {
        if (request.requestId <= 0 || !validBatchTokens(request.previousTokens, false))
            return BatchState(request.requestId, emptyList())
        val fresh = player.containerMenu === player.inventoryMenu &&
            CarriedContainerAccess.acceptsHostRequest(player, request.containerId, request.epoch) &&
            CarriedContainerAccess.acceptRequest(player, request.requestId)
        if (fresh) CarriedContainerAccess.cancelRestoreBatch(player.inventoryMenu)
        val tokens = if (fresh) CarriedContainerAccess.prepareRestoreBatch(player, request.previousTokens, request.requestId)
            else List(request.previousTokens.size) { 0L }
        return BatchState(request.requestId, request.previousTokens.mapIndexed { index, previous ->
            val token = tokens[index]
            val opened = CarriedContainerAccess.accesses(player).firstOrNull { it.token == token }
            BatchRestoreResult(previous, token, opened?.sourceInventoryIndex ?: -1, if (token > 0) 0 else 4,
                opened?.kind ?: CarriedKind.SHULKER, opened?.bankId ?: -1)
        }, if (tokens.any { it > 0 }) CarriedContainerAccess.controller(player.inventoryMenu).epoch else 0)
    }

    fun batchReadyOnServer(player: ServerPlayer, request: BatchReady): Boolean {
        if (!CarriedContainerAccess.acceptsEpoch(player, request.containerId, request.epoch) ||
            !CarriedContainerAccess.matchesRestoreBatch(player, request.requestId)) return false
        val accepted = CarriedContainerAccess.readyBatch(player, request.requestId, request.tokens)
        CarriedInteractionPackets.sendSnapshot(player)
        return accepted
    }

    /** On-demand server catalog: no slots, tokens, stacks or client inventory authority. */
    data class SavedRestore(val requestId: Long, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<SavedRestore>(id("container_saved_restore"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, SavedRestore> = StreamCodec.of(
                { buf, value -> require(value.requestId > 0); buf.writeLong(value.requestId); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch) },
                { buf -> SavedRestore(buf.readLong(), buf.readVarInt(), buf.readLong()).also { require(it.requestId > 0) } })
        }
        override fun type() = TYPE
    }
    data class SavedRestoreResult(val sourceInventoryIndex: Int, val token: Long, val status: Int,
                                  val kind: CarriedKind, val bankId: Int)
    private fun validSavedResults(results: List<SavedRestoreResult>): Boolean {
        if (results.size > CarriedContainerAccess.SOURCE_SLOT_COUNT ||
            results.map { it.sourceInventoryIndex }.toSet().size != results.size ||
            results.count { it.kind == CarriedKind.ENDER } > 1) return false
        val successes = results.filter { it.status == 0 }
        return results.all { it.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT &&
            if (it.status == 0) it.token > 0 && it.bankId in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT
            else it.status == 4 && it.token == 0L && it.bankId == -1
        } && successes.map { it.token }.toSet().size == successes.size &&
            successes.map { it.bankId }.toSet().size == successes.size
    }

    data class SavedState(val requestId: Long, val results: List<SavedRestoreResult>, val epoch: Long = 0, val containerId: Int = 0) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<SavedState>(id("container_saved_state"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, SavedState> = StreamCodec.of(
                { buf, value ->
                    require(value.requestId > 0 && validSavedResults(value.results))
                    buf.writeLong(value.requestId); buf.writeVarInt(value.results.size)
                    value.results.forEach {
                        buf.writeVarInt(it.sourceInventoryIndex); buf.writeLong(it.token); buf.writeVarInt(it.status)
                        buf.writeEnum(it.kind); buf.writeVarInt(it.bankId)
                    }
                    buf.writeLong(value.epoch); buf.writeVarInt(value.containerId)
                },
                { buf ->
                    val requestId = buf.readLong(); val count = buf.readVarInt()
                    require(requestId > 0 && count in 0..CarriedContainerAccess.SOURCE_SLOT_COUNT)
                    val results = List(count) { SavedRestoreResult(buf.readVarInt(), buf.readLong(), buf.readVarInt(),
                        buf.readEnum(CarriedKind::class.java), buf.readVarInt()) }
                    require(validSavedResults(results))
                    SavedState(requestId, results, buf.readLong(), buf.readVarInt())
                })
        }
        override fun type() = TYPE
    }

    fun savedRestoreOnServer(player: ServerPlayer, request: SavedRestore): SavedState {
        val menu = player.containerMenu
        if (!CarriedContainerAccess.acceptsHostRequest(player, request.containerId, request.epoch) ||
            !CarriedContainerAccess.acceptRequest(player, request.requestId))
            return SavedState(request.requestId, emptyList(), containerId = request.containerId)
        CarriedContainerAccess.cancelRestoreBatch(menu)
        CarriedContainerAccess.check(player)
        if (!CarriedContainerAccess.mayRestoreSaved(player)) return SavedState(request.requestId, emptyList(), containerId = menu.containerId)
        val results = CarriedContainerAccess.prepareSavedRestoreBatch(player, request.requestId)
        return SavedState(request.requestId, results, if (results.any { it.token > 0 }) CarriedContainerAccess.controller(menu).epoch else 0, menu.containerId)
    }

    /** Cancels only this player's shared preference; no host, epoch, scope or inventory input. */
    data class CancelSharedRestore(val requestId: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<CancelSharedRestore>(id("container_cancel_shared_restore"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, CancelSharedRestore> = StreamCodec.of(
                { buf, value -> require(value.requestId > 0); buf.writeLong(value.requestId) },
                { buf -> CancelSharedRestore(buf.readLong()).also { require(it.requestId > 0) } })
        }
        override fun type() = TYPE
    }

    /** False is a refused stale/terminal request, not proof that newer shared intent is cancelled. */
    data class SharedRestoreCancelled(val requestId: Long, val accepted: Boolean) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<SharedRestoreCancelled>(id("container_shared_restore_cancelled"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, SharedRestoreCancelled> = StreamCodec.of(
                { buf, value -> require(value.requestId > 0); buf.writeLong(value.requestId); buf.writeBoolean(value.accepted) },
                { buf -> SharedRestoreCancelled(buf.readLong(), buf.readBoolean()).also { require(it.requestId > 0) } })
        }
        override fun type() = TYPE
    }

    fun cancelSharedRestoreOnServer(player: ServerPlayer, request: CancelSharedRestore): SharedRestoreCancelled {
        val menu = player.containerMenu
        val hadCurrentBanks = menu !is InventoryMenu && CarriedContainerAccess.supportsMenu(menu) &&
            CarriedContainerAccess.controller(menu).banks.values.any { it.session?.player === player }
        val accepted = CarriedContainerAccess.cancelSharedRestore(player, request.requestId)
        if (accepted && hadCurrentBanks) {
            CarriedInteractionPackets.sendSnapshot(player)
            // A no-longer-valid host cannot publish stock, but can still invalidate its exact old grants.
            CarriedContainerAccess.flushInvalidations(player)
        }
        return SharedRestoreCancelled(request.requestId, accepted)
    }

    @JvmStatic fun register(event: RegisterPayloadHandlersEvent) {
        val registrar = event.registrar("13")
        CarriedInteractionPackets.register(registrar)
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
        registrar.playToServer(BatchRestore.TYPE, BatchRestore.CODEC) { request, context ->
            context.reply(batchRestoreOnServer(context.player() as ServerPlayer, request))
        }
        registrar.playToServer(BatchReady.TYPE, BatchReady.CODEC) { request, context ->
            batchReadyOnServer(context.player() as ServerPlayer, request)
        }
        registrar.playToServer(SavedRestore.TYPE, SavedRestore.CODEC) { request, context ->
            context.reply(savedRestoreOnServer(context.player() as ServerPlayer, request))
        }
        registrar.playToServer(CancelSharedRestore.TYPE, CancelSharedRestore.CODEC) { request, context ->
            context.reply(cancelSharedRestoreOnServer(context.player() as ServerPlayer, request))
        }
        registrar.playToClient(State.TYPE, State.CODEC) { state, context -> CarriedContainerClientState.accept(state, context.connection()) }
        registrar.playToClient(Closed.TYPE, Closed.CODEC) { state, context -> CarriedContainerClientState.acceptClosed(state, context.connection()) }
        registrar.playToClient(BatchState.TYPE, BatchState.CODEC) { state, context -> CarriedContainerClientState.acceptBatch(state, context.connection()) }
        registrar.playToClient(SavedState.TYPE, SavedState.CODEC) { state, context -> CarriedContainerClientState.acceptSaved(state, context.connection()) }
        registrar.playToClient(SharedRestoreCancelled.TYPE, SharedRestoreCancelled.CODEC) { state, context ->
            CarriedContainerClientState.acceptSharedRestoreCancelled(state, context.connection())
        }
    }
}
