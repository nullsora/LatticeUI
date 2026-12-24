package com.nullsora.latticeui.client.theme

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW
import java.nio.file.Files
import java.nio.file.Path

class PaletteLibraryTest {
    @TempDir lateinit var directory: Path
    private val default = PaletteChoice.builtIns.first().original

    @Test fun `four opaque defaults match preview colors in role order`() {
        val expected = listOf(
            "141B2A 303942 B4C7E8 83CBFF FFFFFF",
            "201E30 37334E CBC2E1 FFCE61 F9F7FF",
            "102B2B 254542 B0DAD2 62EBD6 F4FFFF",
            "F0F3F8 DCE5F0 4B6480 1654A9 192638",
        )
        assertEquals(expected.map { row -> row.split(" ").map { "#FF$it" } }, PaletteChoice.builtIns.map { choice ->
            BaseColor.entries.map { Palette.hex(choice.original[it]) }
        })
        assertEquals(default.panel, Palette.parse("#141b2a"))
        assertEquals(0x01123456, Palette.parse("#01123456"))
        for (value in listOf("00112233", "#1122334", "#112233445", "#GG1122", "#-1000000")) {
            assertNull(Palette.parse(value))
        }
    }

    @Test fun `live preview is reversible per role and globally including opacity`() {
        val library = PaletteLibrary()
        val draft = library.begin()
        draft.cycle(1)
        val preset = draft.selected.original
        for (role in BaseColor.entries) {
            val color = (role.ordinal shl 24) or 0x408080
            draft.set(role, color)
            assertEquals(color, library.active[role])
            assertEquals(color, Palette.parse(Palette.hex(color)))
        }
        val preview = library.active
        assertEquals(4, preview.muted ushr 24)
        assertEquals(3, preview.outline ushr 24)
        for (color in listOf(preview.hover, preview.pressed, preview.disabled, preview.active)) {
            assertEquals(1, color ushr 24)
        }
        draft.reset(BaseColor.PANEL)
        assertEquals(preview.copy(panel = preset.panel), library.active)
        assertTrue(draft.needsCopy)
        assertThrows(IllegalStateException::class.java) { draft.preferences() }
        draft.reset()
        assertEquals(preset, library.active)
        assertFalse(draft.needsCopy)
        library.cancel(draft)
        assertEquals(default, library.active)
    }

    @Test fun `named changes stay isolated until confirm and persist outside host or layout scope`() {
        val store = PaletteStore(directory)
        val library = PaletteLibrary()
        library.reload(store, emptyMap())
        val draft = library.begin()
        assertThrows(IllegalArgumentException::class.java) { draft.delete() }
        assertThrows(IllegalArgumentException::class.java) { draft.rename("readonly") }
        draft.create("first")
        draft.set(BaseColor.CONTROL, 0x10223344)
        draft.create("copy")
        assertFalse(draft.nameAvailable("FIRST"))
        draft.set(BaseColor.TEXT, 0)
        draft.rename("新方案")
        assertEquals(0, library.active.text)
        assertTrue(Files.notExists(directory.resolve("ui-colors.json")))
        library.confirm(draft)
        val copy = default.copy(control = 0x10223344, text = 0)
        assertEquals(copy, library.active)

        val other = PaletteLibrary()
        other.reload(PaletteStore(directory), emptyMap())
        assertEquals(copy, other.active)
        val edit = other.begin()
        edit.delete()
        edit.cycle(-1)
        assertEquals("first", edit.selected.name)
        assertEquals(copy.copy(text = -1), other.active)
        other.cancel(edit)
        assertEquals(copy, other.active)
        val remove = other.begin()
        remove.delete()
        other.confirm(remove)
        assertEquals(listOf("first"), store.read().custom.map { it.name })
        assertEquals(default, other.active)
    }

    @Test fun `pack selection follows resource identity and custom copies survive pack changes`() {
        val library = PaletteLibrary()
        val pack = NamedPalette("Day", default.copy(panel = 0x12121212))
        val path = "pack:latticeui/palettes/one.json"
        val store = PaletteStore(directory)
        library.reload(store, mapOf(path to pack))
        val draft = library.begin()
        draft.cycle(-1)
        assertFalse(draft.selected.custom)
        assertFalse(draft.selected.builtIn)
        library.confirm(draft)
        assertEquals(pack.colors, library.active)
        library.reload(store, emptyMap())
        assertEquals(default, library.active)
        val updated = pack.copy(name = "Night", colors = default.copy(panel = 0))
        library.reload(store, mapOf(path to updated))
        assertEquals(updated.colors, library.active)
        val edit = library.begin()
        edit.set(BaseColor.TEXT, 0x12345678)
        assertTrue(edit.needsCopy)
        edit.create("Local")
        edit.cycle(-1)
        assertEquals(updated.colors, library.active)
        edit.cycle(1)
        library.confirm(edit)
        library.reload(store, emptyMap())
        assertEquals(updated.colors.copy(text = 0x12345678), library.active)
    }

    @Test fun `retired and closed editors cannot capture input or disturb the current preview`() {
        val library = PaletteLibrary()
        val first = PaletteEditor(library)
        assertFalse(first.press(0.0, 0.0, 0))
        first.open()
        assertTrue(first.press(0.0, 0.0, 0))
        val second = PaletteEditor(library)
        second.open()
        first.cancel()
        assertTrue(second.isOpen)
        assertTrue(second.key(GLFW.GLFW_KEY_ESCAPE, 0, 0))
        assertFalse(second.isOpen)
        assertFalse(second.charTyped('x', 0))
        assertFalse(second.drag(0.0, 0.0, 0))
        assertFalse(second.release(0.0, 0.0, 0))
        assertFalse(second.scroll(0.0, 0.0, 1.0))
        assertNull(second.bounds)
    }

    @Test fun `editor translations include every role and preset and match across languages`() {
        val keys = listOf("zh_cn", "en_us").map { language ->
            val json = javaClass.getResourceAsStream("/assets/latticeui/lang/$language.json")!!.reader()
                .use { JsonParser.parseReader(it).asJsonObject }
            json.keySet().filter { it.startsWith("latticeui.palette.") && json[it].asString.isNotBlank() }.toSet()
        }
        assertEquals(keys.first(), keys.last())
        for (key in listOf("title", "save_as", "reset", "reset_all", "import", "export") +
            BaseColor.entries.map { it.name.lowercase() } + PaletteChoice.builtIns.map { it.name }) {
            assertTrue("latticeui.palette.$key" in keys.first())
        }
    }
}
