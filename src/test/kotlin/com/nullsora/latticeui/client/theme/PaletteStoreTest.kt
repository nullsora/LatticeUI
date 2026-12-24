package com.nullsora.latticeui.client.theme

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class PaletteStoreTest {
    @TempDir lateinit var directory: Path
    private val value = NamedPalette("../../outside", Palette(0, 0x11223344, 0x7F888888, -1, -12345678))

    @Test fun `transfer round trip carries only a display name and five colors and never overwrites`() {
        val store = PaletteStore(directory)
        val first = store.exportPalette(value)
        val second = store.exportPalette(value)
        assertNotEquals(first, second)
        assertEquals(setOf(first, second), store.list().toSet())
        assertEquals(value, store.importPalette(first))
        val encoded = Files.readString(store.folder().resolve(first))
        assertEquals(setOf("name", "panel", "control", "border", "accent", "text"), PaletteJson.encode(value).keySet())
        assertTrue("#00000000" in encoded)
        assertTrue("#11223344" in encoded)
        assertFalse(Files.exists(directory.resolve("ui-colors.json")))
        Files.writeString(directory.resolve("outside.json"), encoded)
        for (invalid in listOf("../outside.json", "..\\outside.json", "/outside.json", "D:outside.json", "ignored.txt")) {
            assertThrows(IllegalArgumentException::class.java) { store.importPalette(invalid) }
        }
    }

    @Test fun `pack and import descriptors reject duplicates missing fields paths invalid utf8 and trailing data`() {
        val json = PaletteJson.encode(value).toString()
        assertEquals(value, PaletteJson.read(json.byteInputStream()))
        for (invalid in listOf(
            json.replaceFirst("{", """{"path":"../file","""),
            json.replaceFirst("{", """{"name":"extra","""),
            json.replace("\"#00000000\"", "false"),
            json.replace("#00000000", "#-1000000"),
            json.replace("\"text\"", "\"other\""),
            json.replace(value.name, " "),
            json + "{}",
            json + " ".repeat(4096),
        )) {
            assertThrows(Exception::class.java) { PaletteJson.read(invalid.byteInputStream()) }
        }
        val bytes = json.toByteArray()
        bytes[json.indexOf(value.name)] = 0xFF.toByte()
        assertThrows(Exception::class.java) { PaletteJson.read(bytes.inputStream()) }
    }

    @Test fun `broken preferences and failed saves do not overwrite the original or commit preview`() {
        val path = Files.writeString(directory.resolve("ui-colors.json"), "{broken")
        val library = PaletteLibrary()
        library.reload(PaletteStore(directory), emptyMap())
        val draft = library.begin()
        draft.create("copy", value.colors)
        assertThrows(IllegalStateException::class.java) { library.confirm(draft) }
        assertTrue(library.owns(draft))
        assertEquals(value.colors, library.active)
        library.cancel(draft)
        assertEquals(PaletteChoice.builtIns.first().original, library.active)
        assertEquals("{broken", Files.readString(path))
    }
}
