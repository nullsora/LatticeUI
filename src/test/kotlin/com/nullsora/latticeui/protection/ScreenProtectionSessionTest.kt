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
    fun `layout persistence and sharing retain saved positions but never reset or transfer screen protection settings`() {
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
        assertNotNull(settings.add(UiRect(-201.0, -191.0, 36.0, 63.0)))
        layout.setProtectedRegions(settings.effectiveRegions)
        assertTrue(layout.moduleViews.single().isTemporarilyCollapsed)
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
        assertEquals(UiRect(-201.0, -191.0, 36.0, 63.0), reopenedPolicy.regions.single { it.source == ScreenProtectionSource.MANUAL }.relativeBounds)
        val reopenedLayout = EditingTestModule.store(directory.resolve("layouts")).open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        reopenedLayout.setProtectedRegions(reopenedPolicy.effectiveRegions)
        assertEquals(savedBounds, reopenedLayout.moduleViews.single().displayBounds)

        val recipientWorld = scope("recipient")
        val recipientPolicy = protections.open(recipientWorld, key).also { it.updateGeometry(body, emptyMap()) }
        assertTrue(recipientPolicy.remove("body"))
        val recipientBytes = Files.readAllBytes(protections.path(recipientWorld, key))
        val recipient = layouts.open(recipientWorld, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        assertEquals(LayoutTransferResult.Imported(1, 0, emptyList<String>()), layouts.importLayout(recipient, exported.path.fileName.toString()))
        assertEquals(savedBounds, recipient.moduleViews.single().displayBounds)
        assertTrue(recipientBytes.contentEquals(Files.readAllBytes(protections.path(recipientWorld, key))))
        assertTrue(protections.open(recipientWorld, key).also { it.updateGeometry(body, emptyMap()) }.regions.single().deleted)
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
        assertNull(unbound.add(UiRect(0.0, 0.0, 10.0, 10.0)))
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
        Files.writeString(userFile, """{"version":1,"enabled":false,"regions":[]}""")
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
    fun `invalid edits and geometry are rejected before changing saved protection and bounded capacity is explicit`() {
        val store = ScreenProtectionStore(directory.resolve("protection"))
        val settings = store.open(scope(), key)
        settings.updateGeometry(body, emptyMap())
        val id = requireNotNull(settings.add(UiRect(-291.0, -191.0, 36.0, 63.0)))
        val original = Files.readAllBytes(store.path(scope(), key))
        for (invalid in listOf(UiRect(Double.NaN, 0.0, 1.0, 1.0), UiRect(0.0, 0.0, 0.0, 1.0),
            UiRect(-1_000_001.0, 0.0, 1.0, 1.0), UiRect(0.0, 0.0, 4097.0, 1.0))) {
            assertNull(settings.add(invalid))
            assertFalse(settings.update(id, invalid))
            assertEquals(ScreenProtectionWarning.INVALID_EDIT, settings.warning)
            assertTrue(settings.writable)
            assertThrows(IllegalArgumentException::class.java) { settings.updateGeometry(invalid, emptyMap()) }
            assertThrows(IllegalArgumentException::class.java) { settings.updateGeometry(body, mapOf("recipe_book" to invalid)) }
            assertEquals(listOf(body, UiRect(9.0, 9.0, 36.0, 63.0)), settings.effectiveRegions)
            assertTrue(original.contentEquals(Files.readAllBytes(store.path(scope(), key))))
        }
        assertThrows(IllegalArgumentException::class.java) { settings.updateGeometry(body, mapOf("manual:collision" to body)) }
        for (index in 1..127) assertNotNull(settings.add(UiRect(index.toDouble(), 0.0, 1.0, 1.0)))
        val atCapacity = Files.readAllBytes(store.path(scope(), key))
        assertNull(settings.add(UiRect(0.0, 0.0, 1.0, 1.0)))
        assertEquals(ScreenProtectionWarning.INVALID_EDIT, settings.warning)
        assertTrue(atCapacity.contentEquals(Files.readAllBytes(store.path(scope(), key))))
        val reopened = store.open(scope(), key).also { it.updateGeometry(body, emptyMap()) }
        assertEquals(128, reopened.regions.count { it.source == ScreenProtectionSource.MANUAL })
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        layout.setProtectedRegions(reopened.effectiveRegions)
        assertTrue(layout.moduleViews.single().isTemporarilyCollapsed)
        assertTrue(settings.remove(id))
        assertNotNull(settings.add(UiRect(0.0, 0.0, 1.0, 1.0)))
        assertNull(settings.warning)
    }

    @Test
    fun `external edits and unsafe files or locks reject actions without changing live settings or user files`() {
        val store = ScreenProtectionStore(directory.resolve("protection"))
        val settings = store.open(scope(), key)
        settings.updateGeometry(body, emptyMap())
        val id = requireNotNull(settings.add(UiRect(-291.0, -191.0, 36.0, 63.0)))
        val file = store.path(scope(), key)
        val saved = Files.readAllBytes(file)
        val external = """{"version":1,"enabled":false,"regions":[]}""".toByteArray()
        Files.write(file, external)
        assertFalse(settings.setEnabled(false))
        assertEquals(ScreenProtectionWarning.EXTERNAL_CHANGE, settings.warning)
        assertFalse(settings.writable)
        assertTrue(settings.enabled)
        assertTrue(settings.regions.any { it.id == id })
        assertTrue(external.contentEquals(Files.readAllBytes(file)))
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        layout.setProtectedRegions(settings.effectiveRegions)
        assertTrue(layout.moduleViews.single().isTemporarilyCollapsed)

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
        val valid = """{"version":1,"enabled":true,"regions":[]}"""
        val manual = """{"id":"manual:test","source":"MANUAL","bounds":{"left":-1,"top":2,"width":3,"height":4}}"""
        val invalid = listOf(
            valid.replace("\"version\":1", "\"version\":2"),
            valid.replace("true", "\"true\""),
            valid.replace("[]", "[$manual,$manual]"),
            valid.replace("[]", "[${manual.replace("\"width\":3", "\"width\":0")}]"),
            valid.replace("[]", "[${manual.replace("\"left\":-1", "\"left\":1000001")}]"),
            valid.replace("[]", "[${manual.replace("\"height\":4", "\"height\":4097")}]"),
            valid.replace("[]", "[${manual.replace("\"top\":2", "\"top\":1e999")}]"),
            valid.replace("[]", "[${manual.replace("\"top\":2", "\"top\":\"2\"")}]"),
            valid.replace("[]", (0..128).joinToString(",", "[", "]") { manual.replace("manual:test", "manual:$it") }),
            valid.replace("\"enabled\":true", "\"enabled\":true,\"enabled\":false"),
            valid.replace("\"enabled\":true", "\"enabled\":true,\"inventory\":[]"),
            valid.replace("[]", "[".repeat(100) + "]".repeat(100)),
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
            assertNull(settings.add(UiRect(0.0, 0.0, 10.0, 10.0)))
            assertFalse(settings.restoreDefaults())
            assertTrue(original.contentEquals(Files.readAllBytes(file)))
        }
    }

    @Test
    fun `automatic regions can be overridden or deleted and defaults follow geometry without ghost recipe protection`() {
        val store = ScreenProtectionStore(directory.resolve("protection"))
        val settings = store.open(scope(), key)
        val recipe = UiRect(9.0, 9.0, 150.0, 166.0)
        settings.updateGeometry(body, mapOf("recipe_book" to recipe))
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        layout.setProtectedRegions(settings.effectiveRegions)
        assertTrue(layout.moduleViews.single().isTemporarilyCollapsed)
        assertTrue(settings.update("recipe_book", UiRect(-250.0, -150.0, 20.0, 20.0)))
        assertTrue(settings.remove("body"))
        val bytes = Files.readAllBytes(store.path(scope(), key))
        val reopened = store.open(scope(), key)
        reopened.updateGeometry(body, mapOf("recipe_book" to recipe))
        assertTrue(reopened.regions.single { it.id == "body" }.deleted)
        assertTrue(reopened.regions.single { it.id == "recipe_book" }.modified)
        assertEquals(listOf(UiRect(50.0, 50.0, 20.0, 20.0)), reopened.effectiveRegions)
        layout.setProtectedRegions(reopened.effectiveRegions)
        assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)
        reopened.updateGeometry(body.translated(100.0, 50.0), emptyMap())
        assertTrue(reopened.effectiveRegions.isEmpty(), "closed recipe book does not leave its override active")
        assertFalse(reopened.regions.single { it.id == "recipe_book" }.active)
        reopened.updateGeometry(body.translated(100.0, 50.0), mapOf("recipe_book" to recipe))
        assertEquals(listOf(UiRect(150.0, 100.0, 20.0, 20.0)), reopened.effectiveRegions)
        assertTrue(bytes.contentEquals(Files.readAllBytes(store.path(scope(), key))), "geometry must never save")
        assertTrue(reopened.remove("recipe_book"))
        assertTrue(store.open(scope(), key).also { it.updateGeometry(body, mapOf("recipe_book" to recipe)) }
            .effectiveRegions.isEmpty())
        val manual = requireNotNull(reopened.add(UiRect(-100.0, 0.0, 20.0, 20.0)))
        assertTrue(reopened.update(manual, UiRect(-101.0, -2.0, 22.0, 21.0)))
        assertTrue(reopened.remove(manual))
        assertTrue(reopened.restoreDefaults())
        val defaults = store.open(scope(), key)
        defaults.updateGeometry(body, mapOf("recipe_book" to recipe))
        assertEquals(listOf(recipe, body), defaults.effectiveRegions)
        val savedDefaults = Files.readAllBytes(store.path(scope(), key))
        defaults.updateGeometry(body.translated(5.0, 7.0), mapOf("recipe_book" to recipe.translated(5.0, 7.0)))
        assertEquals(listOf(recipe.translated(5.0, 7.0), body.translated(5.0, 7.0)), defaults.effectiveRegions)
        assertTrue(savedDefaults.contentEquals(Files.readAllBytes(store.path(scope(), key))))
    }

    @Test
    fun `manual relative protection and disabled setting save immediately and reopen only for the same scope and class pair`() {
        val store = ScreenProtectionStore(directory.resolve("protection"))
        val settings = store.open(scope(), key)
        settings.updateGeometry(body, emptyMap())
        assertTrue(settings.enabled)
        assertTrue(settings.writable)
        assertNull(settings.warning)
        assertFalse(Files.exists(store.path(scope(), key)), "runtime defaults do not create files")
        val id = requireNotNull(settings.add(UiRect(-291.0, -191.0, 36.0, 63.0)))
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        layout.setProtectedRegions(settings.effectiveRegions)
        assertTrue(layout.moduleViews.single().isTemporarilyCollapsed)
        assertEquals(GridOffset(1, 1), layout.moduleViews.single().gridOffset)
        assertEquals(0L, layout.layoutRevision)
        val reloaded = ScreenProtectionStore(directory.resolve("protection")).open(scope(), key)
        reloaded.updateGeometry(body.translated(100.0, 50.0), emptyMap())
        val manual = reloaded.regions.single { it.id == id }
        assertEquals(ScreenProtectionSource.MANUAL, manual.source)
        assertEquals(UiRect(-291.0, -191.0, 36.0, 63.0), manual.relativeBounds)
        assertEquals(UiRect(109.0, 59.0, 36.0, 63.0), manual.bounds)
        layout.setProtectedRegions(reloaded.effectiveRegions)
        assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)
        assertTrue(reloaded.setEnabled(false))
        val disabled = store.open(scope(), key)
        disabled.updateGeometry(body, emptyMap())
        assertFalse(disabled.enabled)
        assertTrue(disabled.effectiveRegions.isEmpty())
        assertEquals(2, disabled.regions.size, "disable retains both automatic and manual settings")
        assertTrue(store.open(scope("other"), key).enabled)
        assertTrue(store.open(scope(), key.copy(menuClass = "example.OtherMenu")).enabled)
        assertTrue(store.open(scope(), key.copy(screenClass = "example.OtherScreen")).enabled)
        assertTrue(disabled.setEnabled(true))
        assertTrue(layout.moduleViews.none { it.type.isCarried }, "settings cannot restore inventory access")
    }
}
