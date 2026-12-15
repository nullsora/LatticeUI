package com.nullsora.latticeui.layout
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.resetLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.layout.LayoutWarning
import com.nullsora.latticeui.client.support.withReadOnlyFile
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence

import com.google.gson.JsonParser
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LayoutPersistenceTest {
    @TempDir lateinit var directory: Path

    private fun scope(name: String) = LayoutEnvironment.singleplayer(directory.resolve(name))
    private val inventoryTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR)
    private fun LayoutStore.openInventory(scope: LayoutScope, kind: LayoutKind,
        types: List<ModuleType> = inventoryTypes): LayoutSession = open(scope, kind, types)

    @Test
    fun `title close and manual add commit position variant and title once with the base layout`() {
        val world = scope("closed-layout")
        val player = UUID(0, 60)
        val type = ModuleType.INVENTORY_EQUIPMENT
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, listOf(type), player).also { it.resize(1200, 900) }
        val persistence = LayoutPresentationPersistence(session, { store }, CarriedContainerTabs(session))
        val original = session.visibleModuleViews.single()
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.setVariant(original.instanceId, "square"))
        assertTrue(session.setTitleDisplay(original.instanceId, ModuleTitleDisplay.ALWAYS))
        assertTrue(session.setAnchor(original.instanceId, LayoutAnchor.TOP_LEFT))
        session.setMode(LayoutMode.USE)
        val display = requireNotNull(session.captureModulePresentation(original.instanceId))
        assertTrue(store.saveEdit(session))
        val base = store.path(world, LayoutKind.BACKPACK)
        val sidecar = store.presentationPath(world, player)
        val baseBytes = Files.readString(base)
        assertEquals("always", JsonParser.parseString(baseBytes).asJsonObject.getAsJsonArray("modules").single()
            .asJsonObject.get("titleDisplay").asString)

        fun withBlockedBase(operation: () -> Unit) {
            FileChannel.open(base.resolveSibling("${base.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { operation() }
            }
        }
        withBlockedBase {
            assertFalse(persistence.closeModule(original.instanceId) { error("ordinary close must not retire carried access") })
            assertEquals(display, session.captureModulePresentation(original.instanceId))
            assertNull(persistence.recentlyClosed(type))
            assertFalse(Files.exists(sidecar))
            assertEquals(baseBytes, Files.readString(base))
        }
        assertTrue(persistence.closeModule(original.instanceId) { error("not carried") })
        assertNull(session.captureModulePresentation(original.instanceId))
        val closedDocument = JsonParser.parseString(Files.readString(sidecar)).asJsonObject
        assertEquals(0, closedDocument.getAsJsonArray("groups").size())
        val record = closedDocument.getAsJsonArray("recentlyClosed").single().asJsonObject
        assertEquals(setOf("type", "anchor", "gridX", "gridY", "width", "height", "variant", "titleDisplay"), record.keySet())
        assertEquals("always", record.get("titleDisplay").asString)
        assertEquals(display, persistence.recentlyClosed(type))
        assertNull(persistence.recentlyClosed(ModuleType.INVENTORY_OFFHAND))

        val reopenedStore = LayoutStore(directory)
        val reopened = reopenedStore.open(world, LayoutKind.BACKPACK, listOf(type), player).also { it.resize(1200, 900) }
        val next = LayoutPresentationPersistence(reopened, { reopenedStore }, CarriedContainerTabs(reopened))
        assertEquals(display, next.recentlyClosed(type))
        for ((scope, kind, viewer) in listOf(Triple(world, LayoutKind.BACKPACK, UUID(0, 61)),
            Triple(scope("another-layout"), LayoutKind.BACKPACK, player), Triple(world, LayoutKind.SHARED_OVERLAY, player))) {
            assertNull(reopenedStore.recentlyClosed(reopenedStore.open(scope, kind, playerId = viewer), type))
        }
        val closedBytes = Files.readString(sidecar)
        reopened.resize(10, 10)
        assertNull(next.addModule(type))
        assertEquals(display, next.recentlyClosed(type), "no legal placement never consumes the preference")
        assertEquals(closedBytes, Files.readString(sidecar))
        reopened.resize(1200, 900)
        withBlockedBase {
            assertNull(next.addModule(type))
            assertTrue(reopened.moduleViews.isEmpty())
            assertEquals(display, next.recentlyClosed(type))
            assertEquals(closedBytes, Files.readString(sidecar))
        }
        val addition = requireNotNull(next.addModule(type))
        assertEquals(display, reopened.captureModulePresentation(addition.instanceId))
        assertNotEquals(original.instanceId, addition.instanceId)
        assertNull(next.recentlyClosed(type))
        val finalStore = LayoutStore(directory)
        val finallyOpened = finalStore.open(world, LayoutKind.BACKPACK, listOf(type), player)
        assertNull(finalStore.recentlyClosed(finallyOpened, type))
        assertEquals(display, finallyOpened.captureModulePresentation(addition.instanceId))
    }

    @Test
    fun `replacement clears the close only on commit and shares title but not the one shot preference`() {
        for (importing in listOf(false, true)) {
            val world = scope("closed-replacement-$importing")
            val player = UUID(0, 62)
            val type = ModuleType.INVENTORY_EQUIPMENT
            val kind = LayoutKind.BACKPACK
            val store = LayoutStore(directory)
            val session = store.open(world, kind, listOf(type), player).also { it.resize(1200, 900); it.setMode(LayoutMode.EDIT) }
            val persistence = LayoutPresentationPersistence(session, { store }, CarriedContainerTabs(session))
            val first = session.visibleModuleViews.single()
            assertTrue(session.setTitleDisplay(first.instanceId, ModuleTitleDisplay.ALWAYS))
            val closed = requireNotNull(session.captureModulePresentation(first.instanceId))
            assertTrue(persistence.closeModule(first.instanceId) { error("not carried") })
            // A low-level addition/deletion is not a manual management add or a title close.
            val other = requireNotNull(session.addModule(type))
            assertTrue(session.removeModule(other.instanceId))
            assertTrue(persistence.saveModuleAction(other))
            assertEquals(closed, persistence.recentlyClosed(type))
            val live = requireNotNull(session.addModule(type))
            assertTrue(session.setTitleDisplay(live.instanceId, ModuleTitleDisplay.ALWAYS))
            val share = (store.exportLayout(session) as LayoutTransferResult.Exported).path
            val document = Files.readString(share)
            assertFalse("recentlyClosed" in document || "\"groups\"" in document)
            assertEquals("always", JsonParser.parseString(document).asJsonObject.getAsJsonArray("modules").single()
                .asJsonObject.get("titleDisplay").asString)
            val sidecar = store.presentationPath(world, player, kind)
            val before = session.moduleViews
            val local = Files.readString(sidecar)
            fun replace(): Boolean = if (importing)
                persistence.importLayout(share.fileName.toString()) is LayoutTransferResult.Imported else persistence.resetLayout()
            val base = store.path(world, kind)
            FileChannel.open(base.resolveSibling("${base.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    assertFalse(replace())
                    assertEquals(closed, persistence.recentlyClosed(type))
                    assertEquals(before, session.moduleViews)
                    assertEquals(local, Files.readString(sidecar))
                }
            }
            assertTrue(replace())
            assertNull(persistence.recentlyClosed(type))
            assertEquals(if (importing) ModuleTitleDisplay.ALWAYS else type.defaultTitleDisplay, session.moduleViews.single().titleDisplay)
        }
    }

    @Test
    fun `malformed close records cannot inject source or inventory fields or duplicate a type`() {
        val world = scope("invalid-close")
        val player = UUID(0, 63)
        val type = ModuleType.INVENTORY_EQUIPMENT
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, listOf(type), player).also { it.resize(1200, 900) }
        val display = requireNotNull(session.captureModulePresentation(session.moduleViews.single().instanceId))
        assertTrue(store.saveRecentlyClosed(session, type, display))
        val sidecar = store.presentationPath(world, player)
        val valid = Files.readString(sidecar)
        for (field in listOf("source", "token", "inventory", "titleDisplay", "width", "duplicate")) {
            val document = JsonParser.parseString(valid).asJsonObject
            val entries = document.getAsJsonArray("recentlyClosed")
            val record = entries.single().asJsonObject
            when (field) {
                "duplicate" -> entries.add(record.deepCopy())
                "titleDisplay" -> record.addProperty(field, "while_open")
                "width" -> record.addProperty(field, 4097)
                else -> record.addProperty(field, 123)
            }
            val malformed = document.toString()
            Files.writeString(sidecar, malformed)
            val reload = LayoutStore(directory)
            val loaded = reload.open(world, LayoutKind.BACKPACK, listOf(type), player)
            assertEquals(LayoutWarning.READ_ONLY, reload.warning(loaded), field)
            assertNull(reload.recentlyClosed(loaded, type), field)
            assertFalse(reload.saveRecentlyClosed(loaded, type, display), field)
            assertEquals(malformed, Files.readString(sidecar), field)
        }
    }

    @Test
    fun `failed reset presentation clear stays pending until a successful retry`() {
        val store = LayoutStore(directory)
        val world = scope("reset-clear-retry")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000025")
        val session = store.open(world, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS), player)
        val old = listOf(CarriedGroupPresentation(playerMain(12), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-30, -20)), "default", ModuleTitleDisplay.ON_HOVER)))
        assertTrue(store.saveCarriedContainerPresentationsEdit(session, old))
        assertTrue(store.saveEdit(session))
        val file = store.presentationPath(world, player)
        val original = Files.readAllBytes(file)
        session.resetToDefaultLayout()
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                store.saveIfChanged(session)
                assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))
                assertEquals(old, store.carriedContainerPresentations(session))
                assertTrue(original.contentEquals(Files.readAllBytes(file)))
            }
        }
        assertTrue(store.saveIfChanged(session), "the failed clear must not consume the reset generation")
        assertTrue(store.carriedContainerPresentations(session).isEmpty())
        val reload = LayoutStore(directory)
        assertTrue(reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = player)).isEmpty())
    }

    @Test
    fun `throwing persistence restores each edited live value and rejected resize never reaches persistence`() {
        val store = LayoutStore(directory)
        val world = scope("throwing-edit-save")
        val session = store.open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        assertTrue(store.saveEdit(session))
        val file = store.path(world, LayoutKind.SHARED_OVERLAY)
        val original = Files.readAllBytes(file)
        val before = session.moduleViews
        val module = before.single()
        val revision = session.layoutRevision
        val bounds = module.displayBounds!!
        val edits = listOf<() -> Boolean>(
            { session.setVariant(module.instanceId, "compact") },
            { session.setAnchor(module.instanceId, LayoutAnchor.BOTTOM_RIGHT) },
            { session.mouseReleased(bounds.left + 10, bounds.top + 1, 0) },
        )
        for ((index, edit) in edits.withIndex()) {
            if (index == 2) {
                assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
                assertTrue(session.mouseDragged(bounds.left + 10, bounds.top + 1, 0))
            }
            assertFalse(session.commitEdit(persist = {
                assertNotEquals(before, session.moduleViews, "persistence sees the geometry-validated candidate")
                throw java.io.IOException("Unavailable host persistence")
            }, edit = edit))
            assertEquals(before, session.moduleViews)
            assertEquals(revision, session.layoutRevision)
            assertFalse(session.hasInputConsumption)
            assertTrue(original.contentEquals(Files.readAllBytes(file)))
        }
        // Current production types are fixed or variant-sized: no legal raw resize exists.
        assertFalse(session.commitEdit(persist = { throw AssertionError("invalid geometry must not save") }) {
            session.resizeModule(module.instanceId, 45, 36)
        })
        assertFalse(session.commitEdit(persist = { throw AssertionError("rejected edit must not save") }) {
            assertTrue(session.setVariant(module.instanceId, "compact"))
            session.resizeModule(module.instanceId, 45, 36)
        })
        assertEquals(before, session.moduleViews)
        assertEquals(revision, session.layoutRevision)
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
        assertTrue(session.commitEdit(persist = { store.saveEdit(session) }) {
            session.setAnchor(module.instanceId, LayoutAnchor.BOTTOM_RIGHT)
        })
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, session.moduleViews.single().anchor)
    }

    @Test
    fun `active carried edits roll back failed variant anchor and drop saves and persist only presentation on retry`() {
        val store = LayoutStore(directory)
        val world = scope("carried-edit-save")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000025")
        val session = store.open(world, LayoutKind.BACKPACK, listOf(ModuleType.CARRIED_SHULKER), player)
            .also { it.resize(801, 601) }
        val module = requireNotNull(session.activateCarriedContainer(requireNotNull(session.planCarriedContainerOpen(true))))
        assertTrue(store.saveEdit(session))
        val layoutFile = store.path(world, LayoutKind.BACKPACK)
        val layoutBytes = Files.readAllBytes(layoutFile)
        fun records() = listOf(CarriedGroupPresentation(playerMain(27),
            requireNotNull(session.captureCarriedContainerPresentation(module.instanceId))))
        assertTrue(store.saveCarriedContainerPresentations(session, records()))
        assertTrue(store.saveCarriedContainerPresentationsEdit(session, records()), "already-saved presentation is a successful edit save")
        val file = store.presentationPath(world, player)
        val original = Files.readAllBytes(file)
        val before = session.moduleViews
        val revision = session.layoutRevision
        val lock = file.resolveSibling("${file.fileName}.lock")
        Files.delete(lock)
        Files.createDirectory(lock)
        session.setMode(LayoutMode.EDIT)

        val bounds = module.displayBounds!!
        val edits = listOf<() -> Boolean>(
            { session.setTitleDisplay(module.instanceId, ModuleTitleDisplay.ON_HOVER) },
            { session.setAnchor(module.instanceId, LayoutAnchor.TOP_LEFT) },
            { session.mouseReleased(bounds.left + 10, bounds.top + 1, 0) },
        )
        for ((index, edit) in edits.withIndex()) {
            if (index == 2) {
                assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
                assertTrue(session.mouseDragged(bounds.left + 10, bounds.top + 1, 0))
            }
            assertFalse(session.commitEdit(persist = { store.saveCarriedContainerPresentationsEdit(session, records()) }, edit = edit))
            assertEquals(before, session.moduleViews)
            assertEquals(revision, session.layoutRevision)
            assertFalse(session.hasInputConsumption)
            assertTrue(original.contentEquals(Files.readAllBytes(file)))
            assertTrue(layoutBytes.contentEquals(Files.readAllBytes(layoutFile)))
        }

        Files.delete(lock)
        assertTrue(session.commitEdit(persist = { store.saveCarriedContainerPresentationsEdit(session, records()) }) {
            session.setTitleDisplay(module.instanceId, ModuleTitleDisplay.ON_HOVER)
        })
        assertEquals(revision + 1, session.layoutRevision)
        assertTrue(layoutBytes.contentEquals(Files.readAllBytes(layoutFile)))
        val reload = LayoutStore(directory)
        val reopened = reload.open(world, LayoutKind.BACKPACK, listOf(ModuleType.CARRIED_SHULKER), player)
        assertEquals(records(), reload.carriedContainerPresentations(reopened))
        assertEquals(ModuleTitleDisplay.ON_HOVER, reload.carriedContainerPresentations(reopened).single().presentation.titleDisplay)
        assertTrue(reopened.moduleViews.isEmpty(), "a saved presentation never recreates inventory activity")
    }

    @Test
    fun `edit save reports a verified unchanged file as success but detects external edits`() {
        val store = LayoutStore(directory)
        val world = scope("verified-edit-save")
        val session = store.open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        val file = store.path(world, LayoutKind.SHARED_OVERLAY)
        assertTrue(store.saveEdit(session), "even defaults must be on disk before claiming saved")
        val original = Files.readAllBytes(file)
        val modified = Files.getLastModifiedTime(file)
        assertFalse(store.saveIfChanged(session), "legacy close-save retains its changed-only result")
        assertTrue(store.saveEdit(session))
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
        assertEquals(modified, Files.getLastModifiedTime(file))

        Files.writeString(file, Files.readString(file) + "\n ")
        val external = Files.readAllBytes(file)
        assertFalse(store.saveEdit(session), "baseline equality is not permission to skip the disk comparison")
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, store.warning(session))
        assertTrue(external.contentEquals(Files.readAllBytes(file)))
        assertFalse(store.saveEdit(LayoutSession()))
    }

    @Test
    fun `edit save rejects unchanged read only files and retries after a transient write restriction`() {
        val store = LayoutStore(directory)
        val world = scope("read-only-edit-save")
        val session = store.open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        assertTrue(store.saveEdit(session))
        val file = store.path(world, LayoutKind.SHARED_OVERLAY)
        val original = Files.readAllBytes(file)
        val before = session.moduleViews
        val revision = session.layoutRevision
        withReadOnlyFile(file) {
            assertFalse(store.saveEdit(session), "unchanged does not make a read-only destination writable")
            assertFalse(session.commitEdit(persist = { store.saveEdit(session) }) {
                session.setAnchor(before.single().instanceId, LayoutAnchor.BOTTOM_RIGHT)
            })
            assertEquals(before, session.moduleViews)
            assertEquals(revision, session.layoutRevision)
            assertTrue(original.contentEquals(Files.readAllBytes(file)))
        }
        assertTrue(store.saveEdit(session))
        assertNull(store.warning(session))
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
    }

    @Test
    fun `shared carried edits persist their display without changing base layout or creating backpack activity`() {
        val store = LayoutStore(directory)
        val world = scope("shared-carried-edit")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000025")
        val session = store.open(world, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 594) }
        assertTrue(store.saveEdit(session))
        val file = store.path(world, LayoutKind.SHARED_OVERLAY)
        val original = Files.readAllBytes(file)
        session.setProtectedRegions(listOf(UiRect(300.0, 100.0, 50.0, 50.0)))
        val module = requireNotNull(session.activateCarriedContainer(requireNotNull(session.planCarriedContainerOpen(true))))
        session.setMode(LayoutMode.EDIT)
        fun records() = listOf(CarriedGroupPresentation(playerMain(27),
            requireNotNull(session.captureCarriedContainerPresentation(module.instanceId))))
        assertTrue(session.commitEdit(persist = { store.saveCarriedContainerPresentationsEdit(session, records()) }) {
            session.setTitleDisplay(module.instanceId, ModuleTitleDisplay.ON_HOVER)
        })
        assertEquals(ModuleTitleDisplay.ON_HOVER, records().single().presentation.titleDisplay)
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
        assertFalse(Files.exists(store.presentationPath(world, player)))
        val reload = LayoutStore(directory)
        val reopened = reload.open(world, LayoutKind.SHARED_OVERLAY, playerId = player)
        assertEquals(records(), reload.carriedContainerPresentations(reopened))
        assertTrue(reopened.moduleViews.none { it.type.isCarried })
        assertTrue(reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = player)).isEmpty())
        val exported = store.exportLayout(session) as LayoutTransferResult.Exported
        val root = JsonParser.parseString(Files.readString(exported.path)).asJsonObject
        assertEquals(setOf("version", "kind", "nextInstanceNumber", "modules"), root.keySet())
        assertEquals(listOf("inventory_controls"), root.getAsJsonArray("modules").map { it.asJsonObject.get("type").asString })
    }

    @Test
    fun `failed synchronous variant save restores live footprint and revision and the same edit can be retried`() {
        val store = LayoutStore(directory)
        val world = scope("edit-retry")
        val session = store.open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val id = session.moduleViews.single().instanceId
        assertTrue(session.setVariant(id, "compact"))
        assertTrue(store.saveIfChanged(session))
        val file = store.path(world, LayoutKind.SHARED_OVERLAY)
        val original = Files.readAllBytes(file)
        val before = session.moduleViews
        val revision = session.layoutRevision
        val lock = file.resolveSibling("${file.fileName}.lock")
        Files.delete(lock)
        Files.createDirectory(lock)

        assertFalse(session.commitEdit(persist = { store.saveEdit(session) }) {
            session.setVariant(id, "roomy")
        })
        assertEquals(before, session.moduleViews)
        assertEquals(revision, session.layoutRevision)
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))

        Files.delete(lock)
        assertTrue(session.commitEdit(persist = { store.saveEdit(session) }) {
            session.setVariant(id, "roomy")
        })
        assertEquals(revision + 1, session.layoutRevision)
        assertNull(store.warning(session))
        val reopened = LayoutStore(directory).open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        assertEquals(session.moduleViews, reopened.moduleViews)
        assertEquals(ModuleSize(36, 36), reopened.moduleViews.single().size)
        assertEquals(GridOffset(1, 1), reopened.moduleViews.single().gridOffset)
    }

    @Test
    fun `overlay control geometry changes preserve saved offsets when no legal recovery fits`() {
        val store = LayoutStore(directory)
        val world = scope("overlay-controls")
        val session = store.open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        session.setMode(LayoutMode.EDIT)
        val bounds = session.moduleViews.single().displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 361, bounds.top + 1, 0))
        val saved = session.moduleViews.single()
        assertEquals(GridOffset(41, 1), saved.gridOffset)
        assertTrue(store.saveIfChanged(session))
        val original = Files.readString(store.path(world, LayoutKind.SHARED_OVERLAY))
        val revision = session.layoutRevision

        session.setProtectedRegions(listOf(saved.displayBounds!!, UiRect(600.0, 400.0, 100.0, 100.0)))
        assertTrue(session.moduleViews.single().isTemporarilyCollapsed)
        assertTrue(session.visibleModuleViews.isEmpty(), "host must expose management fallback while controls are collapsed")
        assertEquals(saved.gridOffset, session.moduleViews.single().gridOffset)
        assertFalse(store.saveIfChanged(session))
        session.setProtectedRegions(listOf(UiRect(0.0, 0.0, 320.0, 100.0), UiRect(0.0, 100.0, 320.0, 140.0)))
        session.resize(320, 240)
        assertEquals(saved.gridOffset, session.moduleViews.single().gridOffset)
        assertFalse(session.recoverModule(saved.instanceId))
        assertFalse(store.saveIfChanged(session))
        assertEquals(original, Files.readString(store.path(world, LayoutKind.SHARED_OVERLAY)))
        assertEquals(revision, session.layoutRevision)

        session.setProtectedBounds(null)
        session.resize(321, 240)
        assertTrue(session.moduleViews.single().isTemporarilyCollapsed)
        assertNull(session.moduleViews.single().displayBounds)
        assertEquals(GridOffset(41, 1), session.moduleViews.single().gridOffset)
        assertEquals(LayoutAnchor.TOP_LEFT, session.moduleViews.single().anchor)
        assertFalse(store.saveIfChanged(session))
        val reopened = LayoutStore(directory).open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        assertEquals(GridOffset(41, 1), reopened.moduleViews.single().gridOffset)
        assertEquals(LayoutAnchor.TOP_LEFT, reopened.moduleViews.single().anchor)
        assertEquals(UiRect(369.0, 9.0, 36.0, 36.0), reopened.moduleViews.single().displayBounds)
        assertEquals(original, Files.readString(store.path(world, LayoutKind.SHARED_OVERLAY)))
        reopened.setMode(LayoutMode.EDIT)
        reopened.setProtectedRegions(listOf(UiRect(0.0, 0.0, 369.0, 600.0), UiRect(405.0, 0.0, 395.0, 600.0)))
        assertEquals(UiRect(369.0, 9.0, 36.0, 36.0), reopened.moduleViews.single().displayBounds, "the gap is not protected")
        assertTrue(reopened.mouseClicked(370.0, 10.0, 0))
        assertTrue(reopened.mouseDragged(361.0, 10.0, 0))
        assertFalse(reopened.moduleViews.single().isDragPreviewValid)
        reopened.setProtectedRegions(listOf(UiRect(0.0, 0.0, 369.0, 600.0), UiRect(369.0, 0.0, 431.0, 600.0)))
        assertFalse(reopened.hasInputCapture)
        assertFalse(reopened.mouseReleased(361.0, 10.0, 0))
        assertTrue(reopened.moduleViews.single().isTemporarilyCollapsed)
        assertEquals(GridOffset(41, 1), reopened.moduleViews.single().gridOffset)
        reopened.setProtectedRegions(emptyList())
        assertEquals(saved.displayBounds, reopened.moduleViews.single().displayBounds)
        assertEquals(0L, reopened.layoutRevision)
        assertFalse(store.saveIfChanged(reopened))
        assertEquals(original, Files.readString(store.path(world, LayoutKind.SHARED_OVERLAY)))
    }

    @Test
    fun `public control shrink expand and normal close preserve saved position even with a free fallback location`() {
        val store = LayoutStore(directory)
        val world = scope("public-control-resize")
        val session = store.open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        session.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.mouseClicked(10.0, 10.0, 0))
        assertTrue(session.mouseReleased(370.0, 10.0, 0))
        assertEquals(LayoutAnchor.TOP_LEFT, session.moduleViews.single().anchor)
        assertEquals(GridOffset(41, 1), session.moduleViews.single().gridOffset)
        assertEquals(UiRect(369.0, 9.0, 36.0, 36.0), session.moduleViews.single().displayBounds)
        session.setMode(LayoutMode.USE)
        assertTrue(store.saveIfChanged(session))
        val file = store.path(world, LayoutKind.SHARED_OVERLAY)
        val original = Files.readAllBytes(file)

        session.setProtectedBounds(UiRect(72.0, 37.0, 176.0, 166.0))
        session.resize(320, 240)
        val collapsed = session.moduleViews.single()
        assertEquals(LayoutAnchor.TOP_LEFT, collapsed.anchor)
        assertEquals(GridOffset(41, 1), collapsed.gridOffset)
        assertTrue(collapsed.isOffscreen)
        assertTrue(collapsed.isTemporarilyCollapsed)
        assertNull(collapsed.displayBounds)
        assertTrue(session.visibleModuleViews.isEmpty(), "host uses its runtime management fallback, not a saved relocation")
        assertFalse(store.saveIfChanged(session))
        assertTrue(original.contentEquals(Files.readAllBytes(file)))

        session.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
        session.resize(800, 600)
        assertEquals(LayoutAnchor.TOP_LEFT, session.moduleViews.single().anchor)
        assertEquals(GridOffset(41, 1), session.moduleViews.single().gridOffset)
        assertEquals(UiRect(369.0, 9.0, 36.0, 36.0), session.moduleViews.single().displayBounds)
        session.close()
        assertFalse(store.saveIfChanged(session))
        assertTrue(original.contentEquals(Files.readAllBytes(file)))

        val reopenedStore = LayoutStore(directory)
        val reopened = reopenedStore.open(world, LayoutKind.SHARED_OVERLAY)
        reopened.setProtectedBounds(UiRect(72.0, 37.0, 176.0, 166.0))
        reopened.resize(320, 240)
        assertEquals(LayoutAnchor.TOP_LEFT, reopened.moduleViews.single().anchor)
        assertEquals(GridOffset(41, 1), reopened.moduleViews.single().gridOffset)
        assertTrue(reopened.moduleViews.single().isTemporarilyCollapsed)
        reopened.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
        reopened.resize(800, 600)
        assertEquals(UiRect(369.0, 9.0, 36.0, 36.0), reopened.moduleViews.single().displayBounds)
        reopened.close()
        assertFalse(reopenedStore.saveIfChanged(reopened))
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
    }

    @Test
    fun `public layouts reopen independently and transfer only presentation without access or position pools`() {
        val store = LayoutStore(directory)
        val world = scope("public-layout-world")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000015")
        val backpack = store.open(world, LayoutKind.BACKPACK, playerId = player).also { it.resize(900, 594) }
        backpack.setMode(LayoutMode.EDIT)
        assertTrue(backpack.removeModule(backpack.moduleViews.single { it.type == ModuleType.PLAYER_PREVIEW }.instanceId))
        val backpackControl = backpack.moduleViews.first().displayBounds!!
        assertTrue(backpack.mouseClicked(backpackControl.left + 1, backpackControl.top + 1, 0))
        assertTrue(backpack.mouseReleased(backpackControl.left + 10, backpackControl.top + 1, 0))
        backpack.setMode(LayoutMode.USE)
        val backpackBox = requireNotNull(backpack.activateCarriedContainer(requireNotNull(backpack.planCarriedContainerOpen(true))))
        val backpackEnder = requireNotNull(backpack.activateCarriedContainer(requireNotNull(
            backpack.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER))))
        backpack.close()
        assertEquals(listOf(CarriedContainerPosition(backpackBox.anchor, backpackBox.gridOffset)), backpack.shulkerPositions)
        assertEquals(CarriedContainerPosition(backpackEnder.anchor, backpackEnder.gridOffset), backpack.enderPosition)
        assertTrue(store.saveIfChanged(backpack))
        val backpackBytes = Files.readAllBytes(store.path(world, LayoutKind.BACKPACK))

        val overlay = store.open(world, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 594) }
        overlay.setMode(LayoutMode.EDIT)
        val control = overlay.moduleViews.single()
        assertTrue(overlay.mouseClicked(10.0, 10.0, 0))
        assertTrue(overlay.mouseReleased(100.0, 10.0, 0))
        assertTrue(overlay.setAnchor(control.instanceId, LayoutAnchor.BOTTOM_RIGHT))
        val publicControl = overlay.moduleViews.single()
        assertEquals(GridOffset(-85, -61), publicControl.gridOffset)
        overlay.setProtectedBounds(UiRect(405.0, 252.0, 180.0, 180.0))
        overlay.setMode(LayoutMode.USE)
        val boxes = (0..1).map { overlay.activateCarriedContainer(requireNotNull(overlay.planCarriedContainerOpen(it == 0)))!! }
        val ender = overlay.activateCarriedContainer(requireNotNull(overlay.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)))!!
        assertTrue(store.saveIfChanged(overlay))
        val localRoot = JsonParser.parseString(Files.readString(store.path(world, LayoutKind.SHARED_OVERLAY))).asJsonObject
        assertEquals(setOf("version", "kind", "nextInstanceNumber", "modules", "carriedPositions"), localRoot.keySet())
        assertEquals(1, localRoot.getAsJsonArray("modules").size())
        assertEquals(0, localRoot.getAsJsonObject("carriedPositions").size())
        assertTrue(store.carriedContainerPresentations(overlay).isEmpty())

        val export = store.exportLayout(overlay) as LayoutTransferResult.Exported
        assertEquals(1, export.moduleCount)
        val transferRoot = JsonParser.parseString(Files.readString(export.path)).asJsonObject
        assertEquals(setOf("version", "kind", "nextInstanceNumber", "modules"), transferRoot.keySet())
        val exportedControl = transferRoot.getAsJsonArray("modules").single().asJsonObject
        assertEquals(setOf("type", "instanceId", "gridX", "gridY", "anchor", "width", "height", "hidden", "variant", "titleDisplay"),
            exportedControl.keySet())
        assertEquals("inventory_controls", exportedControl.get("type").asString)
        assertEquals("roomy", exportedControl.get("variant").asString)
        assertEquals(publicControl.titleDisplay.id, exportedControl.get("titleDisplay").asString)
        overlay.close()
        assertTrue(store.saveIfChanged(overlay))

        val reload = LayoutStore(directory)
        val reopened = reload.open(world, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 594) }
        assertEquals(publicControl, reopened.moduleViews.single())
        assertEquals(boxes.reversed().map { CarriedContainerPosition(it.anchor, it.gridOffset) }, reopened.shulkerPositions)
        assertEquals(CarriedContainerPosition(ender.anchor, ender.gridOffset), reopened.enderPosition)
        val otherWorld = reload.open(scope("another-public-world"), LayoutKind.SHARED_OVERLAY).also { it.resize(900, 594) }
        assertEquals(GridOffset(1, 1), otherWorld.moduleViews.single().gridOffset)
        assertTrue(otherWorld.shulkerPositions.isEmpty())
        assertNull(otherWorld.enderPosition)
        val remote = reload.open(LayoutEnvironment.multiplayer("public-layout.example"), LayoutKind.SHARED_OVERLAY)
        assertEquals(GridOffset(1, 1), remote.moduleViews.single().gridOffset)
        assertTrue(remote.shulkerPositions.isEmpty())
        assertNull(remote.enderPosition)

        val nextBox = reopened.planCarriedContainerOpen(false)!!
        assertEquals(reopened.shulkerPositions.first(), nextBox.position)
        assertEquals(ModuleTitleDisplay.ON_HOVER, nextBox.titleDisplay)
        assertTrue(reopened.activateCarriedContainer(nextBox) != null)
        val nextEnder = reopened.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER)!!
        assertEquals(reopened.enderPosition, nextEnder.position)
        assertTrue(reopened.activateCarriedContainer(nextEnder) != null)
        reopened.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 0, emptyList<String>()), reload.importLayout(reopened, export.path.fileName.toString()))
        assertEquals(publicControl, reopened.moduleViews.single())
        assertTrue(reopened.shulkerPositions.isEmpty())
        assertNull(reopened.enderPosition)
        val imported = LayoutStore(directory).open(world, LayoutKind.SHARED_OVERLAY).also { it.resize(900, 594) }
        assertEquals(publicControl, imported.moduleViews.single())
        assertTrue(imported.shulkerPositions.isEmpty())
        assertNull(imported.enderPosition)
        reopened.setMode(LayoutMode.USE)
        reopened.activateCarriedContainer(reopened.planCarriedContainerOpen(true)!!)!!
        reopened.activateCarriedContainer(reopened.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        reopened.close()
        reopened.resetToDefaultLayout()
        assertTrue(reopened.shulkerPositions.isEmpty())
        assertNull(reopened.enderPosition)
        assertEquals(GridOffset(1, 1), reopened.moduleViews.single().gridOffset)
        assertTrue(reload.saveIfChanged(reopened))

        assertTrue(backpackBytes.contentEquals(Files.readAllBytes(store.path(world, LayoutKind.BACKPACK))))
        val unchangedBackpack = LayoutStore(directory).open(world, LayoutKind.BACKPACK).also { it.resize(900, 594) }
        assertTrue(unchangedBackpack.moduleViews.none { it.type == ModuleType.PLAYER_PREVIEW || it.type.isCarried })
        assertEquals(GridOffset(2, 1), unchangedBackpack.moduleViews.first().gridOffset)
        assertEquals(backpack.shulkerPositions, unchangedBackpack.shulkerPositions)
        assertEquals(backpack.enderPosition, unchangedBackpack.enderPosition)
    }

    @Test
    fun `committed groups for all direct sources survive a new store with order and selection`() {
        val world = scope("source-presentations")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, playerId = player).also { it.resize(1800, 1200) }
        val ender = CarriedGroupPresentation(playerMain(35), CarriedContainerPresentation(ModuleType.CARRIED_ENDER,
            CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-20, -10)), "default", ModuleTitleDisplay.ON_HOVER))
        val records = listOf(ender) + (0..34).reversed().chunked(5).mapIndexed { index, sources ->
            CarriedGroupPresentation(sources.map(::playerMain), playerMain(sources[2]), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
                CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(index * 20, 10)), "default", ModuleTitleDisplay.ALWAYS))
        }
        assertTrue(store.saveCarriedContainerPresentations(session, records))
        val json = JsonParser.parseString(Files.readString(store.presentationPath(world, player))).asJsonObject
        assertEquals(5, json.get("version").asInt)
        val group = json.getAsJsonArray("groups")[1].asJsonObject
        assertEquals("always", group.get("titleDisplay").asString)
        assertEquals(JsonParser.parseString("""{"domain":"latticeui:player_main","position":34,"qualifier":""}"""),
            group.getAsJsonArray("sources")[0])
        assertEquals(JsonParser.parseString("""{"domain":"latticeui:player_main","position":32,"qualifier":""}"""), group.get("selectedSource"))
        val newStore = LayoutStore(directory)
        val reopened = newStore.open(world, LayoutKind.BACKPACK, playerId = player)
        assertEquals(records, newStore.carriedContainerPresentations(reopened))
        assertTrue(reopened.moduleViews.none { it.type.isCarried })
        assertTrue(reopened.shulkerPositions.isEmpty())
        assertNull(reopened.enderPosition)
    }

    @Test
    fun `previous development caches do not block edits or reset and are not migrated or modified`() {
        val world = scope("pre-group-cache")
        val player = UUID(0, 27)
        val store = LayoutStore(directory)
        val footprint = CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(9, 9)), "default", ModuleTitleDisplay.ALWAYS)
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${world.type}:${world.identity}:$player".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val legacy = directory.resolve("restore-$hash-backpack.json")
        val oldGroup = directory.resolve("restore-groups-$hash-backpack.json")
        val previous = directory.resolve("restore-groups-v3-$hash-backpack.json")
        val old = """{"version":1,"kind":"backpack","presentations":[{"sourceInventoryIndex":9,"type":"carried_shulker","anchor":"TOP_LEFT","gridX":9,"gridY":9,"variant":"titled"}]}"""
        val positional = """{"version":2,"kind":"backpack","groups":[{"sources":[9,4],"selectedSource":4,"type":"carried_shulker","anchor":"TOP_LEFT","gridX":9,"gridY":9,"variant":"titled"}]}"""
        val oldAddresses = """{"version":3,"kind":"backpack","groups":[{"sources":[{"domain":"latticeui:player_main","position":9}],"selectedSource":{"domain":"latticeui:player_main","position":9},"type":"carried_shulker","anchor":"TOP_LEFT","gridX":9,"gridY":9,"variant":"titled"}]}"""
        Files.writeString(legacy, old)
        Files.writeString(oldGroup, positional)
        Files.writeString(previous, oldAddresses)
        val session = store.open(world, LayoutKind.BACKPACK, playerId = player)
        assertTrue(store.carriedContainerPresentations(session).isEmpty())
        val groups = listOf(CarriedGroupPresentation(listOf(playerMain(9), playerMain(4)), playerMain(4), footprint))
        assertTrue(store.saveCarriedContainerPresentationsEdit(session, groups))
        assertEquals(groups, store.carriedContainerPresentations(session))
        assertTrue(store.resetLayout(session))
        assertTrue(store.carriedContainerPresentations(session).isEmpty())
        assertEquals(old, Files.readString(legacy))
        assertEquals(positional, Files.readString(oldGroup))
        assertEquals(oldAddresses, Files.readString(previous))
    }

    @Test
    fun `explicit clear reset and import remove unavailable groups from disk not just from the in memory projection`() {
        val player = UUID(0, 28)
        val record = CarriedGroupPresentation(playerMain(9), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(9, 9)), "default", ModuleTitleDisplay.ALWAYS))
        for (action in listOf("clear", "reset", "import")) {
            val world = scope("unavailable-$action")
            val store = LayoutStore(directory)
            val session = store.open(world, LayoutKind.BACKPACK, playerId = player)
            assertTrue(store.saveCarriedContainerPresentationsEdit(session, listOf(record)))
            val file = store.presentationPath(world, player)
            val unavailable = Files.readString(file).replace("latticeui:player_main", "example:unavailable")
            Files.writeString(file, unavailable)

            val reload = LayoutStore(directory)
            val current = reload.open(world, LayoutKind.BACKPACK, playerId = player)
                .also { it.resize(1200, 900); it.setMode(LayoutMode.EDIT) }
            assertTrue(reload.carriedContainerPresentations(current).isEmpty())
            assertEquals(unavailable, Files.readString(file), "reading unavailable preferences preserves the original bytes")
            when (action) {
                "clear" -> assertTrue(reload.clearCarriedContainerPresentations(current))
                "reset" -> assertTrue(reload.resetLayout(current))
                else -> {
                    val exported = reload.exportLayout(current) as LayoutTransferResult.Exported
                    assertTrue(reload.importLayout(current, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
                }
            }
            assertEquals(0, JsonParser.parseString(Files.readString(file)).asJsonObject.getAsJsonArray("groups").size(),
                "$action must remove the records even if no known group was loaded")
        }
    }

    @Test
    fun `reset clears only the current players restore preferences and keeps shared layout isolation`() {
        val world = scope("restore-reset")
        val alice = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val bob = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val store = LayoutStore(directory)
        val record = listOf(CarriedGroupPresentation(listOf(playerMain(9), playerMain(17)), playerMain(17), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(1, 10)), "default", ModuleTitleDisplay.ALWAYS)))
        val first = store.open(world, LayoutKind.BACKPACK, playerId = alice)
        val second = store.open(world, LayoutKind.BACKPACK, playerId = bob)
        assertTrue(store.saveCarriedContainerPresentations(first, record))
        assertTrue(store.saveCarriedContainerPresentations(second, record))
        first.resetToDefaultLayout()
        store.saveIfChanged(first)
        val reload = LayoutStore(directory)
        assertTrue(reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = alice)).isEmpty())
        assertEquals(record, reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = bob)))
        assertTrue(reload.carriedContainerPresentations(reload.open(scope("different-world"), LayoutKind.BACKPACK, playerId = bob)).isEmpty())
    }

    @Test
    fun `restore display saves changed committed anchor and title but never an edit preview`() {
        val world = scope("restore-committed")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, listOf(ModuleType.CARRIED_SHULKER), player).also { it.resize(800, 600) }
        val module = requireNotNull(session.activateCarriedContainer(requireNotNull(session.planCarriedContainerOpen(true))))
        val original = requireNotNull(session.captureCarriedContainerPresentation(module.instanceId))
        assertTrue(store.saveCarriedContainerPresentations(session, listOf(CarriedGroupPresentation(playerMain(27), original))))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.setAnchor(module.instanceId, LayoutAnchor.TOP_LEFT))
        assertTrue(session.setTitleDisplay(module.instanceId, ModuleTitleDisplay.ON_HOVER))
        val changed = session.moduleViews.single()
        val bounds = changed.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 28, bounds.top + 10, 0))
        val committed = requireNotNull(session.captureCarriedContainerPresentation(module.instanceId))
        assertEquals(LayoutAnchor.TOP_LEFT, committed.position.anchor)
        assertEquals(ModuleTitleDisplay.ON_HOVER, committed.titleDisplay)
        assertNotEquals(original.position.gridOffset, committed.position.gridOffset)
        val moved = session.moduleViews.single().displayBounds!!
        assertTrue(session.mouseClicked(moved.left + 1, moved.top + 1, 0))
        assertTrue(session.mouseDragged(moved.left + 91, moved.top + 1, 0))
        val records = listOf(CarriedGroupPresentation(playerMain(27), requireNotNull(session.captureCarriedContainerPresentation(module.instanceId))))
        assertEquals(committed, records.single().presentation)
        assertTrue(store.saveCarriedContainerPresentations(session, records))
        assertFalse(store.saveCarriedContainerPresentations(session, records))
        val reload = LayoutStore(directory)
        assertEquals(records, reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = player)))
        assertTrue(store.clearCarriedContainerPresentations(session))
        assertTrue(LayoutStore(directory).let { it.carriedContainerPresentations(it.open(world, LayoutKind.BACKPACK, playerId = player)) }.isEmpty())
    }

    @Test
    fun `ending local activity before closing does not erase separately saved committed restore display`() {
        val world = scope("restore-ended-activity")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val types = listOf(ModuleType.CARRIED_SHULKER)
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, types, player).also { it.resize(800, 600) }
        val module = requireNotNull(session.activateCarriedContainer(requireNotNull(session.planCarriedContainerOpen(false))))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.setAnchor(module.instanceId, LayoutAnchor.TOP_LEFT))
        val records = listOf(CarriedGroupPresentation(playerMain(27),
            requireNotNull(session.captureCarriedContainerPresentation(module.instanceId))))
        assertTrue(store.saveCarriedContainerPresentations(session, records))
        assertTrue(session.endCarriedContainer(module.instanceId))
        assertNull(session.captureCarriedContainerPresentation(module.instanceId))
        session.close()
        store.saveIfChanged(session)

        val reload = LayoutStore(directory)
        val reopened = reload.open(world, LayoutKind.BACKPACK, types, player).also { it.resize(800, 600) }
        assertTrue(reopened.moduleViews.isEmpty()) // Disk display alone never recreates activity.
        assertEquals(records, reload.carriedContainerPresentations(reopened))
        assertEquals(LayoutAnchor.TOP_LEFT, records.single().presentation.position.anchor)
        assertEquals(ModuleTitleDisplay.ON_HOVER, records.single().presentation.titleDisplay)
        assertTrue(store.clearCarriedContainerPresentations(session)) // Explicit cancellation stays distinct.
        val cleared = LayoutStore(directory)
        assertTrue(cleared.carriedContainerPresentations(cleared.open(world, LayoutKind.BACKPACK, types, player)).isEmpty())
    }

    @Test
    fun `unreadable or malformed restore preferences stay protected without partial records or overwrites`() {
        val player = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val world = scope("restore-invalid")
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, playerId = player)
        val records = listOf(CarriedGroupPresentation(listOf(playerMain(9), playerMain(3)), playerMain(3), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.CENTER, GridOffset(1, 10)), "default", ModuleTitleDisplay.ALWAYS)))
        assertTrue(store.saveCarriedContainerPresentations(session, records))
        val file = store.presentationPath(world, player)
        val valid = Files.readString(file)
        fun address(position: Int) = """{"domain":"latticeui:player_main","position":$position,"qualifier":""}"""
        fun members(vararg positions: Int) = positions.joinToString(prefix = "[", postfix = "]", transform = ::address)
        fun withField(field: String, json: String) = JsonParser.parseString(valid).asJsonObject.also {
            it.getAsJsonArray("groups").first().asJsonObject.add(field, JsonParser.parseString(json))
        }.toString()
        val positionalV2 = """{"version":2,"kind":"backpack","groups":[{"sources":[9,3],"selectedSource":3,"type":"carried_shulker","anchor":"CENTER","gridX":1,"gridY":10,"variant":"titled"}]}"""
        val invalid = listOf(
            "not json", positionalV2,
            valid.replace("backpack", "shared_overlay"), valid.replace("carried_shulker", "inventory_main"),
            valid.replace("\"default\"", "\"unknown\""), valid.replace("\"always\"", "\"on_hover\""),
            valid.replace("carried_shulker", "carried_ender"), valid.replace("CENTER", "NOWHERE"),
            valid.replace("\"gridX\": 1", "\"gridX\": 1000001"),
            valid.replace("\"gridX\": 1", "\"gridX\": 1.5"),
            withField("selectedSource", address(36)), withField("selectedSource", address(10)),
            withField("selectedSource", "3"), withField("selectedSource", address(3).replace("latticeui:player_main", "latticeui:unknown")),
            withField("sources", members()), withField("sources", members(3, 3)), withField("sources", "[9,3]"),
            withField("sources", members(9, 3, 4, 5, 6, 7)),
            withField("sources", members(9, 3).replace("\"position\":9", "\"position\":\"9\"")),
            withField("sources", members(9, 3).replace("\"position\":9", "\"position\":9.0")),
            withField("sources", members(9, 3).replace("latticeui:player_main", "latticeui:unknown")),
            withField("sources", members(9, 3).replace("latticeui:player_main", "Invalid Domain")),
            withField("sources", members(9, 3).replace("\"position\":9", "\"position\":9,\"token\":999")),
            valid.replace("\"variant\":", "\"token\": 999, \"variant\":"),
            JsonParser.parseString(valid).asJsonObject.also { root ->
                val entries = root.getAsJsonArray("groups")
                entries.add(entries.first().deepCopy().asJsonObject.also { it.add("sources", JsonParser.parseString(members(8, 3))) })
            }.toString(),
            JsonParser.parseString(valid).asJsonObject.also { root ->
                val entries = root.getAsJsonArray("groups")
                val first = entries.first().asJsonObject
                first.addProperty("type", "carried_ender")
                first.add("sources", JsonParser.parseString(members(3)))
                entries.add(first.deepCopy().also {
                    it.add("sources", JsonParser.parseString(members(10)))
                    it.add("selectedSource", JsonParser.parseString(address(10)))
                })
            }.toString(),
            "x".repeat(64 * 1024 + 1), "[".repeat(2000) + "0" + "]".repeat(2000),
        )
        for (bytes in invalid) {
            Files.writeString(file, bytes)
            val reloaded = LayoutStore(directory)
            val opened = reloaded.open(world, LayoutKind.BACKPACK, playerId = player)
            assertEquals(LayoutWarning.READ_ONLY, reloaded.warning(opened))
            assertTrue(reloaded.carriedContainerPresentations(opened).isEmpty())
            assertFalse(reloaded.saveCarriedContainerPresentations(opened, records))
            assertFalse(reloaded.clearCarriedContainerPresentations(opened))
            assertEquals(bytes, Files.readString(file))
        }
        Files.write(file, byteArrayOf(0xc3.toByte(), 0x28))
        val badUtf = LayoutStore(directory)
        val opened = badUtf.open(world, LayoutKind.BACKPACK, playerId = player)
        assertEquals(LayoutWarning.READ_ONLY, badUtf.warning(opened))
        assertFalse(badUtf.saveCarriedContainerPresentations(opened, records))
        assertTrue(byteArrayOf(0xc3.toByte(), 0x28).contentEquals(Files.readAllBytes(file)))
    }

    @Test
    fun `restore writer rejects invalid mappings and external edits without replacing a readable file`() {
        val world = scope("restore-writer")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, playerId = player)
        val record = CarriedGroupPresentation(playerMain(9), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.CENTER, GridOffset(1, 10)), "default", ModuleTitleDisplay.ON_HOVER))
        assertTrue(store.saveCarriedContainerPresentations(session, listOf(record)))
        val file = store.presentationPath(world, player)
        val original = Files.readString(file)
        for (invalid in listOf(
            listOf(record, record), (0..36).map { CarriedGroupPresentation(record.selectedSource.copy(position = it), record.presentation) },
            listOf(CarriedGroupPresentation(record.selectedSource.copy(position = -1), record.presentation)),
            listOf(CarriedGroupPresentation(record.selectedSource.copy(domain = ResourceLocation.parse("latticeui:unknown")), record.presentation)),
            listOf(record.copy(sources = listOf(playerMain(9), playerMain(12)))),
            listOf(record.copy(selectedSource = playerMain(12))),
            listOf(record.copy(presentation = record.presentation.copy(type = ModuleType.INVENTORY_MAIN))),
            listOf(record.copy(presentation = record.presentation.copy(variantId = "unknown"))),
            listOf(record.copy(presentation = record.presentation.copy(position = CarriedContainerPosition(LayoutAnchor.CENTER, GridOffset(Int.MAX_VALUE, 0))))),
        )) {
            assertFalse(store.saveCarriedContainerPresentations(session, invalid))
            assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))
            assertEquals(original, Files.readString(file))
        }
        val competingStore = LayoutStore(directory)
        val competing = competingStore.open(world, LayoutKind.BACKPACK, playerId = player)
        val changed = listOf(CarriedGroupPresentation(playerMain(12), record.presentation))
        assertTrue(competingStore.saveCarriedContainerPresentations(competing, changed))
        assertFalse(store.saveCarriedContainerPresentationsEdit(session, listOf(record)), "unchanged live records still require disk verification")
        assertFalse(store.clearCarriedContainerPresentations(session))
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, store.warning(session))
        val reload = LayoutStore(directory)
        assertEquals(changed, reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = player)))
    }

    @Test
    fun `read only restore preferences cannot be replaced even by explicit clear`() {
        val world = scope("restore-read-only")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val store = LayoutStore(directory)
        val session = store.open(world, LayoutKind.BACKPACK, playerId = player)
        val record = listOf(CarriedGroupPresentation(playerMain(9), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.CENTER, GridOffset(1, 10)), "default", ModuleTitleDisplay.ON_HOVER)))
        assertTrue(store.saveCarriedContainerPresentations(session, record))
        val type = ModuleType.CARRIED_SHULKER
        val closed = ModulePresentation(type, record.single().presentation.position, type.defaultSize, "default", ModuleTitleDisplay.ALWAYS)
        assertTrue(store.saveRecentlyClosed(session, type, closed))
        val file = store.presentationPath(world, player)
        val original = Files.readString(file)
        withReadOnlyFile(file) {
            val reload = LayoutStore(directory)
            val opened = reload.open(world, LayoutKind.BACKPACK, playerId = player)
            assertEquals(LayoutWarning.READ_ONLY, reload.warning(opened))
            assertEquals(record, reload.carriedContainerPresentations(opened))
            assertEquals(closed, reload.recentlyClosed(opened, type))
            assertFalse(reload.saveRecentlyClosed(opened, type, null))
            assertFalse(reload.clearCarriedContainerPresentations(opened))
            assertFalse(reload.saveCarriedContainerPresentations(opened, record))
            assertFalse(reload.saveCarriedContainerPresentationsEdit(opened, record))
            assertEquals(original, Files.readString(file))
        }
    }

    @Test
    fun `restore files and ancestor symlinks cannot redirect reads or writes outside the store`() {
        val world = scope("restore-symlink")
        val player = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val store = LayoutStore(directory.resolve("layouts"))
        val file = store.presentationPath(world, player)
        Files.createDirectories(file.parent)
        val target = directory.resolve("untouched.json")
        Files.writeString(target, "must not touch")
        try { Files.createSymbolicLink(file, target) } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "Windows symlink privilege unavailable")
        }
        val record = listOf(CarriedGroupPresentation(playerMain(9), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.CENTER, GridOffset(1, 10)), "default", ModuleTitleDisplay.ON_HOVER)))
        val opened = store.open(world, LayoutKind.BACKPACK, playerId = player)
        assertEquals(LayoutWarning.READ_ONLY, store.warning(opened))
        assertFalse(store.saveCarriedContainerPresentations(opened, record))
        assertEquals("must not touch", Files.readString(target))
        val linkedDirectory = directory.resolve("linked-layouts")
        Files.createSymbolicLink(linkedDirectory, file.parent)
        val linkedStore = LayoutStore(linkedDirectory)
        val otherPlayer = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val linked = linkedStore.open(world, LayoutKind.BACKPACK, playerId = otherPlayer)
        assertEquals(LayoutWarning.READ_ONLY, linkedStore.warning(linked))
        assertFalse(linkedStore.saveCarriedContainerPresentations(linked, record))
        assertFalse(Files.exists(store.presentationPath(world, otherPlayer)))
    }

    @Test
    fun `crafting variant and position survive save and invalid old or mismatched records recover as corrupt`() {
        val store = LayoutStore(directory)
        val scope = scope("crafting-variant")
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val bounds = crafting.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 1, bounds.top - 35, 0))
        assertTrue(session.setVariant(crafting.instanceId, "vertical"))
        val changed = session.moduleViews.single { it.instanceId == crafting.instanceId }
        assertTrue(store.saveIfChanged(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val original = JsonParser.parseString(Files.readString(file)).asJsonObject
        fun craft(root: com.google.gson.JsonObject) = root.getAsJsonArray("modules").map { it.asJsonObject }
            .single { it.get("type").asString == ModuleType.INVENTORY_CRAFTING.stableId }
        assertEquals("vertical", craft(original).get("variant").asString)
        assertEquals(36, craft(original).get("width").asInt)
        assertEquals(72, craft(original).get("height").asInt)
        val reopened = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(changed.gridOffset, reopened.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.gridOffset)
        assertEquals("vertical", reopened.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.variantId)
        for (mutate in listOf<(com.google.gson.JsonObject) -> Unit>(
            { it.remove("variant") }, { it.addProperty("variant", "horizontal") },
            { it.addProperty("height", 36) }, { it.addProperty("variant", "unknown") },
        )) {
            val invalid = original.deepCopy()
            mutate(craft(invalid))
            Files.writeString(file, invalid.toString())
            val fallback = store.open(scope, LayoutKind.BACKPACK)
            assertEquals(LayoutWarning.CORRUPT_DEFAULTS, store.warning(fallback))
            assertEquals("horizontal", fallback.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.variantId)
        }
    }

    @Test
    fun `control footprint persists in GUI pixels and legacy control bytes recover as corrupt defaults`() {
        val store = LayoutStore(directory)
        val scope = scope("control-grid-pixels")
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val controls = session.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }
        val bounds = controls.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 10, bounds.top + 1, 0))
        assertTrue(store.saveIfChanged(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val saved = JsonParser.parseString(Files.readString(file)).asJsonObject
        fun com.google.gson.JsonObject.module(type: ModuleType) = getAsJsonArray("modules")
            .map { it.asJsonObject }.single { it.get("type").asString == type.stableId }
        assertEquals(36, saved.module(ModuleType.INVENTORY_CONTROLS).get("width").asInt)
        assertEquals(36, saved.module(ModuleType.INVENTORY_CONTROLS).get("height").asInt)
        assertEquals(162, saved.module(ModuleType.INVENTORY_MAIN).get("width").asInt)
        val reopened = LayoutStore(directory).open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(GridOffset(2, 1), reopened.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.gridOffset)
        assertEquals(ModuleSize(36, 36), reopened.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.size)

        val legacy = saved.deepCopy()
        legacy.module(ModuleType.INVENTORY_CONTROLS).apply { addProperty("width", 32); addProperty("height", 60) }
        val legacyBytes = legacy.toString()
        Files.writeString(file, legacyBytes)
        val recoveringStore = LayoutStore(directory)
        val defaults = recoveringStore.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(LayoutWarning.CORRUPT_DEFAULTS, recoveringStore.warning(defaults))
        assertEquals(UiRect(9.0, 9.0, 36.0, 36.0),
            defaults.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.displayBounds)
        assertEquals(legacyBytes, Files.readString(file)) // An unsuccessful read never rewrites the file.
        assertEquals(saved.module(ModuleType.INVENTORY_MAIN), legacy.module(ModuleType.INVENTORY_MAIN))

        defaults.setMode(LayoutMode.EDIT)
        assertTrue(defaults.hideModule(defaults.moduleViews.single { it.type == ModuleType.INVENTORY_MAIN }.instanceId))
        assertTrue(recoveringStore.saveIfChanged(defaults))
        assertEquals(legacyBytes, Files.readString(file.resolveSibling("${file.fileName}.corrupt")))
        val repaired = JsonParser.parseString(Files.readString(file)).asJsonObject
        assertEquals(saved.module(ModuleType.INVENTORY_OFFHAND), repaired.module(ModuleType.INVENTORY_OFFHAND))
        assertEquals(36, repaired.module(ModuleType.INVENTORY_CONTROLS).get("width").asInt)
        assertEquals(36, repaired.module(ModuleType.INVENTORY_CONTROLS).get("height").asInt)
    }

    @Test
    fun `local unknown variant object and custom fields survive edits as opaque dormant records`() {
        val store = LayoutStore(directory)
        val scope = scope("unknown-variant")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val unknown = JsonParser.parseString(
            """{"type":"future_module","instanceId":"future-80","gridX":0,"gridY":0,"anchor":"CENTER","width":44,"height":44,"hidden":false,"variant":{"shape":[0,1]},"custom":{"tag":"opaque"}}""").asJsonObject
        val root = JsonParser.parseString("""{"version":1,"kind":"backpack","modules":[]}""").asJsonObject
        root.getAsJsonArray("modules").add(unknown)
        Files.writeString(file, root.toString())
        val session = store.open(scope, LayoutKind.BACKPACK, inventoryTypes).also { it.resize(800, 600) }
        assertNull(store.warning(session))
        session.setMode(LayoutMode.EDIT)
        assertEquals(ModuleType.INVENTORY_MAIN, session.addModule(ModuleType.INVENTORY_MAIN)?.type)
        assertTrue(store.saveIfChanged(session))
        val saved = JsonParser.parseString(Files.readString(file)).asJsonObject.getAsJsonArray("modules")
        assertEquals(unknown, saved.first().asJsonObject)
        assertEquals(listOf(ModuleType.INVENTORY_MAIN),
            store.open(scope, LayoutKind.BACKPACK, inventoryTypes).moduleViews.map { it.type })
        val withString = JsonParser.parseString(Files.readString(file)).asJsonObject
        withString.getAsJsonArray("modules").first().asJsonObject.addProperty("variant", "future/shape-v2")
        Files.writeString(file, withString.toString())
        val reopenedStore = LayoutStore(directory)
        val reopened = reopenedStore.open(scope, LayoutKind.BACKPACK, inventoryTypes)
        assertNull(reopenedStore.warning(reopened))
        reopened.setMode(LayoutMode.EDIT)
        assertTrue(reopened.hideModule(reopened.moduleViews.single().instanceId))
        assertTrue(reopenedStore.saveIfChanged(reopened))
        assertEquals("future/shape-v2", JsonParser.parseString(Files.readString(file)).asJsonObject
            .getAsJsonArray("modules").first().asJsonObject.get("variant").asString)
    }

    @Test
    fun `local layout validates explicit variant and matching footprint without migrating old nonvariant modules`() {
        val store = LayoutStore(directory)
        val scope = scope("variant-local")
        val initial = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        initial.setMode(LayoutMode.EDIT)
        val equipment = initial.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        assertTrue(initial.setVariant(equipment.instanceId, "square"))
        assertTrue(store.saveIfChanged(initial))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val original = JsonParser.parseString(Files.readString(file)).asJsonObject
        val armor = original.getAsJsonArray("modules").map { it.asJsonObject }
            .single { it.get("type").asString == ModuleType.INVENTORY_EQUIPMENT.stableId }
        assertEquals("square", armor.get("variant").asString)
        assertEquals("square", store.open(scope, LayoutKind.BACKPACK).moduleViews
            .single { it.type == ModuleType.INVENTORY_EQUIPMENT }.variantId)
        for (mutate in listOf<(com.google.gson.JsonObject) -> Unit>(
            { it.remove("variant") },
            { it.addProperty("variant", "not-a-variant") },
            { it.addProperty("variant", "vertical") },
            { it.addProperty("variant", false) },
        )) {
            val bad = original.deepCopy()
            val badArmor = bad.getAsJsonArray("modules").map { it.asJsonObject }
                .single { it.get("type").asString == ModuleType.INVENTORY_EQUIPMENT.stableId }
            mutate(badArmor)
            Files.writeString(file, bad.toString())
            assertEquals(LayoutWarning.CORRUPT_DEFAULTS, store.warning(store.open(scope, LayoutKind.BACKPACK)))
        }
        val nonvariant = original.deepCopy()
        nonvariant.getAsJsonArray("modules").map { it.asJsonObject }
            .single { it.get("type").asString == ModuleType.INVENTORY_MAIN.stableId }
            .addProperty("variant", "vertical")
        Files.writeString(file, nonvariant.toString())
        assertEquals(LayoutWarning.CORRUPT_DEFAULTS, store.warning(store.open(scope, LayoutKind.BACKPACK)))
        Files.writeString(file, original.toString())
        assertNull(store.warning(store.open(scope, LayoutKind.BACKPACK)))
    }

    @Test
    fun `committed inventory edits survive reopening but drag previews do not`() {
        val store = LayoutStore(directory)
        val scope = scope("save")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        val (main, hotbar) = session.moduleViews
        assertTrue(session.hideModule(hotbar.instanceId))
        assertTrue(session.setAnchor(main.instanceId, LayoutAnchor.TOP_LEFT))
        val bounds = session.moduleViews.first().displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 19, bounds.top + 10, 0))
        val committed = session.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.anchor, it.size, it.isVisible) }
        val moved = session.moduleViews.first().displayBounds!!
        assertTrue(session.mouseClicked(moved.left + 1, moved.top + 1, 0))
        assertTrue(session.mouseDragged(moved.left + 80, moved.top + 1, 0))
        session.close()
        assertTrue(store.saveIfChanged(session))

        val json = Files.readString(store.path(scope, LayoutKind.BACKPACK))
        assertTrue(json.contains("\"inventory_main\""))
        assertTrue(json.contains("\"inventory_hotbar\""))
        assertFalse(json.contains("dragPreview"))
        assertFalse(json.contains("itemStack"))
        val reopened = store.openInventory(scope, LayoutKind.BACKPACK)
        reopened.resize(800, 600)
        assertEquals(committed, reopened.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.anchor, it.size, it.isVisible) })
    }

    @Test
    fun `scope and kind isolate inventory edits when overlay control definition is unavailable`() {
        val store = LayoutStore(directory)
        val one = scope("one")
        val remote = LayoutEnvironment.multiplayer("Example.Org:25565")
        val backpack = store.openInventory(one, LayoutKind.BACKPACK)
        backpack.setMode(LayoutMode.EDIT)
        assertTrue(backpack.hideModule(backpack.moduleViews.first().instanceId))
        assertTrue(store.saveIfChanged(backpack))
        val overlay = store.openInventory(one, LayoutKind.SHARED_OVERLAY)
        assertTrue(overlay.moduleViews.isEmpty())
        overlay.resize(800, 600)
        overlay.setMode(LayoutMode.EDIT)
        assertTrue(overlay.moduleTypes.isEmpty())
        assertFalse(overlay.canAdd(ModuleType.INVENTORY_HOTBAR))
        assertNull(overlay.addModule(ModuleType.INVENTORY_HOTBAR))
        assertFalse(store.saveIfChanged(overlay))
        assertFalse(store.openInventory(one, LayoutKind.BACKPACK).moduleViews.first().isVisible)
        assertTrue(store.openInventory(one, LayoutKind.SHARED_OVERLAY).moduleViews.isEmpty())
        assertEquals(2, store.openInventory(scope("two"), LayoutKind.BACKPACK).moduleViews.size)
        assertEquals(2, store.openInventory(remote, LayoutKind.BACKPACK).moduleViews.size)
        assertTrue(store.openInventory(scope("two"), LayoutKind.SHARED_OVERLAY).moduleViews.isEmpty())
        assertEquals(LayoutEnvironment.multiplayer("example.org"), remote)
        assertNotEquals(store.path(one, LayoutKind.BACKPACK), store.path(one, LayoutKind.SHARED_OVERLAY))
    }

    @Test
    fun `passive reads resize and use mode do not write a layout`() {
        val store = LayoutStore(directory)
        val scope = scope("passive")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        session.resize(800, 600)
        session.moduleViews
        session.visibleModuleViews
        assertFalse(store.saveIfChanged(session))
        assertFalse(Files.exists(store.path(scope, LayoutKind.BACKPACK)))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first().instanceId))
        assertTrue(store.saveIfChanged(session))
        val modified = Files.getLastModifiedTime(store.path(scope, LayoutKind.BACKPACK))
        session.setMode(LayoutMode.USE)
        session.resize(400, 300)
        assertFalse(store.saveIfChanged(session))
        assertEquals(modified, Files.getLastModifiedTime(store.path(scope, LayoutKind.BACKPACK)))
    }

    @Test
    fun `invalid inventory records recover on edit while unsupported versions and wrong kind stay protected`() {
        val store = LayoutStore(directory)
        val valid = """{"version":1,"kind":"backpack","modules":[{"type":"inventory_main","instanceId":"main-1","gridX":0,"gridY":0,"anchor":"CENTER","width":162,"height":54,"hidden":false,"variant":"default"}]}"""
        val cases = listOf(
            "not json" to LayoutWarning.CORRUPT_DEFAULTS,
            valid.replace("\"version\":1", "\"version\":2") to LayoutWarning.READ_ONLY,
            valid.replace("\"backpack\"", "\"shared_overlay\"") to LayoutWarning.READ_ONLY,
            valid.replace("\"width\":162", "\"width\":163") to LayoutWarning.CORRUPT_DEFAULTS,
            valid.replace("\"height\":54", "\"height\":76") to LayoutWarning.CORRUPT_DEFAULTS,
            valid.replace("\"width\":162,\"height\":54", "\"width\":180,\"height\":62") to LayoutWarning.CORRUPT_DEFAULTS,
            valid.replace("\"gridX\":0", "\"gridX\":1.5") to LayoutWarning.CORRUPT_DEFAULTS,
            valid.replace("\"anchor\":\"CENTER\"", "\"anchor\":\"NOWHERE\"") to LayoutWarning.CORRUPT_DEFAULTS,
            valid.replace("\"hidden\":false", "\"hidden\":\"false\"") to LayoutWarning.CORRUPT_DEFAULTS,
            valid.replace("\"modules\":[", "\"modules\":[${valid.substringAfter("\"modules\":[").substringBeforeLast("]")},") to LayoutWarning.CORRUPT_DEFAULTS,
        )
        cases.forEachIndexed { index, (bad, warning) ->
            val scope = scope("invalid-$index")
            val file = store.path(scope, LayoutKind.BACKPACK)
            Files.createDirectories(file.parent)
            Files.writeString(file, bad)
            val session = store.openInventory(scope, LayoutKind.BACKPACK)
            assertEquals(warning, store.warning(session))
            session.setMode(LayoutMode.EDIT)
            assertTrue(session.hideModule(session.moduleViews.first().instanceId))
            assertEquals(warning == LayoutWarning.CORRUPT_DEFAULTS, store.saveIfChanged(session))
            if (warning == LayoutWarning.READ_ONLY) assertEquals(bad, Files.readString(file))
            else assertEquals(bad, Files.readString(file.resolveSibling("${file.fileName}.corrupt")))
        }
    }

    @Test
    fun `corrupt primary restores backup before archiving damaged bytes`() {
        val store = LayoutStore(directory)
        val scope = scope("backup")
        val initial = store.openInventory(scope, LayoutKind.BACKPACK)
        initial.setMode(LayoutMode.EDIT)
        assertTrue(initial.hideModule(initial.moduleViews.first().instanceId))
        assertTrue(store.saveIfChanged(initial))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val backup = file.resolveSibling("${file.fileName}.bak")
        Files.copy(file, backup)
        val bytes = Files.readAllBytes(backup)
        Files.writeString(file, "broken primary")
        val recovered = store.openInventory(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.RECOVERED_BACKUP, store.warning(recovered))
        assertFalse(recovered.moduleViews.first().isVisible)
        recovered.setMode(LayoutMode.EDIT)
        assertTrue(recovered.removeModule(recovered.moduleViews.first().instanceId))
        assertTrue(store.saveIfChanged(recovered))
        assertEquals("broken primary", Files.readString(file.resolveSibling("${file.fileName}.corrupt")))
        assertTrue(bytes.contentEquals(Files.readAllBytes(backup)))
        assertEquals(1, store.openInventory(scope, LayoutKind.BACKPACK).moduleViews.size)
    }

    @Test
    fun `newer primary does not implicitly roll back to an older backup`() {
        val store = LayoutStore(directory)
        val scope = scope("newer")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val newer = """{"version":2,"kind":"backpack","modules":[]}"""
        Files.writeString(file, newer)
        Files.writeString(file.resolveSibling("${file.fileName}.bak"), """{"version":1,"kind":"backpack","modules":[]}""")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY, store.warning(session))
        assertEquals(2, session.moduleViews.size)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first().instanceId))
        assertFalse(store.saveIfChanged(session))
        assertFalse(store.saveEdit(session))
        assertEquals(newer, Files.readString(file))
    }

    @Test
    fun `reader refuses oversized primary and can load backup read only`() {
        val store = LayoutStore(directory)
        val scope = scope("oversized")
        val initial = store.openInventory(scope, LayoutKind.BACKPACK)
        initial.setMode(LayoutMode.EDIT)
        assertTrue(initial.hideModule(initial.moduleViews.first().instanceId))
        assertTrue(store.saveIfChanged(initial))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val backup = file.resolveSibling("${file.fileName}.bak")
        Files.copy(file, backup)
        val oversized = "x".repeat(4 * 1024 * 1024 + 1)
        Files.writeString(file, oversized)
        val recovered = store.openInventory(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY_BACKUP, store.warning(recovered))
        assertFalse(recovered.moduleViews.first().isVisible)
        recovered.setMode(LayoutMode.EDIT)
        assertTrue(recovered.removeModule(recovered.moduleViews.first().instanceId))
        assertFalse(store.saveIfChanged(recovered))
        assertEquals(oversized.length.toLong(), Files.size(file))
    }

    @Test
    fun `reader rejects symbolic layout path without touching target`() {
        val store = LayoutStore(directory)
        val scope = scope("symlink")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val target = directory.resolve("target.json")
        Files.writeString(target, "must not touch")
        try { Files.createSymbolicLink(file, target) } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "Windows symlink privilege unavailable")
        }
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY, store.warning(session))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first().instanceId))
        assertFalse(store.saveIfChanged(session))
        assertEquals("must not touch", Files.readString(target))
    }

    @Test
    fun `record limit permits one real inventory module at 1024 but refuses 1025`() {
        val store = LayoutStore(directory)
        val scope = scope("record-limit")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val dormant = (1..1023).joinToString(",") { number ->
            """{"type":"future_module","instanceId":"future-$number","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":false}"""
        }
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[$dormant]}""")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        assertNull(store.warning(session))
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        requireNotNull(session.addModule(ModuleType.INVENTORY_MAIN))
        assertTrue(store.saveIfChanged(session))
        val atLimit = Files.readString(file)
        val reopened = store.openInventory(scope, LayoutKind.BACKPACK)
        reopened.resize(800, 600)
        reopened.setMode(LayoutMode.EDIT)
        assertNull(reopened.addModule(ModuleType.INVENTORY_HOTBAR), "the session now rejects an edit that cannot fit the persisted record bound")
        assertFalse(store.saveIfChanged(reopened))
        assertNull(store.warning(reopened))
        assertEquals(atLimit, Files.readString(file))
    }

    @Test
    fun `pretty printing an oversized dormant record cannot replace readable layout`() {
        val store = LayoutStore(directory)
        val scope = scope("large-dormant")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val unknown = """{"type":"future_module","instanceId":"missing","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":false,"settings":[${"[0],".repeat(140_000)}[0]]}"""
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[$unknown]}""")
        val original = Files.readString(file)
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        assertNull(store.warning(session))
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        requireNotNull(session.addModule(ModuleType.INVENTORY_MAIN))
        assertFalse(store.saveIfChanged(session))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))
        assertEquals(original, Files.readString(file))
    }

    @Test
    fun `instance IDs and allocation survive removal reopening and dormant IDs`() {
        val store = LayoutStore(directory)
        val scope = scope("numbers")
        val first = store.openInventory(scope, LayoutKind.BACKPACK)
        first.resize(800, 600)
        first.setMode(LayoutMode.EDIT)
        val hotbar = first.moduleViews.last()
        assertTrue(first.removeModule(hotbar.instanceId))
        assertEquals(1, first.moduleViews.size)
        assertTrue(store.saveIfChanged(first))
        val reopened = store.openInventory(scope, LayoutKind.BACKPACK)
        reopened.resize(800, 600)
        reopened.setMode(LayoutMode.EDIT)
        val replacement = requireNotNull(reopened.addModule(ModuleType.INVENTORY_HOTBAR))
        assertNotEquals(hotbar.instanceId, replacement.instanceId)
        assertEquals(2, replacement.instanceNumber)
        assertTrue(store.saveIfChanged(reopened))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val root = JsonParser.parseString(Files.readString(file)).asJsonObject
        root.getAsJsonArray("modules").add(JsonParser.parseString(
            """{"type":"future_module","instanceId":"future-99","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":true}"""))
        root.addProperty("nextInstanceNumber", 100)
        Files.writeString(file, root.toString())
        val withDormant = store.openInventory(scope, LayoutKind.BACKPACK)
        withDormant.resize(800, 600)
        withDormant.setMode(LayoutMode.EDIT)
        assertTrue(withDormant.removeModule(replacement.instanceId))
        val next = requireNotNull(withDormant.addModule(ModuleType.INVENTORY_HOTBAR))
        assertEquals(2, next.instanceNumber)
        assertEquals("inventory_hotbar-100", next.instanceId)
    }

    @Test
    fun `unavailable inventory module retains original record through edits and returns when available`() {
        val store = LayoutStore(directory)
        val scope = scope("dormant")
        val initial = store.openInventory(scope, LayoutKind.BACKPACK)
        initial.setMode(LayoutMode.EDIT)
        assertTrue(initial.hideModule(initial.moduleViews.first().instanceId))
        assertTrue(store.saveIfChanged(initial))
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.writeString(file, Files.readString(file).replace("\"type\": \"inventory_hotbar\"",
            "\"type\": \"inventory_hotbar\", \"futureSetting\": {\"x\": 42}"))
        val restricted = store.openInventory(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_MAIN))
        assertEquals(1, restricted.moduleViews.size)
        restricted.setMode(LayoutMode.EDIT)
        assertTrue(restricted.removeModule(restricted.moduleViews.single().instanceId))
        assertTrue(store.saveIfChanged(restricted))
        assertTrue(Files.readString(file).contains("\"futureSetting\""))
        val restored = store.openInventory(scope, LayoutKind.BACKPACK)
        assertEquals(listOf(ModuleType.INVENTORY_HOTBAR), restored.moduleViews.map { it.type })
    }

    @Test
    fun `unknown modules remain dormant and reserve their identifiers`() {
        val store = LayoutStore(directory)
        val scope = scope("unknown")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[{"type":"future_module","instanceId":"inventory_main-1","gridX":0,"gridY":0,"anchor":"CENTER","width":72,"height":54,"hidden":true,"settings":{"custom":[1,2]}}]}""")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        assertTrue(session.moduleViews.isEmpty())
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        val main = requireNotNull(session.addModule(ModuleType.INVENTORY_MAIN))
        assertNotEquals("inventory_main-1", main.instanceId)
        assertTrue(store.saveIfChanged(session))
        assertTrue(Files.readString(file).contains("\"settings\""))
    }

    @Test
    fun `deep dormant settings are rejected before parsing`() {
        val store = LayoutStore(directory)
        val scope = scope("deep")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val deep = "[".repeat(2000) + "0" + "]".repeat(2000)
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[{"type":"future_module","instanceId":"missing","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":false,"settings":$deep}]}""")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.CORRUPT_DEFAULTS, store.warning(session))
        assertEquals(2, session.moduleViews.size)
    }

    @Test
    fun `two stores detect external changes instead of overwriting prior edits`() {
        val scope = scope("concurrent")
        val firstStore = LayoutStore(directory)
        val secondStore = LayoutStore(directory)
        val first = firstStore.openInventory(scope, LayoutKind.BACKPACK)
        val second = secondStore.openInventory(scope, LayoutKind.BACKPACK)
        first.setMode(LayoutMode.EDIT)
        second.setMode(LayoutMode.EDIT)
        assertTrue(first.hideModule(first.moduleViews.first().instanceId))
        assertTrue(second.removeModule(second.moduleViews.first().instanceId))
        assertTrue(firstStore.saveIfChanged(first))
        assertFalse(secondStore.saveIfChanged(second))
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, secondStore.warning(second))
        assertFalse(firstStore.openInventory(scope, LayoutKind.BACKPACK).moduleViews.first().isVisible)
    }

    @Test
    fun `save failure is retryable after storage becomes writable`() {
        val root = directory.resolve("blocked")
        Files.writeString(root, "not a directory")
        val store = LayoutStore(root)
        val scope = scope("world")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first().instanceId))
        assertFalse(store.saveIfChanged(session))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))
        Files.delete(root)
        Files.createDirectories(root)
        assertTrue(store.saveIfChanged(session))
        assertNull(store.warning(session))
    }

    @Test
    fun `previous layout is backed up on replacement and external edits stay untouched`() {
        val store = LayoutStore(directory)
        val scope = scope("backup-replace")
        val session = store.openInventory(scope, LayoutKind.BACKPACK)
        session.setMode(LayoutMode.EDIT)
        val mainId = session.moduleViews.first().instanceId
        assertTrue(session.hideModule(mainId))
        assertTrue(store.saveIfChanged(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val original = Files.readString(file)
        assertTrue(session.removeModule(mainId))
        assertTrue(store.saveIfChanged(session))
        assertEquals(original, Files.readString(file.resolveSibling("${file.fileName}.bak")))
        val reopened = store.openInventory(scope, LayoutKind.BACKPACK)
        Files.writeString(file, "external change")
        reopened.resetToDefaultLayout()
        assertFalse(store.saveIfChanged(reopened))
        assertEquals("external change", Files.readString(file))
    }
}
