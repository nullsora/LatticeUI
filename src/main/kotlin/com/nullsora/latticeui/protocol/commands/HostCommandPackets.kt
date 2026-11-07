package com.nullsora.latticeui.protocol.commands

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.shared.actions.HostCommandModel
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.api.LayoutKind
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation

/** Transport only: execution and ordering remain in the existing host's authority session. */
internal object HostCommandPackets {
    private fun <T : CustomPacketPayload> type(path: String) = CustomPacketPayload.Type<T>(ResourceLocation.fromNamespaceAndPath(LatticeUI.MODID, path))
    data class Capability(val id: String, val module: String, val schema: Int, val hosts: Set<LayoutKind>, val inputBytes: Int, val outputBytes: Int)
    data class CatalogQuery(val request: Long) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            val TYPE = type<CatalogQuery>("command_catalog_query")
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, CatalogQuery> = StreamCodec.of(
                { b, v -> b.writeLong(v.request) }, { CatalogQuery(it.readLong()) })
        }
    }
    data class Catalog(val request: Long, val commands: List<Capability>) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            val TYPE = type<Catalog>("command_catalog")
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, Catalog> = StreamCodec.of({ b, v ->
                require(v.commands.size <= 128); b.writeLong(v.request); b.writeVarInt(v.commands.size)
                v.commands.forEach { c ->
                    b.writeUtf(c.id, 128); b.writeUtf(c.module, 128); b.writeVarInt(c.schema)
                    b.writeVarInt(c.hosts.fold(0) { mask, kind -> mask or (1 shl kind.ordinal) })
                    b.writeVarInt(c.inputBytes); b.writeVarInt(c.outputBytes)
                }
            }, { b ->
                val request = b.readLong(); val count = b.readVarInt(); require(count in 0..128)
                Catalog(request, List(count) {
                    val id = b.readUtf(128); val module = b.readUtf(128); val schema = b.readVarInt()
                    val mask = b.readVarInt(); val input = b.readVarInt(); val output = b.readVarInt()
                    require(schema > 0 && mask in 1 until (1 shl LayoutKind.entries.size) && input in 1..CommandCodec.MAX_BYTES && output in 1..CommandCodec.MAX_BYTES)
                    require(id.toByteArray(Charsets.UTF_8).size <= 128 && module.toByteArray(Charsets.UTF_8).size <= 128)
                    Capability(id, module, schema, LayoutKind.entries.filter { mask and (1 shl it.ordinal) != 0 }.toSet(), input, output)
                }).also { require(it.commands.map { c -> c.id }.distinct().size == count) }
            })
        }
    }
    data class Bind(val container: Int, val attach: Long) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            val TYPE = type<Bind>("command_host_bind")
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, Bind> = StreamCodec.of(
                { b, v -> b.writeVarInt(v.container); b.writeLong(v.attach) }, { Bind(it.readVarInt(), it.readLong()) })
        }
    }
    data class Bound(val value: HostCommandModel.Bound) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            val TYPE = type<Bound>("command_host_bound")
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, Bound> = StreamCodec.of(
                { b, v -> b.writeLong(v.value.attach); b.writeLong(v.value.host); b.writeLong(v.value.sequence) },
                { Bound(HostCommandModel.Bound(it.readLong(), it.readLong(), it.readLong())) })
        }
    }
    data class Retire(val attach: Long, val host: Long) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            val TYPE = type<Retire>("command_host_retire")
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, Retire> = StreamCodec.of(
                { b, v -> b.writeLong(v.attach); b.writeLong(v.host) }, { Retire(it.readLong(), it.readLong()) })
        }
    }
    data class Request(val value: HostCommandModel.Request) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            val TYPE = type<Request>("host_command")
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, Request> = StreamCodec.of({ b, v ->
                val r = v.value
                require(r.parameters.size <= CommandCodec.MAX_BYTES && r.id.toByteArray(Charsets.UTF_8).size <= 128)
                b.writeVarInt(r.containerId); b.writeLong(r.host); b.writeLong(r.epoch); b.writeLong(r.revision)
                b.writeLong(r.sequence); b.writeVarInt(r.nativeStateId); b.writeUtf(r.id, 128); b.writeVarInt(r.schema); b.writeByteArray(r.parameters)
            }, { b ->
                Request(HostCommandModel.Request(b.readVarInt(), b.readLong(), b.readLong(), b.readLong(), b.readLong(),
                    b.readVarInt(), b.readUtf(128), b.readVarInt(), b.readByteArray(CommandCodec.MAX_BYTES)))
                    .also { require(it.value.id.toByteArray(Charsets.UTF_8).size <= 128) }
            })
        }
    }
    data class Result(val value: HostCommandModel.Result) : CustomPacketPayload {
        override fun type() = TYPE
        companion object {
            val TYPE = type<Result>("host_command_result")
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, Result> = StreamCodec.of({ b, v ->
                val r = v.value; b.writeLong(r.host); b.writeLong(r.sequence)
                when (val result = r.result) {
                    is CommandFinal.Completed -> { require(result.reply.size <= CommandCodec.MAX_BYTES); b.writeBoolean(true); b.writeByteArray(result.reply) }
                    is CommandFinal.Rejected -> { b.writeBoolean(false); b.writeEnum(result.reason); b.writeBoolean(result.mayHaveApplied) }
                }
                b.writeBoolean(r.stock != null); r.stock?.let { CarriedInteractionPackets.Snapshot.CODEC.encode(b, CarriedInteractionPackets.Snapshot(it)) }
            }, { b ->
                val host = b.readLong(); val sequence = b.readLong()
                val final = if (b.readBoolean()) CommandFinal.Completed(b.readByteArray(CommandCodec.MAX_BYTES))
                    else CommandFinal.Rejected(b.readEnum(CommandRejection::class.java), b.readBoolean())
                Result(HostCommandModel.Result(host, sequence, final, if (b.readBoolean()) CarriedInteractionPackets.Snapshot.CODEC.decode(b).model() else null))
            })
        }
    }
}
