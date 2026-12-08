package com.nullsora.latticeui.layout

import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.layout.LayoutWarning
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleTitleDisplay

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LayoutTransferTest {
    @Test
    fun `public import cannot report success or change live layout when restoring display file is protected`() {
        val world = LayoutEnvironment.multiplayer("public-import.example")
        val player = java.util.UUID.fromString("00000000-0000-0000-0000-000000000019")
        val store = LayoutStore(directory)
        val layout = store.open(world, LayoutKind.SHARED_OVERLAY, playerId = player).also { it.resize(900, 600) }
        val box = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
        val records = listOf(CarriedGroupPresentation(listOf(playerMain(23), playerMain(7)), playerMain(7), layout.captureCarriedContainerPresentation(box.instanceId)!!))
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, records))
        val exported = store.exportLayout(layout) as LayoutTransferResult.Exported
        layout.setMode(LayoutMode.EDIT)
        val controls = layout.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }
        assertTrue(layout.setVariant(controls.instanceId, "compact"))
        assertTrue(store.saveEdit(layout))
        val before = layout.moduleViews
        val base = store.path(world, LayoutKind.SHARED_OVERLAY)
        val baseBytes = Files.readAllBytes(base)
        val file = store.presentationPath(world, player, LayoutKind.SHARED_OVERLAY)
        val bytes = Files.readAllBytes(file)
        java.nio.channels.FileChannel.open(file.resolveSibling("${file.fileName}.lock"), java.nio.file.StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED), store.importLayout(layout, exported.path.fileName.toString()))
            }
        }
        assertEquals(before, layout.moduleViews)
        assertEquals(records, store.carriedContainerPresentations(layout))
        org.junit.jupiter.api.Assertions.assertArrayEquals(baseBytes, Files.readAllBytes(base))
        org.junit.jupiter.api.Assertions.assertArrayEquals(bytes, Files.readAllBytes(file))
        java.nio.channels.FileChannel.open(base.resolveSibling("${base.fileName}.lock"), java.nio.file.StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED), store.importLayout(layout, exported.path.fileName.toString()))
            }
        }
        assertEquals(before, layout.moduleViews)
        assertEquals(records, store.carriedContainerPresentations(layout))
        org.junit.jupiter.api.Assertions.assertArrayEquals(baseBytes, Files.readAllBytes(base))
        org.junit.jupiter.api.Assertions.assertArrayEquals(bytes, Files.readAllBytes(file))
        assertTrue(store.importLayout(layout, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertTrue(store.carriedContainerPresentations(layout).isEmpty())
        assertTrue(layout.moduleViews.none { it.type.isCarried })
    }

    @Test
    fun `public source displays reopen independently from backpack player and environment without entering exports`() {
        val alice = java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
        val bob = java.util.UUID.fromString("00000000-0000-0000-0000-000000000002")
        val world = LayoutEnvironment.multiplayer("public-restore.example")
        val other = LayoutEnvironment.multiplayer("other-restore.example")
        val store = LayoutStore(directory)
        val backpack = store.open(world, LayoutKind.BACKPACK, playerId = alice)
        val shared = store.open(world, LayoutKind.SHARED_OVERLAY, playerId = alice)
        val backpackRecords = listOf(CarriedGroupPresentation(listOf(playerMain(9), playerMain(17)), playerMain(17), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_RIGHT, GridOffset(-1, 10)), "default", ModuleTitleDisplay.ALWAYS)))
        val sharedRecords = listOf(
            CarriedGroupPresentation(playerMain(23), CarriedContainerPresentation(ModuleType.CARRIED_ENDER,
                CarriedContainerPosition(LayoutAnchor.BOTTOM_LEFT, GridOffset(3, -12)), "default", ModuleTitleDisplay.ON_HOVER)),
            CarriedGroupPresentation(listOf(playerMain(4), playerMain(17)), playerMain(4), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
                CarriedContainerPosition(LayoutAnchor.TOP_RIGHT, GridOffset(-2, 9)), "default", ModuleTitleDisplay.ALWAYS)),
            CarriedGroupPresentation(playerMain(18), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
                CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(4, 2)), "default", ModuleTitleDisplay.ON_HOVER)),
        )
        assertTrue(store.saveCarriedContainerPresentationsEdit(backpack, backpackRecords))
        assertTrue(store.saveCarriedContainerPresentationsEdit(shared, sharedRecords))
        val reload = LayoutStore(directory)
        assertEquals(sharedRecords, reload.carriedContainerPresentations(reload.open(world, LayoutKind.SHARED_OVERLAY, playerId = alice)))
        assertEquals(backpackRecords, reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = alice)))
        assertTrue(reload.carriedContainerPresentations(reload.open(world, LayoutKind.SHARED_OVERLAY, playerId = bob)).isEmpty())
        assertTrue(reload.carriedContainerPresentations(reload.open(other, LayoutKind.SHARED_OVERLAY, playerId = alice)).isEmpty())
        val exported = store.exportLayout(shared) as LayoutTransferResult.Exported
        val json = Files.readString(exported.path)
        assertFalse(json.contains("selectedSource") || json.contains("\"sources\""))
        assertFalse(json.contains("\"groups\""))
        assertFalse(json.contains("token"))
        shared.setMode(LayoutMode.EDIT)
        assertTrue(store.importLayout(shared, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertTrue(reload.carriedContainerPresentations(reload.open(world, LayoutKind.SHARED_OVERLAY, playerId = alice)).isEmpty())
        assertEquals(backpackRecords, reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = alice)))
    }

    @Test
    fun `source displays are player isolated while base edits are shared and imports clear only local restore preferences`() {
        val world = LayoutEnvironment.singleplayer(directory.resolve("restore-transfer-world"))
        val alice = java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
        val bob = java.util.UUID.fromString("00000000-0000-0000-0000-000000000002")
        val store = LayoutStore(directory)
        val first = store.open(world, LayoutKind.BACKPACK, playerId = alice).also { it.resize(800, 600) }
        val records = listOf(CarriedGroupPresentation(listOf(playerMain(9), playerMain(18)), playerMain(9), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_RIGHT, GridOffset(-1, 10)), "default", ModuleTitleDisplay.ALWAYS)))
        assertTrue(store.saveCarriedContainerPresentations(first, records))
        first.setMode(LayoutMode.EDIT)
        assertTrue(first.hideModule(first.moduleViews.single { it.type == ModuleType.INVENTORY_HOTBAR }.instanceId))
        assertTrue(store.saveIfChanged(first))
        val second = store.open(world, LayoutKind.BACKPACK, playerId = bob).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        assertFalse(second.moduleViews.single { it.type == ModuleType.INVENTORY_HOTBAR }.isVisible)
        assertTrue(store.carriedContainerPresentations(second).isEmpty())
        assertTrue(store.saveCarriedContainerPresentations(second, records))
        val exported = store.exportLayout(first) as LayoutTransferResult.Exported
        val json = Files.readString(exported.path)
        assertFalse(json.contains("selectedSource") || json.contains("\"sources\""))
        assertFalse(json.contains("\"groups\""))
        assertFalse(json.contains("token"))
        assertTrue(store.importLayout(second, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        val reload = LayoutStore(directory)
        assertEquals(records, reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = alice)))
        assertTrue(reload.carriedContainerPresentations(reload.open(world, LayoutKind.BACKPACK, playerId = bob)).isEmpty())
        assertTrue(second.shulkerPositions.isEmpty())
        assertNull(second.enderPosition)
    }
    @TempDir lateinit var directory: Path

    private fun store() = LayoutStore(directory.resolve("config/latticeui/layouts"))
    private fun open(store: LayoutStore, name: String, types: List<ModuleType> = inventoryTypes): LayoutSession =
        store.open(LayoutEnvironment.singleplayer(directory.resolve(name)), LayoutKind.BACKPACK, types).apply { resize(800, 600) }
    private val inventoryTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR)

    private fun failure(result: LayoutTransferResult, reason: LayoutTransferFailure) =
        assertEquals(LayoutTransferResult.Failed(reason), result)

    @Test
    fun `crafting variant export import validates geometry without changing inventory ownership`() {
        val store = store()
        val source = open(store, "craft-source", ModuleType.entries).also { it.setMode(LayoutMode.EDIT) }
        val crafting = source.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val bounds = crafting.displayBounds!!
        assertTrue(source.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(source.mouseReleased(bounds.left + 1, bounds.top - 35, 0))
        assertTrue(source.setVariant(crafting.instanceId, "vertical"))
        val exported = (store.exportLayout(source) as LayoutTransferResult.Exported).path
        val root = JsonParser.parseString(Files.readString(exported)).asJsonObject
        val record = root.getAsJsonArray("modules").map { it.asJsonObject }
            .single { it.get("type").asString == ModuleType.INVENTORY_CRAFTING.stableId }
        assertEquals("vertical", record.get("variant").asString)
        assertEquals(36, record.get("width").asInt)
        assertEquals(72, record.get("height").asInt)
        val target = open(store, "craft-target", ModuleType.entries).also { it.setMode(LayoutMode.EDIT) }
        assertEquals(LayoutTransferResult.Imported(7, 0, emptyList<String>()),
            store.importLayout(target, exported.fileName.toString()))
        assertEquals("vertical", target.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.variantId)
        assertEquals(ModuleSize(36, 72), target.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }.size)
        val before = target.moduleViews
        for (mutate in listOf<(com.google.gson.JsonObject) -> Unit>(
            { it.remove("variant") }, { it.addProperty("variant", "horizontal") },
            { it.addProperty("width", 54) },
        )) {
            val bad = root.deepCopy()
            mutate(bad.getAsJsonArray("modules").map { it.asJsonObject }
                .single { it.get("type").asString == ModuleType.INVENTORY_CRAFTING.stableId })
            Files.writeString(exported, bad.toString())
            failure(store.importLayout(target, exported.fileName.toString()), LayoutTransferFailure.INVALID_DATA)
            assertEquals(before, target.moduleViews)
        }
    }

    @Test
    fun `unknown variant object and extension fields are ignored without poisoning installed modules`() {
        val store = store()
        val path = (store.exportLayout(open(store, "extension-source")) as LayoutTransferResult.Exported).path
        val root = JsonParser.parseString(Files.readString(path)).asJsonObject
        root.getAsJsonArray("modules").add(JsonParser.parseString(
            """{"type":"future_module","instanceId":"future-custom","gridX":0,"gridY":0,"anchor":"CENTER","width":44,"height":44,"hidden":false,"variant":{"shape":[0,1]},"custom":{"tag":"opaque"}}"""))
        Files.writeString(path, root.toString())
        val destination = open(store, "extension-target")
        destination.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(2, 1, listOf("future_module")),
            store.importLayout(destination, path.fileName.toString()))
        assertEquals(inventoryTypes, destination.moduleViews.map { it.type })
        root.getAsJsonArray("modules").last().asJsonObject.addProperty("variant", "future/shape-v2")
        Files.writeString(path, root.toString())
        assertEquals(LayoutTransferResult.Imported(2, 1, listOf("future_module")),
            store.importLayout(destination, path.fileName.toString()))
        assertEquals(inventoryTypes, destination.moduleViews.map { it.type })
    }

    @Test
    fun `shared overlay import skips backpack module records including equipment variants`() {
        val store = store()
        val path = (store.exportLayout(open(store, "backpack-source", ModuleType.entries)) as LayoutTransferResult.Exported).path
        val root = JsonParser.parseString(Files.readString(path)).asJsonObject
        root.addProperty("kind", LayoutKind.SHARED_OVERLAY.fileId)
        Files.writeString(path, root.toString())
        val scope = LayoutEnvironment.singleplayer(directory.resolve("overlay-target"))
        val local = store.path(scope, LayoutKind.SHARED_OVERLAY)
        Files.createDirectories(local.parent)
        Files.writeString(local, root.toString())
        val overlay = store.open(scope, LayoutKind.SHARED_OVERLAY, ModuleType.entries).also { it.resize(800, 600) }
        assertEquals(null, store.warning(overlay))
        assertEquals(listOf(ModuleType.INVENTORY_CONTROLS), overlay.moduleViews.map { it.type })
        overlay.setMode(LayoutMode.EDIT)
        val ignored = root.getAsJsonArray("modules").map { it.asJsonObject.get("type").asString }
            .filter { it != ModuleType.INVENTORY_CONTROLS.stableId }
        assertEquals(LayoutTransferResult.Imported(1, 6, ignored), store.importLayout(overlay, path.fileName.toString()))
        assertEquals(listOf(ModuleType.INVENTORY_CONTROLS), overlay.moduleViews.map { it.type })
        assertEquals(listOf(ModuleType.INVENTORY_CONTROLS), store.open(scope, LayoutKind.SHARED_OVERLAY).moduleViews.map { it.type })
    }

    @Test
    fun `equipment variant ID is exported and imported and invalid variant records are rejected`() {
        val store = store()
        val source = open(store, "variant-source", ModuleType.entries)
        source.setMode(LayoutMode.EDIT)
        val armor = source.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val bounds = armor.displayBounds!!
        assertTrue(source.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(source.mouseReleased(bounds.left - 71, bounds.top + 1, 0))
        assertTrue(source.setVariant(armor.instanceId, "horizontal"))
        val exported = (store.exportLayout(source) as LayoutTransferResult.Exported).path
        val original = Files.readString(exported)
        val root = JsonParser.parseString(original).asJsonObject
        val record = root.getAsJsonArray("modules").map { it.asJsonObject }
            .single { it.get("type").asString == ModuleType.INVENTORY_EQUIPMENT.stableId }
        assertEquals("horizontal", record.get("variant").asString)
        assertEquals(72, record.get("width").asInt)
        assertEquals(18, record.get("height").asInt)
        assertTrue(root.getAsJsonArray("modules").map { it.asJsonObject }
            .filter { it.get("type").asString !in setOf(ModuleType.INVENTORY_EQUIPMENT.stableId,
                ModuleType.INVENTORY_CRAFTING.stableId, ModuleType.INVENTORY_CONTROLS.stableId) }
            .all { it.get("variant").asString == "default" })
        val control = root.getAsJsonArray("modules").map { it.asJsonObject }
            .single { it.get("type").asString == ModuleType.INVENTORY_CONTROLS.stableId }
        assertEquals("roomy", control.get("variant").asString)
        val target = open(store, "variant-target", ModuleType.entries)
        target.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(7, 0, emptyList<String>()),
            store.importLayout(target, exported.fileName.toString()))
        assertEquals("horizontal", target.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }.variantId)
        assertEquals(ModuleSize(72, 18), target.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }.size)
        val saved = target.moduleViews
        for (mutate in listOf<(com.google.gson.JsonObject) -> Unit>(
            { it.remove("variant") },
            { it.addProperty("variant", "unknown") },
            { it.addProperty("variant", "vertical") }, // Valid ID but mismatched footprint.
            { it.addProperty("variant", 7) },
        )) {
            mutate(record)
            Files.writeString(exported, root.toString())
            failure(store.importLayout(target, exported.fileName.toString()), LayoutTransferFailure.INVALID_DATA)
            assertEquals(saved, target.moduleViews)
            record.addProperty("variant", "horizontal")
        }
        record.addProperty("otherSetting", true)
        Files.writeString(exported, root.toString())
        failure(store.importLayout(target, exported.fileName.toString()), LayoutTransferFailure.INVALID_DATA)
    }

    @Test
    fun `backpack layout import without controls restores its unremovable entry point`() {
        val store = store()
        val source = open(store, "controls-source", ModuleType.entries)
        val export = store.exportLayout(source) as LayoutTransferResult.Exported
        assertEquals(7, export.moduleCount)
        val root = JsonParser.parseString(Files.readString(export.path)).asJsonObject
        val records = root.getAsJsonArray("modules")
        val controlIndex = records.indexOfFirst { it.asJsonObject.get("type").asString == "inventory_controls" }
        assertTrue(controlIndex >= 0)
        records.remove(controlIndex)
        Files.writeString(export.path, root.toString())

        val target = open(store, "controls-target", ModuleType.entries)
        target.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(6, 0, emptyList<String>()),
            store.importLayout(target, export.path.fileName.toString()))
        assertEquals(1, target.moduleViews.count { it.type == ModuleType.INVENTORY_CONTROLS && it.isVisible })
        assertEquals(7, open(store, "controls-target", ModuleType.entries).moduleViews.size)
    }

    @Test
    fun `exports with identical timestamps use distinct filenames without replacing previous contents`() {
        val store = LayoutStore(directory.resolve("config/latticeui/layouts"),
            Clock.fixed(Instant.parse("2026-09-26T12:34:56.789Z"), ZoneOffset.UTC))
        val session = open(store, "same-world")
        val first = store.exportLayout(session) as LayoutTransferResult.Exported
        val bytes = Files.readAllBytes(first.path)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first().instanceId))
        val second = store.exportLayout(session) as LayoutTransferResult.Exported
        assertEquals("export-2026-09-26_12-34-56-789.json", first.path.fileName.toString())
        assertEquals("export-2026-09-26_12-34-56-789-1.json", second.path.fileName.toString())
        assertTrue(bytes.contentEquals(Files.readAllBytes(first.path)))
        assertFalse(bytes.contentEquals(Files.readAllBytes(second.path)))
    }

    @Test
    fun `simultaneous exports reserve filenames without replacing each other`() {
        val clock = Clock.fixed(Instant.parse("2026-09-26T12:34:56.789Z"), ZoneOffset.UTC)
        val sources = (1..8).map { number ->
            val store = LayoutStore(directory.resolve("config/latticeui/layouts"), clock)
            store to open(store, "world-$number")
        }
        val start = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(sources.size)
        try {
            val results = sources.map { (store, session) ->
                workers.submit<LayoutTransferResult> { start.await(); store.exportLayout(session) }
            }
            start.countDown()
            val paths = results.map { (it.get(30, TimeUnit.SECONDS) as LayoutTransferResult.Exported).path }
            assertEquals(sources.size, paths.toSet().size)
            assertTrue(paths.all { Files.isRegularFile(it) })
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun `named export can be selected without exposing world paths or accepting traversal`() {
        val store = store()
        val source = open(store, "private-world-A")
        source.setMode(LayoutMode.EDIT)
        assertTrue(source.hideModule(source.moduleViews.last().instanceId))
        val exported = store.exportLayout(source) as LayoutTransferResult.Exported
        assertFalse(exported.path.fileName.toString().contains("private-world-A"))
        val chosen = exported.path.resolveSibling("a friend layout.JSON")
        Files.copy(exported.path, chosen)
        val target = open(store, "target")
        target.setMode(LayoutMode.EDIT)
        assertTrue(store.listTransferFiles().contains(chosen.fileName.toString()))
        assertEquals(LayoutTransferResult.Imported(2, 0, emptyList<String>()), store.importLayout(target, chosen.fileName.toString()))
        assertFalse(open(store, "target").moduleViews.last().isVisible)
        failure(store.importLayout(target, "../layouts/other.json"), LayoutTransferFailure.INVALID_DATA)
        failure(store.importLayout(target, exported.path.toString()), LayoutTransferFailure.INVALID_DATA)
    }

    @Test
    fun `file picker enumerates direct files without a silent limit`() {
        val store = store()
        Files.createDirectories(store.exportDirectory.resolve("nested"))
        Files.writeString(store.exportDirectory.resolve("nested/hidden.json"), "{}")
        repeat(530) { Files.writeString(store.exportDirectory.resolve("file-$it"), "{}") }
        val names = store.listTransferFiles()
        assertEquals(530, names.size)
        assertTrue(names.contains("file-529"))
        assertFalse(names.contains("hidden.json"))
    }

    @Test
    fun `round trip copies only inventory layout presentation and cancels target drag preview`() {
        val store = store()
        val source = open(store, "source")
        source.setMode(LayoutMode.EDIT)
        val main = source.moduleViews.first()
        val hotbar = source.moduleViews.last()
        assertTrue(source.hideModule(hotbar.instanceId))
        assertTrue(source.setAnchor(main.instanceId, LayoutAnchor.TOP_LEFT))
        val b = source.moduleViews.first().displayBounds!!
        assertTrue(source.mouseClicked(b.left + 1, b.top + 1, 0))
        assertTrue(source.mouseReleased(b.left + 28, b.top + 19, 0))
        val expected = source.moduleViews.map { listOf(it.instanceId, it.type, it.gridOffset, it.anchor, it.size, it.isVisible) }
        val exported = store.exportLayout(source) as LayoutTransferResult.Exported
        assertEquals(2, exported.moduleCount)
        val json = Files.readString(exported.path)
        for (forbidden in listOf("sourceItem", "itemStack", "cursor", "session", "futureSetting")) {
            assertFalse(json.contains(forbidden))
        }
        val root = JsonParser.parseString(json).asJsonObject
        assertEquals("backpack", root.get("kind").asString)
        assertEquals(2, root.getAsJsonArray("modules").size())
        val target = open(store, "target")
        target.setMode(LayoutMode.EDIT)
        val drag = target.moduleViews.first().displayBounds!!
        assertTrue(target.mouseClicked(drag.left + 1, drag.top + 1, 0))
        assertTrue(target.mouseDragged(drag.left + 20, drag.top + 1, 0))
        val revision = target.layoutRevision
        assertEquals(LayoutTransferResult.Imported(2, 0, emptyList<String>()), store.importLayout(target, exported.path.fileName.toString()))
        assertFalse(target.hasInputCapture)
        assertTrue(target.layoutRevision > revision)
        assertEquals(expected, target.moduleViews.map { listOf(it.instanceId, it.type, it.gridOffset, it.anchor, it.size, it.isVisible) })
        assertEquals(expected, open(store, "target").moduleViews.map { listOf(it.instanceId, it.type, it.gridOffset, it.anchor, it.size, it.isVisible) })
        val secondExport = store.exportLayout(target) as LayoutTransferResult.Exported
        assertNotEquals(exported.path, secondExport.path)
        assertEquals(json, Files.readString(secondExport.path))
    }

    @Test
    fun `unavailable installed type and unknown type are skipped during import`() {
        val store = store()
        val source = open(store, "source")
        val exported = store.exportLayout(source) as LayoutTransferResult.Exported
        val restricted = open(store, "restricted", listOf(ModuleType.INVENTORY_MAIN))
        restricted.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 1, listOf("inventory_hotbar")),
            store.importLayout(restricted, exported.path.fileName.toString()))
        assertEquals(listOf(ModuleType.INVENTORY_MAIN), restricted.moduleViews.map { it.type })
        val mixed = Files.readString(exported.path).replace("\"modules\": [",
            "\"modules\": [{\"type\":\"future_module\",\"instanceId\":\"future-custom\",\"gridX\":0,\"gridY\":0,\"anchor\":\"CENTER\",\"width\":72,\"height\":54,\"hidden\":true,\"settings\":{\"x\":42}},")
        Files.writeString(exported.path, mixed)
        val target = open(store, "target")
        target.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(2, 1, listOf("future_module")),
            store.importLayout(target, exported.path.fileName.toString()))
        assertEquals(2, target.moduleViews.size)
        assertFalse(Files.readString(store.path(LayoutEnvironment.singleplayer(directory.resolve("target")), LayoutKind.BACKPACK)).contains("future_module"))
    }

    @Test
    fun `unavailable module with invalid size is skipped without poisoning installed modules`() {
        val store = store()
        val exported = (store.exportLayout(open(store, "source")) as LayoutTransferResult.Exported).path
        Files.writeString(exported, Files.readString(exported).replace("\"height\": 18", "\"height\": 19"))
        val target = open(store, "target", listOf(ModuleType.INVENTORY_MAIN))
        target.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 1, listOf("inventory_hotbar")),
            store.importLayout(target, exported.fileName.toString()))
    }

    @Test
    fun `invalid transfer never changes live inventory or saved layout`() {
        val store = store()
        val session = open(store, "target")
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first().instanceId))
        assertTrue(store.saveIfChanged(session))
        val scope = LayoutEnvironment.singleplayer(directory.resolve("target"))
        val saved = Files.readString(store.path(scope, LayoutKind.BACKPACK))
        val original = session.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.isVisible) }
        val good = """{"version":1,"kind":"backpack","modules":[{"type":"inventory_main","instanceId":"main-1","gridX":0,"gridY":0,"anchor":"CENTER","width":162,"height":54,"hidden":false,"variant":"default"}]}"""
        val duplicate = """{"type":"inventory_main","instanceId":"main-2","gridX":0,"gridY":0,"anchor":"CENTER","width":162,"height":54,"hidden":false,"variant":"default"}"""
        val cases = listOf(
            "not json" to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"version\":1", "\"version\":2") to LayoutTransferFailure.UNSUPPORTED_FORMAT,
            good.replace("\"backpack\"", "\"shared_overlay\"") to LayoutTransferFailure.UNSUPPORTED_FORMAT,
            good.replace("\"width\":162", "\"width\":163") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"width\":162,\"height\":54", "\"width\":180,\"height\":62") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"gridX\":0", "\"gridX\":1.5") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"gridX\":0", "\"gridX\":1000001") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"modules\":[", "\"modules\":[${duplicate},") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"hidden\":false", "\"hidden\":false,\"sourceItem\":{}") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"main-1\"", "\"../../other\"") to LayoutTransferFailure.INVALID_DATA,
        )
        val transfer = store.exportDirectory.resolve("invalid.json")
        Files.createDirectories(transfer.parent)
        for ((text, expected) in cases) {
            Files.writeString(transfer, text)
            failure(store.importLayout(session, transfer.fileName.toString()), expected)
            assertEquals(original, session.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.isVisible) })
            assertEquals(saved, Files.readString(store.path(scope, LayoutKind.BACKPACK)))
        }
        Files.write(transfer, byteArrayOf(0xc3.toByte(), 0x28))
        failure(store.importLayout(session, transfer.fileName.toString()), LayoutTransferFailure.INVALID_DATA)
        Files.writeString(transfer, "x".repeat(4 * 1024 * 1024 + 1))
        failure(store.importLayout(session, transfer.fileName.toString()), LayoutTransferFailure.INVALID_DATA)
    }

    @Test
    fun `USE missing file and symlink protections do not mutate layout`() {
        val store = store()
        val session = open(store, "source")
        failure(store.importLayout(session, "missing.json"), LayoutTransferFailure.FILE_MISSING)
        session.setMode(LayoutMode.EDIT)
        failure(store.importLayout(session, "missing.json"), LayoutTransferFailure.FILE_MISSING)
        failure(store.importLayout(LayoutSession(), "missing.json"), LayoutTransferFailure.NO_SESSION)
        failure(store.exportLayout(LayoutSession()), LayoutTransferFailure.NO_SESSION)
        val target = directory.resolve("outside")
        Files.writeString(target, "external")
        val transfer = (store.exportLayout(session) as LayoutTransferResult.Exported).path
        Files.delete(transfer)
        try { Files.createSymbolicLink(transfer, target) } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "Windows symlink privilege unavailable")
        }
        failure(store.importLayout(session, transfer.fileName.toString()), LayoutTransferFailure.INVALID_DATA)
        assertEquals("external", Files.readString(target))
    }

    @Test
    fun `read-only fallback never overwrites a valid export`() {
        val store = store()
        val export = (store.exportLayout(open(store, "source")) as LayoutTransferResult.Exported).path
        val bytes = Files.readAllBytes(export)
        listOf("not json", """{"version":2,"kind":"backpack","modules":[]}""").forEachIndexed { index, bad ->
            val scope = LayoutEnvironment.singleplayer(directory.resolve("bad-$index"))
            val file = store.path(scope, LayoutKind.BACKPACK)
            Files.createDirectories(file.parent)
            Files.writeString(file, bad)
            val fallback = store.open(scope, LayoutKind.BACKPACK)
            failure(store.exportLayout(fallback), LayoutTransferFailure.SOURCE_UNAVAILABLE)
            assertTrue(bytes.contentEquals(Files.readAllBytes(export)))
        }
    }

    @Test
    fun `overlay and backpack exports remain separate formats`() {
        val store = store()
        val overlay = store.open(LayoutEnvironment.singleplayer(directory.resolve("source")), LayoutKind.SHARED_OVERLAY)
        overlay.resize(800, 600)
        overlay.setMode(LayoutMode.EDIT)
        assertFalse(overlay.canAdd(ModuleType.INVENTORY_MAIN))
        val export = (store.exportLayout(overlay) as LayoutTransferResult.Exported).path
        val backpack = open(store, "target")
        backpack.setMode(LayoutMode.EDIT)
        failure(store.importLayout(backpack, export.fileName.toString()), LayoutTransferFailure.UNSUPPORTED_FORMAT)
        val other = store.open(LayoutEnvironment.singleplayer(directory.resolve("other")), LayoutKind.SHARED_OVERLAY)
        other.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 0, emptyList<String>()), store.importLayout(other, export.fileName.toString()))
        assertEquals(listOf(ModuleType.INVENTORY_CONTROLS), other.moduleViews.map { it.type })
    }

    @Test
    fun `unchanged default import still writes destination and detects external changes`() {
        val store = store()
        val export = (store.exportLayout(open(store, "source")) as LayoutTransferResult.Exported).path
        val scope = LayoutEnvironment.singleplayer(directory.resolve("target"))
        val target = store.open(scope, LayoutKind.BACKPACK, inventoryTypes)
        target.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(2, 0, emptyList<String>()), store.importLayout(target, export.fileName.toString()))
        val file = store.path(scope, LayoutKind.BACKPACK)
        assertTrue(Files.isRegularFile(file))
        Files.writeString(file, "external")
        failure(store.importLayout(target, export.fileName.toString()), LayoutTransferFailure.SAVE_FAILED)
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, store.warning(target))
        assertEquals(2, target.moduleViews.size)
        assertEquals("external", Files.readString(file))
    }

    @Test
    fun `failed save rolls back imported modules and retains warning`() {
        val store = store()
        val source = open(store, "source")
        source.setMode(LayoutMode.EDIT)
        assertTrue(source.removeModule(source.moduleViews.last().instanceId))
        val export = (store.exportLayout(source) as LayoutTransferResult.Exported).path
        val target = open(store, "target")
        target.setMode(LayoutMode.EDIT)
        val original = target.moduleViews.map { it.instanceId }
        val revision = target.layoutRevision
        val file = store.path(LayoutEnvironment.singleplayer(directory.resolve("target")), LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        Files.writeString(file, "external")
        failure(store.importLayout(target, export.fileName.toString()), LayoutTransferFailure.SAVE_FAILED)
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, store.warning(target))
        assertEquals(original, target.moduleViews.map { it.instanceId })
        assertEquals(revision, target.layoutRevision)
        assertEquals("external", Files.readString(file))

        val root = directory.resolve("blocked")
        Files.writeString(root, "not a directory")
        val broken = LayoutStore(root)
        val importPath = broken.exportDirectory.resolve(export.fileName)
        Files.createDirectories(importPath.parent)
        Files.copy(export, importPath)
        val session = broken.open(LayoutEnvironment.multiplayer("other.example"), LayoutKind.BACKPACK, inventoryTypes)
        session.setMode(LayoutMode.EDIT)
        failure(broken.importLayout(session, importPath.fileName.toString()), LayoutTransferFailure.SAVE_FAILED)
        assertEquals(LayoutWarning.SAVE_FAILED, broken.warning(session))
        assertEquals(2, session.moduleViews.size)
    }
}
