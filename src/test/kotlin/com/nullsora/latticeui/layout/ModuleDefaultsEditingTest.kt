package com.nullsora.latticeui.layout

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.internal.LazilyParsedNumber
import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.client.storage.layout.DefaultsSaveResult
import com.nullsora.latticeui.client.storage.layout.ModuleDefaultsStore
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.config.ModuleDefaultsEntryScreen
import com.nullsora.latticeui.client.config.ModuleDefaultsScreen
import com.nullsora.latticeui.client.rendering.ModuleTitleSwitch
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.OptionsList
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.options.OptionsSubScreen
import net.minecraft.network.chat.Component
import sun.misc.Unsafe
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE
import org.lwjgl.glfw.GLFW.GLFW_RELEASE
import java.nio.file.Files
import java.nio.file.Path

class ModuleDefaultsEditingTest {
    @TempDir lateinit var directory: Path
    private val count = IntSetting("count", 2, 0, 9, SettingSharing.SHARED_DISPLAY)
    private val caption = StringSetting("caption", "canonical", 4096, SettingSharing.LOCAL_DISPLAY)
    private val flag = BooleanSetting("flag", false, SettingSharing.SHARED_DISPLAY)
    private val scale = DecimalSetting("scale", 1.0, 0.1, 4.0, SettingSharing.SHARED_DISPLAY)
    private val style = EnumSetting("style", "a", setOf("a", "b"), SettingSharing.SHARED_DISPLAY)
    private val definition = ModuleDefinition("example:panel", "example.panel", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
        listOf(DisplayVariant("small", "small", FootprintSpec.Resizable(ModuleGridSize(2,2), ModuleGridSize(12,12), ModuleGridSize(2,2), ModuleGridSize(4,4))),
            DisplayVariant("fixed", "fixed", FootprintSpec.Fixed(ModuleGridSize(6,4)))), settings = SettingsSchema(1, listOf(count, caption, flag, scale, style)))
    private fun registry() = ModuleRegistry.Builder().apply { register(definition) }.freeze()
    private val file get() = directory.resolve("module-defaults.json")
    private fun vector(vararg values: Int) = JsonArray().apply { values.forEach(::add) }

    /** Set up only the native font/list; drive the real settings widgets without starting a client. */
    private fun widgets(editor: ModuleDefaultsStore.Editor, type: ModuleType, kind: LayoutKind, draft: JsonObject): List<AbstractWidget> {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
        val parent = unsafe.allocateInstance(ModuleDefaultsScreen::class.java) as ModuleDefaultsScreen
        val screen = ModuleDefaultsEntryScreen(parent, editor, type, kind, draft)
        Screen::class.java.getDeclaredField("font").also { it.isAccessible = true }.set(screen, nativeTestFont())
        val list = OptionsList(Minecraft.getInstance(), 500, screen)
        OptionsSubScreen::class.java.getDeclaredField("list").also { it.isAccessible = true }.set(screen, list)
        ModuleDefaultsEntryScreen::class.java.getDeclaredMethod("addOptions").also { it.isAccessible = true }.invoke(screen)
        return (list as ContainerEventHandler).children().flatMap { (it as ContainerEventHandler).children() }.filterIsInstance<AbstractWidget>()
    }

    @Test fun `native defaults fields show grid size labels and switching submits the same footprint candidate to the file`() {
        withNativeWidgetAudio {
            val registry = registry(); val type = requireNotNull(registry.find(definition.id))
            val editor = ModuleDefaultsStore(directory, {}).openEditor(registry)
            val draft = editor.entry(type, LayoutKind.BACKPACK)
            val widgets = widgets(editor, type, LayoutKind.BACKPACK, draft)
            val variant = widgets.filterIsInstance<CycleButton<*>>().first()
            fun label(name: String, width: Int, height: Int) = Component.translatable("screen.latticeui.inplace.variant_size",
                Component.translatable(name), width, height)
            assertEquals(label("small", 4, 4), variant.message)
            val width = widgets.filterIsInstance<EditBox>().first { it.message == Component.translatable("latticeui.configuration.defaults.width") }
            assertEquals("4", width.value)
            width.value = "10" // Still only a text draft, not a submitted size.
            assertEquals(label("small", 4, 4), variant.message)
            assertTrue(variant.mouseScrolled(0.0, 0.0, 0.0, -1.0))
            assertEquals(label("fixed", 6, 4), variant.message)
            assertEquals(vector(6, 4), draft["size"])
            assertTrue(variant.mouseScrolled(0.0, 0.0, 0.0, -1.0))
            assertEquals(label("small", 6, 4), variant.message)
            assertEquals("6", width.value)
            assertEquals(DefaultsSaveResult.SAVED, editor.save(type, LayoutKind.BACKPACK, draft))
            assertEquals(ModuleSize(54, 36), ModuleDefaultsStore(directory, {}).load(registry).forModule(type, LayoutKind.BACKPACK).size)
        }
    }

    @Test fun `creation preferences offer presence only and cannot preauthorize carried modules`() {
        withNativeWidgetAudio {
            val editor = ModuleDefaultsStore(directory, {}).openEditor(registry())
            for (type in listOf(ModuleType.INVENTORY_MAIN, ModuleType.CARRIED_SHULKER)) for (kind in type.allowedKinds) {
                val draft = editor.entry(type, kind)
                assertFalse(draft.has("hidden"))
                val present = widgets(editor, type, kind, draft).filterIsInstance<CycleButton<*>>().single { it.value is Boolean }
                assertEquals(!type.isCarried, present.active)
                assertEquals(!type.isCarried, present.value)
                if (present.active) assertTrue(present.mouseScrolled(0.0, 0.0, 0.0, -1.0))
                assertFalse(draft["present"].asBoolean)
                assertEquals(DefaultsSaveResult.SAVED, editor.save(type, kind, draft))
            }
        }
    }

    @Test fun `defaults hover title switch edits only the draft and startup snapshot changes on reload`() {
        withNativeWidgetAudio {
            val registry = registry()
            val type = ModuleType.INVENTORY_OFFHAND
            val kind = LayoutKind.BACKPACK
            val store = ModuleDefaultsStore(directory, {})
            val startup = store.load(registry)
            val editor = store.openEditor(registry)
            val draft = editor.entry(type, kind)
            val toggle = widgets(editor, type, kind, draft).filterIsInstance<ModuleTitleSwitch>().single()
            assertTrue(toggle.hoverEnabled)
            val scan = 57
            toggle.setFocused(true)
            try {
                assertTrue(toggle.keyPressed(GLFW_KEY_SPACE, scan, 0))
                assertFalse(toggle.hoverEnabled)
                repeat(3) {
                    assertTrue(toggle.keyPressed(GLFW_KEY_SPACE, scan, 0))
                    assertFalse(toggle.hoverEnabled, "holding the activation key must not flip the draft again")
                }
                NativeScreenLifecycle.rawKey(GLFW_KEY_SPACE, scan, GLFW_RELEASE)
                assertTrue(toggle.keyPressed(GLFW_KEY_SPACE, scan, 0))
                assertTrue(toggle.hoverEnabled)
            } finally {
                NativeScreenLifecycle.rawKey(GLFW_KEY_SPACE, scan, GLFW_RELEASE)
            }
            assertTrue(toggle.mouseClicked(toggle.x + toggle.width / 2.0, toggle.y + toggle.height / 2.0, 0))
            assertFalse(toggle.hoverEnabled)
            assertEquals("always", draft["titleDisplay"].asString)
            assertEquals("on_hover", editor.entry(type, kind)["titleDisplay"].asString)
            assertEquals(DefaultsSaveResult.SAVED, editor.save(type, kind, draft))
            assertEquals(ModuleTitleDisplay.ON_HOVER, startup.forModule(type, kind).titleDisplay)
            assertEquals(ModuleTitleDisplay.ALWAYS, ModuleDefaultsStore(directory, {}).load(registry).forModule(type, kind).titleDisplay)
        }
    }

    @Test fun `CU-R1 module limit rejects a new entry without writes or state publication and still allows an existing entry`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val equipment = ModuleType.INVENTORY_EQUIPMENT
        val modules = JsonObject().apply {
            repeat(2047) { add("missing_$it:panel", JsonObject()) }
            add(equipment.definition.id, JsonObject().apply { add("backpack", JsonObject().apply { addProperty("variant", "square") }) })
        }
        Files.writeString(file, JsonObject().apply { addProperty("schema", 1); add("modules", modules) }.toString())
        val store = ModuleDefaultsStore(directory, {}); val startup = store.load(registry)
        val editor = store.openEditor(registry); val before = Files.readAllBytes(file)
        val previous = editor.entry(type, LayoutKind.BACKPACK)
        val draft = previous.deepCopy().apply { addProperty("order", 13) }; val originalDraft = draft.deepCopy()
        val outcome = runCatching { editor.save(type, LayoutKind.BACKPACK, draft) }
        assertAll(
            { assertNull(outcome.exceptionOrNull(), "global candidate failure must be a rejection, not a post-write exception") },
            { assertEquals(DefaultsSaveResult.INVALID, outcome.getOrNull()) },
            { assertArrayEquals(before, Files.readAllBytes(file)) },
            { assertEquals(previous, editor.entry(type, LayoutKind.BACKPACK)) },
            { assertEquals(originalDraft, draft) },
            { assertSame(startup, store.load(registry)) },
        )
        val existing = editor.entry(equipment, LayoutKind.BACKPACK).apply { addProperty("order", 21) }
        assertEquals(DefaultsSaveResult.SAVED, editor.save(equipment, LayoutKind.BACKPACK, existing), "the rejected candidate must not poison the editor baseline")
        assertEquals(2048, JsonParser.parseString(Files.readString(file)).asJsonObject.getAsJsonObject("modules").size())
        val next = ModuleDefaultsStore(directory, {}).load(registry)
        assertNotSame(ModuleDefaults.AUTHOR, next)
        assertEquals(21, next.forModule(equipment, LayoutKind.BACKPACK).order)
        assertEquals("square", next.forModule(equipment, LayoutKind.BACKPACK).variantId)
    }

    @Test fun `CU-R1 object field limit is checked before writing and preserves another layout context`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val contexts = JsonObject().apply {
            repeat(4095) { addProperty("future_$it", it) }
            add("shared_overlay", JsonObject().apply { addProperty("order", 6) })
        }
        Files.writeString(file, JsonObject().apply {
            addProperty("schema", 1); add("modules", JsonObject().apply { add(definition.id, contexts) })
        }.toString())
        val editor = ModuleDefaultsStore(directory, {}).openEditor(registry)
        val before = Files.readAllBytes(file); val previous = editor.entry(type, LayoutKind.BACKPACK)
        val outcome = runCatching { editor.save(type, LayoutKind.BACKPACK, previous.deepCopy().apply { addProperty("order", 13) }) }
        assertAll(
            { assertNull(outcome.exceptionOrNull(), "parser object limits must be validated before the commit") },
            { assertEquals(DefaultsSaveResult.INVALID, outcome.getOrNull()) },
            { assertArrayEquals(before, Files.readAllBytes(file)) },
            { assertEquals(previous, editor.entry(type, LayoutKind.BACKPACK)) },
        )
        val shared = editor.entry(type, LayoutKind.SHARED_OVERLAY).apply { addProperty("order", 14) }
        assertEquals(DefaultsSaveResult.SAVED, editor.save(type, LayoutKind.SHARED_OVERLAY, shared))
        val persisted = JsonParser.parseString(Files.readString(file)).asJsonObject.getAsJsonObject("modules")[definition.id].asJsonObject
        assertEquals(4096, persisted.size()); assertEquals(4094, persisted["future_4094"].asInt)
        assertEquals(14, ModuleDefaultsStore(directory, {}).load(registry).forModule(type, LayoutKind.SHARED_OVERLAY).order)
    }

    @Test fun `editor never replaces unpaired surrogate text while serializing an unrelated unknown module`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val raw = """{"schema":1,"modules":{"missing:panel":{"text":"\ud800"}}}"""
        Files.writeString(file, raw)
        val editor = ModuleDefaultsStore(directory, {}).openEditor(registry)
        assertEquals(DefaultsSaveResult.INVALID, editor.save(type, LayoutKind.BACKPACK, editor.entry(type, LayoutKind.BACKPACK)))
        assertEquals(raw, Files.readString(file), "encoding an unknown string must not silently turn its surrogate into '?'")
    }

    @Test fun `cancel and separate drafts never write including a missing file`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val editor = ModuleDefaultsStore(directory).openEditor(registry)
        editor.entry(type, LayoutKind.BACKPACK).addProperty("order", 999)
        assertEquals(100, editor.entry(type, LayoutKind.BACKPACK)["order"].asInt)
        assertFalse(Files.exists(file), "opening and cancelling an editor must not publish a template")
        val draft = editor.entry(type, LayoutKind.SHARED_OVERLAY)
        assertEquals(DefaultsSaveResult.SAVED, editor.save(type, LayoutKind.SHARED_OVERLAY, draft))
        assertTrue(Files.isRegularFile(file))
        assertTrue(Files.list(directory).use { files -> files.noneMatch { it.fileName.toString().endsWith(".tmp") || it.fileName.toString().endsWith(".lock") } })
    }

    @Test fun `invalid values fail at the same parser without losing the file or draft`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val store = ModuleDefaultsStore(directory); store.load(registry)
        val editor = store.openEditor(registry); val before = Files.readAllBytes(file)
        val cases = listOf<(com.google.gson.JsonObject) -> Unit>(
            { it.addProperty("variant", "unknown") },
            { it.add("size", vector(3,4)) },
            { it.addProperty("variant", "fixed") },
            { it.addProperty("authority", true) },
            { it.addProperty("hidden", false) },
            { it.addProperty("order", -1) },
            { it.add("gridOffset", vector(4097,0)) },
            { it.getAsJsonObject("settings").addProperty("style", "unknown") },
            { it.getAsJsonObject("settings").addProperty("count", "7") },
            { it.getAsJsonObject("settings").addProperty("caption", "x".repeat(4097)) },
            { it.getAsJsonObject("settings").add("count", JsonPrimitive(LazilyParsedNumber("1e9999999999"))) },
            { it.getAsJsonObject("settings").add("scale", JsonPrimitive(LazilyParsedNumber("1e-9999999999"))) },
            { it.getAsJsonObject("settings").add("scale", JsonPrimitive(LazilyParsedNumber("4.000000000000000000000000000001"))) },
        )
        for (change in cases) {
            val draft = editor.entry(type, LayoutKind.BACKPACK).also(change)
            val originalDraft = draft.deepCopy()
            assertEquals(DefaultsSaveResult.INVALID, editor.save(type, LayoutKind.BACKPACK, draft), draft.toString())
            assertEquals(originalDraft, draft)
            assertArrayEquals(before, Files.readAllBytes(file))
        }
        for (target in listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)) {
            val draft = editor.entry(target, LayoutKind.BACKPACK).apply { addProperty("present", true) }
            assertEquals(DefaultsSaveResult.INVALID, editor.save(target, LayoutKind.BACKPACK, draft))
        }
        assertEquals(DefaultsSaveResult.INVALID, editor.save(ModuleType.INVENTORY_MAIN, LayoutKind.SHARED_OVERLAY, editor.entry(type, LayoutKind.BACKPACK)))
        val foreign = requireNotNull(registry().find(definition.id))
        assertEquals(DefaultsSaveResult.INVALID, editor.save(foreign, LayoutKind.BACKPACK, editor.entry(type, LayoutKind.BACKPACK)))
        assertArrayEquals(before, Files.readAllBytes(file))
    }

    @Test fun `editor detects another session and external file changes before replacing bytes`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val store = ModuleDefaultsStore(directory); store.load(registry)
        val first = store.openEditor(registry); val stale = store.openEditor(registry)
        val draft = first.entry(type, LayoutKind.BACKPACK).apply { addProperty("order", 12) }
        assertEquals(DefaultsSaveResult.SAVED, first.save(type, LayoutKind.BACKPACK, draft))
        val saved = Files.readAllBytes(file)
        assertEquals(DefaultsSaveResult.CONFLICT, stale.save(type, LayoutKind.BACKPACK, draft))
        assertArrayEquals(saved, Files.readAllBytes(file))
        assertEquals(12, first.entry(type, LayoutKind.BACKPACK)["order"].asInt)
        assertEquals(DefaultsSaveResult.SAVED, first.save(type, LayoutKind.BACKPACK, draft.apply { addProperty("order", 13) }))
        val external = "external edits are never silently replaced".toByteArray()
        Files.write(file, external)
        assertEquals(DefaultsSaveResult.CONFLICT, first.save(type, LayoutKind.BACKPACK, draft))
        assertArrayEquals(external, Files.readAllBytes(file))
        Files.delete(file)
        assertEquals(DefaultsSaveResult.CONFLICT, first.save(type, LayoutKind.BACKPACK, draft))
        assertFalse(Files.exists(file))
    }

    @Test fun `invalid or duplicated source cannot open a destructive editing session`() {
        val registry = registry()
        for (raw in listOf("{", "{}".repeat(600000), """{"schema":1,"modules":{},"modules":{}}""",
            """{"schema":1,"modules":{"missing:mod":{"x":1,"x":2}}}""", """{"schema":999,"modules":{}}""")) {
            Files.writeString(file, raw)
            assertThrows(Exception::class.java) { ModuleDefaultsStore(directory).openEditor(registry) }
            assertEquals(raw, Files.readString(file))
        }
        val malformed = byteArrayOf(0xFF.toByte())
        Files.write(file, malformed)
        assertThrows(Exception::class.java) { ModuleDefaultsStore(directory).openEditor(registry) }
        assertArrayEquals(malformed, Files.readAllBytes(file))
    }

    @Test fun `lock conflicts and blocked directories fail without removing another writers lock or publishing state`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val store = ModuleDefaultsStore(directory); store.load(registry)
        val editor = store.openEditor(registry); val before = Files.readAllBytes(file)
        val lock = directory.resolve(".module-defaults.lock"); Files.writeString(lock, "another writer")
        assertEquals(DefaultsSaveResult.CONFLICT, editor.save(type, LayoutKind.BACKPACK, editor.entry(type, LayoutKind.BACKPACK)))
        assertEquals("another writer", Files.readString(lock)); assertArrayEquals(before, Files.readAllBytes(file))
        val missing = directory.resolve("missing")
        val blocked = ModuleDefaultsStore(missing, {}).openEditor(registry)
        Files.writeString(missing, "not a directory")
        assertEquals(DefaultsSaveResult.FAILED, blocked.save(type, LayoutKind.BACKPACK, blocked.entry(type, LayoutKind.BACKPACK)))
        assertEquals("not a directory", Files.readString(missing))
    }

    @Test fun `editor saves complete preferences through the startup parser without hot changing existing state or unknown entries`() {
        Files.writeString(file, """{"schema":1,"modules":{"example:panel":{"shared_overlay":{"order":22}},"missing:panel":{"future":{"leave":[1,"x",true]}}}}""")
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val store = ModuleDefaultsStore(directory, {})
        val startup = store.load(registry)
        val session = LayoutSession(LayoutKind.BACKPACK, registry.types, defaults = startup)
        try {
            val editor = store.openEditor(registry)
            val draft = editor.entry(type, LayoutKind.BACKPACK).apply {
                addProperty("variant", "small"); add("size", vector(8,6)); addProperty("anchor", "BOTTOM_RIGHT")
                add("gridOffset", vector(-12,7)); addProperty("present", true); addProperty("order", 9)
                getAsJsonObject("settings").apply {
                    addProperty("count", 7); addProperty("caption", "中文😀".repeat(100)); addProperty("flag", true)
                    addProperty("scale", 2.5); addProperty("style", "b")
                }
            }
            assertEquals(DefaultsSaveResult.SAVED, editor.save(type, LayoutKind.BACKPACK, draft))
            assertSame(startup, store.load(registry), "saving edits must not replace the frozen startup snapshot")
            assertEquals(2, startup.forModule(type, LayoutKind.BACKPACK).settings[count])
            assertTrue(session.moduleViews.none { it.type == type }, "saved creation preferences do not manufacture a current instance")
            val next = ModuleDefaultsStore(directory, {}).load(registry).forModule(type, LayoutKind.BACKPACK)
            assertEquals(ModuleSize(72,54), next.size); assertEquals(LayoutAnchor.BOTTOM_RIGHT, next.anchor)
            assertEquals(GridOffset(-12,7), next.gridOffset); assertTrue(next.present); assertEquals(9, next.order)
            assertEquals(7, next.settings[count]); assertEquals("中文😀".repeat(100), next.settings[caption])
            assertTrue(next.settings[flag]); assertEquals(2.5, next.settings[scale]); assertEquals("b", next.settings[style])
            val raw = JsonParser.parseString(Files.readString(file)).asJsonObject.getAsJsonObject("modules")
            assertFalse(raw[definition.id].asJsonObject["backpack"].asJsonObject.has("hidden"))
            assertEquals("""{"future":{"leave":[1,"x",true]}}""", raw["missing:panel"].toString())
            assertEquals(22, raw[definition.id].asJsonObject["shared_overlay"].asJsonObject["order"].asInt)
        } finally { session.close() }
    }
}
