package com.nullsora.latticeui.client.editing
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.resetLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.layout.LayoutWarning
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.host.openTitleProperties
import com.nullsora.latticeui.client.host.titleInput
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.DisplayVariant
import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.InstancePolicy
import com.nullsora.latticeui.api.ModuleDefinition
import com.nullsora.latticeui.api.ModuleGridSize
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.ModuleTitleDisplay

import com.nullsora.latticeui.client.rendering.ModuleTitleSwitch
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.client.support.chooseInPlace
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.client.support.withReadOnlyFile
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
    private val scope = LayoutEnvironment.multiplayer("host-edit.example")
    private val player = UUID.fromString("00000000-0000-0000-0000-000000000025")

    private fun bind(tabs: CarriedContainerTabs, view: ModuleView, source: Int): State {
        val grant = State(source + 1L, source + 1L, playerMain(source), 0,
            if (view.type == ModuleType.CARRIED_ENDER) CarriedKind.ENDER else CarriedKind.SHULKER, bankId = source, epoch = 1)
        assertNotNull(tabs.activate(view.instanceId, grant))
        return grant
    }

    @Test fun `only a matching right short press on the title opens properties in both layouts`() {
        val registry = ModuleRegistry.Builder(includeBuiltIns = false).apply {
            register(ModuleDefinition("test:secondary", "test.secondary", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", "test.default", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
        }.freeze()
        for (kind in LayoutKind.entries) for (button in 0..1) {
            val store = EditingTestModule.store(root.resolve("target-click-$kind-$button"))
            val types = listOf(EditingTestModule.type) + registry.types
            val layout = store.open(scope, kind, types, player).also {
                it.resize(900, 600)
            }
            assertNotNull(layout.addModule(registry.types.single()))
            assertTrue(store.saveEdit(layout))
            val bytes = Files.readAllBytes(store.path(scope, kind))
            val before = layout.moduleViews
            val ui = LayoutUiSession(layout)
            ui.syncGeometry(900, 600)
            for (target in before) {
                val hit = layout.titleInput(target.instanceId, 900, 600, button)
                assertTrue(ui.pressTitle(hit.title, hit.x, hit.y, button))
                assertNull(ui.moduleTarget, "press alone must not open properties")
                assertEquals(LayoutMode.USE, layout.mode)
                assertTrue(ui.mouseDragged(hit.x + 100, hit.y + 100, 1 - button))
                assertTrue(ui.mouseReleased(hit.x, hit.y, 1 - button, hit.title))
                assertEquals(button, ui.capturedButton, "the other button cannot finish this gesture")
                assertNull(ui.moduleTarget)
                assertTrue(ui.mouseReleased(hit.x + 1, hit.y, button, hit.title))
                assertEquals(target.instanceId.takeIf { button == 1 }, ui.moduleTarget)
                assertEquals(button == 1, ui.inPlaceVisible)
                assertFalse(ui.mouseReleased(hit.x, hit.y, button, hit.title))
                ui.collapseInPlace()
                assertEquals(LayoutMode.USE, layout.mode)
            }
            assertEquals(before, layout.moduleViews)
            assertArrayEquals(bytes, Files.readAllBytes(store.path(scope, kind)))
        }
    }

    @Test fun `only a legal primary drag shows the grid and saves movement`() {
        for (kind in LayoutKind.entries) {
            val store = EditingTestModule.store(root.resolve("secondary-drag-$kind"))
            val types = listOf(EditingTestModule.type, ModuleType.CARRIED_SHULKER)
            val layout = store.open(scope, kind, types, player).also { it.resize(900, 600) }
            assertNotNull(layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!))
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
            val saves = mutableListOf<String>()
            val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { id -> saves.add(id); persistence.saveTarget(id) })
            panel.syncGeometry(900, 600)
            val first = layout.moduleViews.single { it.type == EditingTestModule.type }
            val hit = layout.titleInput(first.instanceId, 900, 600, 0)
            val (x, y) = hit.x to hit.y
            val before = layout.moduleViews
            val bytes = Files.readAllBytes(store.path(scope, kind))
            assertTrue(panel.pressTitle(hit.title, x, y, 1))
            assertTrue(panel.mouseReleased(x + 18, y + 9, 1, hit.title))
            assertTrue(panel.pressTitle(hit.title, x, y, 1))
            assertTrue(panel.mouseDragged(x + 18, y + 9, 1))
            assertFalse(panel.showGrid)
            assertTrue(panel.mouseReleased(x, y, 1, hit.title))
            assertFalse(panel.modulePanelOpen)
            assertNull(panel.gridReferenceInstanceId)
            assertEquals(before, layout.moduleViews)
            panel.openTitleProperties(layout, first.instanceId, 900, 600)
            assertFalse(panel.showGrid, "properties edit does not show the grid")
            assertTrue(panel.handleEscape())
            assertTrue(panel.pressTitle(hit.title, x, y, 0))
            assertFalse(panel.showGrid, "press without movement does not show the grid")
            assertTrue(panel.mouseDragged(-100.0, -100.0, 0))
            assertTrue(panel.showGrid)
            assertTrue(panel.mouseReleased(-100.0, -100.0, 0))
            assertFalse(panel.showGrid)
            assertEquals(LayoutMode.USE, layout.mode)
            assertEquals(before, layout.moduleViews)
            assertTrue(saves.isEmpty(), "an illegal drop cannot invoke persistence")
            assertArrayEquals(bytes, Files.readAllBytes(store.path(scope, kind)))
            assertTrue(panel.pressTitle(hit.title, x, y, 0))
            assertTrue(panel.mouseDragged(x + 18, y + 9, 0))
            assertTrue(panel.showGrid)
            assertFalse(panel.modulePanelOpen)
            assertTrue(panel.mouseReleased(x + 18, y + 9, 0))
            assertFalse(panel.showGrid)
            assertFalse(panel.modulePanelOpen)
            assertEquals(LayoutMode.USE, layout.mode)
            assertEquals(listOf(first.instanceId), saves)
            val moved = layout.moduleViews.single { it.instanceId == first.instanceId }
            assertEquals(GridOffset(first.gridOffset.x + 2, first.gridOffset.y + 1), moved.gridOffset)
            assertEquals(moved.gridOffset, store.open(scope, kind, types, player).moduleViews.single().gridOffset)
        }
    }

    @Test fun `a fresh title drag after dismissing another target saves only its actual destination`() {
        for (kind in LayoutKind.entries) for (carriedTarget in listOf(false, true))
            for (outcome in listOf("saved", "cancelled", "locked")) {
                val directory = root.resolve("primary-target-$kind-$carriedTarget-$outcome")
                val store = EditingTestModule.store(directory)
                val types = listOf(EditingTestModule.type, ModuleType.CARRIED_SHULKER)
                val layout = store.open(scope, kind, types, player).also { it.resize(900, 600) }
                val carried = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
                val carriedId = carried.instanceId
                val ordinaryId = layout.moduleViews.single { it.type == EditingTestModule.type }.instanceId
                fun bounds(id: String) = requireNotNull(layout.visibleModuleViews.single { it.instanceId == id }.displayBounds)
                val setup = ManagementPanel(layout, {}, {})
                setup.syncGeometry(900, 600)
                // Separate real targets so the next press really is outside the old panel.
                for ((id, x, y) in listOf(Triple(ordinaryId, 102.0, 102.0), Triple(carriedId, 602.0, 352.0))) {
                    val rect = bounds(id)
                    dragTitle(setup, layout, id, x - 2 - rect.left, y - 2 - rect.top, 900, 600)
                }
                assertTrue(store.saveEdit(layout))
                assertTrue(store.saveCarriedContainerPresentationsEdit(layout,
                    listOf(CarriedGroupPresentation(playerMain(4), requireNotNull(layout.captureCarriedContainerPresentation(carriedId))))))
                val tabs = CarriedContainerTabs(layout)
                bind(tabs, carried, 4)
                val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
                val saveTargets = mutableListOf<String>()
                val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { id ->
                    saveTargets += id
                    persistence.saveTarget(id)
                })
                panel.syncGeometry(900, 600)
                val targetId = if (carriedTarget) carriedId else ordinaryId
                val oldId = if (carriedTarget) ordinaryId else carriedId
                select(panel, layout, oldId, 900, 600)
                assertNotNull(panel.inPlacePointerBounds)
                val before = layout.moduleViews
                val target = before.single { it.instanceId == targetId }
                val hit = layout.titleInput(targetId, 900, 600, 0)
                val (x, y) = hit.x to hit.y
                assertFalse(panel.blocksPointer(x, y), "the press must really reach the new module")
                val baseFile = store.path(scope, kind)
                val displayFile = store.presentationPath(scope, player, kind)
                val baseBytes = Files.readAllBytes(baseFile)
                val displayBytes = Files.readAllBytes(displayFile)
                val revision = layout.layoutRevision
                assertTrue(panel.mouseClicked(x, y, 0))
                assertTrue(panel.mouseReleased(x, y, 0, hit.title))
                assertNull(panel.gridReferenceInstanceId, "the first press only dismisses the previous properties")
                assertEquals(LayoutMode.USE, layout.mode)
                assertTrue(panel.pressTitle(hit.title, x, y, 0))
                assertTrue(panel.mouseReleased(x + 18, y + 9, 1))
                assertTrue(panel.hasPointerCapture, "a wrong-button release cannot drop the new target")
                assertTrue(panel.mouseDragged(x + 18, y + 9, 0))
                assertEquals(targetId, panel.gridReferenceInstanceId)
                assertNull(panel.inPlacePointerBounds)
                if (outcome == "cancelled") panel.cancelInput()
                val destination = if (carriedTarget) displayFile else baseFile
                if (outcome == "locked") {
                    FileChannel.open(destination.resolveSibling("${destination.fileName}.lock"),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                        channel.lock().use { assertTrue(panel.mouseReleased(x + 18, y + 9, 0)) }
                    }
                } else assertTrue(panel.mouseReleased(x + 18, y + 9, 0))
                assertFalse(panel.mouseReleased(x + 18, y + 9, 0))
                assertFalse(panel.hasPointerCapture)
                assertEquals(LayoutMode.USE, layout.mode)
                assertEquals(if (outcome == "cancelled") emptyList<String>() else listOf(targetId), saveTargets,
                    "the previous property target must never select the persistence destination")
                if (outcome != "saved") {
                    assertEquals(before, layout.moduleViews)
                    assertEquals(revision, layout.layoutRevision)
                    assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))
                    assertArrayEquals(displayBytes, Files.readAllBytes(displayFile))
                    assertFalse(persistence.savePending(), "cancelled or rolled-back previews leave no deferred save")
                } else {
                    val moved = layout.moduleViews.single { it.instanceId == targetId }
                    assertEquals(GridOffset(target.gridOffset.x + 2, target.gridOffset.y + 1), moved.gridOffset)
                    assertEquals(before.single { it.instanceId == oldId }, layout.moduleViews.single { it.instanceId == oldId })
                    val reloadedStore = EditingTestModule.store(directory)
                    val reloaded = reloadedStore.open(scope, kind, types, player)
                    if (carriedTarget) {
                        assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))
                        assertEquals(layout.captureCarriedContainerPresentation(carriedId),
                            reloadedStore.carriedContainerPresentations(reloaded).single().presentation)
                    } else {
                        assertArrayEquals(displayBytes, Files.readAllBytes(displayFile))
                        assertEquals(moved.gridOffset, reloaded.moduleViews.single().gridOffset)
                    }
                }
            }
    }

    @Test fun `both target buttons retain cancelled releases across every editing lifetime boundary`() {
        for (kind in LayoutKind.entries) for (button in 0..1) for (boundary in listOf(
            "cancel", "viewport", "layout-geometry", "revision", "target", "replacement", "close", "nonfinite",
        )) {
            if (boundary == "layout-geometry" && button != 0) continue // No layout preview until a primary drag.
            val store = EditingTestModule.store(root.resolve("release-$kind-$button-$boundary"))
            val layout = store.open(scope, kind, listOf(EditingTestModule.type, ModuleType.CARRIED_SHULKER), player)
                .also { it.resize(900, 600) }
            val target = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            assertTrue(store.saveEdit(layout))
            val ui = LayoutUiSession(layout)
            ui.syncGeometry(900, 600)
            val hit = layout.titleInput(target.instanceId, 900, 600, button)
            val (x, y) = hit.x to hit.y
            assertTrue(ui.pressTitle(hit.title, x, y, button))
            assertTrue(ui.mouseDragged(x + 100, y + 100, 1 - button), "wrong-button movement is consumed but cannot advance the gesture")
            when (boundary) {
                "cancel" -> ui.cancelInput()
                "viewport" -> ui.syncGeometry(901, 601)
                "layout-geometry" -> {
                    assertTrue(ui.mouseDragged(x + 18, y + 9, 0))
                    assertTrue(layout.hasInputCapture)
                    layout.resize(901, 601)
                }
                "revision" -> {
                    layout.setMode(LayoutMode.EDIT)
                    assertTrue(layout.setTitleDisplay(target.instanceId, ModuleTitleDisplay.ON_HOVER))
                    layout.setMode(LayoutMode.USE)
                }
                "target" -> assertTrue(layout.endCarriedContainer(target.instanceId))
                "replacement" -> assertTrue(layout.resetToDefaultLayout())
                "close" -> ui.close()
                "nonfinite" -> assertTrue(ui.mouseDragged(Double.NaN, y, button))
            }
            ui.validate()
            val afterBoundary = layout.moduleViews
            assertNull(ui.capturedButton, "$kind/$button/$boundary")
            assertFalse(ui.mouseReleased(x, y, 1 - button))
            if (boundary == "close") {
                assertTrue(ClientModuleInputRetirement.consumeMouseRelease(button))
            } else assertTrue(ui.mouseReleased(x, y, button, hit.title), "old $kind/$button/$boundary release must not reach inventory")
            assertFalse(ui.mouseReleased(x, y, button), "the cancelled release is consumed only once")
            assertFalse(ui.inPlaceVisible)
            assertEquals(afterBoundary, layout.moduleViews)
        }
    }

    @Test fun `module content and middle button on title never enter editing`() {
        for (kind in LayoutKind.entries) {
            val layout = EditingTestModule.layout(kind).also { it.resize(900, 600) }
            val ui = LayoutUiSession(layout)
            ui.syncGeometry(900, 600)
            val rect = requireNotNull(layout.moduleViews.single().displayBounds)
            val x = rect.left + 4; val y = rect.top + 4
            for (button in 0..2) {
                assertFalse(ui.mouseClicked(x, y, button))
                assertFalse(ui.mouseReleased(x, y, button))
                assertNull(ui.moduleTarget)
                assertFalse(ui.inPlaceVisible)
            }
            val hit = layout.titleInput(layout.moduleViews.single().instanceId, 900, 600, 2)
            assertFalse(ui.pressTitle(hit.title, hit.x, hit.y, 2))
            assertFalse(ui.mouseReleased(hit.x, hit.y, 2, hit.title))
            assertNull(ui.moduleTarget)
            assertFalse(ui.inPlaceVisible)
        }
    }

    @Test fun `title minus accepts an idle cursor stack but never a busy press, a page close or a mismatched release`() {
        for (kind in LayoutKind.entries) {
            val layout = EditingTestModule.layout(kind, ModuleType.CARRIED_SHULKER).also { it.resize(801, 601) }
            val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            var idle = false
            val minimized = mutableListOf<String>()
            lateinit var panel: ManagementPanel
            panel = ManagementPanel(layout, {}, {}, protectionEditAllowed = { false }, carriedPageCount = { 3 },
                minimizeAllowed = { idle }, minimizeModule = {
                    assertFalse(panel.hasPointerCapture)
                    assertTrue(layout.minimizeModule(it))
                    minimized += it
                }, closeModule = { error("never close a group on a minus press") })
            panel.syncGeometry(801, 601)
            for (view in layout.visibleModuleViews.toList()) {
                val title = layout.titleInput(view.instanceId, 801, 601, 0).title
                val minus = requireNotNull(title.minimize)
                val close = requireNotNull(title.close)
                val x = minus.left + 2
                val y = minus.top + 2
                if (view == box) assertFalse(panel.pressTitle(title, title.tabBounds.right - 1, y, 0))
                idle = false
                assertTrue(panel.pressTitle(title, x, y, 0))
                assertFalse(panel.hasPointerCapture)
                idle = true
                assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0))
                assertTrue(panel.pressTitle(title, x, y, 0))
                assertTrue(panel.mouseDragged(close.left + 2, y, 0))
                assertFalse(panel.showGrid)
                assertTrue(panel.mouseReleased(close.left + 2, y, 0, title))
                assertTrue(panel.pressTitle(title, x, y, 0))
                idle = false
                assertTrue(panel.mouseReleased(x, y, 0, title))
                assertTrue(layout.isModuleExpanded(view.instanceId))
                idle = true
                assertTrue(panel.pressTitle(title, x, y, 0))
                assertTrue(panel.mouseReleased(x, y, 1, title))
                assertTrue(panel.hasPointerCapture)
                assertTrue(panel.mouseReleased(x, y, 0, title))
                assertFalse(panel.mouseReleased(x, y, 0, title))
                assertEquals(LayoutMode.USE, layout.mode)
                assertFalse(layout.isModuleExpanded(view.instanceId))
            }
            assertEquals(listOf(EditingTestModule.type, ModuleType.CARRIED_SHULKER), layout.minimizedModuleViews.map { it.type })
            assertEquals(layout.minimizedModuleViews.map { it.instanceId }, minimized)
        }
    }

    @Test fun `busy title input is fenced and the next idle press can edit`() {
        for (kind in LayoutKind.entries) for (button in 0..1) {
            val layout = EditingTestModule.layout(kind).also { it.resize(801, 601) }
            var busy = true
            val pendingSaves = mutableListOf<String>()
            val panel = ManagementPanel(layout, {}, {}, protectionEditAllowed = { !busy },
                saveLayoutEdit = { pendingSaves.add(it); true })
            val original = layout.visibleModuleViews.single()
            panel.syncGeometry(801, 601)
            val hit = layout.titleInput(original.instanceId, 801, 601, button)
            ClientModuleInputRetirement.newMousePress(button)
            assertTrue(panel.pressTitle(hit.title, hit.x, hit.y, button))
            assertFalse(panel.hasPointerCapture, "a rejection must not steal an existing native gesture")
            assertFalse(panel.mouseDragged(hit.x + 18, hit.y + 9, button))
            busy = false
            assertTrue(ClientModuleInputRetirement.consumeMouseRelease(button), "the event-level fence owns only the rejected release")
            assertFalse(ClientModuleInputRetirement.consumeMouseRelease(button))
            assertEquals(LayoutMode.USE, layout.mode)
            assertEquals(original, layout.visibleModuleViews.single())
            assertTrue(pendingSaves.isEmpty())
            assertFalse(panel.modulePanelOpen)
            assertFalse(panel.showGrid)
            assertFalse(panel.mouseReleased(hit.x, hit.y, button, hit.title))
            select(panel, layout, original.instanceId)
            assertTrue(panel.modulePanelOpen, "a rejected press cannot block the next physical gesture")
        }
    }

    @Test fun `any outside mouse button closes properties without starting a second title gesture`() {
        for (kind in LayoutKind.entries) for (button in 0..2) {
            val layout = EditingTestModule.layout(kind, ModuleType.CARRIED_SHULKER)
                .also { it.resize(900, 600) }
            val panel = ManagementPanel(layout, {}, {})
            panel.syncGeometry(900, 600)
            val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val ordinary = layout.visibleModuleViews.single { it.type == EditingTestModule.type }
            val initial = requireNotNull(box.displayBounds)
            dragTitle(panel, layout, box.instanceId, 600.0 - initial.left, 360.0 - initial.top, 900, 600)
            select(panel, layout, ordinary.instanceId, 900, 600)
            val hit = layout.titleInput(box.instanceId, 900, 600, button)
            assertFalse(panel.blocksPointer(hit.x, hit.y))
            assertTrue(panel.mouseScrolled(hit.x, hit.y, -1.0))
            assertTrue(panel.modulePanelOpen, "wheel outside keeps the panel")
            val before = layout.moduleViews
            assertTrue(panel.mouseClicked(hit.x, hit.y, button))
            assertEquals(LayoutMode.USE, layout.mode)
            assertFalse(panel.modulePanelOpen)
            assertTrue(panel.mouseDragged(hit.x + 18, hit.y + 9, button))
            assertTrue(panel.mouseReleased(hit.x, hit.y, button, hit.title))
            assertFalse(panel.mouseReleased(hit.x, hit.y, button, hit.title))
            assertFalse(panel.modulePanelOpen, "right-button dismissal does not open the next title")
            assertEquals(before, layout.moduleViews, "left-button dismissal does not start a drag")
            select(panel, layout, box.instanceId, 900, 600)
        }
    }

    @Test fun `replacement failure never calls activity cleanup before the joint local commit`() {
        for (kind in LayoutKind.entries) for (operation in listOf("reset", "import")) {
            val store = EditingTestModule.store(root.resolve("joint-$kind-$operation"))
            val layout = store.open(scope, kind, playerId = player).also { it.resize(900, 600) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val records = listOf(CarriedGroupPresentation(playerMain(20), layout.captureCarriedContainerPresentation(box.instanceId)!!))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
            assertTrue(store.saveEdit(layout))
            val otherKind = LayoutKind.entries.single { it != kind }
            val otherLayout = store.open(scope, otherKind, playerId = player)
            assertTrue(store.saveCarriedContainerPresentationsEdit(otherLayout, records))
            val otherPersistence = LayoutPresentationPersistence(otherLayout, { store }, CarriedContainerTabs(otherLayout))
            assertEquals(records, otherPersistence.presentations)
            assertTrue(otherLayout.moduleViews.none { it.type.isCarried }, "loading display records grants no activity")
            val exported = store.exportLayout(layout) as LayoutTransferResult.Exported
            var cleanups = 0
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout), replaceActivities = {
                    cleanups++
                    assertTrue(store.carriedContainerPresentations(layout).isEmpty())
                })
            val before = layout.moduleViews
            val identities = before.associate { it.instanceId to layout.instanceById(it.instanceId) }
            val ordinaryId = before.single { it.type == EditingTestModule.type }.instanceId
            val panel = ManagementPanel(layout, {}, {})
            select(panel, layout, ordinaryId)
            val file = store.path(scope, kind)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    if (operation == "reset") assertFalse(persistence.resetLayout())
                    else assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED), persistence.importLayout(exported.path.fileName.toString()))
                    assertEquals(0, cleanups)
                    assertEquals(before, layout.moduleViews)
                    identities.forEach { (id, instance) -> assertSame(instance, layout.instanceById(id)) }
                    panel.validation()
                    assertEquals(ordinaryId, panel.gridReferenceInstanceId, "failed replacement retains the exact selected instance")
                    assertEquals(records, persistence.presentations)
                }
            }
            if (operation == "reset") assertTrue(persistence.resetLayout())
            else assertTrue(persistence.importLayout(exported.path.fileName.toString()) is LayoutTransferResult.Imported)
            assertEquals(1, cleanups)
            panel.validation()
            assertNull(panel.gridReferenceInstanceId, "successful same-ID replacement cannot adopt the old editing target")
            assertEquals(records, otherPersistence.presentations)
            assertEquals(records, store.carriedContainerPresentations(otherLayout))
            val reopened = EditingTestModule.store(root.resolve("joint-$kind-$operation"))
            assertTrue(reopened.carriedContainerPresentations(reopened.open(scope, kind, playerId = player)).isEmpty())
        }
    }

    private fun press(panel: ManagementPanel, button: Button) {
        assertTrue(button.visible && button.active)
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
    }

    @Test fun `USE file selection and confirmation reach joint import without changing mode or retiring activity on failure`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("use-import-$kind")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, playerId = player).also { it.resize(900, 600) }
            val exported = store.exportLayout(layout) as LayoutTransferResult.Exported
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val records = listOf(CarriedGroupPresentation(playerMain(20), layout.captureCarriedContainerPresentation(box.instanceId)!!))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
            assertTrue(store.saveEdit(layout))
            val other = store.open(scope, LayoutKind.entries.single { it != kind }, playerId = player)
            assertTrue(store.saveCarriedContainerPresentationsEdit(other, records))
            var cleanups = 0
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout), replaceActivities = {
                assertTrue(store.carriedContainerPresentations(layout).isEmpty())
                cleanups++
            })
            var result: LayoutTransferResult? = null
            val buttons = mutableListOf<Button>()
            lateinit var panel: ManagementPanel
            fun rebuild() { buttons.clear(); panel.rebuild(900, 600) { it.also(buttons::add) } }
            panel = ManagementPanel(layout, ::rebuild, {},
                exportFileName = { exported.path.fileName.toString() }, listTransferFiles = store::listTransferFiles,
                importLayout = { persistence.importLayout(it).also { imported -> result = imported } })
            fun action(key: String) = press(panel, buttons.single { it.message == Component.translatable(key) })
            panel.toggleOpen(); rebuild()
            action("screen.latticeui.transfer.open")
            press(panel, buttons.single { it.message == Component.literal(exported.path.fileName.toString()) })
            action("screen.latticeui.transfer.import")
            val before = layout.moduleViews
            val file = store.path(scope, kind)
            val bytes = Files.readAllBytes(file)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    action("screen.latticeui.transfer.confirm")
                    assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED), result)
                    assertEquals(LayoutMode.USE, layout.mode)
                    assertEquals(ManagementPage.TRANSFER, panel.page)
                    assertTrue(panel.isOpen)
                    assertEquals(before, layout.moduleViews)
                    assertEquals(records, persistence.presentations)
                    assertArrayEquals(bytes, Files.readAllBytes(file))
                    assertEquals(0, cleanups)
                }
            }
            action("screen.latticeui.transfer.import")
            action("screen.latticeui.transfer.confirm")
            assertTrue(result is LayoutTransferResult.Imported)
            assertEquals(LayoutMode.USE, layout.mode)
            assertEquals(1, cleanups)
            assertTrue(persistence.presentations.isEmpty())
            assertEquals(records, store.carriedContainerPresentations(other))
            val reopened = LayoutStore(directory)
            assertTrue(reopened.carriedContainerPresentations(reopened.open(scope, kind, playerId = player)).isEmpty())
        }
    }

    @Test fun `collapsing transfer preserves the scrolled selection but retires confirmation and its press`() {
        val store = LayoutStore(root.resolve("transfer-navigation"))
        val layout = store.open(scope, LayoutKind.BACKPACK, playerId = player).also { it.resize(400, 220) }
        assertTrue(store.saveEdit(layout))
        repeat(7) { assertTrue(store.exportLayout(layout) is LayoutTransferResult.Exported) }
        val files = store.listTransferFiles()
        assertEquals(7, files.size)
        val chosen = files[5]
        val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
        var imports = 0
        var listings = 0
        val buttons = mutableListOf<Button>()
        lateinit var panel: ManagementPanel
        fun rebuild() { buttons.clear(); panel.rebuild(400, 220) { it.also(buttons::add) } }
        panel = ManagementPanel(layout, ::rebuild, {},
            exportFileName = { store.exportPath(layout)?.fileName?.toString() },
            listTransferFiles = { listings++; store.listTransferFiles() },
            importLayout = { imports++; persistence.importLayout(it) })
        fun reveal(message: Component): Button {
            repeat(60) {
                rebuild()
                val button = buttons.single { it.message == message }
                if (button.visible) return button
                panel.mouseScrolled(300.0, 90.0, if (button.y < 28) 1.0 else -1.0)
            }
            error("Unreachable transfer action: $message")
        }
        fun action(key: String) = press(panel, reveal(Component.translatable(key)))
        fun browserState() = buttons.filter { button ->
            files.any { button.message == Component.literal(it) || button.message == Component.literal("● $it") } ||
                button.message == Component.translatable("screen.latticeui.manage.previous") ||
                button.message == Component.translatable("screen.latticeui.manage.next")
        }.map { Triple(it.message, it.y, it.active) }
        panel.toggleOpen(); rebuild()
        action("screen.latticeui.transfer.open")
        action("screen.latticeui.manage.next")
        press(panel, reveal(Component.literal(chosen)))
        action("screen.latticeui.transfer.import")
        val oldConfirm = reveal(Component.translatable("screen.latticeui.transfer.confirm"))
        val browsing = browserState()
        val before = layout.moduleViews
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        assertTrue(panel.capturePointerIfInside(oldConfirm.x + 1.0, oldConfirm.y + 1.0, 0))
        panel.toggleOpen(); rebuild()
        assertTrue(panel.mouseReleased(oldConfirm.x + 1.0, oldConfirm.y + 1.0, 0))
        assertFalse(panel.mouseReleased(oldConfirm.x + 1.0, oldConfirm.y + 1.0, 0))
        assertFalse(oldConfirm.visible)
        assertFalse(withNativeWidgetAudio { oldConfirm.mouseClicked(oldConfirm.x + 1.0, oldConfirm.y + 1.0, 0) })
        assertFalse(panel.isOpen)
        assertEquals(LayoutMode.USE, layout.mode)
        assertEquals(ManagementPage.TRANSFER, panel.page)
        assertTrue(buttons.isEmpty())
        panel.toggleOpen(); rebuild()
        assertEquals(browsing, browserState())
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.transfer.confirm") })
        assertEquals(1, listings, "visibility changes retain the valid browser rather than reload it")
        assertEquals(0, imports)
        assertEquals(before, layout.moduleViews)
        assertArrayEquals(bytes, Files.readAllBytes(file))
        action("screen.latticeui.transfer.import")
        assertEquals(0, imports, "the retained selection still requires a fresh second confirmation")
        action("screen.latticeui.transfer.confirm")
        assertEquals(1, imports)
        assertEquals(LayoutMode.USE, layout.mode)
    }

    @Test fun `public USE management confirms a persisted reset without changing mode`() {
        val store = EditingTestModule.store(root.resolve("use-reset"))
        val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
        val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
        val idle = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
        val ender = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        assertTrue(layout.endCarriedContainer(idle.instanceId))
        assertTrue(layout.endCarriedContainer(ender.instanceId))
        val presentation = layout.captureCarriedContainerPresentation(box.instanceId)!!
        val records = listOf(CarriedGroupPresentation(playerMain(20), presentation))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.setVariant(layout.moduleViews.single { it.type == EditingTestModule.type }.instanceId, "compact"))
        layout.setMode(LayoutMode.USE)
        assertTrue(store.saveEdit(layout))
        val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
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
        assertEquals("roomy", reload.moduleViews.single().variantId)
    }

    @Test fun `failed public reset and import preserve source displays through rebuild passive saves and close under the same base lock`() {
        for (operation in listOf("reset", "import")) {
            val directory = root.resolve("failed-rebuild-$operation")
            val store = EditingTestModule.store(directory)
            val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val idle = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
            assertTrue(layout.endCarriedContainer(idle.instanceId))
            val presentation = layout.captureCarriedContainerPresentation(box.instanceId)!!
            val records = listOf(CarriedGroupPresentation(playerMain(20), presentation))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
            val transfer = store.exportLayout(layout) as LayoutTransferResult.Exported
            layout.setMode(LayoutMode.EDIT)
            assertTrue(layout.setVariant(layout.moduleViews.single { it.type == EditingTestModule.type }.instanceId, "compact"))
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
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
                    val reload = EditingTestModule.store(directory)
                    val reopened = reload.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
                    assertEquals(records, reload.carriedContainerPresentations(reopened))
                    assertEquals(positions, reopened.shulkerPositions)
                    assertEquals("compact", reopened.moduleViews.single().variantId)
                    assertArrayEquals(baseBytes, Files.readAllBytes(baseFile))
                    assertArrayEquals(displayBytes, Files.readAllBytes(displayFile))
                }
            }
        }
    }

    private fun select(panel: ManagementPanel, layout: LayoutSession, id: String, width: Int = 801, height: Int = 601) {
        panel.openTitleProperties(layout, id, width, height)
        assertNotNull(panel.inPlacePointerBounds)
    }

    private fun dragTitle(panel: ManagementPanel, layout: LayoutSession, id: String, dx: Double, dy: Double,
                          width: Int = 801, height: Int = 601) {
        panel.syncGeometry(width, height)
        val hit = layout.titleInput(id, width, height, 0)
        assertTrue(panel.pressTitle(hit.title, hit.x, hit.y, 0))
        assertTrue(panel.mouseDragged(hit.x + dx, hit.y + dy, 0))
        assertTrue(panel.mouseReleased(hit.x + dx, hit.y + dy, 0))
    }

    @Test fun `ordinary in place minimize and remove explicitly roll back locked saves then retire the target after durable retry`() {
        for (action in listOf("minimize", "remove")) {
            val directory = root.resolve("action-$action")
            val store = LayoutStore(directory)
            val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CRAFTING), player)
                .also { it.resize(801, 601) }
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
            val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget,
                saveModuleAction = persistence::saveModuleAction)
            val original = layout.moduleViews.single()
            select(panel, layout, original.instanceId)
            val minimize = panel.inPlaceWidgets.filterIsInstance<Button>().single {
                it.message == Component.translatable("screen.latticeui.manage.minimize")
            }
            val remove = panel.inPlaceWidgets.filterIsInstance<Button>().single {
                it.message == Component.translatable("screen.latticeui.manage.remove")
            }
            assertTrue(minimize.visible && remove.visible && minimize.active && remove.active)
            assertEquals(minimize.y, remove.y, "ordinary target actions share a single row")
            assertEquals(minimize.height, remove.height)
            assertTrue(minimize.x + minimize.width < remove.x, "the two visible actions do not overlap")
            val panelBounds = requireNotNull(panel.inPlacePointerBounds)
            assertTrue(minimize.x >= panelBounds.left && remove.x + remove.width <= panelBounds.right)
            fun actionButton() = panel.inPlaceWidgets.filterIsInstance<Button>().single {
                it.message == Component.translatable("screen.latticeui.manage.$action")
            }
            val file = store.path(scope, LayoutKind.BACKPACK)
            val bytes = Files.readAllBytes(file)
            val revision = layout.layoutRevision
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { press(panel, actionButton()) }
            }
            assertEquals(original, layout.moduleViews.single())
            assertEquals(revision, layout.layoutRevision)
            assertArrayEquals(bytes, Files.readAllBytes(file))
            assertEquals(original.instanceId, panel.gridReferenceInstanceId)
            assertEquals(Component.translatable("screen.latticeui.inplace.save_failed"), panel.inPlaceStatus)
            val oldWidgets = panel.inPlaceWidgets.toList()
            press(panel, actionButton())
            assertNull(panel.gridReferenceInstanceId)
            assertNull(panel.inPlacePointerBounds)
            assertTrue(oldWidgets.none { it.visible || it.isFocused })
            val reopened = LayoutStore(directory).open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CRAFTING), player)
            if (action == "minimize") {
                assertTrue(layout.moduleViews.single().isMinimized)
                assertEquals(original.instanceId, reopened.minimizedModuleViews.single().instanceId)
                assertTrue(store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CRAFTING),
                    UUID.randomUUID()).minimizedModuleViews.isEmpty())
            } else {
                assertTrue(layout.moduleViews.isEmpty())
                assertTrue(reopened.moduleViews.isEmpty())
            }
            assertFalse(persistence.savePending(), "successful explicit action has no deferred persistence debt")
        }
    }

    @Test fun `in place minimize keeps the carried group and commits only its display record`() {
        for (kind in LayoutKind.entries) {
            val store = LayoutStore(root.resolve("minimize-group-$kind"))
            val layout = store.open(scope, kind, listOf(ModuleType.CARRIED_SHULKER), player).also { it.resize(801, 601) }
            val group = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            assertTrue(persistence.rememberOpen(bind(tabs, group, 4)))
            assertTrue(store.saveEdit(layout))
            val original = persistence.presentations.single()
            val base = Files.readAllBytes(store.path(scope, kind))
            val panel = ManagementPanel(layout, {}, {}, saveModuleAction = persistence::saveModuleAction,
                organizeCarriedTabs = { error("not a tab edit") }, endCarriedContainer = { _, _ -> error("not a close") })
            select(panel, layout, group.instanceId)
            fun button(key: String) = panel.inPlaceWidgets.filterIsInstance<Button>().single {
                it.message == Component.translatable("screen.latticeui.$key") }
            val minimize = button("manage.minimize")
            assertTrue(button("carried_tabs.manage").y < minimize.y)
            assertEquals(minimize.y, button("manage.remove").y)
            press(panel, minimize)
            assertEquals(LayoutMode.USE, layout.mode)
            assertNull(panel.gridReferenceInstanceId)
            assertNotNull(tabs.group(group.instanceId))
            val order = layout.minimizedModuleViews.single().minimizedOrder
            assertTrue(order > 0)
            assertEquals(original.copy(minimizedOrder = order), store.carriedContainerPresentations(layout).single())
            assertArrayEquals(base, Files.readAllBytes(store.path(scope, kind)))
            assertTrue(layout.shulkerPositions.isEmpty())
        }
    }

    @Test fun `management recovery skips taskbar entries and rolls back a failed save or no room`() {
        val directory = root.resolve("recovery")
        val store = LayoutStore(directory)
        val types = listOf(ModuleType.INVENTORY_CRAFTING, ModuleType.INVENTORY_MAIN)
        val layout = store.open(scope, LayoutKind.BACKPACK, types, player).also { it.resize(801, 601) }
        val crafting = layout.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val main = layout.moduleViews.single { it.type == ModuleType.INVENTORY_MAIN }
        assertTrue(layout.minimizeModule(main.instanceId))
        layout.setProtectedBounds(requireNotNull(crafting.committedBounds))
        assertTrue(store.saveEdit(layout))
        val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
        val panel = ManagementPanel(layout, {}, {}, saveModuleAction = persistence::saveModuleAction)
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(801, 601) { it.also(buttons::add) } }
        fun recovery() = buttons.single { it.message == Component.translatable("screen.latticeui.manage.recover") }
        panel.toggleOpen(); rebuild()
        assertFalse(panel.ui.canRecoverModule(main.instanceId))
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.settings") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.minimize") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.remove") })
        assertTrue(recovery().active, "recovery is a direct use-mode action")
        assertNotNull(recovery().tooltip, "the full original name and instance number remain hover reachable")
        val before = layout.moduleViews
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { press(panel, recovery()) }
        }
        assertEquals(before, layout.moduleViews)
        assertArrayEquals(bytes, Files.readAllBytes(file))
        layout.setProtectedBounds(UiRect(0.0, 0.0, 801.0, 601.0))
        rebuild()
        val noRoom = layout.moduleViews
        press(panel, recovery())
        assertEquals(noRoom, layout.moduleViews)
        assertArrayEquals(bytes, Files.readAllBytes(file))
        layout.setProtectedBounds(requireNotNull(crafting.committedBounds))
        rebuild()
        press(panel, recovery()); rebuild()
        assertEquals(LayoutMode.USE, layout.mode)
        val recovered = layout.moduleViews.single { it.instanceId == crafting.instanceId }
        assertTrue(recovered.isVisible && !recovered.isTemporarilyCollapsed)
        assertEquals(crafting.instanceNumber, recovered.instanceNumber)
        val reopened = LayoutStore(directory).open(scope, LayoutKind.BACKPACK, types, player).moduleViews.single {
            it.instanceId == crafting.instanceId
        }
        assertTrue(reopened.isVisible)
        assertEquals(recovered.gridOffset, reopened.gridOffset)
        assertEquals(main.instanceId, layout.minimizedModuleViews.single().instanceId)
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.recover") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.previous") ||
            it.message == Component.translatable("screen.latticeui.manage.next") }, "an empty recovery list has no pagination")
        assertFalse(persistence.savePending())
    }

    @Test fun `management adds directly in use and a locked save leaves no inserted module`() {
        for (kind in LayoutKind.entries) {
            val registry = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                register(ModuleDefinition("test:managed", "test.managed", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                    listOf(DisplayVariant("default", "test.default", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
            }.freeze()
            val directory = root.resolve("direct-add-$kind")
            val store = LayoutStore(directory, registry = registry)
            val type = registry.types.single()
            val layout = store.open(scope, kind, registry.types, player).also { it.resize(900, 600) }
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
            val buttons = mutableListOf<Button>()
            lateinit var panel: ManagementPanel
            fun rebuild() { buttons.clear(); panel.rebuild(900, 600) { it.also(buttons::add) } }
            panel = ManagementPanel(layout, ::rebuild, {}, addModule = persistence::addModule)
            panel.toggleOpen()
            rebuild()
            press(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") })
            fun add() = press(panel, buttons.single { it.message == Component.translatable(type.addTranslationKey) })
            val file = store.path(scope, kind)
            val bytes = Files.readAllBytes(file)
            val before = layout.moduleViews
            val revision = layout.layoutRevision
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use {
                it.lock().use { add() }
            }
            assertEquals(LayoutMode.USE, layout.mode)
            assertEquals(before, layout.moduleViews)
            assertEquals(revision, layout.layoutRevision)
            assertArrayEquals(bytes, Files.readAllBytes(file))
            assertFalse(persistence.savePending())
            add()
            assertEquals(LayoutMode.USE, layout.mode)
            assertFalse(panel.showGrid)
            assertEquals(before, layout.moduleViews.filterNot { it.type == type })
            val added = layout.moduleViews.single { it.type == type }
            val reopened = LayoutStore(directory, registry = registry).open(scope, kind, registry.types, player)
            assertEquals(added.gridOffset, reopened.moduleViews.single { it.type == type }.gridOffset)
            assertFalse(persistence.savePending())
        }
    }

    @Test fun `failed carried end persistence exposes feedback without resurrecting retired display or replaying old widgets`() {
        for (kind in LayoutKind.entries) {
            for (type in listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)) {
                val directory = root.resolve("carried-end-$kind-$type")
                val store = LayoutStore(directory)
                val types = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)
                val layout = store.open(scope, kind, types, player).also { it.resize(801, 601) }
                assertTrue(store.saveEdit(layout))
                val tabs = CarriedContainerTabs(layout)
                val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
                val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
                val target = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, type)!!)!!
                val closed = bind(tabs, target, 20)
                assertTrue(persistence.rememberOpen(closed))
                val siblingType = types.single { it != type }
                val sibling = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, siblingType)!!)!!
                assertTrue(persistence.rememberOpen(bind(tabs, sibling, 21)))
                val siblingRecord = persistence.presentations.single { it.sources == listOf(playerMain(21)) }
                val other = store.open(scope, LayoutKind.entries.single { it != kind }, types, player)
                assertTrue(store.saveCarriedContainerPresentationsEdit(other, persistence.presentations))
                val otherRecords = store.carriedContainerPresentations(other)
                var ends = 0
                val buttons = mutableListOf<Button>()
                lateinit var panel: ManagementPanel
                fun rebuild() { buttons.clear(); panel.rebuild(801, 601) { it.also(buttons::add) } }
                panel = ManagementPanel(layout, ::rebuild, {}, endCarriedContainer = { id, keepPosition ->
                    // Existing panel removal seam only: this is not a token grant or network host.
                    ends++
                    assertEquals(target.instanceId, id)
                    assertFalse(keepPosition, "in-place Remove is deletion, not a title close")
                    assertTrue(transaction.retire(tabs.group(id)!!.pages, keepPosition) { grant, _ ->
                        assertSame(closed, grant)
                        false
                    })
                    persistence.saveAfterCarriedAction()
                })
                select(panel, layout, target.instanceId)
                val oldWidgets = panel.inPlaceWidgets.toList()
                val action = panel.inPlaceWidgets.filterIsInstance<Button>().single {
                    it.message == Component.translatable("screen.latticeui.manage.remove") }
                val file = store.presentationPath(scope, player, kind)
                val bytes = Files.readAllBytes(file)
                FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                    channel.lock().use {
                        press(panel, action)
                        assertEquals(1, ends)
                        assertNull(panel.gridReferenceInstanceId)
                        assertNull(panel.inPlacePointerBounds)
                        assertEquals(listOf(sibling.instanceId), layout.moduleViews.map { it.instanceId })
                        assertEquals(listOf(siblingRecord), persistence.presentations)
                        assertTrue(panel.isOpen, "a save failure after the target disappeared needs reachable feedback")
                        assertEquals(Component.translatable("screen.latticeui.carried_container.end_save_failed"), panel.managementStatus)
                        assertTrue(buttons.any { it.visible && it.message == Component.translatable("screen.latticeui.manage.close") })
                        assertTrue(oldWidgets.none { it.visible || it.isFocused })
                        assertFalse(withNativeWidgetAudio { action.mouseClicked(action.x + 1.0, action.y + 1.0, 0) })
                        repeat(3) { rebuild(); assertFalse(persistence.savePending()) }
                        assertFalse(persistence.rememberOpen(closed))
                        assertEquals(listOf(siblingRecord), persistence.presentations,
                            "an old grant cannot recapture the explicitly forgotten source")
                        assertEquals(listOf(sibling.instanceId), layout.moduleViews.map { it.instanceId })
                        assertArrayEquals(bytes, Files.readAllBytes(file))
                    }
                }
                assertTrue(layout.shulkerPositions.isEmpty(), "in-place Remove does not remember a carried position")
                assertNull(layout.enderPosition)
                assertTrue(persistence.saveOnExit(), "exit can retry the retired display without restoring live access")
                assertTrue(persistence.saveAfterCarriedAction(), "a clean explicit no-op is not a failed write")
                assertEquals(1, ends)
                assertEquals(listOf(sibling.instanceId), layout.moduleViews.map { it.instanceId })
                val reopenedStore = LayoutStore(directory)
                val reopened = reopenedStore.open(scope, kind, types, player)
                assertTrue(reopened.moduleViews.none { it.type.isCarried })
                assertEquals(listOf(siblingRecord), reopenedStore.carriedContainerPresentations(reopened))
                assertEquals(layout.shulkerPositions, reopened.shulkerPositions)
                assertEquals(layout.enderPosition, reopened.enderPosition)
                assertEquals(otherRecords, store.carriedContainerPresentations(other))
            }
        }
    }

    @Test fun `both ordinary host adapters immediately save released module drags and dropdowns without a scope rejecting the same edits`() {
        for (kind in listOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY)) {
            val store = EditingTestModule.store(root.resolve("ordinary-$kind"))
            val layout = store.open(scope, kind, listOf(EditingTestModule.type), player).also {
                it.resize(801, 601)
            }
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
            val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
            val id = layout.visibleModuleViews.single().instanceId
            select(panel, layout, id)
            chooseInPlace(panel, Component.translatable("test.panel.compact"))
            assertEquals("compact", store.open(scope, kind, listOf(EditingTestModule.type), player).moduleViews.single().variantId)
            assertTrue(panel.handleEscape())
            val start = layout.moduleViews.single()
            dragTitle(panel, layout, id, 18.0, 9.0)
            assertEquals(GridOffset(start.gridOffset.x + 2, start.gridOffset.y + 1), layout.moduleViews.single().gridOffset)
            assertEquals(layout.moduleViews.single().gridOffset,
                store.open(scope, kind, listOf(EditingTestModule.type), player).moduleViews.single().gridOffset)
            assertFalse(persistence.savePending(), "already committed edits need no tick/rebuild write")

            val noScope = EditingTestModule.layout(kind).also { it.resize(801, 601) }
            val absent = LayoutPresentationPersistence(noScope, { null }, CarriedContainerTabs(noScope))
            val noScopePanel = ManagementPanel(noScope, {}, {}, saveLayoutEdit = absent::saveTarget)
            val before = noScope.moduleViews.single()
            select(noScopePanel, noScope, before.instanceId)
            chooseInPlace(noScopePanel, Component.translatable("test.panel.compact"))
            assertEquals(before, noScope.moduleViews.single())
            assertEquals(Component.translatable("screen.latticeui.inplace.save_failed"), noScopePanel.inPlaceStatus)
            assertEquals(0L, absent.savedRevision)
        }
    }

    @Test fun `a failed ordinary file save rolls back the drag and revision while explicit retry succeeds without a stale passive candidate`() {
        val store = EditingTestModule.store(root.resolve("ordinary-failure"))
        var layout = store.open(scope, LayoutKind.BACKPACK, listOf(EditingTestModule.type), player).also {
            it.resize(801, 601)
        }
        assertTrue(store.saveEdit(layout))
        var persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
        var panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget,
            protectionEditAllowed = { !layout.isClosed })
        panel.syncGeometry(801, 601)
        val before = layout.moduleViews.single()
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        val oldTitle = layout.titleInput(before.instanceId, 801, 601, 0)
        fun drag() = dragTitle(panel, layout, before.instanceId, 18.0, 9.0)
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
        assertTrue(panel.pressTitle(oldTitle.title, oldTitle.x, oldTitle.y, 0))
        assertFalse(panel.mouseDragged(oldTitle.x + 18, oldTitle.y + 9, 0))
        assertFalse(panel.showGrid)
        assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0))
        assertEquals(before, layout.moduleViews.single(), "retired layouts cannot accept a new gesture")
        assertArrayEquals(bytes, Files.readAllBytes(file))
        // Retry belongs to a newly opened host, never the retired layout above.
        layout = store.open(scope, LayoutKind.BACKPACK, listOf(EditingTestModule.type), player).also {
            it.resize(801, 601)
        }
        persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
        panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        panel.syncGeometry(801, 601)
        // The failed first drag left no committed position or open properties.
        drag()
        assertEquals(GridOffset(before.gridOffset.x + 2, before.gridOffset.y + 1), layout.moduleViews.single().gridOffset)
        assertEquals(layout.layoutRevision, persistence.savedRevision)
        assertFalse(bytes.contentEquals(Files.readAllBytes(file)))
    }

    @Test fun `backpack carried property edits only replace their bound source in the presentation destination and cache after save`() {
        val store = LayoutStore(root.resolve("carried"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val first = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        val second = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        val firstPresentation = requireNotNull(layout.captureCarriedContainerPresentation(first.instanceId))
        val secondPresentation = requireNotNull(layout.captureCarriedContainerPresentation(second.instanceId))
        val initial = listOf(CarriedGroupPresentation(playerMain(20), secondPresentation),
            CarriedGroupPresentation(playerMain(1), firstPresentation), CarriedGroupPresentation(playerMain(12), secondPresentation))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, initial))
        assertTrue(store.saveEdit(layout))
        val baseBytes = Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK))
        val restoreFile = store.presentationPath(scope, player)
        val restoreBytes = Files.readAllBytes(restoreFile)
        var liveBinding = true
        val tabs = CarriedContainerTabs(layout)
        bind(tabs, first, 1)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs, canSavePage = { liveBinding })
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        select(panel, layout, first.instanceId)
        val revision = layout.layoutRevision
        FileChannel.open(restoreFile.resolveSibling("${restoreFile.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { chooseTitleDisplay(panel, ModuleTitleDisplay.ON_HOVER) }
        }
        assertEquals(firstPresentation, layout.captureCarriedContainerPresentation(first.instanceId))
        assertEquals(initial, persistence.presentations)
        assertEquals(revision, persistence.savedRevision)
        assertArrayEquals(restoreBytes, Files.readAllBytes(restoreFile))
        repeat(3) { panel.rebuild(801, 601) { it }; assertFalse(persistence.savePending()) }
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))

        chooseTitleDisplay(panel, ModuleTitleDisplay.ON_HOVER)
        assertEquals(ModuleTitleDisplay.ON_HOVER, persistence.presentation(playerMain(1))!!.titleDisplay)
        assertEquals(listOf(20, 1, 12).map(::playerMain), persistence.presentations.flatMap { it.sources })
        assertEquals(secondPresentation, persistence.presentation(playerMain(20)))
        assertEquals(secondPresentation, persistence.presentation(playerMain(12)))
        assertEquals(persistence.presentations, store.carriedContainerPresentations(layout))
        assertFalse(persistence.savePending())
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        val beforeDrag = layout.moduleViews.single { it.instanceId == first.instanceId }
        assertTrue(panel.handleEscape())
        dragTitle(panel, layout, first.instanceId, 0.0, 9.0)
        assertEquals(CarriedContainerPosition(beforeDrag.anchor, GridOffset(beforeDrag.gridOffset.x, beforeDrag.gridOffset.y + 1)), persistence.presentation(playerMain(1))!!.position)
        assertEquals(persistence.presentations, store.carriedContainerPresentations(layout))
        assertFalse(persistence.savePending())
        assertArrayEquals(baseBytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        val successfulBytes = Files.readAllBytes(restoreFile)
        val successfulCache = persistence.presentations
        liveBinding = false
        select(panel, layout, first.instanceId)
        chooseTitleDisplay(panel, ModuleTitleDisplay.ALWAYS)
        assertEquals(successfulCache, persistence.presentations)
        assertEquals(ModuleTitleDisplay.ON_HOVER, layout.moduleViews.single { it.instanceId == first.instanceId }.titleDisplay)
        assertArrayEquals(successfulBytes, Files.readAllBytes(restoreFile))
        assertEquals(successfulCache, store.carriedContainerPresentations(layout))
    }

    @Test fun `a carried display commit never masks an earlier unsaved structural base edit`() {
        val store = EditingTestModule.store(root.resolve("pending-base"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(EditingTestModule.type, ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedGroupPresentation(playerMain(1), requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))))))
        assertTrue(store.saveEdit(layout))
        val tabs = CarriedContainerTabs(layout)
        bind(tabs, box, 1)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        layout.setMode(LayoutMode.EDIT)
        val ordinary = layout.moduleViews.single { it.type == EditingTestModule.type }
        assertTrue(layout.setVariant(ordinary.instanceId, "compact")) // Existing management seam, not yet tick-saved.
        layout.setMode(LayoutMode.USE)
        select(panel, layout, box.instanceId)
        chooseTitleDisplay(panel, ModuleTitleDisplay.ON_HOVER)
        assertEquals("roomy", store.open(scope, LayoutKind.BACKPACK, listOf(EditingTestModule.type), player).moduleViews.single().variantId)
        assertTrue(persistence.savePending())
        assertEquals("compact", store.open(scope, LayoutKind.BACKPACK, listOf(EditingTestModule.type), player).moduleViews.single().variantId)
        assertFalse(persistence.savePending())
    }

    @Test fun `accepted restore subset crops records without recapturing an excluded binding`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("accepted-subset-$kind")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val first = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val second = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            assertTrue(persistence.rememberOpen(bind(tabs, first, 4)))
            assertTrue(persistence.rememberOpen(bind(tabs, second, 23)))
            assertTrue(persistence.finishRestore(setOf(playerMain(4))))
            val expected = listOf(CarriedGroupPresentation(playerMain(4), layout.captureCarriedContainerPresentation(first.instanceId)!!))
            assertEquals(expected, persistence.presentations)
            val reload = LayoutStore(directory)
            assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)))
        }
    }

    @Test fun `an accepted ender open replaces only the old ender preference in its layout`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("ender-preference-$kind")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val ender = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
            val oldEnder = layout.captureCarriedContainerPresentation(ender.instanceId)!!
            val oldBox = layout.captureCarriedContainerPresentation(box.instanceId)!!
            val initial = listOf(CarriedGroupPresentation(playerMain(12), oldEnder), CarriedGroupPresentation(playerMain(20), oldBox))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, initial))
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            assertTrue(persistence.rememberOpen(bind(tabs, ender, 4)))
            assertNull(persistence.presentation(playerMain(12)))
            val laterBox = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
            assertTrue(persistence.rememberOpen(bind(tabs, laterBox, 23)))
            val later = layout.captureCarriedContainerPresentation(laterBox.instanceId)!!
            val expected = listOf(initial[1], CarriedGroupPresentation(playerMain(4), oldEnder), CarriedGroupPresentation(playerMain(23), later))
            assertEquals(expected, persistence.presentations)
            val reload = LayoutStore(directory)
            assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)))
        }
    }

    @Test fun `joint replacement retires older bindings while new source presentations survive close`() {
        for (kind in LayoutKind.entries) for (operation in listOf("reset", "import")) {
            val directory = root.resolve("replace-new-presentations-$kind-$operation")
            val store = LayoutStore(directory)
            val types = listOf(ModuleType.CARRIED_SHULKER)
            val layout = store.open(scope, kind, types, player).also { it.resize(801, 601) }
            val oldBox = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val oldPresentation = requireNotNull(layout.captureCarriedContainerPresentation(oldBox.instanceId))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedGroupPresentation(playerMain(12), oldPresentation))))
            assertTrue(store.saveEdit(layout))
            val exported = store.exportLayout(layout) as LayoutTransferResult.Exported
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs, replaceActivities = {
                tabs.accesses.keys.forEach { tabs.remove(it, rememberPosition = false) }
            })
            val old = bind(tabs, oldBox, 4)
            assertTrue(persistence.rememberOpen(old))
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
            assertTrue(persistence.rememberOpen(bind(tabs, first, 23)))
            assertTrue(persistence.rememberOpen(bind(tabs, second, 4)))
            val expected = persistence.presentations
            assertEquals(listOf(playerMain(23), playerMain(4)), expected.flatMap { it.sources })
            assertEquals(listOf(ModuleTitleDisplay.ON_HOVER, ModuleTitleDisplay.ALWAYS), expected.map { it.presentation.titleDisplay })
            assertFalse(persistence.rememberOpen(old))
            assertEquals(expected, persistence.presentations, "an old grant cannot overwrite a newer binding at the same source")

            layout.close()
            assertTrue(persistence.saveOnExit())
            val reload = LayoutStore(directory)
            val reopened = reload.open(scope, kind, types, player)
            assertEquals(expected, reload.carriedContainerPresentations(reopened))
            assertTrue(reopened.moduleViews.none { it.type.isCarried })
        }
    }

    @Test fun `a retirement without intent clears an active source without file IO until a safe save boundary`() {
        for (kind in LayoutKind.entries) for (failedTick in listOf(false, true)) {
            val directory = root.resolve("geometry-retirement-$kind-$failedTick")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val records = listOf(CarriedGroupPresentation(playerMain(4), layout.captureCarriedContainerPresentation(box.instanceId)!!))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
            assertTrue(store.saveEdit(layout))
            val tabs = CarriedContainerTabs(layout)
            bind(tabs, box, 4)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
            val base = store.path(scope, kind)
            val display = store.presentationPath(scope, player, kind)
            val baseBytes = Files.readAllBytes(base)
            val displayBytes = Files.readAllBytes(display)
            FileChannel.open(base.resolveSibling("${base.fileName}.lock"), StandardOpenOption.WRITE).use { baseChannel ->
                baseChannel.lock().use {
                    FileChannel.open(display.resolveSibling("${display.fileName}.lock"), StandardOpenOption.WRITE).use { displayChannel ->
                        displayChannel.lock().use {
                            layout.resize(45, 45)
                            assertTrue(box.instanceId in layout.collapsedCarriedContainerIds)
                            assertTrue(transaction.collapse { _, _ -> false })
                            assertNull(persistence.presentation(playerMain(4)))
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
            val types = listOf(EditingTestModule.type, ModuleType.CARRIED_SHULKER)
            val oldStore = EditingTestModule.store(directory)
            val oldLayout = oldStore.open(scope, kind, types, player).also { it.resize(1000, 800) }
            val oldBox = oldLayout.activateCarriedContainer(oldLayout.planCarriedContainerOpen(true)!!)!!
            val oldTabs = CarriedContainerTabs(oldLayout)
            val oldPersistence = LayoutPresentationPersistence(oldLayout, { oldStore }, oldTabs)
            assertTrue(oldPersistence.rememberOpen(bind(oldTabs, oldBox, 4)))
            assertTrue(oldStore.saveEdit(oldLayout))
            oldLayout.resize(45, 45)
            assertTrue(oldBox.instanceId in oldLayout.collapsedCarriedContainerIds)
            oldPersistence.clearPresentations()
            oldLayout.close()

            val newStore = EditingTestModule.store(directory)
            fun openReplacement() = LayoutPresentationPersistence.openAfterExits(listOf(oldPersistence), newStore, scope, kind, player, types)
            val newLayout = if (blockedExit == null) openReplacement() else {
                val locked = if (blockedExit == "base") oldStore.path(scope, kind) else oldStore.presentationPath(scope, player, kind)
                FileChannel.open(locked.resolveSibling("${locked.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                    channel.lock().use { openReplacement() }
                }.also { assertEquals(LayoutWarning.SAVE_FAILED, oldStore.warning(oldLayout)) }
            }
            newLayout.resize(1000, 800)
            val newTabs = CarriedContainerTabs(newLayout)
            val newPersistence = LayoutPresentationPersistence(newLayout, { newStore }, newTabs)
            assertEquals(if (blockedExit == "display") listOf(playerMain(4)) else emptyList(),
                newPersistence.presentations.flatMap { it.sources })
            if (blockedExit == "base") assertTrue(newLayout.shulkerPositions.isEmpty())
            else assertEquals(oldLayout.shulkerPositions, newLayout.shulkerPositions)
            val base = newStore.path(scope, kind)
            val display = newStore.presentationPath(scope, player, kind)
            val baseBytes = Files.readAllBytes(base)
            val displayBytes = Files.readAllBytes(display)
            fun saveBase() {
                newLayout.setMode(LayoutMode.EDIT)
                val id = newLayout.moduleViews.single { it.type == EditingTestModule.type }.instanceId
                assertTrue(newLayout.commitEdit(persist = { newPersistence.saveTarget(id) }) {
                    newLayout.setVariant(id, "compact")
                }, "an old in-process exit must not disable the replacement base file")
                newLayout.setMode(LayoutMode.USE)
            }
            fun saveDisplay() {
                val box = newLayout.activateCarriedContainer(newLayout.planCarriedContainerOpen(false)!!)!!
                newPersistence.clearPresentations()
                assertTrue(newPersistence.rememberOpen(bind(newTabs, box, 23)),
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
            val reload = EditingTestModule.store(directory)
            val reopened = reload.open(scope, kind, types, player)
            assertEquals(newPersistence.presentations, reload.carriedContainerPresentations(reopened))
            assertEquals("compact", reopened.moduleViews.single().variantId)
        }
    }

    @Test fun `a failed preference write neither blocks close nor retries on rebuild and never saves the preview`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve("exit-failure-$kind")
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, ModuleType.entries, player).also { it.resize(1000, 800) }
            val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            val original = layout.captureCarriedContainerPresentation(box.instanceId)!!
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedGroupPresentation(playerMain(4), original))))
            assertTrue(store.saveEdit(layout))
            val tabs = CarriedContainerTabs(layout)
            val grant = bind(tabs, box, 4)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            layout.setMode(LayoutMode.EDIT)
            assertTrue(layout.setTitleDisplay(box.instanceId, ModuleTitleDisplay.ON_HOVER))
            layout.setMode(LayoutMode.USE)
            val committed = layout.captureCarriedContainerPresentation(box.instanceId)!!
            val panel = ManagementPanel(layout, {}, {})
            panel.syncGeometry(1000, 800)
            val hit = layout.titleInput(box.instanceId, 1000, 800, 0)
            assertTrue(panel.pressTitle(hit.title, hit.x, hit.y, 0))
            assertTrue(panel.mouseDragged(hit.x + 18, hit.y + 9, 0))
            val file = store.presentationPath(scope, player, kind)
            val bytes = Files.readAllBytes(file)
            val expected = listOf(CarriedGroupPresentation(playerMain(4), committed))
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    assertFalse(persistence.rememberOpen(grant))
                    assertEquals(expected, persistence.presentations)
                    assertEquals(committed, layout.captureCarriedContainerPresentation(box.instanceId))
                    panel.close()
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
            val types = listOf(ModuleType.CARRIED_SHULKER)
            val layout = store.open(scope, kind, types, player).also { it.resize(801, 601) }
            val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
            val presentation = requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))
            val old = listOf(CarriedGroupPresentation(playerMain(12), presentation))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, old))
            assertTrue(store.saveEdit(layout))
            val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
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
                    assertFalse(persistence.finishRestore(emptySet()))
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
        val store = EditingTestModule.store(root.resolve("reset-before-property"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(EditingTestModule.type), player)
            .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val old = listOf(CarriedGroupPresentation(playerMain(12), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
             CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-30, -20)), "default", ModuleTitleDisplay.ON_HOVER)))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, old))
        assertTrue(store.saveEdit(layout))
        val persistence = LayoutPresentationPersistence(layout, { store }, CarriedContainerTabs(layout))
        val file = store.presentationPath(scope, player)
        val bytes = Files.readAllBytes(file)
        layout.resetToDefaultLayout()
        val id = layout.visibleModuleViews.single().instanceId
        assertTrue(layout.commitEdit(persist = { persistence.saveTarget(id) }) {
            layout.setVariant(id, "compact")
        })
        assertArrayEquals(bytes, Files.readAllBytes(file), "ordinary property save must not write a second destination")
        assertTrue(persistence.savePending(), "saving the base cannot hide its pending reset generation")
        assertTrue(store.carriedContainerPresentations(layout).isEmpty())
        assertFalse(persistence.savePending())
    }

    @Test fun `new successful source save supersedes a failed passive reset clear and survives close`() {
        val directory = root.resolve("reset-failed-then-source")
        val store = LayoutStore(directory)
        val types = listOf(ModuleType.CARRIED_SHULKER)
        val layout = store.open(scope, LayoutKind.BACKPACK, types, player).also { it.resize(801, 601) }
        val old = listOf(CarriedGroupPresentation(playerMain(12), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
             CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-30, -20)), "default", ModuleTitleDisplay.ALWAYS)))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, old))
        assertTrue(store.saveEdit(layout))
        val tabs = CarriedContainerTabs(layout)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        layout.resetToDefaultLayout()
        val file = store.presentationPath(scope, player)
        val original = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { assertFalse(persistence.savePending()) }
        }
        repeat(3) { assertFalse(persistence.savePending()) }
        assertArrayEquals(original, Files.readAllBytes(file), "passive rebuilds must not retry failed IO")
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(false))))
        assertTrue(persistence.rememberOpen(bind(tabs, box, 23)))
        val expected = persistence.presentations
        assertEquals(expected, LayoutStore(directory).let { reloaded ->
            reloaded.carriedContainerPresentations(reloaded.open(scope, LayoutKind.BACKPACK, types, player))
        }, "the new-format source must already be durable before exit settlement")
        layout.close()
        assertTrue(persistence.saveOnExit())
        val reload = LayoutStore(directory)
        assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, LayoutKind.BACKPACK, types, player)))
    }

    @Test fun `shared carried edit persists only its source display and rolls back failed writes or a withdrawn live binding`() {
        val directory = root.resolve("shared")
        val store = LayoutStore(directory)
        val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, listOf(ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val box = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true))))
        val original = requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedGroupPresentation(playerMain(4), original))))
        assertTrue(store.saveEdit(layout))
        val bytes = Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY))
        var liveBinding = true
        val tabs = CarriedContainerTabs(layout)
        bind(tabs, box, 4)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs, canSavePage = { liveBinding })
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = persistence::saveTarget)
        select(panel, layout, box.instanceId)
        val file = store.presentationPath(scope, player, LayoutKind.SHARED_OVERLAY)
        val originalBytes = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { chooseTitleDisplay(panel, ModuleTitleDisplay.ON_HOVER) }
        }
        assertEquals(original, layout.captureCarriedContainerPresentation(box.instanceId))
        assertEquals(original, persistence.presentation(playerMain(4)))
        assertArrayEquals(originalBytes, Files.readAllBytes(file))
        chooseTitleDisplay(panel, ModuleTitleDisplay.ON_HOVER)
        assertEquals(ModuleTitleDisplay.ON_HOVER, layout.moduleViews.single { it.instanceId == box.instanceId }.titleDisplay)
        assertFalse(persistence.savePending())
        assertArrayEquals(bytes, Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY)))
        val reload = LayoutStore(directory)
        val expected = listOf(CarriedGroupPresentation(playerMain(4), requireNotNull(layout.captureCarriedContainerPresentation(box.instanceId))))
        assertEquals(original.variantId, expected.single().presentation.variantId, "title preference is independent of content variant")
        assertEquals(expected, reload.carriedContainerPresentations(reload.open(scope, LayoutKind.SHARED_OVERLAY, playerId = player)))
        assertTrue(reload.carriedContainerPresentations(reload.open(scope, LayoutKind.BACKPACK, playerId = player)).isEmpty())
        val savedBytes = Files.readAllBytes(file)
        withReadOnlyFile(file) {
            chooseTitleDisplay(panel, ModuleTitleDisplay.ALWAYS)
            assertEquals(ModuleTitleDisplay.ON_HOVER, layout.moduleViews.single { it.instanceId == box.instanceId }.titleDisplay)
            assertEquals(expected, store.carriedContainerPresentations(layout))
            assertArrayEquals(savedBytes, Files.readAllBytes(file))
        }
        liveBinding = false
        chooseTitleDisplay(panel, ModuleTitleDisplay.ALWAYS)
        assertEquals(ModuleTitleDisplay.ON_HOVER, layout.moduleViews.single { it.instanceId == box.instanceId }.titleDisplay)
        assertEquals(expected, store.carriedContainerPresentations(layout))
    }

    @Test fun `in place and popup surfaces cover module content and outside dismissal owns its matching release`() {
        val layout = EditingTestModule.layout(LayoutKind.SHARED_OVERLAY).also {
            it.resize(175, 58); it.setMode(LayoutMode.EDIT)
            assertTrue(it.setVariant(it.moduleViews.single().instanceId, "compact"))
            it.setMode(LayoutMode.USE)
        }
        val panel = ManagementPanel(layout, {}, {})
        val module = layout.visibleModuleViews.single()
        select(panel, layout, module.instanceId, 175, 58)
        val content = requireNotNull(module.contentBounds)
        fun owner(x: Double, y: Double) = UiSurfaceOrder.pointerOwner(x, y,
            listOf(UiSurfaceHit(UiSurface.MODULE, content)) + panel.surfaceHits)
        assertEquals(UiSurface.IN_PLACE, owner(content.left + 2, content.top + 2))
        val field = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().single { it.visible }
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
        assertEquals(LayoutMode.USE, layout.mode)
    }

    private fun chooseTitleDisplay(panel: ManagementPanel, display: ModuleTitleDisplay) {
        val toggle = panel.inPlaceWidgets.filterIsInstance<ModuleTitleSwitch>().single { it.visible }
        assertNotEquals(display == ModuleTitleDisplay.ON_HOVER, toggle.hoverEnabled)
        val x = toggle.x + toggle.width / 2.0
        val y = toggle.y + toggle.height / 2.0
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(x, y, 0) })
        assertTrue(panel.mouseReleased(x, y, 0))
        assertNull(panel.popupPointerBounds)
    }
}
