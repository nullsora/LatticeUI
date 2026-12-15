package com.nullsora.latticeui.protocol.carried


import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.RestoreScope
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import com.nullsora.latticeui.shared.carried.validShape

import com.nullsora.latticeui.LatticeUI
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation

/** All requests execute on the server thread; no payload includes a client-supplied inventory stack. */
object CarriedContainerPackets {
    // Wire IDs and the user key ID retain their original names; internal APIs are container-generic.
    private fun id(name: String) = ResourceLocation.fromNamespaceAndPath(LatticeUI.MODID, name)

    data class Open @JvmOverloads constructor(val source: SourceAddress, val requestId: Long, val containerId: Int = 0, val epoch: Long = 0, val host: Long = 0) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.Open) : this(value.source, value.requestId, value.containerId, value.epoch, value.host)
        fun model() = CarriedAccessModel.Open(source, requestId, containerId, epoch, host)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Open>(id("shulker_open"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Open> = StreamCodec.of(
                { buf, value -> buf.writeSource(value.source); buf.writeLong(value.requestId); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch); buf.writeLong(value.host) },
                { buf -> Open(buf.readSource(), buf.readLong(), buf.readVarInt(), buf.readLong(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    data class Close(val token: Long, val restore: Boolean = false, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.Close) : this(value.token, value.restore, value.containerId, value.epoch)
        fun model() = CarriedAccessModel.Close(token, restore, containerId, epoch)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Close>(id("shulker_close"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Close> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.token); buf.writeBoolean(value.restore); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch) },
                { buf -> Close(buf.readLong(), buf.readBoolean(), buf.readVarInt(), buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Client confirms the slot table AND the on-screen module were created successfully. */
    data class Ready(val token: Long, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.Ready) : this(value.token, value.containerId, value.epoch)
        fun model() = CarriedAccessModel.Ready(token, containerId, epoch)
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
        constructor(value: CarriedAccessModel.Closed) : this(value.token, value.containerId, value.epoch)
        fun model() = CarriedAccessModel.Closed(token, containerId, epoch)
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
     * A denied Open echoes its address without granting access. Invalidation carries only the revoked token. */
    data class State @JvmOverloads constructor(val requestId: Long, val token: Long, val source: SourceAddress, val status: Int,
                      val kind: CarriedKind = CarriedKind.SHULKER, val bankId: Int = -1, val containerId: Int = 0, val epoch: Long = 0,
                      val descriptor: CarriedDescriptor? = null) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.State) : this(value.requestId, value.token, value.source, value.status, value.kind,
            value.bankId, value.containerId, value.epoch, value.descriptor)
        fun model() = CarriedAccessModel.State(requestId, token, source, status, kind, bankId, containerId, epoch, descriptor)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<State>(id("shulker_state"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, State> = StreamCodec.of(
                { buf, value ->
                    buf.writeLong(value.requestId); buf.writeLong(value.token)
                    buf.writeSource(value.source); buf.writeVarInt(value.status)
                    buf.writeEnum(value.kind); buf.writeVarInt(value.bankId); buf.writeVarInt(value.containerId)
                    buf.writeLong(value.epoch)
                    require(validDescriptor(value.kind, value.token, value.descriptor))
                    buf.writeOptionalDescriptor(value.descriptor)
                },
                { buf -> State(buf.readLong(), buf.readLong(), buf.readSource(), buf.readVarInt(), buf.readEnum(CarriedKind::class.java),
                    buf.readVarInt(), buf.readVarInt(), buf.readLong(), buf.readOptionalDescriptor()).also {
                    require(validDescriptor(it.kind, it.token, it.descriptor))
                } })
        }
        override fun type() = TYPE
    }

    private fun validDescriptor(kind: CarriedKind, token: Long, descriptor: CarriedDescriptor?): Boolean =
        (kind == CarriedKind.EXTENSION && token > 0) == (descriptor != null)

    private fun validBatchTokens(tokens: List<Long>): Boolean =
        tokens.size <= MAX_CARRIED_BANKS &&
            tokens.all { it > 0 } && tokens.toSet().size == tokens.size

    /** Exactly one phase per batch; the empty list explicitly cancels every reserved bank. */
    data class BatchReady(val requestId: Long, val tokens: List<Long>, val containerId: Int = 0, val epoch: Long = 0) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.BatchReady) : this(value.requestId, value.tokens, value.containerId, value.epoch)
        fun model() = CarriedAccessModel.BatchReady(requestId, tokens, containerId, epoch)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<BatchReady>(id("container_batch_ready"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, BatchReady> = StreamCodec.of(
                { buf, value ->
                    require(value.requestId > 0 && validBatchTokens(value.tokens))
                    buf.writeLong(value.requestId); buf.writeVarInt(value.tokens.size); value.tokens.forEach(buf::writeLong)
                    buf.writeVarInt(value.containerId); buf.writeLong(value.epoch)
                },
                { buf ->
                    val requestId = buf.readLong()
                    val count = buf.readVarInt()
                    require(requestId > 0 && count in 0..MAX_CARRIED_BANKS)
                    val tokens = List(count) { buf.readLong() }
                    require(validBatchTokens(tokens))
                    BatchReady(requestId, tokens, buf.readVarInt(), buf.readLong())
                })
        }
        override fun type() = TYPE
    }

    /** On-demand server catalog: no slots, tokens, stacks or client inventory authority. */
    data class SavedRestore(val requestId: Long, val containerId: Int = 0, val epoch: Long = 0, val host: Long = 0) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.SavedRestore) : this(value.requestId, value.containerId, value.epoch, value.host)
        fun model() = CarriedAccessModel.SavedRestore(requestId, containerId, epoch, host)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<SavedRestore>(id("container_saved_restore"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, SavedRestore> = StreamCodec.of(
                { buf, value -> require(value.requestId > 0); buf.writeLong(value.requestId); buf.writeVarInt(value.containerId); buf.writeLong(value.epoch); buf.writeLong(value.host) },
                { buf -> SavedRestore(buf.readLong(), buf.readVarInt(), buf.readLong(), buf.readLong()).also { require(it.requestId > 0) } })
        }
        override fun type() = TYPE
    }
    data class SavedRestoreResult(val source: SourceAddress, val token: Long, val status: Int,
                                  val kind: CarriedKind, val bankId: Int, val descriptor: CarriedDescriptor? = null)
    private fun validSavedResults(results: List<SavedRestoreResult>): Boolean {
        if (results.size > MAX_CARRIED_BANKS ||
            results.map { it.source }.toSet().size != results.size ||
            results.count { it.kind == CarriedKind.ENDER } > 1) return false
        val successes = results.filter { it.status == 0 }
        return results.all {
            // Optional client integrations can be absent; only the owner interprets extension domains.
            val shape = if (it.kind == CarriedKind.EXTENSION) it.source.validShape() && it.source.position >= 0
                else CarriedLocations.isKnown(it.source) && it.kind.allowsSource(it.source)
            shape && validDescriptor(it.kind, it.token, it.descriptor) &&
                (if (it.status == 0) it.token > 0 && it.bankId in 0 until MAX_CARRIED_BANKS
                else it.status == 4 && it.token == 0L && it.bankId == -1)
        } && successes.map { it.token }.toSet().size == successes.size &&
            successes.map { it.bankId }.toSet().size == successes.size
    }

    data class SavedState(val requestId: Long, val results: List<SavedRestoreResult>, val epoch: Long = 0, val containerId: Int = 0) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.SavedState) : this(value.requestId, value.results.map {
            SavedRestoreResult(it.source, it.token, it.status, it.kind, it.bankId, it.descriptor)
        }, value.epoch, value.containerId)
        fun model() = CarriedAccessModel.SavedState(requestId, results.map {
            CarriedAccessModel.SavedRestoreResult(it.source, it.token, it.status, it.kind, it.bankId, it.descriptor)
        }, epoch, containerId)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<SavedState>(id("container_saved_state"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, SavedState> = StreamCodec.of(
                { buf, value ->
                    require(value.requestId > 0 && validSavedResults(value.results))
                    buf.writeLong(value.requestId); buf.writeVarInt(value.results.size)
                    value.results.forEach {
                        buf.writeSource(it.source); buf.writeLong(it.token); buf.writeVarInt(it.status)
                        buf.writeEnum(it.kind); buf.writeVarInt(it.bankId)
                        buf.writeOptionalDescriptor(it.descriptor)
                    }
                    buf.writeLong(value.epoch); buf.writeVarInt(value.containerId)
                },
                { buf ->
                    val requestId = buf.readLong(); val count = buf.readVarInt()
                    require(requestId > 0 && count in 0..MAX_CARRIED_BANKS)
                    val results = List(count) { SavedRestoreResult(buf.readSource(), buf.readLong(), buf.readVarInt(),
                        buf.readEnum(CarriedKind::class.java), buf.readVarInt(), buf.readOptionalDescriptor()) }
                    require(validSavedResults(results))
                    SavedState(requestId, results, buf.readLong(), buf.readVarInt())
                })
        }
        override fun type() = TYPE
    }

    data class CreativeBaseline(val slots: Long) : CustomPacketPayload {
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<CreativeBaseline>(id("creative_baseline"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, CreativeBaseline> = StreamCodec.of(
                { buf, value -> buf.writeLong(value.slots) }, { buf -> CreativeBaseline(buf.readLong()) })
        }
        override fun type() = TYPE
    }

    /** Explicit layout target; no host, epoch, token or inventory input. */
    data class CancelRestore(val requestId: Long, val scope: RestoreScope) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.CancelRestore) : this(value.requestId, value.scope)
        fun model() = CarriedAccessModel.CancelRestore(requestId, scope)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<CancelRestore>(id("container_cancel_restore"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, CancelRestore> = StreamCodec.of(
                { buf, value -> require(value.requestId > 0); buf.writeLong(value.requestId); buf.writeEnum(value.scope) },
                { buf -> CancelRestore(buf.readLong(), buf.readEnum(RestoreScope::class.java)).also { require(it.requestId > 0) } })
        }
        override fun type() = TYPE
    }

    /** False refuses a stale/terminal request, not proof that newer intent was cancelled. */
    data class RestoreCancelled(val requestId: Long, val accepted: Boolean, val scope: RestoreScope) : CustomPacketPayload {
        constructor(value: CarriedAccessModel.RestoreCancelled) : this(value.requestId, value.accepted, value.scope)
        fun model() = CarriedAccessModel.RestoreCancelled(requestId, accepted, scope)
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<RestoreCancelled>(id("container_restore_cancelled"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, RestoreCancelled> = StreamCodec.of(
                { buf, value -> require(value.requestId > 0); buf.writeLong(value.requestId); buf.writeBoolean(value.accepted); buf.writeEnum(value.scope) },
                { buf -> RestoreCancelled(buf.readLong(), buf.readBoolean(), buf.readEnum(RestoreScope::class.java)).also { require(it.requestId > 0) } })
        }
        override fun type() = TYPE
    }

}
