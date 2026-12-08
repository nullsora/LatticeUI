package com.nullsora.latticeui.client.storage.layout

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.layout.*
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.supports
import com.google.gson.*
import com.google.gson.internal.LazilyParsedNumber
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.mojang.logging.LogUtils
import java.io.StringReader
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.*
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path

internal enum class DefaultsSaveResult { SAVED, INVALID, CONFLICT, FAILED }

/** Startup file seam shared by built-ins and all installed provider definitions. */
class ModuleDefaultsStore(private val directory: Path, private val warn: (String) -> Unit = { LogUtils.getLogger().warn(it) }) {
    private var startup: ModuleDefaults? = null
    private val file = directory.resolve("module-defaults.json")

    /** A fresh disk view for explicit editing, never a replacement for the startup snapshot. */
    internal fun openEditor(registry: ModuleRegistry): Editor {
        require(safe(file)) { "unsafe defaults path" }
        val bytes = if (Files.exists(file, NOFOLLOW_LINKS)) readBytes() else null
        val text = bytes?.let(::utf8) ?: template(registry).toString()
        val duplicates = mutableListOf<List<String>>()
        val root = parse(text, duplicates)
        // A tree cannot preserve repeated object keys when rewritten. Refuse rather than lose data.
        require(duplicates.isEmpty()) { "duplicate defaults fields; repair the file before editing" }
        return Editor(registry, root, bytes, decode(text, registry))
    }

    internal inner class Editor internal constructor(
        val registry: ModuleRegistry,
        private var root: JsonObject,
        private var original: ByteArray?,
        private var values: ModuleDefaults,
    ) {
        fun entry(type: ModuleType, kind: LayoutKind): JsonObject {
            require(registry.find(type.definition.id) === type && kind in type.allowedKinds)
            return encode(values.forModule(type, kind))
        }

        fun save(type: ModuleType, kind: LayoutKind, draft: JsonObject): DefaultsSaveResult {
            val checked = try {
                require(registry.find(type.definition.id) === type && kind in type.allowedKinds)
                encode(decodeEntry(draft, type, kind))
            } catch (_: Exception) { return DefaultsSaveResult.INVALID }
            val next = root.deepCopy()
            val modules = next.getAsJsonObject("modules")
            val contexts = modules[type.definition.id]?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject().also {
                modules.add(type.definition.id, it)
            }
            contexts.add(kind.fileId, checked)
            val bytes = try { jsonBytes(next) } catch (_: Exception) { return DefaultsSaveResult.INVALID }
            if (bytes.size > MAX_BYTES) return DefaultsSaveResult.INVALID
            // Reader-wide limits also apply to preserved/added objects, before any disk mutation.
            val prepared = try { decode(utf8(bytes), registry) } catch (_: Exception) { return DefaultsSaveResult.INVALID }
            val outcome = writeEdit(original, bytes)
            if (outcome == DefaultsSaveResult.SAVED) {
                root = next
                original = bytes
                values = prepared
            }
            return outcome
        }
    }

    /** Same lock as template generation; compare the captured bytes before atomic replacement. */
    private fun writeEdit(expected: ByteArray?, bytes: ByteArray): DefaultsSaveResult {
        val lock = directory.resolve(".module-defaults.lock")
        var owned = false
        var temporary: Path? = null
        fun unchanged(): Boolean {
            val current = if (Files.exists(file, NOFOLLOW_LINKS)) readBytes() else null
            return if (expected == null) current == null else current != null && expected.contentEquals(current)
        }
        return try {
            require(safe(file)) { "unsafe defaults path" }
            Files.createDirectories(directory)
            require(safe(file)) { "unsafe defaults path" }
            val writer = try {
                FileChannel.open(lock, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
            } catch (_: FileAlreadyExistsException) { return DefaultsSaveResult.CONFLICT }
            writer.use { channel ->
                owned = true
                channel.lock().use {
                    if (!unchanged()) return DefaultsSaveResult.CONFLICT
                    temporary = Files.createTempFile(directory, ".module-defaults-", ".tmp")
                    FileChannel.open(temporary, WRITE, NOFOLLOW_LINKS).use { output ->
                        val buffer = ByteBuffer.wrap(bytes)
                        while (buffer.hasRemaining()) output.write(buffer)
                        output.force(true)
                    }
                    require(safe(file)) { "unsafe defaults path" }
                    if (!unchanged()) return DefaultsSaveResult.CONFLICT
                    Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
                    DefaultsSaveResult.SAVED
                }
            }
        } catch (failure: Exception) {
            warn("LatticeUI defaults $file: edit not saved: ${failure.message}")
            DefaultsSaveResult.FAILED
        } finally {
            for (path in listOfNotNull(temporary, lock.takeIf { owned })) {
                try { Files.deleteIfExists(path) }
                catch (failure: Exception) { warn("LatticeUI defaults $file: edit cleanup failed: ${failure.message}") }
            }
        }
    }

    @Synchronized fun load(registry: ModuleRegistry): ModuleDefaults {
        startup?.let { return it }
        val loaded = try {
            require(safe(file)) { "unsafe path or symlink" }
            if (!Files.exists(file, NOFOLLOW_LINKS)) generate(registry)
            decode(read(), registry)
        } catch (failure: Exception) {
            warn("LatticeUI defaults $file: ${failure.message}; original preserved, using author defaults until restart")
            ModuleDefaults.AUTHOR
        }
        startup = loaded
        return loaded
    }

    private fun safe(path: Path): Boolean {
        var current: Path? = path.toAbsolutePath().normalize()
        while (current != null) { if (Files.isSymbolicLink(current)) return false; current = current.parent }
        return true
    }

    private fun read(): String = utf8(readBytes())

    private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()

    private fun jsonBytes(root: JsonObject): ByteArray {
        val text = GsonBuilder().setPrettyPrinting().create().toJson(root)
        val encoded = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
        return ByteArray(encoded.remaining()).also { encoded.get(it) }
    }

    private fun readBytes(): ByteArray {
        require(safe(file) && Files.isRegularFile(file, NOFOLLOW_LINKS)) { "not a regular defaults file" }
        return Files.newByteChannel(file, setOf(READ, NOFOLLOW_LINKS)).use { channel ->
            val bytes = Channels.newInputStream(channel).readNBytes(MAX_BYTES + 1)
            require(bytes.size <= MAX_BYTES) { "defaults file exceeds $MAX_BYTES bytes" }
            bytes
        }
    }

    private fun generate(registry: ModuleRegistry) {
        require(safe(directory)) { "unsafe defaults directory" }
        Files.createDirectories(directory)
        require(safe(directory)) { "unsafe defaults directory" }
        val lock = directory.resolve(".module-defaults.lock")
        var owned = false
        var temporary: Path? = null
        try {
            FileChannel.open(lock, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                owned = true
                channel.lock().use {
                    if (Files.exists(file, NOFOLLOW_LINKS)) return
                    val root = template(registry)
                    val bytes = jsonBytes(root)
                    require(bytes.size <= MAX_BYTES) { "generated template too large" }
                    temporary = Files.createTempFile(directory, ".module-defaults-", ".tmp")
                    Files.write(temporary, bytes, TRUNCATE_EXISTING)
                    require(safe(file) && !Files.exists(file, NOFOLLOW_LINKS)) { "defaults appeared during generation" }
                    Files.move(temporary, file, ATOMIC_MOVE)
                }
            }
        } finally {
            temporary?.let { Files.deleteIfExists(it) }
            if (owned) Files.deleteIfExists(lock)
        }
    }

    private fun template(registry: ModuleRegistry): JsonObject {
        val modules = JsonObject()
        registry.types.sortedBy { it.definition.id }.forEach { type ->
            val contexts = JsonObject()
            type.allowedKinds.forEach { kind -> contexts.add(kind.fileId, encode(ModuleDefaults.author(type, kind))) }
            modules.add(type.definition.id, contexts)
        }
        return JsonObject().apply { addProperty("schema", 1); add("modules", modules) }
    }

    private fun encode(value: ModuleInitialState): JsonObject = JsonObject().apply {
        value.variantId?.let { addProperty("variant", it) }
        addProperty("titleDisplay", value.titleDisplay.id)
        add("size", ints(value.size.width / 9, value.size.height / 9))
        addProperty("anchor", value.anchor.name); add("gridOffset", ints(value.gridOffset.x, value.gridOffset.y))
        addProperty("present", value.present); addProperty("hidden", value.hidden); addProperty("order", value.order)
        add("settings", Gson().toJsonTree(value.settings.values))
    }

    private fun ints(vararg values: Int) = JsonArray().apply { values.forEach(::add) }

    private fun decode(text: String, registry: ModuleRegistry): ModuleDefaults {
        val duplicates = mutableListOf<List<String>>()
        val root = parse(text, duplicates)
        require(duplicates.none { it.size <= 1 }) { "duplicate root fields" }
        require(root.keySet().all { it in setOf("schema", "modules") } && integer(root["schema"]) == 1) { "unsupported defaults schema or root field" }
        val modules = root["modules"].asJsonObject
        require(modules.size() <= 2048) { "too many module entries" }
        modules.keySet().filter { id -> registry.types.none { it.definition.id == id } }.forEach {
            warn("LatticeUI defaults $file: unavailable module $it preserved, not instantiated")
        }
        duplicates.forEach { warn("LatticeUI defaults $file: duplicate fields at ${it.joinToString("/")}; affected entry uses author defaults") }
        val entries = linkedMapOf<Pair<String, LayoutKind>, ModuleInitialState>()
        for (type in registry.types) {
            val raw = modules[type.definition.id] ?: continue
            if (raw.isJsonObject) raw.asJsonObject.keySet().filter { key -> type.allowedKinds.none { it.fileId == key } }.forEach {
                warn("LatticeUI defaults $file/${type.definition.id}/$it: unsupported layout context preserved, not applied")
            }
            for (kind in type.allowedKinds) {
                val at = listOf("modules", type.definition.id, kind.fileId)
                try {
                    val entry = raw.asJsonObject[kind.fileId] ?: continue
                    require(duplicates.none { it.take(at.size) == at || at.take(it.size) == it }) { "duplicate fields" }
                    entries[type.definition.id to kind] = decodeEntry(entry.asJsonObject, type, kind)
                } catch (failure: Exception) {
                    warn("LatticeUI defaults $file/${type.definition.id}/${kind.fileId}: ${failure.message}; using author defaults")
                }
            }
        }
        return ModuleDefaults(entries)
    }

    private fun parse(text: String, duplicates: MutableList<List<String>>): JsonObject = JsonReader(StringReader(text)).use { reader ->
        val value = value(reader, emptyList(), duplicates)
        require(reader.peek() == JsonToken.END_DOCUMENT) { "trailing data" }
        value.asJsonObject
    }

    private fun decodeEntry(entry: JsonObject, type: ModuleType, kind: LayoutKind): ModuleInitialState {
        require(entry.keySet().all { it in setOf("variant", "titleDisplay", "size", "anchor", "gridOffset", "present", "hidden", "order", "settings") }) { "unknown creation field" }
        val base = ModuleDefaults.author(type, kind)
        val titleDisplay = entry["titleDisplay"]?.let {
            val id = string(it)
            ModuleTitleDisplay.entries.firstOrNull { it.id == id } ?: error("unknown title display $id")
        } ?: base.titleDisplay
        require(type.supports(titleDisplay)) { "unsupported title display" }
        val variant = entry["variant"]?.let(::string) ?: base.variantId
        val selected = type.variantsFor(kind).firstOrNull { it.stableId == variant }
        require(variant == null || selected != null) { "unknown variant $variant" }
        val size = entry["size"]?.let { vector(it).let { (w, h) ->
            require(w in 1..4096 && h in 1..4096) { "invalid grid size" }; ModuleSize(w * 9, h * 9)
        } } ?: selected?.size ?: base.size
        require(type.supports(kind, variant, size)) { "size violates context, fixed/resizable bounds or step" }
        val anchor = entry["anchor"]?.let { LayoutAnchor.valueOf(string(it)) } ?: base.anchor
        val offset = entry["gridOffset"]?.let { vector(it).let { (x, y) ->
            require(x in -4096..4096 && y in -4096..4096) { "offset out of range" }; GridOffset(x, y)
        } } ?: base.gridOffset
        val present = entry["present"]?.let(::boolean) ?: base.present
        val hidden = entry["hidden"]?.let(::boolean) ?: base.hidden
        require(!type.isCarried || !present) { "carried access cannot be pre-authorized by a template" }
        require(!type.isCarried || !hidden) { "active carried modules cannot be hidden" }
        require(type != ModuleType.INVENTORY_CONTROLS || present && !hidden) { "required controls must remain visible and present" }
        val order = entry["order"]?.let(::integer) ?: base.order
        require(order in 0 until MAX_LAYOUT_MODULES) { "order out of range" }
        val schema = type.definition.settings
        val raw = entry["settings"]?.asJsonObject
        require(raw == null || raw.keySet().all { id -> schema.keys.any { it.id == id } }) { "unknown setting" }
        val settings = schema.keys.mapNotNull { key -> raw?.get(key.id)?.let { json -> key.id to when (key) {
            is BooleanSetting -> boolean(json)
            is IntSetting -> integer(json)
            is DecimalSetting -> {
                require(json.isJsonPrimitive && json.asJsonPrimitive.isNumber)
                val precise = json.asBigDecimal
                require(precise >= BigDecimal.valueOf(key.minimum) && precise <= BigDecimal.valueOf(key.maximum)) { "decimal out of range" }
                precise.toDouble().also {
                    require(it.isFinite() && (it != 0.0 || precise.signum() == 0)) { "decimal not representable" }
                }
            }
            is StringSetting, is EnumSetting -> string(json)
        } } }.toMap()
        val checked = schema.validate(schema.version, settings)
        require(checked is SettingsValidation.Valid) { "invalid settings: $checked" }
        return ModuleInitialState(variant, size, anchor, offset, present, hidden, order, checked.settings, titleDisplay)
    }

    private fun integer(value: JsonElement?): Int {
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "expected integer" }
        return value.asBigDecimal.intValueExact()
    }
    private fun boolean(value: JsonElement): Boolean {
        require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { "expected boolean" }; return value.asBoolean
    }
    private fun string(value: JsonElement): String {
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "expected string" }; return value.asString
    }
    private fun vector(value: JsonElement): List<Int> {
        require(value.isJsonArray && value.asJsonArray.size() == 2) { "expected two integers" }; return value.asJsonArray.map(::integer)
    }

    /** Recursive strict reader retains duplicate locations instead of silently accepting last-wins JSON. */
    private fun value(reader: JsonReader, path: List<String>, duplicates: MutableList<List<String>>): JsonElement {
        require(path.size <= 16) { "defaults nesting too deep" }
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    require(size() < 4096) { "too many object fields" }
                    val key = reader.nextName(); require(key.length <= 256) { "field name too long" }
                    if (has(key)) duplicates += path + key
                    add(key, value(reader, path + key, duplicates))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                reader.beginArray()
                while (reader.hasNext()) { require(size() < 2048); add(value(reader, path + size().toString(), duplicates)) }
                reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(reader.nextString())
            // Retain numeric identity/literal; unsupported magnitude is an entry validation error.
            JsonToken.NUMBER -> JsonPrimitive(LazilyParsedNumber(reader.nextString()))
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
            else -> error("invalid JSON token")
        }
    }

    companion object { private const val MAX_BYTES = 1024 * 1024 }
}
