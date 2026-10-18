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

    @Test fun `replacement failure never calls activity cleanup before the joint local commit`() {
        for (kind in LayoutKind.entries) for (operation in listOf("reset", "import")) {
            val store = LayoutStore(root.resolve("joint-$kind-$operation"))
            val layout = store.open(scope, kind, playerId = player).also { it.resize(900, 600) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val records = listOf(CarriedContainerSourcePresentation(20, layout.captureCarriedContainerPresentation(box.instanceId)!!))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
            assertTrue(store.saveEdit(layout))
            val otherKind = LayoutKind.entries.single { it != kind }
            val otherLayout = store.open(scope, otherKind, playerId = player)
            assertTrue(store.saveCarriedContainerPresentationsEdit(otherLayout, records))
            val otherPersistence = LayoutEditPersistence(otherLayout, { store }, { null })
            assertEquals(records, otherPersistence.presentations)
            assertTrue(otherLayout.moduleViews.none { it.type.isCarried }, "loading display records grants no activity")
            val exported = store.exportLayout(layout) as LayoutTransferResult.Exported
            layout.setMode(LayoutMode.EDIT)
            var cleanups = 0
            val persistence = LayoutEditPersistence(layout, { store }, { null }, replaceActivities = {
                    cleanups++
                    assertTrue(store.carriedContainerPresentations(layout).isEmpty())
                })
            val before = layout.moduleViews
            val file = store.path(scope, kind)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    if (operation == "reset") assertFalse(persistence.resetLayout())
                    else assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED), persistence.importLayout(exported.path.fileName.toString()))
                    assertEquals(0, cleanups)
                    assertEquals(before, layout.moduleViews)
                    assertEquals(records, persistence.presentations)
                }
            }
            if (operation == "reset") assertTrue(persistence.resetLayout())
            else assertTrue(persistence.importLayout(exported.path.fileName.toString()) is LayoutTransferResult.Imported)
            assertEquals(1, cleanups)
            assertEquals(records, otherPersistence.presentations)
            assertEquals(records, store.carriedContainerPresentations(otherLayout))
            val reopened = LayoutStore(root.resolve("joint-$kind-$operation"))
            assertTrue(reopened.carriedContainerPresentations(reopened.open(scope, kind, playerId = player)).isEmpty())
        }
    }

    private fun press(panel: ManagementPanel, button: Button) {
        assertTrue(button.visible && button.active)
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
    }

    @Test fun `public USE management confirms a persisted reset without changing mode`() {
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
        val persistence = LayoutEditPersistence(layout, { store }, { null })
        var result: Boolean? = null
        val buttons = mutableListOf<Button>()
        lateinit var panel: ManagementPanel
        fun rebuild() { buttons.clear(); panel.rebuild(900, 600) { it.also(buttons::add) } }
        panel = ManagementPanel(layout, ::rebuild, {}, resetLayout = {
            persistence.resetLayout().also { result = it }
        }, nowMillis = { 1000L })
        panel.toggleOpen()
        rebuild()
        fun confirmReset() {
            press(panel, buttons.single { it.message == Component.translatable("screen.latticeui.reset") })
            press(panel, buttons.single { it.message == Component.translatable("screen.latticeui.reset.confirm") })
        }
        confirmReset()
        assertEquals(true, result)
        assertEquals(LayoutMode.USE, layout.mode)
        assertTrue(layout.moduleViews.none { it.type.isCarried })
        assertTrue(layout.shulkerPositions.isEmpty())
        assertNull(layout.enderPosition)
        assertTrue(persistence.presentations.isEmpty())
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
            val persistence = LayoutEditPersistence(layout, { store }, { null })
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
                        assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED), persistence.importLayout(transfer.path.fileName.toString()))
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
            val persistence = LayoutEditPersistence(layout, { store }, { null })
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
            val absent = LayoutEditPersistence(noScope, { null }, { null })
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
        val persistence = LayoutEditPersistence(layout, { store }, { null })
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
        layout.close()
        store.saveIfChanged(layout)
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
        val initial = listOf(CarriedContainerSourcePresentation(20, secondPresentation), CarriedContainerSourcePresentation(1, firstPresentation), CarriedContainerSourcePresentation(12, secondPresentation))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, initial))
        assertTrue(store.saveEdit(layout))
        val baseBytes = Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK))
        val restoreFile = store.presentationPath(scope, player)
        val restoreBytes = Files.readAllBytes(restoreFile)
        layout.setMode(LayoutMode.EDIT)
        var liveBinding = true
        val persistence = LayoutEditPersistence(layout, { store }, { id ->
            if (liveBinding && id == first.instanceId) 1 else null
        })
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        select(panel, layout, first.instanceId)
        val revision = layout.layoutRevision
        FileChannel.open(restoreFile.resolveSibling("${restoreFile.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled")) }
        }
        assertEquals(firstPresentation, layout.captureCarriedContainerPresentation(first.instanceId))
        assertEquals(initial, persistence.presentations)
        assertEquals(revision, persistence.savedRevision)
        assertArrayEquals(restoreBytes, Files.readAllBytes(restoreFile))
        repeat(3) { panel.rebuild(801, 601) { it }; assertFalse(persistence.savePending()) }
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))

        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled"))
        assertEquals("untitled", persistence.presentation(1)!!.variantId)
        assertEquals(listOf(20, 1, 12), persistence.presentations.map { it.sourceInventoryIndex })
        assertEquals(secondPresentation, persistence.presentation(20)); assertEquals(secondPresentation, persistence.presentation(12))
        assertEquals(persistence.presentations, store.carriedContainerPresentations(layout))
        assertFalse(persistence.savePending())
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        val beforeDrag = layout.moduleViews.single { it.instanceId == first.instanceId }
        val dragBounds = requireNotNull(beforeDrag.displayBounds)
        assertTrue(panel.mouseClicked(dragBounds.left + 3, dragBounds.top + 3, 0))
        assertTrue(panel.mouseDragged(dragBounds.left + 3, dragBounds.top + 12, 0))
        assertTrue(panel.mouseReleased(dragBounds.left + 3, dragBounds.top + 12, 0))
        assertEquals(CarriedContainerPosition(beforeDrag.anchor, GridOffset(beforeDrag.gridOffset.x, beforeDrag.gridOffset.y + 1)), persistence.presentation(1)!!.position)
        assertEquals(persistence.presentations, store.carriedContainerPresentations(layout))
        assertFalse(persistence.savePending())
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        val successfulBytes = Files.readAllBytes(restoreFile)
        val successfulCache = persistence.presentations
        liveBinding = false
        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.titled"))
        assertEquals(successfulCache, persistence.presentations)
        assertEquals("untitled", layout.moduleViews.single { it.instanceId == first.instanceId }.variantId)
        assertArrayEquals(successfulBytes, Files.readAllBytes(restoreFile))
        assertEquals(successfulCache, store.carriedContainerPresentations(layout))
    }

    @Test fun `a carried display commit never masks an earlier unsaved structural base edit`() {
        val store = LayoutStore(root.resolve("pending-base"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedContainerSourcePresentation(1, requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))))))
        assertTrue(store.saveEdit(layout))
        val persistence = LayoutEditPersistence(layout, { store }, { if (it == box.instanceId) 1 else null })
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

    @Test fun `accepted restore subset crops records without recapturing an excluded binding`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("accepted-subset-$kind")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val first = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val second = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
            val persistence = LayoutEditPersistence(layout, { store }, { null })
            val bindings = linkedMapOf(first.instanceId to 4, second.instanceId to 23)
            assertTrue(persistence.savePresentations(bindings))
            assertTrue(persistence.savePresentations(bindings, retainSources = setOf(4)))
            val expected = listOf(CarriedContainerSourcePresentation(4, layout.captureCarriedContainerPresentation(first.instanceId)!!))
            assertEquals(expected, persistence.presentations)
            val reload = LayoutStore(directory)
            assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)))
        }
    }

    @Test fun `candidate rollback restores deduplicated ender siblings without dropping a later batch grant`() {
        for (kind in LayoutKind.entries) for (retiredSource in listOf(null, 20, 12)) {
            val directory = root.resolve("candidate-$kind-$retiredSource")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val ender = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
            val oldEnder = layout.captureCarriedContainerPresentation(ender.instanceId)!!
            val oldBox = layout.captureCarriedContainerPresentation(box.instanceId)!!
            val initial = listOf(CarriedContainerSourcePresentation(12, oldEnder), CarriedContainerSourcePresentation(20, oldBox))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, initial))
            val persistence = LayoutEditPersistence(layout, { store }, { null })
            val rollback = persistence.recordActivation(ender.instanceId, 4)
            assertNull(persistence.presentation(12))
            val laterBox = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
            persistence.recordActivation(laterBox.instanceId, 23)
            val later = layout.captureCarriedContainerPresentation(laterBox.instanceId)!!
            if (retiredSource != null) persistence.forgetPresentation(retiredSource)
            assertTrue(layout.endCarriedContainer(ender.instanceId))
            rollback()
            val expected = initial.filterNot { it.sourceInventoryIndex == retiredSource } + CarriedContainerSourcePresentation(23, later)
            assertEquals(expected, persistence.presentations)
            val reload = LayoutStore(directory)
            assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)))
        }
    }

    @Test fun `joint replacement invalidates an older candidate rollback while new source presentations survive close`() {
        for (kind in LayoutKind.entries) for (operation in listOf("reset", "import")) {
            val directory = root.resolve("replace-new-presentations-$kind-$operation")
            val store = LayoutStore(directory)
            val types = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER)
            val layout = store.open(scope, kind, types, player).also { it.resize(801, 601) }
            val oldBox = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val oldPresentation = requireNotNull(layout.captureCarriedContainerPresentation(oldBox.instanceId))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedContainerSourcePresentation(12, oldPresentation))))
            assertTrue(store.saveEdit(layout))
            val exported = store.exportLayout(layout) as LayoutTransferResult.Exported
            val persistence = LayoutEditPersistence(layout, { store }, { null })
            val rollback = persistence.recordActivation(oldBox.instanceId, 4)
            if (operation == "reset") assertTrue(persistence.resetLayout())
            else {
                layout.setMode(LayoutMode.EDIT)
                assertTrue(persistence.importLayout(exported.path.fileName.toString()) is LayoutTransferResult.Imported)
            }
            assertTrue(persistence.presentations.isEmpty())
            assertFalse(persistence.savePending())
            layout.setMode(LayoutMode.USE)
            val first = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(false))))
            val second = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            assertTrue(persistence.savePresentations(linkedMapOf(first.instanceId to 23, second.instanceId to 4)))
            val expected = persistence.presentations
            assertEquals(listOf(23, 4), expected.map { it.sourceInventoryIndex })
            assertEquals(listOf("untitled", "titled"), expected.map { it.presentation.variantId })
            rollback()
            rollback()
            assertEquals(expected, persistence.presentations, "an old candidate cannot revive cleared records or remove a new grant")

            layout.close()
            assertTrue(persistence.saveOnExit())
            val reload = LayoutStore(directory)
            val reopened = reload.open(scope, kind, types, player)
            assertEquals(expected, reload.carriedContainerPresentations(reopened))
            assertTrue(reopened.moduleViews.none { it.type.isCarried })
        }
    }

    @Test fun `geometry retirement clears an active source in memory without file IO until a safe save boundary`() {
        for (kind in LayoutKind.entries) for (failedTick in listOf(false, true)) {
            val directory = root.resolve("geometry-retirement-$kind-$failedTick")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val records = listOf(CarriedContainerSourcePresentation(4, layout.captureCarriedContainerPresentation(box.instanceId)!!))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutEditPersistence(layout, { store }, { null })
            layout.setMode(LayoutMode.EDIT)
            assertTrue(layout.setVariant(box.instanceId, "untitled"))
            layout.setMode(LayoutMode.USE)
            val base = store.path(scope, kind)
            val display = store.presentationPath(scope, player, kind)
            val baseBytes = Files.readAllBytes(base)
            val displayBytes = Files.readAllBytes(display)
            FileChannel.open(base.resolveSibling("${base.fileName}.lock"), StandardOpenOption.WRITE).use { baseChannel ->
                baseChannel.lock().use {
                    FileChannel.open(display.resolveSibling("${display.fileName}.lock"), StandardOpenOption.WRITE).use { displayChannel ->
                        displayChannel.lock().use {
                            persistence.capturePresentations(mapOf(box.instanceId to 4))
                            assertEquals("untitled", persistence.presentation(4)!!.variantId)
                            assertNull(store.warning(layout), "exit capture must also stay memory-only")
                            layout.resize(45, 45)
                            assertTrue(box.instanceId in layout.collapsedCarriedContainerIds)
                            persistence.forgetPresentation(4)
                            assertTrue(layout.endCarriedContainer(box.instanceId, rememberPosition = true))
                            assertNull(persistence.presentation(4))
                            assertTrue(layout.moduleViews.none { it.type.isCarried })
                            assertNull(store.warning(layout), "geometry retirement must not even attempt locked-file IO")
                            repeat(3) { layout.resize(1000 + it, 800) }
                            assertArrayEquals(baseBytes, Files.readAllBytes(base))
                            assertArrayEquals(displayBytes, Files.readAllBytes(display))
                            if (failedTick) assertFalse(persistence.savePending())
                        }
                    }
                }
            }
            if (failedTick) {
                assertEquals(LayoutWarning.SAVE_FAILED, store.warning(layout))
                repeat(3) {
                    assertFalse(persistence.savePending(), "an unchanged failed tick must not retry after the locks are released")
                    assertArrayEquals(baseBytes, Files.readAllBytes(base))
                    assertArrayEquals(displayBytes, Files.readAllBytes(display))
                }
            } else {
                assertTrue(persistence.savePending(), "the safe host tick settles the retired source and idle position")
                assertTrue(store.carriedContainerPresentations(layout).isEmpty())
            }
            assertFalse(persistence.savePending())
            assertTrue(persistence.saveOnExit())
            val reload = LayoutStore(directory)
            assertTrue(reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)).isEmpty())
        }
    }

    @Test fun `replacement loads settled exit baselines and either file can be its first explicit save`() {
        for (kind in LayoutKind.entries) for (firstSave in listOf("base", "display")) for (blockedExit in listOf(null, "base", "display")) {
            val directory = root.resolve("deferred-exit-$kind-$firstSave-$blockedExit")
            val types = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER)
            val oldStore = LayoutStore(directory)
            val oldLayout = oldStore.open(scope, kind, types, player).also { it.resize(1000, 800) }
            val oldBox = oldLayout.activateCarriedContainer(oldLayout.planCarriedContainerOpen(true)!!)!!
            val oldPersistence = LayoutEditPersistence(oldLayout, { oldStore }, { null })
            assertTrue(oldPersistence.savePresentations(mapOf(oldBox.instanceId to 4)))
            assertTrue(oldStore.saveEdit(oldLayout))
            oldLayout.resize(45, 45)
            assertTrue(oldBox.instanceId in oldLayout.collapsedCarriedContainerIds)
            oldPersistence.capturePresentations(retainSources = emptySet())
            oldLayout.close()

            val newStore = LayoutStore(directory)
            fun openReplacement() = LayoutEditPersistence.openAfterExits(listOf(oldPersistence), newStore, scope, kind, player, types)
            val newLayout = if (blockedExit == null) openReplacement() else {
                val locked = if (blockedExit == "base") oldStore.path(scope, kind) else oldStore.presentationPath(scope, player, kind)
                FileChannel.open(locked.resolveSibling("${locked.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                    channel.lock().use { openReplacement() }
                }.also { assertEquals(LayoutWarning.SAVE_FAILED, oldStore.warning(oldLayout)) }
            }
            newLayout.resize(1000, 800)
            val newPersistence = LayoutEditPersistence(newLayout, { newStore }, { null })
            assertEquals(if (blockedExit == "display") listOf(4) else emptyList<Int>(),
                newPersistence.presentations.map { it.sourceInventoryIndex })
            if (blockedExit == "base") assertTrue(newLayout.shulkerPositions.isEmpty())
            else assertEquals(oldLayout.shulkerPositions, newLayout.shulkerPositions)
            val base = newStore.path(scope, kind)
            val display = newStore.presentationPath(scope, player, kind)
            val baseBytes = Files.readAllBytes(base)
            val displayBytes = Files.readAllBytes(display)
            fun saveBase() {
                newLayout.setMode(LayoutMode.EDIT)
                val controls = newLayout.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.instanceId
                assertTrue(newLayout.commitEdit(persist = { newPersistence.saveTarget(controls) }) {
                    newLayout.setVariant(controls, "compact_vertical")
                }, "an old in-process exit must not disable the replacement base file")
                newLayout.setMode(LayoutMode.USE)
            }
            fun saveDisplay() {
                val box = newLayout.activateCarriedContainer(newLayout.planCarriedContainerOpen(false)!!)!!
                assertTrue(newPersistence.savePresentations(mapOf(box.instanceId to 23), retainSources = setOf(23)),
                    "an old in-process exit must not disable the replacement display file")
            }
            if (firstSave == "base") {
                saveBase()
                assertArrayEquals(displayBytes, Files.readAllBytes(display), "a base edit writes only its own file")
                saveDisplay()
            } else {
                saveDisplay()
                assertArrayEquals(baseBytes, Files.readAllBytes(base), "a display edit writes only its own file")
                saveBase()
            }
            assertNull(newStore.warning(newLayout))
            val savedBase = Files.readAllBytes(base)
            val savedDisplay = Files.readAllBytes(display)
            repeat(3) {
                assertFalse(oldPersistence.savePending(), "the completed old exit must not retry its failed destination")
                assertArrayEquals(savedBase, Files.readAllBytes(base))
                assertArrayEquals(savedDisplay, Files.readAllBytes(display))
            }
            val reload = LayoutStore(directory)
            val reopened = reload.open(scope, kind, types, player)
            assertEquals(newPersistence.presentations, reload.carriedContainerPresentations(reopened))
            assertEquals("compact_vertical", reopened.moduleViews.single().variantId)
        }
    }

    @Test fun `exit captures committed displays after live editing is revoked and a failed write neither blocks close nor retries on rebuild`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("exit-failure-$kind")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val original = layout.captureCarriedContainerPresentation(box.instanceId)!!
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedContainerSourcePresentation(4, original))))
            assertTrue(store.saveEdit(layout))
            // Capture is not an explicit property edit: the host's live-edit source is gone.
            val persistence = LayoutEditPersistence(layout, { store }, { null })
            layout.setMode(LayoutMode.EDIT)
            assertTrue(layout.setVariant(box.instanceId, "untitled"))
            val committed = layout.captureCarriedContainerPresentation(box.instanceId)!!
            val rect = layout.visibleModuleViews.single { it.instanceId == box.instanceId }.displayBounds!!
            assertTrue(layout.mouseClicked(rect.left + 3, rect.top + 3, 0))
            assertTrue(layout.mouseDragged(rect.left + 21, rect.top + 12, 0))
            val file = store.presentationPath(scope, player, kind)
            val bytes = Files.readAllBytes(file)
            val expected = listOf(CarriedContainerSourcePresentation(4, committed))
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    assertFalse(persistence.savePresentations(mapOf(box.instanceId to 4)))
                    assertEquals(expected, persistence.presentations)
                    assertEquals(committed, layout.captureCarriedContainerPresentation(box.instanceId))
                    layout.close()
                    assertFalse(persistence.saveOnExit())
                    assertTrue(layout.moduleViews.none { it.type.isCarried })
                    assertEquals(LayoutWarning.SAVE_FAILED, store.warning(layout))
                }
            }
            repeat(3) {
                layout.resize(1000 + it, 800)
                assertFalse(persistence.savePending())
                assertArrayEquals(bytes, Files.readAllBytes(file))
            }
            // Explicit exit retry must still save: the failed attempt did not advance baseline.
            assertTrue(persistence.saveOnExit())
            val reload = LayoutStore(directory)
            assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)))
        }
    }

    @Test fun `joint reset preserves both destinations under a presentation lock and explicitly retries after an empty capture`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("reset-clear-$kind")
            val store = LayoutStore(directory)
            val types = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER)
            val layout = store.open(scope, kind, types, player).also { it.resize(801, 601) }
            val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val presentation = requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))
            val old = listOf(CarriedContainerSourcePresentation(12, presentation))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, old))
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutEditPersistence(layout, { store }, { null })
            val before = layout.moduleViews
            val revision = layout.layoutRevision
            val file = store.presentationPath(scope, player, kind)
            val bytes = Files.readAllBytes(file)
            val baseFile = store.path(scope, kind)
            val baseBytes = Files.readAllBytes(baseFile)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    assertFalse(persistence.resetLayout())
                    assertEquals(old, persistence.presentations)
                    assertFalse(persistence.savePresentations(retainSources = emptySet()))
                }
            }
            assertEquals(before, layout.moduleViews)
            assertEquals(revision, layout.layoutRevision)
            assertArrayEquals(bytes, Files.readAllBytes(file))
            assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))

            assertTrue(persistence.resetLayout())
            assertTrue(persistence.presentations.isEmpty())
            assertTrue(store.carriedContainerPresentations(layout).isEmpty())
            assertFalse(persistence.savePending())
            layout.close()
            assertTrue(persistence.saveOnExit())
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
        val persistence = LayoutEditPersistence(layout, { store }, { null })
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
        val persistence = LayoutEditPersistence(layout, { store }, { null })
        layout.resetToDefaultLayout()
        val file = store.presentationPath(scope, player)
        val original = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { assertFalse(persistence.savePending()) }
        }
        repeat(3) { assertFalse(persistence.savePending()) }
        assertArrayEquals(original, Files.readAllBytes(file), "passive rebuilds must not retry failed IO")
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(false))))
        assertTrue(persistence.savePresentations(mapOf(box.instanceId to 23)))
        val expected = persistence.presentations
        layout.close()
        assertTrue(persistence.saveOnExit())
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
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedContainerSourcePresentation(4, original))))
        assertTrue(store.saveEdit(layout))
        val bytes = Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY))
        layout.setMode(LayoutMode.EDIT)
        var liveBinding = true
        val persistence = LayoutEditPersistence(layout, { store }, { if (liveBinding && it == box.instanceId) 4 else null })
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        select(panel, layout, box.instanceId)
        val file = store.presentationPath(scope, player, LayoutKind.SHARED_OVERLAY)
        val originalBytes = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled")) }
        }
        assertEquals(original, layout.captureCarriedContainerPresentation(box.instanceId))
        assertEquals(original, persistence.presentation(4))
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
