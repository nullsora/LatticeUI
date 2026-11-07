package com.nullsora.latticeui.client.storage.protection
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.protection.ScreenProtectionData
import com.nullsora.latticeui.protection.ScreenProtectionEdit
import com.nullsora.latticeui.protection.ScreenProtectionKey
import com.nullsora.latticeui.protection.ScreenProtectionLimits
import com.nullsora.latticeui.protection.ScreenProtectionSession
import com.nullsora.latticeui.protection.ScreenProtectionSource
import com.nullsora.latticeui.protection.ScreenProtectionWarning
import com.nullsora.latticeui.shared.layout.LayoutScope

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/** Independent sidecar: not part of layout sharing, layout reset, or restoration display caches. */
class ScreenProtectionStore(private val directory: Path) {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun path(scope: LayoutScope, key: ScreenProtectionKey): Path {
        val identity = listOf(scope.type, scope.identity, key.screenClass, key.menuClass)
            .joinToString("") { "${it.length}:$it" }
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return directory.resolve("protection-$hash.json")
    }

    fun open(scope: LayoutScope?, key: ScreenProtectionKey): ScreenProtectionSession {
        val file = scope?.let { path(it, key) }
        var warning: ScreenProtectionWarning? = if (file == null) ScreenProtectionWarning.NO_SCOPE else null
        var data = ScreenProtectionData()
        val binding = file?.let { Binding(it) }
        if (file != null) {
            try {
                require(safeFile(file))
                if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                    binding!!.source = read(file)
                    try {
                        data = decode(binding.source!!)
                    } catch (_: Exception) {
                        warning = ScreenProtectionWarning.INVALID_DATA
                    }
                }
                // A bad lock prevents writes, not reading an otherwise safe disabled policy.
                if (warning == null && (!safeFile(lockPath(file)) || !writableLocation(file) || !writableLocation(lockPath(file)))) {
                    warning = ScreenProtectionWarning.READ_ONLY
                }
            } catch (_: Exception) {
                warning = ScreenProtectionWarning.READ_ONLY
            }
        }
        return ScreenProtectionSession(data, warning == null, warning) { next ->
            save(binding!!, next)
        }
    }

    private fun save(binding: Binding, data: ScreenProtectionData): ScreenProtectionWarning? {
        val file = binding.file
        val lock = lockPath(file)
        var temporary: Path? = null
        var committed = false
        return try {
            if (!safeFile(file) || !safeFile(lock) || !writableLocation(file) || !writableLocation(lock)) {
                return ScreenProtectionWarning.READ_ONLY
            }
            Files.createDirectories(directory)
            val bytes = gson.toJson(encode(data)).toByteArray(Charsets.UTF_8)
            decode(bytes) // Writer output must meet the same limits and schema as reader input.
            require(safeFile(file) && safeFile(lock))
            FileChannel.open(lock, setOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).use { channel ->
                // Never truncate a regular lock file or wait forever on another client's lock.
                val acquired = channel.tryLock() ?: return ScreenProtectionWarning.SAVE_FAILED
                acquired.use {
                    val current = if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) read(file) else null
                    if (!sameBytes(current, binding.source)) return ScreenProtectionWarning.EXTERNAL_CHANGE
                    temporary = Files.createTempFile(directory, ".latticeui-protection-", ".tmp")
                    FileChannel.open(temporary, setOf(StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).use { output ->
                        val buffer = ByteBuffer.wrap(bytes)
                        while (buffer.hasRemaining()) output.write(buffer)
                        output.force(true)
                    }
                    require(safeFile(file) && safeFile(lock) && writableLocation(file))
                    val latest = if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) read(file) else null
                    if (!sameBytes(latest, binding.source)) return ScreenProtectionWarning.EXTERNAL_CHANGE
                    // No non-atomic fallback: unsupported atomic replacement is an explicit failure.
                    Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    binding.source = bytes
                    committed = true
                }
            }
            null
        } catch (_: Exception) {
            if (committed) null else ScreenProtectionWarning.SAVE_FAILED
        } finally {
            temporary?.let { try { Files.deleteIfExists(it) } catch (_: IOException) { } }
        }
    }

    private fun lockPath(file: Path): Path = file.resolveSibling("${file.fileName}.lock")

    private fun safeFile(file: Path): Boolean {
        var current: Path? = file.toAbsolutePath()
        while (current != null) {
            if (Files.isSymbolicLink(current)) return false
            if (current != file.toAbsolutePath() && Files.exists(current, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) return false
            current = current.parent
        }
        return !Files.exists(file, LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
    }

    private fun writableLocation(file: Path): Boolean {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isWritable(file)) return false
        var parent = file.toAbsolutePath().parent
        while (parent != null && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) parent = parent.parent
        return parent != null && Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS) && Files.isWritable(parent)
    }

    private fun sameBytes(left: ByteArray?, right: ByteArray?): Boolean =
        if (left == null || right == null) left == null && right == null else left.contentEquals(right)

    private class Binding(val file: Path, var source: ByteArray? = null)

    private fun encode(data: ScreenProtectionData): JsonObject = JsonObject().apply {
        addProperty("version", 1)
        addProperty("enabled", data.enabled)
        add("regions", JsonArray().also { entries -> data.edits.forEach { (id, edit) ->
            entries.add(JsonObject().apply {
                addProperty("id", id)
                addProperty("source", edit.source.name)
                edit.bounds?.let { bounds ->
                    add("bounds", JsonObject().apply {
                        addProperty("left", bounds.left)
                        addProperty("top", bounds.top)
                        addProperty("width", bounds.width)
                        addProperty("height", bounds.height)
                    })
                }
            })
        } })
    }

    private fun read(file: Path): ByteArray {
        require(safeFile(file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
        Files.newByteChannel(file, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
            require(channel.size() <= MAX_FILE_BYTES)
            val output = ByteArrayOutputStream()
            val buffer = ByteBuffer.allocate(8192)
            while (channel.read(buffer) != -1) {
                buffer.flip()
                require(output.size() + buffer.remaining() <= MAX_FILE_BYTES)
                output.write(buffer.array(), 0, buffer.remaining())
                buffer.clear()
            }
            return output.toByteArray()
        }
    }

    /** Fixed-schema streaming decode: no recursive DOM allocation, duplicate keys, or coercions. */
    private fun decode(bytes: ByteArray): ScreenProtectionData {
        require(bytes.size <= MAX_FILE_BYTES)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        JsonReader(StringReader(text)).use { reader ->
            val fields = mutableSetOf<String>()
            var enabled = true
            val edits = linkedMapOf<String, ScreenProtectionEdit>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(fields.add(field))
                when (field) {
                    "version" -> { require(reader.peek() == JsonToken.NUMBER && reader.nextString() == "1") }
                    "enabled" -> { require(reader.peek() == JsonToken.BOOLEAN); enabled = reader.nextBoolean() }
                    "regions" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(edits.size < ScreenProtectionLimits.MAX_REGIONS)
                            var id: String? = null
                            var source: ScreenProtectionSource? = null
                            var bounds: UiRect? = null
                            val regionFields = mutableSetOf<String>()
                            reader.beginObject()
                            while (reader.hasNext()) {
                                val name = reader.nextName()
                                require(regionFields.add(name))
                                when (name) {
                                    "id" -> { require(reader.peek() == JsonToken.STRING); id = reader.nextString() }
                                    "source" -> {
                                        require(reader.peek() == JsonToken.STRING)
                                        source = ScreenProtectionSource.valueOf(reader.nextString())
                                    }
                                    "bounds" -> bounds = readRect(reader)
                                    else -> error("Unknown protection region field")
                                }
                            }
                            reader.endObject()
                            require(id != null && source != null && ScreenProtectionLimits.validId(id))
                            require((source == ScreenProtectionSource.MANUAL) == id.startsWith("manual:"))
                            require(source != ScreenProtectionSource.MANUAL || bounds != null)
                            require(!edits.containsKey(id))
                            edits[id] = ScreenProtectionEdit(source, bounds)
                        }
                        reader.endArray()
                    }
                    else -> error("Unknown protection field")
                }
            }
            reader.endObject()
            require(fields == setOf("version", "enabled", "regions") && reader.peek() == JsonToken.END_DOCUMENT)
            return ScreenProtectionData(enabled, edits)
        }
    }

    private fun readRect(reader: JsonReader): UiRect {
        val values = mutableMapOf<String, Double>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            require(field in setOf("left", "top", "width", "height") && field !in values)
            require(reader.peek() == JsonToken.NUMBER)
            values[field] = reader.nextString().toDouble()
        }
        reader.endObject()
        require(values.keys == setOf("left", "top", "width", "height"))
        return UiRect(values.getValue("left"), values.getValue("top"), values.getValue("width"), values.getValue("height"))
            .also { require(ScreenProtectionLimits.validRect(it)) }
    }

    private companion object {
        const val MAX_FILE_BYTES = 64 * 1024
    }
}
