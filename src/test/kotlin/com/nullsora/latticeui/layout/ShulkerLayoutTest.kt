package com.nullsora.latticeui.layout
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.layout.LayoutWarning
import com.nullsora.latticeui.shared.catalog.ModuleSlotOffset
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.api.LayoutKind

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ShulkerLayoutTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `minimized groups reuse the only slot and reauthorize in taskbar order without free space`() {
        val type = ModuleType.CARRIED_SHULKER
        for (kind in LayoutKind.entries) {
            val layout = LayoutSession(kind, listOf(type)).also { it.resize(162, 72) }
            val first = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val display = requireNotNull(layout.captureCarriedContainerPresentation(first.instanceId))
            assertTrue(layout.minimizeModule(first.instanceId))
            assertEquals(display, layout.captureCarriedContainerPresentation(first.instanceId))
            assertFalse(layout.isCarriedExpanded(first.instanceId))
            assertTrue(layout.shulkerPositions.isEmpty())
            val second = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            assertEquals(first.displayBounds, second.displayBounds)
            assertTrue(layout.restoreModule(first.instanceId))
            assertEquals(second, layout.visibleModuleView(second.instanceId))
            assertEquals(first.displayBounds, layout.visibleModuleView(first.instanceId)?.displayBounds)
            assertTrue(layout.minimizeModule(second.instanceId))
            assertEquals(first, layout.visibleModuleViews.single())
            assertTrue(layout.shulkerPositions.isEmpty())

            val fresh = LayoutSession(kind, listOf(type))
            fresh.reserveMinimizedOrder(8)
            val later = requireNotNull(fresh.activateMinimizedCarriedContainer(display, 8))
            val earlier = requireNotNull(fresh.activateMinimizedCarriedContainer(display, 3))
            assertNull(fresh.activateMinimizedCarriedContainer(display, 3))
            assertEquals(listOf(earlier, later), fresh.minimizedModuleViews)
            assertTrue(fresh.collapsedCarriedContainerIds.isEmpty())
            assertFalse(fresh.restoreModule(earlier.instanceId))
            fresh.resize(162, 72)
            assertTrue(fresh.restoreModule(earlier.instanceId))
            assertTrue(fresh.minimizeModule(earlier.instanceId))
            assertEquals(listOf(8L, 9L), fresh.minimizedModuleViews.map { it.minimizedOrder })
            assertTrue(fresh.endCarriedContainer(later.instanceId))
            assertEquals(listOf(display.position), fresh.shulkerPositions)
            assertEquals(earlier.instanceId, fresh.minimizedModuleViews.single().instanceId)
        }
    }

    @Test
    fun `one receipt style restore of thirty six presentations keeps original order positions and title variants`() = LayoutKind.entries.forEach { kind ->
        val types = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)
        val old = LayoutSession(kind, types).also { it.resize(1800, 1200) }
        val presentations = (0 until 36).map { index ->
            val type = if (index == 35) ModuleType.CARRIED_ENDER else ModuleType.CARRIED_SHULKER
            val view = old.activateCarriedContainer(old.planCarriedContainerOpen(index % 2 == 0, type)!!)!!
            old.captureCarriedContainerPresentation(view.instanceId)!!
        }
        old.close()
        val fresh = LayoutSession(kind, types).also { it.resize(1800, 1200) }
        presentations.forEach { presentation ->
            assertNotNull(fresh.activateCarriedContainer(fresh.planCarriedContainerRestore(presentation)!!))
        }
        assertEquals(presentations, fresh.visibleModuleViews.map { fresh.captureCarriedContainerPresentation(it.instanceId) })
        assertTrue(fresh.collapsedCarriedContainerIds.isEmpty())
    }

    @Test
    fun `mixed batch restores overlapping and offscreen memories without disturbing peers`() = LayoutKind.entries.forEach { kind ->
        val types = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)
        val old = LayoutSession(kind, types).also { it.resize(1800, 1200) }
        val presentations = (0 until 36).map { index ->
            val type = if (index == 35) ModuleType.CARRIED_ENDER else ModuleType.CARRIED_SHULKER
            val view = old.activateCarriedContainer(old.planCarriedContainerOpen(index % 2 == 0, type)!!)!!
            old.captureCarriedContainerPresentation(view.instanceId)!!
        }.toMutableList()
        old.close()
        presentations[1] = presentations[1].copy(position = presentations[0].position)
        presentations[2] = presentations[2].copy(position = CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(9999, 9999)))
        val fresh = LayoutSession(kind, types).also { it.resize(1800, 1200) }
        presentations.forEach { presentation ->
            val placement = requireNotNull(fresh.planCarriedContainerRestore(presentation))
            val activated = requireNotNull(fresh.activateCarriedContainer(placement))
            assertTrue(LayoutGeometry.isFullyInViewport(activated.displayBounds!!, 1800, 1200))
            assertEquals(presentation.position, fresh.captureCarriedContainerPresentation(activated.instanceId)?.position)
        }
        assertEquals(36, fresh.visibleModuleViews.size)
        assertEquals(presentations, fresh.visibleModuleViews.map { fresh.captureCarriedContainerPresentation(it.instanceId) })
        assertTrue(fresh.collapsedCarriedContainerIds.isEmpty())
        assertTrue(fresh.shulkerPositions.isEmpty())
        assertNull(fresh.enderPosition)
    }

    @Test
    fun `restoration into a new session retains each modules committed position and title instead of swapping MRU preferences`() {
        val old = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(900, 600) }
        val first = old.activateCarriedContainer(old.planCarriedContainerOpen(true)!!)!!
        val second = old.activateCarriedContainer(old.planCarriedContainerOpen(true)!!)!!
        old.setMode(LayoutMode.EDIT)
        val originalBounds = first.displayBounds!!
        assertTrue(old.mouseClicked(originalBounds.left + 1, originalBounds.top + 1, 0))
        assertTrue(old.mouseReleased(10.0, 19.0, 0))
        assertTrue(old.setAnchor(first.instanceId, LayoutAnchor.TOP_LEFT))
        assertTrue(old.setTitleDisplay(first.instanceId, ModuleTitleDisplay.ON_HOVER))
        val moved = old.moduleViews.single { it.instanceId == first.instanceId }
        val from = moved.displayBounds!!
        assertTrue(old.mouseClicked(from.left + 1, from.top + 1, 0))
        assertTrue(old.mouseDragged(181.0, 181.0, 0))
        // Capture committed placement, never the in-progress drag preview.
        val firstPresentation = old.captureCarriedContainerPresentation(first.instanceId)!!
        val secondPresentation = old.captureCarriedContainerPresentation(second.instanceId)!!
        assertEquals(CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(1, 3)), firstPresentation.position)
        assertEquals(ModuleTitleDisplay.ON_HOVER, firstPresentation.titleDisplay)
        old.close()
        val fresh = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(900, 600) }
        val restoredFirst = fresh.activateCarriedContainer(fresh.planCarriedContainerRestore(firstPresentation)!!)!!
        val restoredSecond = fresh.activateCarriedContainer(fresh.planCarriedContainerRestore(secondPresentation)!!)!!
        assertEquals(firstPresentation.position, CarriedContainerPosition(restoredFirst.anchor, restoredFirst.gridOffset))
        assertEquals(ModuleTitleDisplay.ON_HOVER, restoredFirst.titleDisplay)
        assertEquals(secondPresentation.position, CarriedContainerPosition(restoredSecond.anchor, restoredSecond.gridOffset))
        assertEquals(ModuleTitleDisplay.ALWAYS, restoredSecond.titleDisplay)
        assertTrue(fresh.shulkerPositions.isEmpty())
    }

    @Test
    fun `restore accepts collisions and temporary moves but rejects oversize windows and old session owners`() {
        val types = listOf(ModuleType.CARRIED_SHULKER)
        val old = LayoutSession(availableTypes = types).also { it.resize(900, 600) }
        val oldPlacement = old.planCarriedContainerOpen(true)!!
        val activity = old.activateCarriedContainer(oldPlacement)!!
        val presentation = old.captureCarriedContainerPresentation(activity.instanceId)!!
        old.close()
        val fresh = LayoutSession(availableTypes = types).also { it.resize(900, 600) }
        assertNull(fresh.activateCarriedContainer(oldPlacement), "ownership never crosses sessions")
        val planned = fresh.planCarriedContainerRestore(presentation)!!
        val blocker = fresh.activateCarriedContainer(fresh.planCarriedContainerOpen(false)!!)!!
        assertEquals(presentation.position, fresh.planCarriedContainerRestore(presentation)?.position)
        val overlapping = requireNotNull(fresh.activateCarriedContainer(planned))
        assertEquals(activity.displayBounds, overlapping.displayBounds)
        assertEquals(blocker.displayBounds, fresh.visibleModuleView(blocker.instanceId)?.displayBounds)
        assertTrue(fresh.shulkerPositions.isEmpty())
        fresh.endCarriedContainer(blocker.instanceId, false)
        fresh.endCarriedContainer(overlapping.instanceId, false)
        fresh.resize(162, 63)
        val temporary = fresh.activateCarriedContainer(fresh.planCarriedContainerRestore(presentation)!!)!!
        assertEquals(UiRect(0.0, 0.0, 162.0, 63.0), temporary.displayBounds)
        assertEquals(presentation.position, fresh.captureCarriedContainerPresentation(temporary.instanceId)?.position)
        fresh.resize(900, 600)
        assertEquals(activity.displayBounds, fresh.visibleModuleView(temporary.instanceId)?.displayBounds)
        fresh.resize(162, 62)
        assertNull(fresh.planCarriedContainerRestore(presentation))
        assertTrue(fresh.visibleModuleViews.isEmpty())
        assertTrue(fresh.shulkerPositions.isEmpty())
        val large = LayoutSession(availableTypes = types).also { it.resize(900, 600) }
        val expanded = large.activateCarriedContainer(large.planCarriedContainerRestore(presentation)!!)!!
        large.resize(100, 100)
        assertNull(large.captureCarriedContainerPresentation(expanded.instanceId), "collapsed modules carry no restore intention")
    }

    @Test
    fun `restore presentation is transient across save export and import and cannot activate in an editing or unrelated layout`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("restore-world"))
        val old = store.open(scope, LayoutKind.BACKPACK).also { it.resize(900, 600) }
        val activity = old.activateCarriedContainer(old.planCarriedContainerOpen(false)!!)!!
        val presentation = old.captureCarriedContainerPresentation(activity.instanceId)!!
        old.close()
        assertTrue(store.saveIfChanged(old))
        val local = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(store.path(scope, LayoutKind.BACKPACK))).asJsonObject
        val entry = local.getAsJsonObject("carriedPositions").getAsJsonArray("carried_shulker").single().asJsonObject
        assertEquals(ModuleTitleDisplay.ON_HOVER.id, entry.get("titleDisplay").asString)
        val fresh = store.open(scope, LayoutKind.BACKPACK).also { it.resize(900, 600) }
        assertTrue(fresh.moduleViews.none { it.type.isCarried })
        val restored = fresh.activateCarriedContainer(fresh.planCarriedContainerRestore(presentation)!!)!!
        assertEquals(ModuleTitleDisplay.ON_HOVER, restored.titleDisplay)
        val exported = store.exportLayout(fresh) as LayoutTransferResult.Exported
        val transferText = java.nio.file.Files.readString(exported.path)
        assertFalse(transferText.contains("carried_shulker"))
        assertFalse(transferText.contains("carriedPositions"))
        assertFalse(transferText.contains("restore", ignoreCase = true))
        fresh.endCarriedContainer(restored.instanceId)
        fresh.setMode(LayoutMode.EDIT)
        assertTrue(store.importLayout(fresh, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        val before = fresh.moduleViews
        assertNull(fresh.planCarriedContainerRestore(presentation), "import does not bypass use-mode activation")
        assertEquals(before, fresh.moduleViews)
        assertTrue(fresh.shulkerPositions.isEmpty())
        assertTrue(store.open(scope, LayoutKind.BACKPACK).moduleViews.none { it.type.isCarried })
        val unavailable = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_MAIN)).also { it.resize(900, 600) }
        assertNull(unavailable.planCarriedContainerRestore(presentation))
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(900, 600) }
        assertNotNull(overlay.planCarriedContainerRestore(presentation))
        assertNull(fresh.planCarriedContainerRestore(presentation.copy(variantId = "unknown")))
    }

    @Test
    fun `public layout restores saved displays over native UI but rejects stale sessions and editing`() {
        val types = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)
        val old = LayoutSession(LayoutKind.SHARED_OVERLAY, types).also { it.resize(900, 600) }
        val placement = old.planCarriedContainerOpen(false)!!
        val box = old.activateCarriedContainer(placement)!!
        val saved = old.captureCarriedContainerPresentation(box.instanceId)!!
        old.close()
        val fresh = LayoutSession(LayoutKind.SHARED_OVERLAY, types).also { it.resize(900, 600) }
        assertNull(fresh.activateCarriedContainer(placement))
        val restored = fresh.activateCarriedContainer(fresh.planCarriedContainerRestore(saved)!!)!!
        assertEquals(saved, fresh.captureCarriedContainerPresentation(restored.instanceId))
        fresh.endCarriedContainer(restored.instanceId, false)
        fresh.setProtectedRegions(listOf(restored.displayBounds!!))
        assertEquals(saved.position, fresh.planCarriedContainerRestore(saved)?.position)
        fresh.setProtectedRegions(emptyList())
        fresh.setMode(LayoutMode.EDIT)
        assertNull(fresh.planCarriedContainerRestore(saved))
        assertTrue(fresh.moduleViews.isEmpty())
    }

    @Test
    fun `shulker content has twenty seven cells independent of its optional title and cannot be added manually`() {
        val type = ModuleType.CARRIED_SHULKER
        assertFalse(type.singleton)
        val variant = type.variants.single()
        assertEquals("default", variant.stableId)
        assertEquals(ModuleSize(162, 54), variant.size)
        assertEquals(27, variant.slotOffsets.size)
        assertEquals(ModuleSlotOffset(0, 0), variant.slotOffsets.first())
        assertEquals(ModuleSlotOffset(144, 36), variant.slotOffsets.last())
        val session = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        assertFalse(type in session.moduleTypes)
        assertFalse(session.canAdd(type))
        assertNull(session.addModule(type))
    }

    @Test
    fun `use mode preflights but only explicit confirmation creates an editable active module`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val placement = session.planCarriedContainerOpen(showTitle = true)!!
        assertTrue(session.moduleViews.none { it.type == ModuleType.CARRIED_SHULKER })
        val active = session.activateCarriedContainer(placement)!!
        assertEquals(ModuleTitleDisplay.ALWAYS, active.titleDisplay)
        assertEquals(ModuleSize(162, 54), active.size)
        assertEquals(63.0, active.displayBounds?.height)
        assertNotNull(active.displayBounds)
        assertTrue(session.minimizeModule(active.instanceId))
        session.setMode(LayoutMode.EDIT)
        assertFalse(session.minimizeModule(active.instanceId))
        assertTrue(session.restoreModule(active.instanceId))
        assertTrue(session.setTitleDisplay(active.instanceId, ModuleTitleDisplay.ON_HOVER))
        assertEquals(ModuleSize(162, 54), session.moduleViews.single { it.instanceId == active.instanceId }.size)
        assertTrue(session.endCarriedContainer(active.instanceId, rememberPosition = true))
        assertTrue(session.moduleViews.none { it.type == ModuleType.CARRIED_SHULKER })
        session.setMode(LayoutMode.USE)
        assertEquals(ModuleTitleDisplay.ON_HOVER, session.activateCarriedContainer(session.planCarriedContainerOpen(showTitle = false)!!)!!.titleDisplay)
    }

    @Test
    fun `the same footprint can host multiple groups but a stale confirmation cannot create an oversize window`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER))
        session.resize(162, 72)
        val first = session.planCarriedContainerOpen(true)!!
        assertEquals(GridOffset(-9, -4), first.position.gridOffset)
        assertNotNull(session.activateCarriedContainer(first))
        val next = requireNotNull(session.planCarriedContainerOpen(true))
        assertNotNull(session.activateCarriedContainer(next))
        assertEquals(2, session.visibleModuleViews.size)
        session.resize(163, 64)
        assertEquals(UiRect(0.5, 0.5, 162.0, 63.0), session.visibleModuleViews.first().committedBounds)
        assertEquals(GridOffset(-9, -3), session.planCarriedContainerOpen(true)?.position?.gridOffset)
        session.resize(162, 62)
        assertNull(session.planCarriedContainerOpen(true))
        assertNull(session.activateCarriedContainer(first))
        assertEquals(2, session.moduleViews.size)
    }

    @Test
    fun `recent close presentation takes precedence over the position pool and does not publish on preflight`() {
        val type = ModuleType.CARRIED_SHULKER
        val session = LayoutSession(availableTypes = listOf(type)).also { it.resize(900, 600) }
        val pool = CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(1, 1))
        val preferred = ModulePresentation(type, CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-1, -1)),
            type.defaultSize, type.defaultVariantId, ModuleTitleDisplay.ON_HOVER)
        session.loadPositionPools(mapOf(type.stableId to listOf(preferred.copy(position = pool).preference())))
        val exact = requireNotNull(session.planCarriedContainerOpen(type = type, preferred = preferred))
        assertEquals(preferred.position, exact.position)
        assertEquals(preferred.titleDisplay, exact.titleDisplay)
        assertEquals(listOf(pool), session.shulkerPositions)
        assertTrue(session.moduleViews.isEmpty())
        val active = requireNotNull(session.activateCarriedContainer(exact))
        assertEquals(preferred, session.captureModulePresentation(active.instanceId))
        val next = requireNotNull(session.planCarriedContainerOpen(type = type, preferred = preferred))
        assertEquals(preferred.position, next.position)
        assertEquals(preferred.position.anchor, next.position.anchor)
        assertEquals(preferred.titleDisplay, next.titleDisplay)
        assertEquals(active, session.visibleModuleViews.single())

        val kind = LayoutKind.BACKPACK
        val defaults = ModuleDefaults(mapOf((type.definition.id to kind) to
            ModuleDefaults.author(type, kind).copy(titleDisplay = ModuleTitleDisplay.ON_HOVER)))
        val tight = LayoutSession(kind, listOf(type), defaults = defaults).also { it.resize(162, 54) }
        val fallback = requireNotNull(tight.planCarriedContainerOpen(
            preferred = preferred.copy(titleDisplay = ModuleTitleDisplay.ALWAYS),
        ))
        assertEquals(ModuleTitleDisplay.ON_HOVER, fallback.titleDisplay, "ordinary opening rules still work if the saved title does not fit")
    }

    @Test
    fun `successful recent close placement consumes only the matching position when Ready commits`() {
        val type = ModuleType.CARRIED_SHULKER
        val session = LayoutSession(availableTypes = listOf(type)).also { it.resize(900, 600) }
        val blocker = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val occupied = session.captureModulePresentation(blocker.instanceId)!!
        val preferred = occupied.copy(position = CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(1, 1)))
        val free = occupied.copy(position = CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-1, -1)))
        val history = listOf(occupied, preferred, free)
        session.loadPositionPools(mapOf(type.stableId to history.map { it.preference() }))
        val plan = session.planCarriedContainerOpen(type = type, preferred = preferred)!!
        assertEquals(preferred.position, plan.position)
        lateinit var commit: () -> Unit
        assertNotNull(session.activateCarriedContainer(plan) { commit = it })
        assertEquals(history.map { it.position }, session.shulkerPositions)
        commit()
        assertEquals(listOf(occupied.position, free.position), session.shulkerPositions)
    }

    @Test
    fun `sixteen position preferences survive in MRU order and the seventeenth evicts only the oldest`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(1800, 1200) }
        val active = (0 until 17).map { session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!! }
        active.forEachIndexed { index, view ->
            assertTrue(session.endCarriedContainer(view.instanceId))
            assertEquals(minOf(index + 1, 16), session.shulkerPositions.size, "closing position ${index + 1} must retain up to sixteen preferences")
        }
        assertEquals(active.drop(1).reversed().map { CarriedContainerPosition(it.anchor, it.gridOffset) }, session.shulkerPositions)
        val reused = session.planCarriedContainerOpen(false)!!
        assertEquals(CarriedContainerPosition(active.last().anchor, active.last().gridOffset), reused.position)
        assertEquals(ModuleTitleDisplay.ON_HOVER, session.activateCarriedContainer(reused)!!.titleDisplay)
        assertEquals(15, session.shulkerPositions.size)
        assertTrue(session.endCarriedContainer(session.moduleViews.single().instanceId, rememberPosition = false))
        assertEquals(15, session.shulkerPositions.size)
    }

    @Test
    fun sixteenLocalPreferencesSaveAndReopenWithoutTruncationActivitiesOrTransferData() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("sixteen-positions-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(1800, 1200) }
        val active = (0 until 16).map { session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!! }
        val expected = active.reversed().map { CarriedContainerPosition(it.anchor, it.gridOffset) }
        active.forEach { assertTrue(session.endCarriedContainer(it.instanceId)) }
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER)!!)!!
        assertTrue(session.endCarriedContainer(ender.instanceId))
        val enderPosition = CarriedContainerPosition(ender.anchor, ender.gridOffset)
        assertEquals(expected, session.shulkerPositions)
        assertEquals(enderPosition, session.enderPosition)
        assertTrue(store.saveIfChanged(session), "a writer must accept all sixteen local geometry preferences")
        val file = store.path(scope, LayoutKind.BACKPACK)
        val root = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).asJsonObject
        val pool = root.getAsJsonObject("carriedPositions").getAsJsonArray("carried_shulker")
        assertEquals(16, pool.size())
        for (position in pool) {
            assertEquals(setOf("anchor", "gridX", "gridY", "width", "height", "variant", "titleDisplay"), position.asJsonObject.keySet())
        }
        assertFalse(root.getAsJsonArray("modules").toString().contains("carried_shulker"))
        val reopened = store.open(scope, LayoutKind.BACKPACK).also { it.resize(1800, 1200) }
        assertNull(store.warning(reopened))
        assertEquals(expected, reopened.shulkerPositions, "load must not truncate valid entries nine through sixteen")
        assertEquals(enderPosition, reopened.enderPosition)
        assertTrue(reopened.moduleViews.none { it.type.isCarried })
        assertEquals(expected.first(), reopened.planCarriedContainerOpen(false)!!.position)
        assertTrue(reopened.moduleViews.none { it.type.isCarried }, "a local placement preference grants no active access")
        val exported = store.exportLayout(reopened) as LayoutTransferResult.Exported
        val transfer = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(exported.path)).asJsonObject
        assertFalse(transfer.has("carriedPositions"))
        assertFalse(java.nio.file.Files.readString(exported.path).contains("carried_shulker"))
        reopened.setMode(LayoutMode.EDIT)
        assertTrue(store.importLayout(reopened, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertTrue(reopened.shulkerPositions.isEmpty())
        assertNull(reopened.enderPosition)
        val imported = store.open(scope, LayoutKind.BACKPACK)
        assertTrue(imported.shulkerPositions.isEmpty())
        assertNull(imported.enderPosition)
        assertTrue(imported.moduleViews.none { it.type.isCarried })
        session.resetToDefaultLayout()
        assertTrue(session.shulkerPositions.isEmpty())
        assertNull(session.enderPosition)
    }

    @Test
    fun seventeenthPersistedPreferenceIsRejectedAndTheValidSixteenBackupIsPreserved() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("oversized-position-history-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(1800, 1200) }
        val active = (0 until 16).map { session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!! }
        active.forEach { assertTrue(session.endCarriedContainer(it.instanceId)) }
        val expected = active.reversed().map { CarriedContainerPosition(it.anchor, it.gridOffset) }
        assertTrue(store.saveIfChanged(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val validBytes = java.nio.file.Files.readAllBytes(file)
        val backup = file.resolveSibling("${file.fileName}.bak")
        java.nio.file.Files.write(backup, validBytes)
        val invalid = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).asJsonObject
        val pool = invalid.getAsJsonObject("carriedPositions").getAsJsonArray("carried_shulker")
        pool.add(pool[0].asJsonObject.deepCopy().apply {
            addProperty("anchor", "CENTER")
            addProperty("gridX", 777)
            addProperty("gridY", 888)
        })
        val invalidBytes = invalid.toString().toByteArray(Charsets.UTF_8)
        java.nio.file.Files.write(file, invalidBytes)
        val recovered = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.RECOVERED_BACKUP, store.warning(recovered), "seventeen local entries must fail validation, not silently truncate")
        assertEquals(expected, recovered.shulkerPositions)
        assertTrue(recovered.moduleViews.none { it.type.isCarried })
        assertFalse(store.saveIfChanged(recovered))
        assertArrayEquals(invalidBytes, java.nio.file.Files.readAllBytes(file), "opening a rejected file never overwrites its evidence")
        assertArrayEquals(validBytes, java.nio.file.Files.readAllBytes(backup), "valid prior layout and sixteen preferences remain intact")
    }

    @Test
    fun `an offscreen candidate survives and an occupied candidate can be reused exactly`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(900, 600) }
        val old = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val other = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.endCarriedContainer(old.instanceId)
        session.endCarriedContainer(other.instanceId)
        val oldPosition = CarriedContainerPosition(old.anchor, old.gridOffset)
        val otherPosition = CarriedContainerPosition(other.anchor, other.gridOffset)
        session.resize(162, 72)
        val small = session.planCarriedContainerOpen(true)!!
        assertEquals(listOf(otherPosition, oldPosition), session.shulkerPositions)
        assertNotEquals(otherPosition, small.position)
        session.resize(900, 600)
        assertEquals(otherPosition, session.planCarriedContainerOpen(true)!!.position)
        val occupied = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        assertEquals(otherPosition, CarriedContainerPosition(occupied.anchor, occupied.gridOffset))
        // An edit can cover an idle preference without invalidating it.
        session.setMode(LayoutMode.EDIT)
        val oldBounds = LayoutGeometry.bounds(900, 600, oldPosition.gridOffset, occupied.size.withTitle(occupied.titleDisplay), oldPosition.anchor)
        val from = occupied.displayBounds!!
        assertTrue(session.mouseClicked(from.left + 1, from.top + 1, 0))
        assertTrue(session.mouseReleased(oldBounds.left + 1, oldBounds.top + 1, 0))
        session.setMode(LayoutMode.USE)
        val next = requireNotNull(session.planCarriedContainerOpen(true))
        assertEquals(oldPosition, next.position)
        assertEquals(listOf(oldPosition), session.shulkerPositions, "preflight does not publish a history change")
        assertNotNull(session.activateCarriedContainer(next))
        assertTrue(session.shulkerPositions.isEmpty())
    }

    @Test
    fun `position preferences are local per scope and absent from layout exports`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world-a"))
        val otherScope = LayoutEnvironment.singleplayer(directory.resolve("world-b"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        assertTrue(session.endCarriedContainer(active.instanceId))
        val preference = session.shulkerPositions.single()
        assertTrue(store.saveIfChanged(session))
        val local = com.google.gson.JsonParser.parseString(
            java.nio.file.Files.readString(store.path(scope, LayoutKind.BACKPACK))).asJsonObject
        assertFalse(local.getAsJsonArray("modules").toString().contains("carried_shulker"))
        assertEquals(1, local.getAsJsonObject("carriedPositions").getAsJsonArray("carried_shulker").size())
        val reopened = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(listOf(preference), reopened.shulkerPositions)
        assertTrue(store.open(otherScope, LayoutKind.BACKPACK).shulkerPositions.isEmpty())
        assertTrue(store.open(scope, LayoutKind.SHARED_OVERLAY).shulkerPositions.isEmpty())
        assertTrue(reopened.moduleViews.none { it.type == ModuleType.CARRIED_SHULKER })
        assertEquals(preference, reopened.planCarriedContainerOpen(false)!!.position)
        val exported = store.exportLayout(reopened) as LayoutTransferResult.Exported
        val text = java.nio.file.Files.readString(exported.path)
        assertFalse(text.contains("carried_shulker"))
        assertFalse(text.contains("carriedPositions"))
        reopened.setMode(LayoutMode.EDIT)
        assertTrue(store.importLayout(reopened, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertTrue(reopened.shulkerPositions.isEmpty())
        assertTrue(store.open(scope, LayoutKind.BACKPACK).shulkerPositions.isEmpty())
    }

    @Test
    fun `reset clears preferences and collapse is reported for server shutdown before removal`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(900, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.resize(100, 100)
        assertEquals(listOf(active.instanceId), session.collapsedCarriedContainerIds)
        assertTrue(session.endCarriedContainer(active.instanceId))
        assertEquals(1, session.shulkerPositions.size)
        session.resetToDefaultLayout()
        assertTrue(session.shulkerPositions.isEmpty())
    }

    @Test
    fun `closing a layout session removes all activities and remembers their locations`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(900, 600) }
        val first = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val second = session.activateCarriedContainer(session.planCarriedContainerOpen(false)!!)!!
        session.close()
        assertTrue(session.moduleViews.isEmpty())
        assertEquals(listOf(CarriedContainerPosition(second.anchor, second.gridOffset),
            CarriedContainerPosition(first.anchor, first.gridOffset)), session.shulkerPositions)
    }

    @Test
    fun `explicit removal in edit mode leaves no reusable position`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER)).also { it.resize(900, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.removeModule(active.instanceId))
        assertTrue(session.shulkerPositions.isEmpty())
        assertTrue(session.moduleViews.isEmpty())
    }

    @Test
    fun `a layout transfer cannot revive a carried container without server confirmation`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("import-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val exported = store.exportLayout(session) as LayoutTransferResult.Exported
        val root = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(exported.path)).asJsonObject
        root.getAsJsonArray("modules").add(com.google.gson.JsonObject().apply {
            addProperty("type", "carried_shulker")
            addProperty("instanceId", "carried_shulker-999")
            addProperty("gridX", 0)
            addProperty("gridY", 0)
            addProperty("anchor", "CENTER")
            addProperty("width", 162)
            addProperty("height", 54)
            addProperty("variant", "default")
            addProperty("titleDisplay", "always")
        })
        root.addProperty("nextInstanceNumber", 1000)
        java.nio.file.Files.writeString(exported.path, root.toString())
        session.setMode(LayoutMode.EDIT)
        val result = store.importLayout(session, exported.path.fileName.toString()) as LayoutTransferResult.Imported
        assertEquals(1, result.ignoredCount)
        assertTrue(session.moduleViews.none { it.type == ModuleType.CARRIED_SHULKER })
    }

    @Test
    fun `import commits layout and pool together without depending on a second file`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("atomic-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        session.endCarriedContainer(active.instanceId)
        assertTrue(store.saveIfChanged(session))
        val export = store.exportLayout(session) as LayoutTransferResult.Exported
        val root = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(export.path)).asJsonObject
        val modules = root.getAsJsonArray("modules")
        modules.remove(modules.first { it.asJsonObject.get("type").asString == "inventory_hotbar" })
        java.nio.file.Files.writeString(export.path, root.toString())
        // A separate obsolete sidecar must not be involved in an atomic layout import.
        val obsolete = directory.resolve(store.path(scope, LayoutKind.BACKPACK).fileName.toString()
            .removeSuffix(".json") + "-shulker-positions.json")
        java.nio.file.Files.deleteIfExists(obsolete)
        java.nio.file.Files.createDirectory(obsolete)
        session.setMode(LayoutMode.EDIT)
        assertTrue(store.importLayout(session, export.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertTrue(session.shulkerPositions.isEmpty())
        val reopened = store.open(scope, LayoutKind.BACKPACK)
        assertTrue(reopened.shulkerPositions.isEmpty())
        assertTrue(reopened.moduleViews.none { it.type == ModuleType.INVENTORY_HOTBAR })
    }

    @Test
    fun `failed import restores both live layout and position preferences without changing disk`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("rollback-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(1800, 1200) }
        val active = (0 until 16).map { session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!! }
        active.forEach { assertTrue(session.endCarriedContainer(it.instanceId)) }
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        assertTrue(session.endCarriedContainer(ender.instanceId))
        assertTrue(store.saveIfChanged(session))
        val originalFile = java.nio.file.Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK))
        val originalViews = session.moduleViews
        val originalPositions = session.shulkerPositions
        val originalEnderPosition = session.enderPosition
        assertEquals(16, originalPositions.size)
        val export = store.exportLayout(session) as LayoutTransferResult.Exported
        val root = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(export.path)).asJsonObject
        val modules = root.getAsJsonArray("modules")
        modules.remove(modules.first { it.asJsonObject.get("type").asString == "inventory_hotbar" })
        java.nio.file.Files.writeString(export.path, root.toString())
        // Make the destination lock unavailable before any layout or position data can be replaced.
        val lock = store.path(scope, LayoutKind.BACKPACK).resolveSibling(
            store.path(scope, LayoutKind.BACKPACK).fileName.toString() + ".lock")
        java.nio.file.Files.deleteIfExists(lock)
        java.nio.file.Files.createDirectory(lock)
        session.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED),
            store.importLayout(session, export.path.fileName.toString()))
        assertEquals(originalViews, session.moduleViews)
        assertEquals(originalPositions, session.shulkerPositions)
        assertEquals(originalEnderPosition, session.enderPosition)
        assertArrayEquals(originalFile, java.nio.file.Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        val reopened = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(originalPositions, reopened.shulkerPositions)
        assertEquals(originalEnderPosition, reopened.enderPosition)
        assertTrue(reopened.moduleViews.any { it.type == ModuleType.INVENTORY_HOTBAR })
    }

    @Test
    fun `ending access marks the session dirty so the existing revision based autosave writes the pool`() {
        val store = LayoutStore(directory)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("autosave-world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        val active = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        store.saveIfChanged(session)
        val previousRevision = session.layoutRevision
        assertTrue(session.endCarriedContainer(active.instanceId))
        assertTrue(session.layoutRevision > previousRevision)
        assertTrue(store.saveIfChanged(session))
        assertEquals(session.shulkerPositions, store.open(scope, LayoutKind.BACKPACK).shulkerPositions)
    }
}
