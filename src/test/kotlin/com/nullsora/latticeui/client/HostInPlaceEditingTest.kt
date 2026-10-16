package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW.*
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID

/** Real panel input, layout sessions and host persistence adapter/files. No woven Screen,
 * inventory authorization, native window, GPU rendering or network execution is claimed. */
class HostInPlaceEditingTest {
    @TempDir lateinit var root: Path
    private val scope = LayoutScope.multiplayer("host-edit.example")
    private val player = UUID.fromString("00000000-0000-0000-0000-000000000025")

    private fun press(panel: ManagementPanel, button: Button) {
        assertTrue(button.visible && button.active)
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
    }

    @Test fun `public USE management confirms a persisted reset without changing mode and respects host cursor drag and waiting gates`() {
        val store = LayoutStore(root.resolve("use-reset"))
        val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
        val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
        val idle = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
        val ender = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        assertTrue(layout.endCarriedContainer(idle.instanceId))
        assertTrue(layout.endCarriedContainer(ender.instanceId))
        val presentation = layout.captureCarriedContainerPresentation(box.instanceId)!!
        val records = listOf(CarriedContainerSourcePresentation(20, presentation))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.setVariant(layout.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.instanceId, "standard_horizontal"))
        layout.setMode(LayoutMode.USE)
        assertTrue(store.saveEdit(layout))
        val cache = linkedMapOf(20 to presentation)
        val persistence = LayoutEditPersistence(layout, LayoutKind.SHARED_OVERLAY, { store }, { null }, cache)
        // The headless layout seam supplies host inventory signals, not native gestures.
        var cursorEmpty = false
        var dragging = false
        var waiting = false
        var result: Boolean? = null
        val buttons = mutableListOf<Button>()
        lateinit var panel: ManagementPanel
        fun rebuild() { buttons.clear(); panel.rebuild(900, 600) { it.also(buttons::add) } }
        panel = ManagementPanel(layout, ::rebuild, {}, resetLayout = {
            (if (!cursorEmpty || dragging || waiting) false else persistence.resetLayout()).also { result = it }
        }, nowMillis = { 1000L })
        panel.toggleOpen()
        rebuild()
        fun confirmReset() {
            press(panel, buttons.single { it.message == Component.translatable("screen.latticeui.reset") })
            press(panel, buttons.single { it.message == Component.translatable("screen.latticeui.reset.confirm") })
        }
        val before = layout.moduleViews
        val baseFile = store.path(scope, LayoutKind.SHARED_OVERLAY)
        val displayFile = store.presentationPath(scope, player, LayoutKind.SHARED_OVERLAY)
        val baseBytes = Files.readAllBytes(baseFile)
        val displayBytes = Files.readAllBytes(displayFile)
        repeat(3) { gate ->
            cursorEmpty = gate != 0
            dragging = gate == 1
            waiting = gate == 2
            confirmReset()
            assertEquals(false, result)
            assertEquals(before, layout.moduleViews)
            assertEquals(LayoutMode.USE, layout.mode)
            assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))
            assertArrayEquals(displayBytes, Files.readAllBytes(displayFile))
        }
        waiting = false
        confirmReset()
        assertEquals(true, result)
        assertEquals(LayoutMode.USE, layout.mode)
        assertTrue(layout.moduleViews.none { it.type.isCarried })
        assertTrue(layout.shulkerPositions.isEmpty())
        assertNull(layout.enderPosition)
        assertTrue(cache.isEmpty())
        val reload = store.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player)
        assertTrue(store.carriedContainerPresentations(reload).isEmpty())
        assertEquals("standard_vertical", reload.moduleViews.single().variantId)
    }

    @Test fun `failed public reset and import preserve source displays through rebuild passive saves and close under the same base lock`() {
        for (operation in listOf("reset", "import")) {
            val directory = root.resolve("failed-rebuild-$operation")
            val store = LayoutStore(directory)
            val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val idle = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
            assertTrue(layout.endCarriedContainer(idle.instanceId))
            val presentation = layout.captureCarriedContainerPresentation(box.instanceId)!!
            val records = listOf(CarriedContainerSourcePresentation(20, presentation))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
            val transfer = store.exportLayout(layout) as LayoutTransferResult.Exported
            layout.setMode(LayoutMode.EDIT)
            assertTrue(layout.setVariant(layout.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.instanceId, "standard_horizontal"))
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutEditPersistence(layout, LayoutKind.SHARED_OVERLAY, { store }, { null }, linkedMapOf(20 to presentation))
            val buttons = mutableListOf<Button>()
            lateinit var panel: ManagementPanel
            fun rebuild() {
                persistence.savePending()
                buttons.clear()
                panel.rebuild(900, 600) { it.also(buttons::add) }
            }
            var resetResult: Boolean? = null
            panel = ManagementPanel(layout, ::rebuild, {}, resetLayout = { persistence.resetLayout().also { resetResult = it } }, nowMillis = { 1000L })
            panel.toggleOpen()
            rebuild()
            val before = layout.moduleViews
            val positions = layout.shulkerPositions
            val baseFile = store.path(scope, LayoutKind.SHARED_OVERLAY)
            val displayFile = store.presentationPath(scope, player, LayoutKind.SHARED_OVERLAY)
            val baseBytes = Files.readAllBytes(baseFile)
            val displayBytes = Files.readAllBytes(displayFile)
            FileChannel.open(baseFile.resolveSibling("${baseFile.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    if (operation == "reset") {
                        press(panel, buttons.single { it.message == Component.translatable("screen.latticeui.reset") })
                        press(panel, buttons.single { it.message == Component.translatable("screen.latticeui.reset.confirm") })
                        assertEquals(false, resetResult)
                    } else {
                        assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED), store.importLayout(layout, transfer.path.fileName.toString()))
                    }
                    repeat(3) { rebuild(); persistence.savePending() }
                    assertEquals(before, layout.moduleViews)
                    assertEquals(positions, layout.shulkerPositions)
                    assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))
                    assertArrayEquals(displayBytes, Files.readAllBytes(displayFile))
                    panel.close()
                    layout.close()
                    store.saveIfChanged(layout)
                    val reload = LayoutStore(directory)
                    val reopened = reload.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
                    assertEquals(records, reload.carriedContainerPresentations(reopened))
                    assertEquals(positions, reopened.shulkerPositions)
                    assertEquals("standard_horizontal", reopened.moduleViews.single().variantId)
                    assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))
                    assertArrayEquals(displayBytes, Files.readAllBytes(displayFile))
                }
            }
        }
    }

    @Test fun `public reset sends cancellation only after both destinations commit and a failed base save preserves live source displays`() {
        val store = LayoutStore(root.resolve("cancel-reset"))
        val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
        val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
        val display = layout.captureCarriedContainerPresentation(box.instanceId)!!
        val records = listOf(CarriedContainerSourcePresentation(20, display))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.setVariant(layout.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.instanceId, "standard_horizontal"))
        assertTrue(store.saveEdit(layout))
        val cache = linkedMapOf(20 to display)
        val persistence = LayoutEditPersistence(layout, LayoutKind.SHARED_OVERLAY, { store }, { null }, cache)
        val identity = CarriedOwnerIdentity(Any(), Any(), Any(), player, Any(), Any(), 1)
        val sent = mutableListOf<com.nullsora.latticeui.server.CarriedContainerPackets.CancelSharedRestore>()
        var sequence = 800L
        val cancellation = SharedRestoreCancellation({ ++sequence }, { true }, { _, request -> sent += request; true })
        fun reset(): Boolean = persistence.resetLayout().also { if (it) cancellation.cancel(scope, identity) }
        val before = layout.moduleViews
        val baseFile = store.path(scope, LayoutKind.SHARED_OVERLAY)
        val displayFile = store.presentationPath(scope, player, LayoutKind.SHARED_OVERLAY)
        val baseBytes = Files.readAllBytes(baseFile)
        val displayBytes = Files.readAllBytes(displayFile)
        FileChannel.open(baseFile.resolveSibling("${baseFile.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { assertFalse(reset()) }
        }
        assertEquals(before, layout.moduleViews)
        assertEquals(display, cache[20])
        assertEquals(records, store.carriedContainerPresentations(layout))
        assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))
        assertArrayEquals(displayBytes, Files.readAllBytes(displayFile))
        assertTrue(sent.isEmpty())
        assertTrue(reset())
        assertEquals(listOf(801L), sent.map { it.requestId })
        assertTrue(cache.isEmpty())
        assertTrue(store.carriedContainerPresentations(layout).isEmpty())
        val reopened = store.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player)
        assertTrue(reopened.moduleViews.none { it.type.isCarried })
        assertEquals("standard_vertical", reopened.moduleViews.single().variantId)
    }

    private fun select(panel: ManagementPanel, layout: LayoutSession, id: String, width: Int = 801, height: Int = 601) {
        panel.syncGeometry(width, height)
        val rect = requireNotNull(layout.visibleModuleViews.single { it.instanceId == id }.displayBounds)
        assertTrue(panel.mouseClicked(rect.left + 3, rect.top + 3, 0))
        assertTrue(panel.mouseReleased(rect.left + 3, rect.top + 3, 0))
        panel.rebuild(width, height) { it }
        assertNotNull(panel.inPlacePointerBounds)
    }

    @Test fun `both ordinary host adapters immediately save released module drags and dropdowns without a scope rejecting the same edits`() {
        for (kind in listOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY)) {
            val store = LayoutStore(root.resolve("ordinary-$kind"))
            val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS), player).also {
                it.resize(801, 601); it.setMode(LayoutMode.EDIT)
            }
            val persistence = LayoutEditPersistence(layout, kind, { store }, { null })
            val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
            val id = layout.visibleModuleViews.single().instanceId
            select(panel, layout, id)
            chooseInPlace(panel, Component.translatable("screen.latticeui.manage.controls_variant.standard_horizontal"))
            assertEquals("standard_horizontal", store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS), player).moduleViews.single().variantId)
            val start = layout.moduleViews.single()
            val rect = requireNotNull(start.displayBounds)
            assertTrue(panel.mouseClicked(rect.left + 3, rect.top + 3, 0))
            assertTrue(panel.mouseDragged(rect.left + 21, rect.top + 12, 0))
            assertTrue(panel.mouseReleased(rect.left + 21, rect.top + 12, 0))
            assertEquals(GridOffset(start.gridOffset.x + 2, start.gridOffset.y + 1), layout.moduleViews.single().gridOffset)
            assertEquals(layout.moduleViews.single().gridOffset,
                store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS), player).moduleViews.single().gridOffset)
            assertFalse(persistence.savePending(), "already committed edits need no tick/rebuild write")

            val noScope = LayoutSession(kind, listOf(ModuleType.INVENTORY_CONTROLS)).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
            val absent = LayoutEditPersistence(noScope, kind, { null }, { null })
            val noScopePanel = ManagementPanel(noScope, {}, {}, saveLayoutEdit = absent::saveTarget)
            val before = noScope.moduleViews.single()
            select(noScopePanel, noScope, before.instanceId)
            chooseInPlace(noScopePanel, Component.translatable("screen.latticeui.manage.controls_variant.standard_horizontal"))
            assertEquals(before, noScope.moduleViews.single())
            assertEquals(Component.translatable("screen.latticeui.inplace.save_failed"), noScopePanel.inPlaceStatus)
            assertEquals(0L, absent.savedRevision)
        }
    }

    @Test fun `a failed ordinary file save rolls back the drag and revision while explicit retry succeeds without a stale passive candidate`() {
        val store = LayoutStore(root.resolve("ordinary-failure"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS), player).also {
            it.resize(801, 601); it.setMode(LayoutMode.EDIT)
        }
        assertTrue(store.saveEdit(layout))
        val persistence = LayoutEditPersistence(layout, LayoutKind.BACKPACK, { store }, { null })
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        panel.syncGeometry(801, 601)
        val before = layout.moduleViews.single()
        val rect = requireNotNull(before.displayBounds)
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        fun drag() {
            assertTrue(panel.mouseClicked(rect.left + 3, rect.top + 3, 0))
            assertTrue(panel.mouseDragged(rect.left + 21, rect.top + 12, 0))
            assertTrue(panel.mouseReleased(rect.left + 21, rect.top + 12, 0))
        }
        val revision = layout.layoutRevision
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { drag() }
        }
        assertEquals(before, layout.moduleViews.single())
        assertEquals(revision, layout.layoutRevision)
        assertEquals(revision, persistence.savedRevision)
        repeat(3) { panel.rebuild(801, 601) { it }; assertFalse(persistence.savePending()) }
        assertArrayEquals(bytes, Files.readAllBytes(file))
        // A failed first drag preserves the original collapsed property-panel state.
        drag()
        assertEquals(GridOffset(before.gridOffset.x + 2, before.gridOffset.y + 1), layout.moduleViews.single().gridOffset)
        assertEquals(layout.layoutRevision, persistence.savedRevision)
        assertFalse(bytes.contentEquals(Files.readAllBytes(file)))
    }

    @Test fun `backpack carried property edits only replace their bound source in the presentation destination and cache after save`() {
        val store = LayoutStore(root.resolve("carried"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val first = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        val second = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        val firstPresentation = requireNotNull(layout.captureCarriedContainerPresentation(first.instanceId))
        val secondPresentation = requireNotNull(layout.captureCarriedContainerPresentation(second.instanceId))
        val cache = linkedMapOf(20 to secondPresentation, 1 to firstPresentation, 12 to secondPresentation)
        fun records() = cache.map { CarriedContainerSourcePresentation(it.key, it.value) }
        var lastSaved = records()
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, lastSaved))
        assertTrue(store.saveEdit(layout))
        val baseBytes = Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK))
        val restoreFile = store.presentationPath(scope, player)
        val restoreBytes = Files.readAllBytes(restoreFile)
        layout.setMode(LayoutMode.EDIT)
        var liveBinding = true
        val persistence = LayoutEditPersistence(layout, LayoutKind.BACKPACK, { store }, { id ->
            if (liveBinding && id == first.instanceId) 1 else null
        }, cache, { lastSaved = it })
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        select(panel, layout, first.instanceId)
        val revision = layout.layoutRevision
        FileChannel.open(restoreFile.resolveSibling("${restoreFile.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled")) }
        }
        assertEquals(firstPresentation, layout.captureCarriedContainerPresentation(first.instanceId))
        assertEquals(listOf(20, 1, 12), cache.keys.toList())
        assertEquals(firstPresentation, cache[1])
        assertEquals(records(), lastSaved)
        assertEquals(revision, persistence.savedRevision)
        assertArrayEquals(restoreBytes, Files.readAllBytes(restoreFile))
        repeat(3) { panel.rebuild(801, 601) { it }; assertFalse(persistence.savePending()) }
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))

        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled"))
        assertEquals("untitled", cache.getValue(1).variantId)
        assertEquals(listOf(20, 1, 12), cache.keys.toList())
        assertEquals(secondPresentation, cache[20]); assertEquals(secondPresentation, cache[12])
        assertEquals(records(), lastSaved)
        assertEquals(lastSaved, store.carriedContainerPresentations(layout))
        assertFalse(persistence.savePending())
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        val beforeDrag = layout.moduleViews.single { it.instanceId == first.instanceId }
        val dragBounds = requireNotNull(beforeDrag.displayBounds)
        assertTrue(panel.mouseClicked(dragBounds.left + 3, dragBounds.top + 3, 0))
        assertTrue(panel.mouseDragged(dragBounds.left + 3, dragBounds.top + 12, 0))
        assertTrue(panel.mouseReleased(dragBounds.left + 3, dragBounds.top + 12, 0))
        assertEquals(CarriedContainerPosition(beforeDrag.anchor, GridOffset(beforeDrag.gridOffset.x, beforeDrag.gridOffset.y + 1)), cache.getValue(1).position)
        assertEquals(records(), store.carriedContainerPresentations(layout))
        assertEquals(records(), lastSaved)
        assertFalse(persistence.savePending())
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        val successfulBytes = Files.readAllBytes(restoreFile)
        val successfulCache = cache.toMap()
        liveBinding = false
        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.titled"))
        assertEquals(successfulCache, cache)
        assertEquals("untitled", layout.moduleViews.single { it.instanceId == first.instanceId }.variantId)
        assertArrayEquals(successfulBytes, Files.readAllBytes(restoreFile))
        assertEquals(records(), lastSaved)
    }

    @Test fun `a carried display commit never masks an earlier unsaved structural base edit`() {
        val store = LayoutStore(root.resolve("pending-base"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        val cache = linkedMapOf(1 to requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId)))
        assertTrue(store.saveEdit(layout))
        val persistence = LayoutEditPersistence(layout, LayoutKind.BACKPACK, { store }, { if (it == box.instanceId) 1 else null }, cache)
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        layout.setMode(LayoutMode.EDIT)
        val controls = layout.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }
        assertTrue(layout.setVariant(controls.instanceId, "standard_horizontal")) // Existing management seam, not yet tick-saved.
        select(panel, layout, box.instanceId)
        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled"))
        assertEquals("standard_vertical", store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS), player).moduleViews.single().variantId)
        assertTrue(persistence.savePending())
        assertEquals("standard_horizontal", store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS), player).moduleViews.single().variantId)
        assertFalse(persistence.savePending())
    }

    @Test fun `reset then passive save and new source presentations survive normal close in source order`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("reset-new-presentations-$kind")
            val store = LayoutStore(directory)
            val types = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER)
            val layout = store.open(scope, kind, types, player).also { it.resize(801, 601) }
            val oldBox = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val oldPresentation = requireNotNull(layout.captureCarriedContainerPresentation(oldBox.instanceId))
            val cache = linkedMapOf(12 to oldPresentation)
            fun records() = cache.map { CarriedContainerSourcePresentation(it.key, it.value) }
            var lastSaved = records()
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, lastSaved))
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutEditPersistence(layout, kind, { store }, { null }, cache, { lastSaved = it })

            // The host clears its restore file/cache, resets the layout, then reaches passive save.
            assertTrue(persistence.clearPresentationsForReset())
            assertTrue(cache.isEmpty())
            assertTrue(lastSaved.isEmpty())
            layout.resetToDefaultLayout()
            assertTrue(persistence.savePending())
            val first = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(false))))
            val second = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            cache[23] = requireNotNull(layout.captureCarriedContainerPresentation(first.instanceId))
            cache[4] = requireNotNull(layout.captureCarriedContainerPresentation(second.instanceId))
            val expected = records()
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, expected))
            lastSaved = expected
            assertEquals(listOf(23, 4), expected.map { it.sourceInventoryIndex })
            assertEquals(listOf("untitled", "titled"), expected.map { it.presentation.variantId })

            // Normal host close saves the base first; an unchanged cache does not trigger another write.
            layout.close()
            store.saveIfChanged(layout)
            if (records() != lastSaved && store.saveCarriedContainerPresentationsEdit(layout, records())) lastSaved = records()
            val reload = LayoutStore(directory)
            val reopened = reload.open(scope, kind, types, player)
            assertEquals(expected, reload.carriedContainerPresentations(reopened))
            assertEquals(expected, lastSaved)
            assertTrue(reopened.moduleViews.none { it.type.isCarried })
        }
    }

    @Test fun `explicit reset clear preserves live and cache on failure and retries even with an already empty host cache`() {
        for (kind in LayoutKind.entries) for (emptyCache in listOf(false, true)) {
            val directory = root.resolve("reset-clear-$kind-$emptyCache")
            val store = LayoutStore(directory)
            val types = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER)
            val layout = store.open(scope, kind, types, player).also { it.resize(801, 601) }
            val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val presentation = requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))
            val old = listOf(CarriedContainerSourcePresentation(12, presentation))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, old))
            assertTrue(store.saveEdit(layout))
            val cache = if (emptyCache) linkedMapOf() else linkedMapOf(12 to presentation)
            var lastSaved = cache.map { CarriedContainerSourcePresentation(it.key, it.value) }
            val persistence = LayoutEditPersistence(layout, kind, { store }, { null }, cache, { lastSaved = it })
            val before = layout.moduleViews
            val revision = layout.layoutRevision
            val cacheBefore = cache.toMap()
            val lastBefore = lastSaved
            val file = store.presentationPath(scope, player, kind)
            val bytes = Files.readAllBytes(file)
            val baseFile = store.path(scope, kind)
            val baseBytes = Files.readAllBytes(baseFile)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { assertFalse(persistence.clearPresentationsForReset()) }
            }
            assertEquals(before, layout.moduleViews)
            assertEquals(revision, layout.layoutRevision)
            assertEquals(cacheBefore, cache)
            assertEquals(lastBefore, lastSaved)
            assertArrayEquals(bytes, Files.readAllBytes(file))
            assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))

            assertTrue(persistence.clearPresentationsForReset())
            assertTrue(cache.isEmpty())
            assertTrue(lastSaved.isEmpty())
            assertTrue(store.carriedContainerPresentations(layout).isEmpty())
            layout.resetToDefaultLayout()
            assertTrue(persistence.savePending())
            layout.close()
            store.saveIfChanged(layout)
            val reload = LayoutStore(directory)
            assertTrue(reload.carriedContainerPresentations(reload.open(scope, kind, types, player)).isEmpty())
        }
    }

    @Test fun `ordinary property save stays layout only while pending reset is processed by passive save`() {
        val store = LayoutStore(root.resolve("reset-before-property"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS), player)
            .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val old = listOf(CarriedContainerSourcePresentation(12, CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-30, -20)), "untitled")))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, old))
        assertTrue(store.saveEdit(layout))
        val persistence = LayoutEditPersistence(layout, LayoutKind.BACKPACK, { store }, { null }, linkedMapOf())
        val file = store.presentationPath(scope, player)
        val bytes = Files.readAllBytes(file)
        layout.resetToDefaultLayout()
        val id = layout.visibleModuleViews.single().instanceId
        assertTrue(layout.commitEdit(persist = { persistence.saveTarget(id) }) {
            layout.setVariant(id, "standard_horizontal")
        })
        assertArrayEquals(bytes, Files.readAllBytes(file), "ordinary property save must not write a second destination")
        assertTrue(persistence.savePending(), "saving the base cannot hide its pending reset generation")
        assertTrue(store.carriedContainerPresentations(layout).isEmpty())
        assertFalse(persistence.savePending())
    }

    @Test fun `new successful source save supersedes a failed passive reset clear and survives close`() {
        val directory = root.resolve("reset-failed-then-source")
        val store = LayoutStore(directory)
        val types = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER)
        val layout = store.open(scope, LayoutKind.BACKPACK, types, player).also { it.resize(801, 601) }
        val old = listOf(CarriedContainerSourcePresentation(12, CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-30, -20)), "titled")))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, old))
        assertTrue(store.saveEdit(layout))
        val cache = linkedMapOf<Int, CarriedContainerPresentation>()
        val persistence = LayoutEditPersistence(layout, LayoutKind.BACKPACK, { store }, { null }, cache)
        layout.resetToDefaultLayout()
        val file = store.presentationPath(scope, player)
        val original = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { assertFalse(persistence.savePending()) }
        }
        repeat(3) { assertFalse(persistence.savePending()) }
        assertArrayEquals(original, Files.readAllBytes(file), "passive rebuilds must not retry failed IO")
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(false))))
        cache[23] = requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))
        val expected = cache.map { CarriedContainerSourcePresentation(it.key, it.value) }
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, expected))
        layout.close()
        store.saveIfChanged(layout)
        val reload = LayoutStore(directory)
        assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, LayoutKind.BACKPACK, types, player)))
    }

    @Test fun `shared carried edit persists only its source display and rolls back failed writes or a withdrawn live binding`() {
        val directory = root.resolve("shared")
        val store = LayoutStore(directory)
        val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        val original = requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))
        val cache = linkedMapOf(4 to original)
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedContainerSourcePresentation(4, original))))
        assertTrue(store.saveEdit(layout))
        val bytes = Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY))
        layout.setMode(LayoutMode.EDIT)
        var liveBinding = true
        val persistence = LayoutEditPersistence(layout, LayoutKind.SHARED_OVERLAY, { store }, { if (liveBinding && it == box.instanceId) 4 else null }, cache)
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        select(panel, layout, box.instanceId)
        val file = store.presentationPath(scope, player, LayoutKind.SHARED_OVERLAY)
        val originalBytes = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled")) }
        }
        assertEquals(original, layout.captureCarriedContainerPresentation(box.instanceId))
        assertEquals(original, cache[4])
        assertArrayEquals(originalBytes, Files.readAllBytes(file))
        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled"))
        assertEquals("untitled", layout.moduleViews.single { it.instanceId == box.instanceId }.variantId)
        assertFalse(persistence.savePending())
        assertArrayEquals(bytes, Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY)))
        val reload = LayoutStore(directory)
        val expected = listOf(CarriedContainerSourcePresentation(4, original.copy(variantId = "untitled")))
        assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player)))
        assertTrue(reload.carriedContainerPresentations(reload.open(scope, LayoutKind.BACKPACK, playerId = player)).isEmpty())
        if (Files.getFileStore(file).supportsFileAttributeView("dos")) {
            val savedBytes = Files.readAllBytes(file)
            Files.setAttribute(file, "dos:readonly", true)
            try {
                chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.titled"))
                assertEquals("untitled", layout.moduleViews.single { it.instanceId == box.instanceId }.variantId)
                assertEquals(expected, store.carriedContainerPresentations(layout))
                assertArrayEquals(savedBytes, Files.readAllBytes(file))
            } finally { Files.setAttribute(file, "dos:readonly", false) }
        }
        liveBinding = false
        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.titled"))
        assertEquals("untitled", layout.moduleViews.single { it.instanceId == box.instanceId }.variantId)
        assertEquals(expected, store.carriedContainerPresentations(layout))
    }

    @Test fun `in place and popup surfaces cover L10 controls and outside dismissal owns its matching release without clicking a gear`() {
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also {
            it.resize(175, 58); it.setMode(LayoutMode.EDIT)
            assertTrue(it.setVariant(it.moduleViews.single().instanceId, "compact_horizontal"))
        }
        val panel = ManagementPanel(layout, {}, {})
        val control = layout.visibleModuleViews.single()
        select(panel, layout, control.instanceId, 175, 58)
        val geometry = ControlModuleGeometry(requireNotNull(control.displayBounds))
        val gear = geometry.visibleButton(1)
        fun owner(x: Double, y: Double) = UiLayers.pointerOwner(x, y,
            listOf(UiSurfaceHit(UiSurface.CONTROLS, geometry.bounds)) + panel.surfaceHits)
        assertEquals(UiSurface.IN_PLACE, owner(gear.left + 2, gear.top + 2))
        val field = panel.inPlaceWidgets.filterIsInstance<Button>().single { it.visible }
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(field.x + 1.0, field.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(field.x + 1.0, field.y + 1.0, 0))
        val popup = requireNotNull(panel.popupPointerBounds)
        assertEquals(UiSurface.POPUP, owner(popup.left + 1, popup.top + 1))
        val outsideX = 174.0; val outsideY = 1.0
        assertFalse(popup.contains(outsideX, outsideY))
        assertTrue(panel.mouseClicked(outsideX, outsideY, 0))
        assertNull(panel.popupPointerBounds)
        assertTrue(panel.mouseReleased(outsideX, outsideY, 0))
        assertFalse(panel.mouseReleased(outsideX, outsideY, 0))
        assertFalse(panel.isOpen)
        assertEquals(LayoutMode.EDIT, layout.mode)
    }
}
