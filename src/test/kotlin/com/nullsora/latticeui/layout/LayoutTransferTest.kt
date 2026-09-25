package com.nullsora.latticeui.layout

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class LayoutTransferTest {
    @TempDir lateinit var directory: Path

    private fun store() = LayoutStore(directory.resolve("config/latticeui/layouts"))
    private fun open(store: LayoutStore, name: String, types: List<ModuleType> = ModuleType.entries): LayoutSession =
        store.open(LayoutScope.singleplayer(directory.resolve(name)), LayoutKind.BACKPACK, types).apply { resize(800, 600) }

    private fun failure(result: LayoutTransferResult, reason: LayoutTransferFailure) =
        assertEquals(LayoutTransferResult.Failed(reason), result)

    @Test
    fun `round trip transfers only committed presentation and preserves integer positions`() {
        val store = store()
        val source = open(store, "first")
        val button = source.moduleViews.single().actionBounds!!
        assertTrue(source.mouseClicked(button.left + 1, button.top + 1, 0))
        assertTrue(source.mouseReleased(button.left + 1, button.top + 1, 0))
        assertEquals(1, source.moduleViews.single().counterCount)
        source.setMode(LayoutMode.EDIT)
        val counter = source.moduleViews.single()
        assertTrue(source.resizeModule(counter.instanceId, 198, 118))
        assertTrue(source.setAnchor(counter.instanceId, LayoutAnchor.TOP_LEFT))
        val card = requireNotNull(source.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(source.hideModule(card.instanceId))
        val bounds = source.moduleViews.first().displayBounds!!
        assertTrue(source.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(source.mouseReleased(bounds.left + 28, bounds.top + 19, 0))
        val expected = source.moduleViews.map { listOf(it.instanceId, it.type, it.gridOffset, it.anchor, it.size, it.isVisible) }
        val exported = store.exportLayout(source) as LayoutTransferResult.Exported
        assertEquals(store.transferPath(LayoutKind.BACKPACK), exported.path)
        assertEquals(2, exported.moduleCount)
        val json = Files.readString(exported.path)
        for (forbidden in listOf("counterCount", "sourceItem", "itemStack", "cursor", "session", "futureSetting")) {
            assertFalse(json.contains(forbidden))
        }
        val root = JsonParser.parseString(json).asJsonObject
        assertEquals(1, root.get("version").asInt)
        assertEquals("backpack", root.get("kind").asString)
        assertEquals(2, root.getAsJsonArray("modules").size())
        val target = open(store, "second")
        target.setMode(LayoutMode.EDIT)
        val drag = target.moduleViews.single().displayBounds!!
        assertTrue(target.mouseClicked(drag.left + 1, drag.top + 1, 0))
        assertTrue(target.mouseDragged(drag.left + 20, drag.top + 1, 0))
        assertTrue(target.hasInputCapture)
        val revision = target.layoutRevision
        assertEquals(LayoutTransferResult.Imported(2, 0, emptyList<String>()), store.importLayout(target))
        assertFalse(target.hasInputCapture)
        assertTrue(target.layoutRevision > revision)
        assertEquals(0, target.moduleViews.single { it.type == ModuleType.EXAMPLE_COUNTER }.counterCount)
        assertEquals(expected, target.moduleViews.map { listOf(it.instanceId, it.type, it.gridOffset, it.anchor, it.size, it.isVisible) })
        assertEquals(expected, open(store, "second").moduleViews.map { listOf(it.instanceId, it.type, it.gridOffset, it.anchor, it.size, it.isVisible) })
        assertEquals(exported, store.exportLayout(target))
    }

    @Test
    fun `unknown and locally dormant types are omitted without losing original local records`() {
        val store = store()
        val source = open(store, "source")
        source.setMode(LayoutMode.EDIT)
        requireNotNull(source.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(2, (store.exportLayout(source) as LayoutTransferResult.Exported).moduleCount)
        val restricted = open(store, "restricted", listOf(ModuleType.EXAMPLE_COUNTER))
        restricted.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 1, listOf("example_card")), store.importLayout(restricted))
        assertEquals(listOf(ModuleType.EXAMPLE_COUNTER), restricted.moduleViews.map { it.type })
        assertEquals(1, open(store, "restricted").moduleViews.size)

        val file = store.transferPath(LayoutKind.BACKPACK)
        val withFuture = Files.readString(file).replace(
            "\"modules\": [",
            "\"modules\": [{\"type\":\"future_card\",\"instanceId\":\"future-custom\",\"gridX\":3,\"gridY\":-2,\"anchor\":\"BOTTOM_RIGHT\",\"width\":72,\"height\":54,\"hidden\":true,\"settings\":{\"text\":\"ignored\"}},",
        )
        Files.writeString(file, withFuture)
        val mixed = open(store, "mixed")
        mixed.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(2, 1, listOf("future_card")), store.importLayout(mixed))
        assertEquals(2, open(store, "mixed").moduleViews.size)

        val localFile = store.path(LayoutScope.singleplayer(directory.resolve("dormant")), LayoutKind.BACKPACK)
        Files.createDirectories(localFile.parent)
        Files.writeString(localFile, """{"version":1,"kind":"backpack","modules":[{"type":"future_card","instanceId":"future-12","gridX":0,"gridY":0,"anchor":"CENTER","width":12,"height":12,"hidden":false,"futureSetting":{"value":42}}]}""")
        val dormant = open(store, "dormant", listOf(ModuleType.EXAMPLE_COUNTER))
        assertTrue(dormant.moduleViews.isEmpty())
        assertEquals(0, (store.exportLayout(dormant) as LayoutTransferResult.Exported).moduleCount)
        assertFalse(Files.readString(store.transferPath(LayoutKind.BACKPACK)).contains("futureSetting"))
        assertTrue(Files.readString(localFile).contains("futureSetting"))
    }

    @Test
    fun `unavailable module is ignored even if its size violates the installed definition`() {
        val store = store()
        val source = open(store, "source")
        source.setMode(LayoutMode.EDIT)
        requireNotNull(source.addModule(ModuleType.EXAMPLE_CARD))
        store.exportLayout(source)
        val file = store.transferPath(LayoutKind.BACKPACK)
        Files.writeString(file, Files.readString(file).replace("\"width\": 108", "\"width\": 109"))

        val target = open(store, "target", listOf(ModuleType.EXAMPLE_COUNTER))
        target.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 1, listOf("example_card")), store.importLayout(target))
        assertEquals(listOf(ModuleType.EXAMPLE_COUNTER), open(store, "target", listOf(ModuleType.EXAMPLE_COUNTER)).moduleViews.map { it.type })
    }

    @Test
    fun `invalid imports never change live or saved layout`() {
        val store = store()
        val session = open(store, "target")
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.single().instanceId))
        assertTrue(store.saveIfChanged(session))
        val original = session.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.size, it.isVisible) }
        val saved = Files.readString(store.path(LayoutScope.singleplayer(directory.resolve("target")), LayoutKind.BACKPACK))
        val good = """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"counter-1","gridX":0,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false}]}"""
        val record = """{"type":"example_counter","instanceId":"counter-2","gridX":0,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false}"""
        val cases = listOf(
            "not json" to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"version\":1", "\"version\":2") to LayoutTransferFailure.UNSUPPORTED_FORMAT,
            good.replace("\"kind\":\"backpack\"", "\"kind\":\"shared_overlay\"") to LayoutTransferFailure.UNSUPPORTED_FORMAT,
            good.replace("\"width\":180", "\"width\":181") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"gridX\":0", "\"gridX\":1.5") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"gridX\":0", "\"gridX\":1000001") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"modules\":[", "\"modules\":[${record},") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"hidden\":false", "\"hidden\":false,\"sourceItem\":{\"command\":\"run\"}") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"instanceId\":\"counter-1\"", "\"instanceId\":\"../../other\"") to LayoutTransferFailure.INVALID_DATA,
            good.replace("\"gridX\":0", "\"gridX\":NaN") to LayoutTransferFailure.INVALID_DATA,
            "[".repeat(100) + "0" + "]".repeat(100) to LayoutTransferFailure.INVALID_DATA,
        )
        val transfer = store.transferPath(LayoutKind.BACKPACK)
        Files.createDirectories(transfer.parent)
        for ((text, expected) in cases) {
            Files.writeString(transfer, text)
            failure(store.importLayout(session), expected)
            assertEquals(original, session.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.size, it.isVisible) })
            assertEquals(saved, Files.readString(store.path(LayoutScope.singleplayer(directory.resolve("target")), LayoutKind.BACKPACK)))
        }
        Files.write(transfer, byteArrayOf(0xc3.toByte(), 0x28))
        failure(store.importLayout(session), LayoutTransferFailure.INVALID_DATA)
        Files.writeString(transfer, "x".repeat(4 * 1024 * 1024 + 1))
        failure(store.importLayout(session), LayoutTransferFailure.INVALID_DATA)
    }

    @Test
    fun `mode session protections missing file and symlinks do not mutate`() {
        val store = store()
        val source = open(store, "source")
        failure(store.importLayout(source), LayoutTransferFailure.EDIT_REQUIRED)
        source.setMode(LayoutMode.EDIT)
        failure(store.importLayout(source), LayoutTransferFailure.FILE_MISSING)
        failure(store.importLayout(LayoutSession()), LayoutTransferFailure.NO_SESSION)
        failure(store.exportLayout(LayoutSession()), LayoutTransferFailure.NO_SESSION)
        assertTrue(store.exportLayout(source) is LayoutTransferResult.Exported)
        val target = directory.resolve("outside")
        Files.writeString(target, "external")
        val transfer = store.transferPath(LayoutKind.BACKPACK)
        Files.delete(transfer)
        try {
            Files.createSymbolicLink(transfer, target)
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "Windows symlink privilege unavailable")
        }
        failure(store.importLayout(source), LayoutTransferFailure.INVALID_DATA)
        failure(store.exportLayout(source), LayoutTransferFailure.IO_ERROR)
        assertEquals("external", Files.readString(target))
    }

    @Test
    fun `read only local layout refuses import without touching its newer version`() {
        val store = store()
        val scope = LayoutScope.multiplayer("newer.example")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val newer = """{"version":2,"kind":"backpack","modules":[]}"""
        Files.writeString(file, newer)
        val session = store.open(scope, LayoutKind.BACKPACK)
        session.setMode(LayoutMode.EDIT)
        failure(store.importLayout(session), LayoutTransferFailure.READ_ONLY)
        assertEquals(newer, Files.readString(file))
        assertEquals(LayoutWarning.READ_ONLY, store.warning(session))
    }

    @Test
    fun `fallback defaults cannot overwrite a valid shared export`() {
        val store = store()
        val source = open(store, "source")
        source.setMode(LayoutMode.EDIT)
        requireNotNull(source.addModule(ModuleType.EXAMPLE_CARD))
        val shared = (store.exportLayout(source) as LayoutTransferResult.Exported).path
        val validExport = Files.readAllBytes(shared)
        listOf("not json", """{"version":2,"kind":"backpack","modules":[]}""").forEachIndexed { index, bad ->
            val scope = LayoutScope.singleplayer(directory.resolve("damaged-$index"))
            val file = store.path(scope, LayoutKind.BACKPACK)
            Files.createDirectories(file.parent)
            Files.writeString(file, bad)
            val fallback = store.open(scope, LayoutKind.BACKPACK)
            failure(store.exportLayout(fallback), LayoutTransferFailure.SOURCE_UNAVAILABLE)
            assertTrue(validExport.contentEquals(Files.readAllBytes(shared)))
        }
    }

    @Test
    fun `overlay has its own fixed transfer path and cannot replace backpack`() {
        val store = store()
        val scope = LayoutScope.singleplayer(directory.resolve("source"))
        val overlay = store.open(scope, LayoutKind.SHARED_OVERLAY)
        overlay.resize(800, 600)
        overlay.setMode(LayoutMode.EDIT)
        val card = requireNotNull(overlay.addModule(ModuleType.EXAMPLE_CARD))
        val result = store.exportLayout(overlay) as LayoutTransferResult.Exported
        assertEquals(store.transferPath(LayoutKind.SHARED_OVERLAY), result.path)
        assertNotEquals(store.transferPath(LayoutKind.BACKPACK), result.path)
        val backpack = open(store, "backpack")
        backpack.setMode(LayoutMode.EDIT)
        failure(store.importLayout(backpack), LayoutTransferFailure.FILE_MISSING)
        val other = store.open(LayoutScope.singleplayer(directory.resolve("other")), LayoutKind.SHARED_OVERLAY)
        other.resize(800, 600)
        other.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 0, emptyList<String>()), store.importLayout(other))
        assertEquals(card.instanceId, other.moduleViews.single().instanceId)
    }

    @Test
    fun `importing unchanged defaults still writes a recoverable destination file`() {
        val store = store()
        val source = open(store, "source")
        assertTrue(store.exportLayout(source) is LayoutTransferResult.Exported)
        val scope = LayoutScope.singleplayer(directory.resolve("destination"))
        val target = store.open(scope, LayoutKind.BACKPACK)
        target.setMode(LayoutMode.EDIT)
        assertEquals(LayoutTransferResult.Imported(1, 0, emptyList<String>()), store.importLayout(target))
        assertTrue(Files.isRegularFile(store.path(scope, LayoutKind.BACKPACK)))
    }

    @Test
    fun `unchanged import still detects a concurrent change to the destination file`() {
        val store = store()
        val scope = LayoutScope.singleplayer(directory.resolve("destination"))
        val original = store.open(scope, LayoutKind.BACKPACK)
        original.setMode(LayoutMode.EDIT)
        assertTrue(original.hideModule(original.moduleViews.single().instanceId))
        assertTrue(store.saveIfChanged(original))
        assertTrue(store.exportLayout(original) is LayoutTransferResult.Exported)

        val target = store.open(scope, LayoutKind.BACKPACK)
        target.setMode(LayoutMode.EDIT)
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.writeString(file, "changed outside this client")
        failure(store.importLayout(target), LayoutTransferFailure.SAVE_FAILED)
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, store.warning(target))
        assertFalse(target.moduleViews.single().isVisible)
        assertEquals("changed outside this client", Files.readString(file))
    }

    @Test
    fun `failed save and external change roll back imported state and retain warning`() {
        val store = store()
        val source = open(store, "source")
        source.setMode(LayoutMode.EDIT)
        requireNotNull(source.addModule(ModuleType.EXAMPLE_CARD))
        store.exportLayout(source)
        val target = open(store, "target")
        val action = target.moduleViews.single().actionBounds!!
        assertTrue(target.mouseClicked(action.left + 1, action.top + 1, 0))
        assertTrue(target.mouseReleased(action.left + 1, action.top + 1, 0))
        target.setMode(LayoutMode.EDIT)
        val original = target.moduleViews.map { it.instanceId }
        val revision = target.layoutRevision
        val file = store.path(LayoutScope.singleplayer(directory.resolve("target")), LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        Files.writeString(file, "external")
        failure(store.importLayout(target), LayoutTransferFailure.SAVE_FAILED)
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, store.warning(target))
        assertEquals(original, target.moduleViews.map { it.instanceId })
        assertEquals(revision, target.layoutRevision)
        assertEquals(1, target.moduleViews.single().counterCount)
        assertEquals("external", Files.readString(file))

        val root = directory.resolve("blocked")
        Files.writeString(root, "not a directory")
        val broken = LayoutStore(root)
        val importPath = broken.transferPath(LayoutKind.BACKPACK)
        // Import file lives next to layouts, so a blocked layouts directory leaves exports usable.
        Files.createDirectories(importPath.parent)
        Files.copy(store.transferPath(LayoutKind.BACKPACK), importPath)
        val session = broken.open(LayoutScope.multiplayer("other.example"), LayoutKind.BACKPACK)
        session.setMode(LayoutMode.EDIT)
        failure(broken.importLayout(session), LayoutTransferFailure.SAVE_FAILED)
        assertEquals(LayoutWarning.SAVE_FAILED, broken.warning(session))
        assertEquals(1, session.moduleViews.size)
    }
}
