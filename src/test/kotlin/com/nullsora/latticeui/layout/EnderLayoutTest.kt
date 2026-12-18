package com.nullsora.latticeui.layout
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.api.LayoutKind

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import com.google.gson.JsonParser
import com.google.gson.JsonObject

class EnderLayoutTest {
    @Test
    fun `restore of an ender singleton rejects a second activity even at another valid location without mutating siblings`() {
        val types = listOf(ModuleType.CARRIED_ENDER, ModuleType.CARRIED_SHULKER)
        val old = LayoutSession(availableTypes = types).also { it.resize(900, 600) }
        val ender = old.activateCarriedContainer(old.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER)!!)!!
        val presentation = old.captureCarriedContainerPresentation(ender.instanceId)!!
        old.close()
        val fresh = LayoutSession(availableTypes = types).also { it.resize(900, 600) }
        val restored = fresh.activateCarriedContainer(fresh.planCarriedContainerRestore(presentation)!!)!!
        assertEquals(ModuleTitleDisplay.ON_HOVER, restored.titleDisplay)
        val otherPosition = fresh.planCarriedContainerOpen(true)!!.position
        val before = fresh.moduleViews
        assertNull(fresh.planCarriedContainerRestore(presentation.copy(position = otherPosition)))
        assertEquals(before, fresh.moduleViews)
        assertNull(fresh.enderPosition)
        assertTrue(fresh.shulkerPositions.isEmpty())
    }

    @TempDir lateinit var directory: Path
    @Test
    fun `ender confirmation creates one editable activity even while minimized`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val placement = session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!
        assertTrue(session.moduleViews.none { it.type.isCarried })
        val active = session.activateCarriedContainer(placement)!!
        assertEquals(ModuleType.CARRIED_ENDER, active.type)
        assertEquals(ModuleSize(162, 54), active.size)
        assertEquals(63.0, active.displayBounds?.height)
        assertNull(session.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER))
        assertTrue(session.minimizeModule(active.instanceId))
        assertNull(session.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER))
        assertNull(session.enderPosition)
        session.setMode(LayoutMode.EDIT)
        assertFalse(ModuleType.CARRIED_ENDER in session.moduleTypes)
        assertTrue(session.restoreModule(active.instanceId))
        assertNull(session.addModule(ModuleType.CARRIED_ENDER))
        assertTrue(session.setTitleDisplay(active.instanceId, ModuleTitleDisplay.ON_HOVER))
        assertEquals(ModuleSize(162, 54), session.moduleViews.single { it.type.isCarried }.size)
        assertTrue(session.endCarriedContainer(active.instanceId))
        session.setMode(LayoutMode.USE)
        assertEquals(ModuleTitleDisplay.ALWAYS,
            session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!.titleDisplay)
    }
    @Test
    fun `ender remembers only its last location independently of the shulker MRU`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER))
            .also { it.resize(900, 600) }
        val shulker = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.endCarriedContainer(shulker.instanceId)
        val pool = session.shulkerPositions
        repeat(3) { index ->
            val active = session.activateCarriedContainer(session.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER)!!)!!
            val bounds = active.displayBounds!!
            session.setMode(LayoutMode.EDIT)
            session.mouseClicked(bounds.left + 1, bounds.top + 1, 0)
            session.mouseReleased(bounds.left + 1 + (index + 1) * 18, bounds.top + 1, 0)
            val moved = session.moduleViews.single()
            assertTrue(session.endCarriedContainer(active.instanceId))
            session.setMode(LayoutMode.USE)
            assertEquals(CarriedContainerPosition(moved.anchor, moved.gridOffset), session.enderPosition)
            assertEquals(pool, session.shulkerPositions)
            assertEquals(session.enderPosition, session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!.position)
        }
        session.resetToDefaultLayout()
        assertNull(session.enderPosition)
        assertTrue(session.shulkerPositions.isEmpty())
    }
    @Test
    fun `local ender location survives save but activities and preferences never cross export`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER)!!)!!
        assertTrue(store.saveIfChanged(session))
        assertFalse(Files.readString(store.path(scope, LayoutKind.BACKPACK)).contains("carried_ender"))
        session.close()
        val preference = session.enderPosition!!
        assertTrue(store.saveIfChanged(session))
        val reopened = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(preference, reopened.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!.position)
        assertEquals(preference, reopened.enderPosition)
        assertTrue(reopened.moduleViews.none { it.type.isCarried })
        val local = JsonParser.parseString(Files.readString(store.path(scope, LayoutKind.BACKPACK))).asJsonObject
        val entry = local.getAsJsonObject("carriedPositions").getAsJsonArray("carried_ender").single().asJsonObject
        assertEquals(setOf("anchor", "gridX", "gridY", "width", "height", "variant", "titleDisplay"), entry.keySet())
        assertEquals(active.titleDisplay, reopened.planCarriedContainerOpen(type = ModuleType.CARRIED_ENDER)!!.titleDisplay)
        assertNull(store.open(LayoutEnvironment.singleplayer(directory.resolve("other")), LayoutKind.BACKPACK).enderPosition)
        val export = store.exportLayout(reopened) as LayoutTransferResult.Exported
        val text = Files.readString(export.path)
        assertFalse(text.contains("carriedPositions"))
        assertFalse(text.contains("carried_ender"))
        assertNotNull(active.displayBounds)
    }

    @Test
    fun `no space and stale confirmation never create an invisible ender activity while collapse ends it`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_ENDER)).also { it.resize(900, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        session.endCarriedContainer(active.instanceId)
        val last = session.enderPosition
        session.resize(100, 100)
        assertNull(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER))
        assertEquals(last, session.enderPosition)
        session.resize(162, 72)
        val small = session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!
        assertEquals(last, session.enderPosition) // offscreen preference survives preflight
        session.resize(100, 100)
        assertNull(session.activateCarriedContainer(small))
        assertTrue(session.moduleViews.isEmpty())
        session.resize(900, 600)
        assertEquals(last, session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!.position)
        val reopened = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        session.resize(100, 100)
        assertEquals(listOf(reopened.instanceId), session.collapsedCarriedContainerIds)
        session.endCarriedContainer(reopened.instanceId)
        session.resize(900, 600)
        assertTrue(session.moduleViews.isEmpty()) // expanding does not restore authorization
    }

    @Test
    fun `successful import commits the new layout and clears both local position records`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("import-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val shulker = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.endCarriedContainer(shulker.instanceId)
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        session.endCarriedContainer(ender.instanceId)
        assertFalse(session.shulkerPositions.isEmpty())
        assertNotNull(session.enderPosition)
        assertTrue(store.saveIfChanged(session))
        val export = store.exportLayout(session) as LayoutTransferResult.Exported
        val root = JsonParser.parseString(Files.readString(export.path)).asJsonObject
        val modules = root.getAsJsonArray("modules")
        modules.remove(modules.first { it.asJsonObject.get("type").asString == "inventory_hotbar" })
        Files.writeString(export.path, root.toString())

        session.setMode(LayoutMode.EDIT)
        assertTrue(store.importLayout(session, export.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertTrue(session.shulkerPositions.isEmpty())
        assertNull(session.enderPosition)
        assertTrue(session.moduleViews.none { it.type == ModuleType.INVENTORY_HOTBAR })
        val reopened = store.open(scope, LayoutKind.BACKPACK)
        assertTrue(reopened.shulkerPositions.isEmpty())
        assertNull(reopened.enderPosition)
        assertTrue(reopened.moduleViews.none { it.type == ModuleType.INVENTORY_HOTBAR || it.type.isCarried })
    }

    @Test
    fun `failed import rolls back layout and both position records without changing the local file`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("rollback-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val shulker = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.endCarriedContainer(shulker.instanceId)
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER)!!)!!
        session.endCarriedContainer(ender.instanceId)
        assertTrue(store.saveIfChanged(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val originalFile = Files.readAllBytes(file)
        val originalViews = session.moduleViews
        val originalShulkerPositions = session.shulkerPositions
        val originalEnderPosition = session.enderPosition
        assertFalse(originalShulkerPositions.isEmpty())
        assertNotNull(originalEnderPosition)
        val export = store.exportLayout(session) as LayoutTransferResult.Exported
        val root = JsonParser.parseString(Files.readString(export.path)).asJsonObject
        val modules = root.getAsJsonArray("modules")
        modules.remove(modules.first { it.asJsonObject.get("type").asString == "inventory_hotbar" })
        Files.writeString(export.path, root.toString())
        // Force a real destination I/O failure rather than mocking the layout/store internals.
        val lock = file.resolveSibling(file.fileName.toString() + ".lock")
        Files.deleteIfExists(lock)
        Files.createDirectory(lock)

        session.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED),
            store.importLayout(session, export.path.fileName.toString()))
        assertEquals(originalViews, session.moduleViews)
        assertEquals(originalShulkerPositions, session.shulkerPositions)
        assertEquals(originalEnderPosition, session.enderPosition)
        assertArrayEquals(originalFile, Files.readAllBytes(file))
        val reopened = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(originalShulkerPositions, reopened.shulkerPositions)
        assertEquals(originalEnderPosition, reopened.enderPosition)
        assertTrue(reopened.moduleViews.any { it.type == ModuleType.INVENTORY_HOTBAR })
    }

    @Test
    fun `active ender is omitted from export and carried records cannot authorize import or local load`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("filter-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        val export = store.exportLayout(session) as LayoutTransferResult.Exported
        val root = JsonParser.parseString(Files.readString(export.path)).asJsonObject
        val modules = root.getAsJsonArray("modules")
        assertTrue(modules.none { it.asJsonObject.get("type").asString == "carried_ender" })
        assertTrue(session.moduleViews.any { it.instanceId == active.instanceId })
        listOf("carried_ender" to 999, "carried_shulker" to 998).forEach { (type, number) ->
            modules.add(JsonObject().apply {
                addProperty("type", type)
                addProperty("instanceId", "$type-$number")
                addProperty("gridX", 0)
                addProperty("gridY", 0)
                addProperty("anchor", "CENTER")
                addProperty("width", 162)
                addProperty("height", 54)
                addProperty("variant", "default")
                addProperty("titleDisplay", "always")
            })
        }
        root.addProperty("nextInstanceNumber", 1000)
        Files.writeString(export.path, root.toString())

        session.setMode(LayoutMode.EDIT)
        val result = store.importLayout(session, export.path.fileName.toString()) as LayoutTransferResult.Imported
        assertEquals(2, result.ignoredCount)
        assertEquals(setOf("carried_ender", "carried_shulker"), result.ignoredTypeIds.toSet())
        assertTrue(session.moduleViews.none { it.type.isCarried })
        assertFalse(Files.readString(store.path(scope, LayoutKind.BACKPACK)).contains("carried_ender"))
        // Even a hand-edited local file may not recreate an authorized inventory view.
        Files.writeString(store.path(scope, LayoutKind.BACKPACK), root.toString())
        assertTrue(store.open(scope, LayoutKind.BACKPACK).moduleViews.none { it.type.isCarried })
    }
}
