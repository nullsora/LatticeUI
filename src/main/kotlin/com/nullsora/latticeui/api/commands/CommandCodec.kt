package com.nullsora.latticeui.api.commands

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Bounded values, not arbitrary NBT or a caller-provided unbounded packet decoder. */
class CommandCodec<T> internal constructor(
    val maximumBytes: Int,
    private val read: (DataInputStream) -> T,
    private val write: (DataOutputStream, T) -> Unit,
) {
    init { require(maximumBytes in 1..MAX_BYTES) }
    fun encode(value: T): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { write(it, value) }
        bytes.toByteArray().also { require(it.size <= maximumBytes) }
    }
    fun decode(bytes: ByteArray): T {
        require(bytes.size <= maximumBytes)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            read(input).also { require(input.available() == 0) { "Trailing command data" } }
        }
    }
    fun <R> map(decode: (T) -> R, encode: (R) -> T): CommandCodec<R> =
        CommandCodec(maximumBytes, { decode(read(it)) }, { out, value -> write(out, encode(value)) })

    internal fun readFrom(input: DataInputStream): T = read(input)
    internal fun writeTo(output: DataOutputStream, value: T) = write(output, value)
    companion object { const val MAX_BYTES = 16 * 1024 }
}

object CommandCodecs {
    val boolean = CommandCodec(1, { input -> input.readUnsignedByte().also { require(it in 0..1) } == 1 }, DataOutputStream::writeBoolean)
    fun int(minimum: Int, maximum: Int): CommandCodec<Int> {
        require(minimum <= maximum)
        return CommandCodec(4, { it.readInt().also { n -> require(n in minimum..maximum) } },
            { out, n -> require(n in minimum..maximum); out.writeInt(n) })
    }
    fun long(minimum: Long, maximum: Long): CommandCodec<Long> {
        require(minimum <= maximum)
        return CommandCodec(8, { it.readLong().also { n -> require(n in minimum..maximum) } },
            { out, n -> require(n in minimum..maximum); out.writeLong(n) })
    }
    fun text(maximumUtf8Bytes: Int): CommandCodec<String> {
        require(maximumUtf8Bytes in 1..CommandCodec.MAX_BYTES - 4)
        return CommandCodec(maximumUtf8Bytes + 4, { input ->
            val size = input.readInt(); require(size in 0..maximumUtf8Bytes)
            val bytes = ByteArray(size); input.readFully(bytes)
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        }, { out, value ->
            require(value.length <= maximumUtf8Bytes)
            val bytes = value.toByteArray(Charsets.UTF_8); require(bytes.size <= maximumUtf8Bytes)
            out.writeInt(bytes.size); out.write(bytes)
        })
    }
    fun <A, B> pair(a: CommandCodec<A>, b: CommandCodec<B>): CommandCodec<Pair<A, B>> =
        CommandCodec(Math.addExact(a.maximumBytes, b.maximumBytes),
            { a.readFrom(it) to b.readFrom(it) }, { out, value -> a.writeTo(out, value.first); b.writeTo(out, value.second) })
    fun <T> list(element: CommandCodec<T>, maximumCount: Int): CommandCodec<List<T>> {
        require(maximumCount in 0..256)
        return CommandCodec(Math.addExact(4, Math.multiplyExact(element.maximumBytes, maximumCount)), { input ->
            val count = input.readInt(); require(count in 0..maximumCount)
            List(count) { element.readFrom(input) }
        }, { out, values ->
            require(values.size <= maximumCount); out.writeInt(values.size); values.forEach { element.writeTo(out, it) }
        })
    }
}
