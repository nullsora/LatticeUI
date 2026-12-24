package com.nullsora.latticeui.protection
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.editing.EditingTestModule
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.protection.ScreenProtectionStore
import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.api.LayoutKind

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ScreenProtectionSessionTest {
    @TempDir lateinit var directory: Path
    private val key = ScreenProtectionKey("example.ContainerScreen", "example.ContainerMenu")
    private fun scope(name: String = "world") = LayoutEnvironment.singleplayer(directory.resolve(name))
    private val body = UiRect(300.0, 200.0, 176.0, 166.0)

    @Test
    fun `layout reset and sharing do not change the per-screen switch or share placement hints`() {
        val layouts = EditingTestModule.store(directory.resolve("layouts"))
        val protections = ScreenProtectionStore(directory.resolve("layouts"))
        val world = scope()
        val layout = layouts.open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        assertTrue(layout.mouseClicked(10.0, 10.0, 0))
        assertTrue(layout.mouseReleased(100.0, 10.0, 0))
        assertTrue(layouts.saveIfChanged(layout))
        val savedBounds = UiRect(99.0, 9.0, 36.0, 36.0)
        assertEquals(savedBounds, layout.moduleViews.single().displayBounds)
        val layoutFile = layouts.path(world, LayoutKind.SHARED_OVERLAY)
        val layoutBytes = Files.readAllBytes(layoutFile)
        val settings = protections.open(world, key).also { it.updateGeometry(body, emptyMap()) }
        settings.updateGeometry(savedBounds, emptyMap())
        layout.setProtectedRegions(settings.effectiveRegions)
        assertEquals(savedBounds, layout.moduleViews.single().displayBounds)
        assertFalse(layouts.saveIfChanged(layout))
        settings.updateGeometry(body.translated(100.0, 50.0), mapOf("recipe_book" to UiRect(9.0, 200.0, 150.0, 166.0)))
        layout.setProtectedRegions(settings.effectiveRegions)
        assertEquals(savedBounds, layout.moduleViews.single().displayBounds)
        assertFalse(layouts.saveIfChanged(layout))
        assertTrue(layoutBytes.contentEquals(Files.readAllBytes(layoutFile)))

        assertTrue(settings.setEnabled(false))
        val policyFile = protections.path(world, key)
        val policyBytes = Files.readAllBytes(policyFile)
        val exported = layouts.exportLayout(layout) as LayoutTransferResult.Exported
        val exportedRoot = JsonParser.parseString(Files.readString(exported.path)).asJsonObject
        assertEquals(setOf("version", "kind", "nextInstanceNumber", "modules"), exportedRoot.keySet())
        assertTrue(policyBytes.contentEquals(Files.readAllBytes(policyFile)))
        assertTrue(layout.resetToDefaultLayout())
        assertTrue(layouts.saveIfChanged(layout))
        assertTrue(policyBytes.contentEquals(Files.readAllBytes(policyFile)))
        assertEquals(LayoutTransferResult.Imported(1, 0, emptyList<String>()), layouts.importLayout(layout, exported.path.fileName.toString()))
        assertEquals(GridOffset(11, 1), layout.moduleViews.single().gridOffset)
        assertTrue(policyBytes.contentEquals(Files.readAllBytes(policyFile)))
        val reopenedPolicy = protections.open(world, key).also { it.updateGeometry(body, emptyMap()) }
        assertFalse(reopenedPolicy.enabled)
        val reopenedLayout = EditingTestModule.store(directory.resolve("layouts")).open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        reopenedLayout.setProtectedRegions(reopenedPolicy.effectiveRegions)
        assertEquals(savedBounds, reopenedLayout.moduleViews.single().displayBounds)
        assertTrue(protections.open(scope("recipient"), key).enabled)
    }

    @Test
    fun `unsafe lock keeps a readable saved disabled policy and missing scope stays explicitly unsaved`() {
        val store = ScreenProtectionStore(directory.resolve("protection"))
        val settings = store.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        assertTrue(settings.setEnabled(false))
        val file = store.path(scope(), key)
        val original = Files.readAllBytes(file)
        val lock = file.resolveSibling("${file.fileName}.lock")
        Files.deleteIfExists(lock)
        Files.createDirectory(lock)
        val readOnly = store.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        assertFalse(readOnly.enabled, "a bad lock must not silently re-enable a saved disabled screen")
        assertFalse(readOnly.writable)
        assertEquals(ScreenProtectionWarning.READ_ONLY, readOnly.warning)
        assertFalse(readOnly.setEnabled(true))
        assertTrue(readOnly.effectiveRegions.isEmpty())
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
        val unbound = store.open(null, key).also { it.updateGeometry(body, emptyMap()) }
        assertTrue(unbound.enabled)
        assertFalse(unbound.writable)
        assertEquals(ScreenProtectionWarning.NO_SCOPE, unbound.warning)
        assertFalse(unbound.setEnabled(false))
        assertEquals(listOf(body), unbound.effectiveRegions)
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        layout.setProtectedRegions(unbound.effectiveRegions)
        assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
    }

    @Test
    fun `sidecar and lock symlinks and a symlink ancestor never change their targets`() {
        val target = directory.resolve("target")
        Files.createDirectory(target)
        val link = directory.resolve("link")
        val canLink = runCatching { Files.createSymbolicLink(link, target); true }.getOrDefault(false)
        assumeTrue(canLink, "Windows requires symlink privilege or Developer Mode")
        val linkedStore = ScreenProtectionStore(link.resolve("protection"))
        val linked = linkedStore.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        assertFalse(linked.writable)
        assertEquals(ScreenProtectionWarning.READ_ONLY, linked.warning)
        assertFalse(linked.setEnabled(false))
        assertFalse(Files.exists(target.resolve("protection")))
        val store = ScreenProtectionStore(directory.resolve("protection"))
        Files.createDirectories(store.path(scope(), key).parent)
        val file = store.path(scope(), key)
        val userFile = target.resolve("user.json")
        Files.writeString(userFile, """{"version":2,"enabled":false}""")
        val original = Files.readAllBytes(userFile)
        Files.createSymbolicLink(file, userFile)
        val unsafe = store.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        assertFalse(unsafe.writable)
        assertFalse(unsafe.setEnabled(false))
        assertTrue(original.contentEquals(Files.readAllBytes(userFile)))
        Files.delete(file)
        Files.write(file, original)
        val lock = file.resolveSibling("${file.fileName}.lock")
        Files.createSymbolicLink(lock, userFile)
        val unsafeLock = store.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        assertFalse(unsafeLock.writable)
        assertFalse(unsafeLock.enabled)
        assertFalse(unsafeLock.setEnabled(true))
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        layout.setProtectedRegions(unsafeLock.effectiveRegions)
        assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)
        assertTrue(original.contentEquals(Files.readAllBytes(userFile)))
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
    }

    @Test
    fun `external edits and unsafe files or locks reject actions without changing live settings or user files`() {
        val store = ScreenProtectionStore(directory.resolve("protection"))
        val settings = store.open(scope(), key)
        settings.updateGeometry(body, emptyMap())
        assertTrue(settings.setEnabled(false))
        assertTrue(settings.setEnabled(true))
        val file = store.path(scope(), key)
        val saved = Files.readAllBytes(file)
        val external = """{"version":2,"enabled":false}""".toByteArray()
        Files.write(file, external)
        assertFalse(settings.setEnabled(false))
        assertEquals(ScreenProtectionWarning.EXTERNAL_CHANGE, settings.warning)
        assertFalse(settings.writable)
        assertTrue(settings.enabled)
        assertEquals(listOf(body), settings.effectiveRegions)
        assertTrue(external.contentEquals(Files.readAllBytes(file)))
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        layout.setProtectedRegions(settings.effectiveRegions)
        assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)

        Files.write(file, saved)
        val lock = file.resolveSibling("${file.fileName}.lock")
        Files.deleteIfExists(lock)
        Files.createDirectory(lock)
        val unsafeLock = store.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        assertFalse(unsafeLock.writable)
        assertEquals(ScreenProtectionWarning.READ_ONLY, unsafeLock.warning)
        assertFalse(unsafeLock.setEnabled(false))
        assertTrue(saved.contentEquals(Files.readAllBytes(file)))
        Files.delete(lock)
        Files.writeString(lock, "user lock content")
        val locked = store.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        FileChannel.open(lock, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertFalse(locked.setEnabled(false))
                assertEquals(ScreenProtectionWarning.SAVE_FAILED, locked.warning)
                assertTrue(locked.enabled)
                assertTrue(saved.contentEquals(Files.readAllBytes(file)))
            }
        }
        assertEquals("user lock content", Files.readString(lock))
        assertTrue(locked.setEnabled(false), "a released OS lock can be retried")
        assertFalse(store.open(scope(), key).enabled)
        assertEquals("user lock content", Files.readString(lock))
        Files.delete(file)
        Files.createDirectory(file)
        val nonRegular = store.open(scope(), key)
        nonRegular.updateGeometry(body, emptyMap())
        assertFalse(nonRegular.writable)
        assertFalse(nonRegular.setEnabled(false))
        assertTrue(Files.isDirectory(file))
    }

    @Test
    fun `untrusted sidecars fall back to runtime defaults read only and never replace the original file`() {
        val store = ScreenProtectionStore(directory.resolve("protection"))
        val file = store.path(scope(), key)
        Files.createDirectories(file.parent)
        val valid = """{"version":2,"enabled":true}"""
        val invalid = listOf(
            valid.replace("\"version\":2", "\"version\":1"),
            valid.replace("true", "\"true\""),
            valid.replace("true", "true,\"regions\":[]"),
            valid.replace("\"enabled\":true", "\"enabled\":true,\"enabled\":false"),
            valid.replace("\"enabled\":true", "\"enabled\":true,\"inventory\":[]"),
            valid.replace("true", "[".repeat(100) + "]".repeat(100)),
            valid + " garbage",
            "x".repeat(65 * 1024),
        ).map { it.toByteArray(Charsets.UTF_8) } + listOf(byteArrayOf(0xC3.toByte(), 0x28))
        for (original in invalid) {
            Files.write(file, original)
            val settings = store.open(scope(), key)
            settings.updateGeometry(body, emptyMap())
            assertFalse(settings.writable)
            assertNotNull(settings.warning)
            assertTrue(settings.enabled)
            assertEquals(listOf(body), settings.effectiveRegions)
            val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
            layout.setProtectedRegions(settings.effectiveRegions)
            assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)
            assertFalse(settings.setEnabled(false))
            assertTrue(original.contentEquals(Files.readAllBytes(file)))
        }
    }

    @Test
    fun `only visible automatic body book and tabs are suggested without storing geometry`() {
        val store = ScreenProtectionStore(directory)
        val settings = store.open(scope(), key)
        val book = UiRect(140.0, 200.0, 150.0, 166.0)
        val tab = UiRect(112.0, 210.0, 28.0, 32.0)
        val visible = linkedMapOf("body" to body, "recipe_book" to book, "recipe_tabs:2" to tab)
        settings.updateGeometry(body, visible)
        visible.clear()
        assertEquals(listOf(body, book, tab), settings.effectiveRegions)
        assertThrows(IllegalArgumentException::class.java) {
            settings.updateGeometry(body, mapOf("recipe_book" to book.copy(width = Double.NaN)))
        }
        assertEquals(listOf(body, book, tab), settings.effectiveRegions)
        val shifted = body.translated(-80.0, 0.0)
        settings.updateGeometry(shifted, emptyMap())
        assertEquals(listOf(shifted), settings.effectiveRegions)
        assertFalse(Files.exists(store.path(scope(), key)))
    }

    @Test
    fun `only enabled is persisted per environment and exact screen menu pair`() {
        val store = ScreenProtectionStore(directory)
        val settings = store.open(scope(), key)
        settings.updateGeometry(body, emptyMap())
        assertTrue(settings.setEnabled(false))
        assertTrue(settings.effectiveRegions.isEmpty())
        val record = JsonParser.parseString(Files.readString(store.path(scope(), key))).asJsonObject
        assertEquals(setOf("version", "enabled"), record.keySet())
        assertFalse(record.get("enabled").asBoolean)
        assertTrue(store.open(scope("other"), key).enabled)
        assertTrue(store.open(LayoutEnvironment.multiplayer("example.org"), key).enabled)
        assertTrue(store.open(scope(), key.copy(menuClass = "example.OtherMenu")).enabled)
        assertTrue(store.open(scope(), key.copy(screenClass = "example.OtherScreen")).enabled)
        val reopened = store.open(scope(), key)
        assertFalse(reopened.enabled)
        assertNull(reopened.warning)
        reopened.updateGeometry(body, emptyMap())
        assertTrue(reopened.effectiveRegions.isEmpty())
        assertTrue(reopened.setEnabled(true))
        assertEquals(listOf(body), reopened.effectiveRegions)
        assertTrue(store.open(scope(), key).enabled)
    }
}
