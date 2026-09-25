package com.nullsora.latticeui.layout

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class LayoutPersistenceTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `committed edits survive reopening but use state and drag previews do not`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("save A"))
        val session = store.open(scope, LayoutKind.BACKPACK)
        session.resize(800, 600)
        val counter = session.moduleViews.single()
        val action = counter.actionBounds!!
        assertTrue(session.mouseClicked(action.left + 1, action.top + 1, 0))
        assertTrue(session.mouseReleased(action.left + 1, action.top + 1, 0))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.resizeModule(counter.instanceId, 198, 118))
        assertTrue(session.setAnchor(counter.instanceId, LayoutAnchor.TOP_LEFT))
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.hideModule(card.instanceId))
        val placed = session.moduleViews.single { it.type == ModuleType.EXAMPLE_COUNTER }
        val bounds = placed.displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 19, bounds.top + 10, 0))
        val saved = session.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.anchor, it.size, it.isVisible) }
        val savedOffset = session.moduleViews.first().gridOffset
        val movedBounds = session.moduleViews.first().displayBounds!!
        assertTrue(session.mouseClicked(movedBounds.left + 1, movedBounds.top + 1, 0))
        assertTrue(session.mouseDragged(movedBounds.left + 80, movedBounds.top + 1, 0))
        session.close()
        assertFalse(session.hasInputCapture)
        store.saveIfChanged(session)

        val file = store.path(scope, LayoutKind.BACKPACK)
        val json = Files.readString(file)
        assertTrue(json.contains("\"version\": 1"))
        assertTrue(json.contains("\"anchor\": \"TOP_LEFT\""))
        assertFalse(json.contains("counterCount"))
        assertFalse(json.contains("dragPreview"))
        assertFalse(json.contains("Screen"))
        val reopened = store.open(scope, LayoutKind.BACKPACK)
        reopened.resize(800, 600)
        assertEquals(saved, reopened.moduleViews.map { listOf(it.instanceId, it.gridOffset, it.anchor, it.size, it.isVisible) })
        assertEquals(savedOffset, reopened.moduleViews.first().gridOffset)
        assertEquals(0, reopened.moduleViews.first().counterCount)
        reopened.setMode(LayoutMode.EDIT)
        val next = requireNotNull(reopened.addModule(ModuleType.EXAMPLE_CARD))
        assertNotEquals(card.instanceId, next.instanceId)
    }

    @Test
    fun `scope and kind isolate edits including default-less overlay`() {
        val store = LayoutStore(directory)
        val one = LayoutScope.singleplayer(directory.resolve("one"))
        val two = LayoutScope.singleplayer(directory.resolve("two"))
        val remote = LayoutScope.multiplayer("Example.Org:25565")
        val backpack = store.open(one, LayoutKind.BACKPACK)
        backpack.setMode(LayoutMode.EDIT)
        assertTrue(backpack.hideModule(backpack.moduleViews.single().instanceId))
        store.saveIfChanged(backpack)
        val overlay = store.open(one, LayoutKind.SHARED_OVERLAY)
        assertTrue(overlay.moduleViews.isEmpty())
        overlay.resize(800, 600)
        overlay.setMode(LayoutMode.EDIT)
        val card = requireNotNull(overlay.addModule(ModuleType.EXAMPLE_CARD))
        store.saveIfChanged(overlay)
        assertFalse(store.open(one, LayoutKind.BACKPACK).moduleViews.single().isVisible)
        assertEquals(card.instanceId, store.open(one, LayoutKind.SHARED_OVERLAY).moduleViews.single().instanceId)
        assertEquals(1, store.open(two, LayoutKind.BACKPACK).moduleViews.size)
        assertEquals(1, store.open(remote, LayoutKind.BACKPACK).moduleViews.size)
        assertTrue(store.open(two, LayoutKind.SHARED_OVERLAY).moduleViews.isEmpty())
        assertEquals(LayoutScope.multiplayer("example.org"), remote)
        assertNotEquals(store.path(one, LayoutKind.BACKPACK), store.path(remote, LayoutKind.BACKPACK))
        assertNotEquals(store.path(one, LayoutKind.BACKPACK), store.path(one, LayoutKind.SHARED_OVERLAY))
        assertNotEquals(LayoutScope.multiplayer("example.org:25566"), remote)
        assertNotEquals(LayoutScope.singleplayer(directory.resolve("one")), LayoutScope.singleplayer(directory.resolve("other")))
        assertEquals(one, LayoutScope.singleplayer(directory.resolve("one/../one")))
    }

    @Test
    fun `passive reads resize and use actions do not write files`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("save"))
        val session = store.open(scope, LayoutKind.BACKPACK)
        session.resize(800, 600)
        session.moduleViews
        session.visibleModuleViews
        session.resize(400, 300)
        store.saveIfChanged(session)
        assertFalse(Files.exists(store.path(scope, LayoutKind.BACKPACK)))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.single().instanceId))
        store.saveIfChanged(session)
        val file = store.path(scope, LayoutKind.BACKPACK)
        val modified = Files.getLastModifiedTime(file)
        store.saveIfChanged(session)
        session.resize(800, 600)
        store.saveIfChanged(session)
        assertEquals(modified, Files.getLastModifiedTime(file))
    }

    @Test
    fun `invalid files recover on edit while unsupported or wrong kind remain read only`() {
        val store = LayoutStore(directory)
        val cases = listOf(
            "not json", """{"version":2,"kind":"backpack","modules":[]}""",
            """{"version":1,"kind":"shared_overlay","modules":[]}""",
            """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"a","gridX":1.5,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false}]}""",
            """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"a","gridX":0,"gridY":0,"anchor":"CENTER","width":181,"height":100,"hidden":false}]}""",
            """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"a","gridX":2147483648,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false}]}""",
            """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"a","gridX":0,"gridY":0,"anchor":"NOWHERE","width":180,"height":100,"hidden":false}]}""",
            """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"a","gridX":0,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":"false"}]}""",
            """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"a","gridX":0,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false},{"type":"example_card","instanceId":"a","gridX":0,"gridY":0,"anchor":"CENTER","width":108,"height":56,"hidden":false}]}""",
            """{"version":1,"kind":"backpack","modules":[{"type":"example_counter","instanceId":"a","gridX":0,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false},{"type":"example_counter","instanceId":"b","gridX":0,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false}]}""",
        )
        cases.forEachIndexed { index, bad ->
            val scope = LayoutScope.singleplayer(directory.resolve("bad-$index"))
            val file = store.path(scope, LayoutKind.BACKPACK)
            Files.createDirectories(file.parent)
            Files.writeString(file, bad)
            val session = store.open(scope, LayoutKind.BACKPACK)
            session.resize(800, 600)
            val protected = bad.contains("\"version\":2") || bad.contains("shared_overlay")
            assertEquals(if (protected) LayoutWarning.READ_ONLY else LayoutWarning.CORRUPT_DEFAULTS, store.warning(session))
            assertEquals(bad, Files.readString(file))
            session.setMode(LayoutMode.EDIT)
            assertTrue(session.hideModule(session.moduleViews.single().instanceId))
            assertEquals(!protected, store.saveIfChanged(session))
            if (protected) {
                assertEquals(bad, Files.readString(file))
            } else {
                assertEquals(bad, Files.readString(file.resolveSibling("${file.fileName}.corrupt")))
                assertFalse(store.open(scope, LayoutKind.BACKPACK).moduleViews.single().isVisible)
            }
        }
    }

    @Test
    fun `damaged primary loads valid backup and archives primary before saving`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("world"))
        val original = store.open(scope, LayoutKind.BACKPACK)
        original.setMode(LayoutMode.EDIT)
        assertTrue(original.hideModule(original.moduleViews.single().instanceId))
        assertTrue(store.saveIfChanged(original))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val backup = file.resolveSibling("${file.fileName}.bak")
        Files.copy(file, backup)
        val savedBackup = Files.readString(backup)
        Files.writeString(file, "broken primary")

        val recovered = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.RECOVERED_BACKUP, store.warning(recovered))
        assertFalse(recovered.moduleViews.single().isVisible)
        assertEquals("broken primary", Files.readString(file)) // no write on passive open
        recovered.setMode(LayoutMode.EDIT)
        assertTrue(recovered.removeModule(recovered.moduleViews.single().instanceId))
        assertTrue(store.saveIfChanged(recovered))
        assertEquals("broken primary", Files.readString(file.resolveSibling("${file.fileName}.corrupt")))
        assertEquals(savedBackup, Files.readString(backup))
        assertTrue(store.open(scope, LayoutKind.BACKPACK).moduleViews.isEmpty())
        assertNull(store.warning(recovered))
    }

    @Test
    fun `newer primary version remains protected even with valid older backup`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("newer.example")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val newer = """{"version":2,"kind":"backpack","modules":[]}"""
        Files.writeString(file, newer)
        Files.writeString(file.resolveSibling("${file.fileName}.bak"), """{"version":1,"kind":"backpack","modules":[]}""")
        val session = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY, store.warning(session))
        assertEquals(1, session.moduleViews.size) // no implicit rollback from an intentionally newer layout
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.single().instanceId))
        assertFalse(store.saveIfChanged(session))
        assertEquals(newer, Files.readString(file))
        assertFalse(Files.exists(file.resolveSibling("${file.fileName}.corrupt")))
    }

    @Test
    fun `oversized dormant pretty JSON cannot replace readable layout`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("oversize.example")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val unknown = """{"type":"future_card","instanceId":"missing","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":false,"settings":[${"[0],".repeat(140_000)}[0]]}"""
        // Compact input fits; pretty printing expands nested arrays beyond the read limit.
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[$unknown]}""")
        val before = Files.readString(file)
        val session = store.open(scope, LayoutKind.BACKPACK)
        assertNull(store.warning(session))
        session.setMode(LayoutMode.EDIT)
        session.resize(800, 600)
        requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertFalse(store.saveIfChanged(session))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))
        assertEquals(before, Files.readString(file))
    }

    @Test
    fun `maximum record count saves and reopens but one more cannot corrupt the file`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("module-limit.example")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val dormant = (1..1023).joinToString(",") { number ->
            """{"type":"future_card","instanceId":"missing-$number","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":false}"""
        }
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[$dormant]}""")
        val session = store.open(scope, LayoutKind.BACKPACK)
        assertNull(store.warning(session))
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(store.saveIfChanged(session))
        val atLimit = Files.readString(file)
        val reopened = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(1, reopened.moduleViews.size)
        reopened.resize(800, 600)
        reopened.setMode(LayoutMode.EDIT)
        requireNotNull(reopened.addModule(ModuleType.EXAMPLE_CARD))
        assertFalse(store.saveIfChanged(reopened))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(reopened))
        assertEquals(atLimit, Files.readString(file))
    }

    @Test
    fun `reader refuses symlink without following or replacing it`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("unsafe"))
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val target = directory.resolve("target.json")
        Files.writeString(target, "must not touch")
        try {
            Files.createSymbolicLink(file, target)
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "Windows symlink privilege unavailable")
        }
        val symlink = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY, store.warning(symlink))
        symlink.setMode(LayoutMode.EDIT)
        assertTrue(symlink.hideModule(symlink.moduleViews.single().instanceId))
        assertFalse(store.saveIfChanged(symlink))
        assertTrue(Files.isSymbolicLink(file))
        assertEquals("must not touch", Files.readString(target))
    }

    @Test
    fun `reader refuses oversized file without replacing it`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("unsafe"))
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        Files.writeString(file, "x".repeat(4 * 1024 * 1024 + 1))
        val session = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY, store.warning(session))
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.single().instanceId))
        assertFalse(store.saveIfChanged(session))
        assertEquals(4 * 1024 * 1024 + 1, Files.size(file))
    }

    @Test
    fun `oversized primary recovers valid backup in memory but remains read only`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("oversized-with-backup"))
        val initial = store.open(scope, LayoutKind.BACKPACK)
        initial.setMode(LayoutMode.EDIT)
        assertTrue(initial.hideModule(initial.moduleViews.single().instanceId))
        assertTrue(store.saveIfChanged(initial))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val backup = file.resolveSibling("${file.fileName}.bak")
        Files.copy(file, backup)
        val backupBytes = Files.readAllBytes(backup)
        val oversized = "x".repeat(4 * 1024 * 1024 + 1)
        Files.writeString(file, oversized)

        val recovered = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY_BACKUP, store.warning(recovered))
        assertFalse(recovered.moduleViews.single().isVisible)
        recovered.setMode(LayoutMode.EDIT)
        assertTrue(recovered.removeModule(recovered.moduleViews.single().instanceId))
        assertFalse(store.saveIfChanged(recovered))
        assertEquals(LayoutWarning.READ_ONLY_BACKUP, store.warning(recovered))
        assertEquals(oversized, Files.readString(file))
        assertTrue(backupBytes.contentEquals(Files.readAllBytes(backup)))
        assertFalse(Files.exists(file.resolveSibling("${file.fileName}.corrupt")))
    }

    @Test
    fun `display numbers compact while instance IDs and allocation survive reopening and dormant IDs`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("numbers.example")
        val first = store.open(scope, LayoutKind.BACKPACK)
        first.resize(800, 600)
        first.setMode(LayoutMode.EDIT)
        val earlier = requireNotNull(first.addModule(ModuleType.EXAMPLE_CARD))
        val survivor = requireNotNull(first.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(3, survivor.instanceNumber)
        assertTrue(first.removeModule(earlier.instanceId))
        assertEquals(2, first.moduleViews.single { it.instanceId == survivor.instanceId }.instanceNumber)
        assertTrue(store.saveIfChanged(first))

        val reopened = store.open(scope, LayoutKind.BACKPACK)
        reopened.resize(800, 600)
        assertEquals(2, reopened.moduleViews.single { it.instanceId == survivor.instanceId }.instanceNumber)
        reopened.setMode(LayoutMode.EDIT)
        val fourth = requireNotNull(reopened.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(3, fourth.instanceNumber)
        assertEquals("example_card-4", fourth.instanceId)
        assertTrue(reopened.removeModule(fourth.instanceId))
        assertTrue(store.saveIfChanged(reopened))

        val again = store.open(scope, LayoutKind.BACKPACK)
        again.resize(800, 600)
        again.setMode(LayoutMode.EDIT)
        val fifth = requireNotNull(again.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(3, fifth.instanceNumber)
        assertNotEquals(fourth.instanceId, fifth.instanceId)
        assertTrue(store.saveIfChanged(again))

        val file = store.path(scope, LayoutKind.BACKPACK)
        val raw = JsonParser.parseString(Files.readString(file)).asJsonObject
        val dormant = """{"type":"future_card","instanceId":"example_card-99","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":true}"""
        raw.getAsJsonArray("modules").add(JsonParser.parseString(dormant))
        raw.addProperty("nextInstanceNumber", 100)
        Files.writeString(file, raw.toString())
        val withDormant = store.open(scope, LayoutKind.BACKPACK)
        withDormant.resize(800, 600)
        withDormant.setMode(LayoutMode.EDIT)
        val next = requireNotNull(withDormant.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(4, next.instanceNumber)
        assertEquals("example_card-100", next.instanceId)
    }

    @Test
    fun `loaded custom IDs cannot give the next added module an existing display number`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("custom-ids.example")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[
            {"type":"example_counter","instanceId":"example_counter-1","gridX":0,"gridY":0,"anchor":"CENTER","width":180,"height":100,"hidden":false},
            {"type":"example_card","instanceId":"custom-card","gridX":0,"gridY":0,"anchor":"CENTER","width":108,"height":56,"hidden":true}
        ]}""")

        val session = store.open(scope, LayoutKind.BACKPACK)
        session.resize(800, 600)
        assertEquals(2, session.moduleViews.single { it.instanceId == "custom-card" }.instanceNumber)
        session.setMode(LayoutMode.EDIT)
        val added = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(3, added.instanceNumber)
        assertTrue(store.saveIfChanged(session))
        assertEquals(3, store.open(scope, LayoutKind.BACKPACK).moduleViews.single { it.instanceId == added.instanceId }.instanceNumber)
    }

    @Test
    fun `committed revision ignores drag previews resize and use actions`() {
        val session = LayoutSession()
        val revision = session.layoutRevision
        session.resize(800, 600)
        val view = session.moduleViews.single()
        val action = view.actionBounds!!
        assertTrue(session.mouseClicked(action.left + 1, action.top + 1, 0))
        assertTrue(session.mouseReleased(action.left + 1, action.top + 1, 0))
        assertEquals(revision, session.layoutRevision)
        session.setMode(LayoutMode.EDIT)
        val bounds = session.moduleViews.single().displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseDragged(bounds.left + 19, bounds.top + 1, 0))
        assertEquals(revision, session.layoutRevision)
        session.close()
        assertEquals(revision, session.layoutRevision)
        assertTrue(session.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 19, bounds.top + 1, 0))
        assertEquals(revision + 1, session.layoutRevision)
    }

    @Test
    fun `invalid local storage directory fails safely with visible save warning`() {
        val invalidRoot = directory.resolve("not-a-directory")
        Files.writeString(invalidRoot, "leave this file alone")
        val store = LayoutStore(invalidRoot)
        val session = store.open(LayoutScope.singleplayer(directory.resolve("world")), LayoutKind.BACKPACK)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.single().instanceId))
        assertFalse(store.saveIfChanged(session))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))
        assertEquals("leave this file alone", Files.readString(invalidRoot))
    }

    @Test
    fun `a transient save failure can be retried after storage becomes writable`() {
        val root = directory.resolve("temporarily-unavailable")
        Files.writeString(root, "unavailable")
        val store = LayoutStore(root)
        val scope = LayoutScope.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.single().instanceId))
        assertFalse(store.saveIfChanged(session))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(session))

        Files.delete(root)
        Files.createDirectories(root)
        assertTrue(store.saveIfChanged(session))
        assertNull(store.warning(session))
        assertFalse(store.open(scope, LayoutKind.BACKPACK).moduleViews.single().isVisible)
    }

    @Test
    fun `deep dormant settings cannot crash parser or be copied`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("deep.example")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val deeplyNested = "[".repeat(2000) + "0" + "]".repeat(2000)
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[{"type":"future_card","instanceId":"missing","gridX":0,"gridY":0,"anchor":"CENTER","width":10,"height":10,"hidden":false,"settings":$deeplyNested}]}""")
        val session = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.CORRUPT_DEFAULTS, store.warning(session))
        assertEquals(1, session.moduleViews.size)
    }

    @Test
    fun `two store instances serialize compare and replacement rather than clobbering the first`() {
        val scope = LayoutScope.multiplayer("concurrent.example")
        val firstStore = LayoutStore(directory)
        val secondStore = LayoutStore(directory)
        val first = firstStore.open(scope, LayoutKind.BACKPACK)
        val second = secondStore.open(scope, LayoutKind.BACKPACK)
        first.setMode(LayoutMode.EDIT)
        second.setMode(LayoutMode.EDIT)
        assertTrue(first.hideModule(first.moduleViews.single().instanceId))
        assertTrue(second.removeModule(second.moduleViews.single().instanceId))
        assertTrue(firstStore.saveIfChanged(first))
        assertFalse(secondStore.saveIfChanged(second))
        assertEquals(LayoutWarning.EXTERNAL_CHANGE, secondStore.warning(second))
        assertFalse(firstStore.open(scope, LayoutKind.BACKPACK).moduleViews.single().isVisible)
    }

    @Test
    fun `dormant module retains full record through other edits and returns when available`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("other.example")
        val original = store.open(scope, LayoutKind.BACKPACK)
        original.resize(800, 600)
        original.setMode(LayoutMode.EDIT)
        val card = requireNotNull(original.addModule(ModuleType.EXAMPLE_CARD))
        store.saveIfChanged(original)
        val file = store.path(scope, LayoutKind.BACKPACK)
        val json = Files.readString(file)
        Files.writeString(file, json.replace("\"type\": \"example_card\"", "\"type\": \"example_card\", \"futureSetting\": {\"x\": 42}"))
        val withoutCard = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.EXAMPLE_COUNTER))
        withoutCard.resize(800, 600)
        assertEquals(1, withoutCard.moduleViews.size)
        withoutCard.setMode(LayoutMode.EDIT)
        assertTrue(withoutCard.hideModule(withoutCard.moduleViews.single().instanceId))
        store.saveIfChanged(withoutCard)
        assertTrue(Files.readString(file).contains("\"futureSetting\""))
        val restored = store.open(scope, LayoutKind.BACKPACK)
        assertEquals(card.instanceId, restored.moduleViews.single { it.type == ModuleType.EXAMPLE_CARD }.instanceId)
        assertFalse(restored.moduleViews.single { it.type == ModuleType.EXAMPLE_COUNTER }.isVisible)
    }

    @Test
    fun `unknown types stay dormant with full records and reserve their IDs`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.multiplayer("unknown.example")
        val file = store.path(scope, LayoutKind.BACKPACK)
        Files.createDirectories(file.parent)
        val unknown = """{"type":"future_card","instanceId":"example_card-1","gridX":3,"gridY":-2,"anchor":"BOTTOM_RIGHT","width":72,"height":54,"hidden":true,"settings":{"custom":[1,2]}}"""
        Files.writeString(file, """{"version":1,"kind":"backpack","modules":[$unknown]}""")
        val session = store.open(scope, LayoutKind.BACKPACK)
        session.resize(800, 600)
        assertTrue(session.moduleViews.isEmpty())
        session.setMode(LayoutMode.EDIT)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertNotEquals("example_card-1", card.instanceId)
        store.saveIfChanged(session)
        val written = Files.readString(file)
        assertTrue(written.contains("\"settings\""))
        assertTrue(written.contains("\"future_card\""))
        assertTrue(written.contains("\"example_card-1\""))
        assertEquals(card.instanceId, store.open(scope, LayoutKind.BACKPACK).moduleViews.single().instanceId)
    }

    @Test
    fun `valid previous layout is backed up and external edits are not overwritten`() {
        val store = LayoutStore(directory)
        val scope = LayoutScope.singleplayer(directory.resolve("save"))
        val session = store.open(scope, LayoutKind.BACKPACK)
        session.setMode(LayoutMode.EDIT)
        val id = session.moduleViews.single().instanceId
        assertTrue(session.hideModule(id))
        assertTrue(store.saveIfChanged(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val first = Files.readString(file)
        assertTrue(session.removeModule(id))
        assertTrue(store.saveIfChanged(session))
        assertEquals(first, Files.readString(file.resolveSibling("${file.fileName}.bak")))

        val reopened = store.open(scope, LayoutKind.BACKPACK)
        reopened.setMode(LayoutMode.EDIT)
        Files.writeString(file, "external change")
        reopened.resetToDefaultLayout()
        assertFalse(store.saveIfChanged(reopened))
        assertEquals("external change", Files.readString(file))
    }
}
