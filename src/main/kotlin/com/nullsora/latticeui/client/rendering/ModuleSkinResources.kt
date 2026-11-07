package com.nullsora.latticeui.client.rendering

import net.minecraft.resources.ResourceLocation
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.server.packs.resources.ResourceManager
import java.io.StringReader

/** Resource-only descriptor seam; no arbitrary filesystem/network access. */
internal object ModuleSkinResources {
    private const val MAX_BYTES = 16384
    private const val PREFIX = "latticeui/module_skins/"

    fun load(manager: ResourceManager, warn: (ResourceLocation, String) -> Unit): Map<ResourceLocation, ModuleSkin> =
        manager.listResources(PREFIX.removeSuffix("/")) { it.path.endsWith(".json") }.entries.associate { (file, resource) ->
            val id = ResourceLocation.fromNamespaceAndPath(file.namespace, file.path.removePrefix(PREFIX).removeSuffix(".json"))
            val skin = try {
                val bytes = resource.open().use { it.readNBytes(MAX_BYTES + 1) }
                require(bytes.size <= MAX_BYTES) { "descriptor exceeds $MAX_BYTES bytes" }
                decode(id, bytes.toString(Charsets.UTF_8), { manager.getResource(it).isPresent }, warn)
            } catch (failure: Exception) {
                warn(id, failure.message ?: "unreadable descriptor; using built-in tiled")
                ModuleSkin.Tiled()
            }
            id to skin
        }

    fun decode(id: ResourceLocation, json: String, textureExists: (ResourceLocation) -> Boolean,
        warn: (ResourceLocation, String) -> Unit): ModuleSkin = try {
        require(json.length <= MAX_BYTES) { "descriptor too large" }
        val fields = linkedMapOf<String, JsonElement>()
        JsonReader(StringReader(json)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                require(key !in fields && fields.size < 16) { "duplicate field or too many fields: $key" }
                fields[key] = JsonParser.parseReader(reader)
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT) { "trailing data" }
        }
        fun text(key: String, fallback: String? = null): String {
            val value = fields[key] ?: return requireNotNull(fallback) { "missing $key" }
            require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$key must be a string" }
            return value.asString
        }
        fun flag(key: String, fallback: Boolean): Boolean {
            val value = fields[key] ?: return fallback
            require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { "$key must be boolean" }
            return value.asBoolean
        }
        fun number(value: JsonElement): Double {
            require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "expected finite number" }
            return value.asDouble.also { require(it.isFinite()) { "expected finite number" } }
        }
        fun vector(key: String, size: Int, fallback: List<Double>? = null): List<Double> {
            val value = fields[key] ?: return requireNotNull(fallback) { "missing $key" }
            require(value.isJsonArray && value.asJsonArray.size() == size) { "$key must have $size numbers" }
            return value.asJsonArray.map(::number)
        }
        val mode = text("mode")
        val tint = if ("tint" !in fields) -1 else text("tint").let {
            require(it.matches(Regex("#[0-9a-fA-F]{8}"))) { "tint must be #AARRGGBB" }; it.drop(1).toLong(16).toInt()
        }
        val common = setOf("mode", "slots", "arrows", "tint")
        if (mode == "tiled") {
            require(fields.keys.all { it in common }) { "unknown tiled field" }
            ModuleSkin.Tiled(flag("slots", true), flag("arrows", true), tint)
        } else {
            require(mode == "image") { "unknown mode $mode" }
            require(fields.keys.all { it in common + setOf("texture", "textureSize", "source", "logicalSize", "origin", "fit", "decoration") }) { "unknown image field" }
            val texture = ResourceLocation.parse(text("texture"))
            require(texture.path.startsWith("textures/") && texture.path.endsWith(".png") && texture.path.split('/').none { it == ".." || it.isEmpty() }) { "expected namespaced textures/*.png resource" }
            val size = vector("textureSize", 2)
            require(size.all { it in 1.0..16384.0 && it == it.toInt().toDouble() }) { "invalid declared textureSize" }
            val source = vector("source", 4)
            require(source[0] >= 0 && source[1] >= 0 && source[2] > 0 && source[3] > 0 &&
                source[0] + source[2] <= size[0] && source[1] + source[3] <= size[1]) { "source exceeds declared textureSize" }
            val logical = vector("logicalSize", 2)
            require(logical.all { it in 0.01..4096.0 }) { "invalid logicalSize" }
            val origin = vector("origin", 2, listOf(0.0, 0.0))
            require(origin.all { it in -4096.0..4096.0 }) { "invalid origin" }
            val decoration = fields["decoration"]?.let { value ->
                if (value.isJsonArray) vector("decoration", 4).let { SkinDecoration(it[0], it[1], it[2], it[3]) }
                else SkinDecoration.uniform(number(value))
            } ?: SkinDecoration.uniform(0.0)
            val fit = when (text("fit", "native")) { "native" -> ModuleSkin.Fit.NATIVE; "stretch" -> ModuleSkin.Fit.STRETCH; else -> error("unknown fit") }
            require(textureExists(texture)) { "missing texture $texture" }
            ModuleSkin.Image(texture, size[0].toInt(), size[1].toInt(), UiRect(source[0], source[1], source[2], source[3]),
                logical[0], logical[1], origin[0], origin[1], fit, decoration, flag("slots", false), flag("arrows", false), tint)
        }
    } catch (failure: Exception) {
        warn(id, "${failure.message ?: "invalid descriptor"}; using built-in tiled")
        ModuleSkin.Tiled()
    }
}
