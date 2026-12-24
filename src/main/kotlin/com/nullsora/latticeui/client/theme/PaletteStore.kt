package com.nullsora.latticeui.client.theme

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.mojang.logging.LogUtils
import java.io.InputStream
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE

/** Flat, bounded descriptors shared by resource packs and individual JSON transfers. */
internal object PaletteJson {
    private const val MAX_DESCRIPTOR = 4096
    const val MAX_PREFERENCES = 1024 * 1024

    private fun <T> parse(stream: InputStream, limit: Int, read: (JsonReader) -> T): T {
        val bytes = stream.readNBytes(limit + 1)
        require(bytes.size <= limit) { "Palette file too large" }
        return JsonReader(StringReader(bytes.decodeToString(throwOnInvalidSequence = true))).use { reader ->
            val result = read(reader)
            require(reader.peek() == JsonToken.END_DOCUMENT)
            result
        }
    }

    private fun JsonReader.string(): String {
        require(peek() == JsonToken.STRING)
        return nextString()
    }

    private fun readPalette(reader: JsonReader): NamedPalette {
        val fields = mutableMapOf<String, String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(key !in fields && fields.size < 6)
            fields[key] = reader.string()
        }
        reader.endObject()
        fun color(key: String) = requireNotNull(Palette.parse(fields.getValue(key))) { "Invalid $key color" }
        return NamedPalette(fields.getValue("name"),
            Palette(color("panel"), color("control"), color("border"), color("accent"), color("text")))
    }

    fun read(stream: InputStream) = parse(stream, MAX_DESCRIPTOR, ::readPalette)

    fun readPreferences(stream: InputStream) = parse(stream, MAX_PREFERENCES) { reader ->
        var selected: String? = null
        val custom = mutableListOf<NamedPalette>()
        val names = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
        var hasCustom = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "selected" -> {
                    require(selected == null)
                    selected = reader.string()
                }
                "custom" -> {
                    require(!hasCustom)
                    hasCustom = true
                    reader.beginArray()
                    while (reader.hasNext()) {
                        val palette = readPalette(reader)
                        require(names.add(palette.name))
                        custom += palette
                    }
                    reader.endArray()
                }
                else -> error("Unknown palette preference")
            }
        }
        reader.endObject()
        require(hasCustom)
        PalettePreferences(requireNotNull(selected), custom)
    }

    fun encode(value: NamedPalette) = JsonObject().apply {
        addProperty("name", value.name)
        for (role in BaseColor.entries) addProperty(role.name.lowercase(), Palette.hex(value.colors[role]))
    }

    fun encode(value: PalettePreferences) = JsonObject().apply {
        addProperty("selected", value.selected)
        add("custom", JsonArray().apply { value.custom.forEach { add(encode(it)) } })
    }
}

internal class PaletteStore(private val directory: Path) {
    private val file = directory.resolve("ui-colors.json")
    private val transfers = directory.resolve("palettes")
    private var unreadable = false

    private fun safe(path: Path) {
        var current: Path? = path.toAbsolutePath().normalize()
        while (current != null) {
            require(!Files.isSymbolicLink(current)) { "Unexpected symlink in palette path" }
            current = current.parent
        }
    }

    fun read(): PalettePreferences = try {
        safe(file)
        if (Files.notExists(file, NOFOLLOW_LINKS)) PalettePreferences()
        else {
            require(Files.isRegularFile(file, NOFOLLOW_LINKS))
            Files.newInputStream(file, NOFOLLOW_LINKS).use(PaletteJson::readPreferences)
        }
    } catch (failure: Exception) {
        unreadable = true
        LogUtils.getLogger().warn("Invalid UI color preferences {}, preserving original", file, failure)
        PalettePreferences()
    }

    fun save(value: PalettePreferences) {
        check(!unreadable) { "Repair ui-colors.json and restart first" }
        val bytes = PaletteJson.encode(value).toString().toByteArray()
        require(bytes.size <= PaletteJson.MAX_PREFERENCES)
        safe(file)
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, ".ui-colors-", ".tmp")
        try {
            Files.write(temp, bytes, WRITE, NOFOLLOW_LINKS)
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    fun folder(): Path {
        safe(transfers)
        return Files.createDirectories(transfers)
    }

    fun list(): List<String> = Files.list(folder()).use { paths ->
        paths.filter { it.fileName.toString().endsWith(".json") && Files.isRegularFile(it, NOFOLLOW_LINKS) }
            .map { it.fileName.toString() }.sorted().toList()
    }

    fun importPalette(name: String): NamedPalette {
        require(name.endsWith(".json") && name.none { it in "/\\:" })
        val path = folder().resolve(name)
        require(path.parent == transfers && Files.isRegularFile(path, NOFOLLOW_LINKS))
        return Files.newInputStream(path, NOFOLLOW_LINKS).use(PaletteJson::read)
    }

    /** Neither palette names nor data from imported JSON are ever used as paths. */
    fun exportPalette(value: NamedPalette): String {
        val path = Files.createTempFile(folder(), "palette-", ".json")
        try {
            Files.writeString(path, PaletteJson.encode(value).toString(), WRITE, NOFOLLOW_LINKS)
            return path.fileName.toString()
        } catch (failure: Exception) {
            Files.deleteIfExists(path)
            throw failure
        }
    }
}
