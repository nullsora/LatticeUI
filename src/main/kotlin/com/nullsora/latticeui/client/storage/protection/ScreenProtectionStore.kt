package com.nullsora.latticeui.client.storage.protection

import com.nullsora.latticeui.protection.ScreenProtectionKey
import com.nullsora.latticeui.protection.ScreenProtectionSession
import com.nullsora.latticeui.protection.ScreenProtectionWarning
import com.nullsora.latticeui.shared.layout.LayoutScope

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
    fun path(scope: LayoutScope, key: ScreenProtectionKey): Path {
        val identity = listOf(scope.type, scope.identity, key.screenClass, key.menuClass)
            .joinToString("") { "${it.length}:$it" }
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return directory.resolve("overlay-$hash.json")
    }

    fun open(scope: LayoutScope?, key: ScreenProtectionKey): ScreenProtectionSession {
        val file = scope?.let { path(it, key) }
        var warning: ScreenProtectionWarning? = if (file == null) ScreenProtectionWarning.NO_SCOPE else null
        var enabled = true
        val binding = file?.let { Binding(it) }
        if (file != null) {
            try {
                require(safeFile(file))
                if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                    binding!!.source = read(file)
                    try {
                        enabled = decode(binding.source!!)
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
        return ScreenProtectionSession(enabled, warning) { next ->
            save(binding!!, next)
        }
    }

    private fun save(binding: Binding, enabled: Boolean): ScreenProtectionWarning? {
        val file = binding.file
        val lock = lockPath(file)
        var temporary: Path? = null
        var committed = false
        return try {
            if (!safeFile(file) || !safeFile(lock) || !writableLocation(file) || !writableLocation(lock)) {
                return ScreenProtectionWarning.READ_ONLY
            }
            Files.createDirectories(directory)
            val bytes = """{"version":2,"enabled":$enabled}""".toByteArray(Charsets.UTF_8)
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
    private fun decode(bytes: ByteArray): Boolean {
        require(bytes.size <= MAX_FILE_BYTES)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        JsonReader(StringReader(text)).use { reader ->
            val fields = mutableSetOf<String>()
            var enabled = true
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(fields.add(field))
                when (field) {
                    "version" -> { require(reader.peek() == JsonToken.NUMBER && reader.nextString() == "2") }
                    "enabled" -> { require(reader.peek() == JsonToken.BOOLEAN); enabled = reader.nextBoolean() }
                    else -> error("Unknown protection field")
                }
            }
            reader.endObject()
            require(fields == setOf("version", "enabled") && reader.peek() == JsonToken.END_DOCUMENT)
            return enabled
        }
    }

    private companion object {
        const val MAX_FILE_BYTES = 1024
    }
}
