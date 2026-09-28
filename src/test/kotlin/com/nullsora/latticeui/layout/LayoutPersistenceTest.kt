package com.nullsora.latticeui.layout

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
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

    private fun scope(name: String) = LayoutScope.singleplayer(directory.resolve(name))
    private val inventoryTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR)
    private fun LayoutStore.openInventory(scope: LayoutScope, kind: LayoutKind,
        types: List<ModuleType> = inventoryTypes): LayoutSession = open(scope, kind, types)

    @Test
    fun `crafting variant and position survive save and invalid old or mismatched records recover as corrupt`() {
        val store = LayoutStore(directory)
        val scope = scope("crafting-variant")
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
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
        assertEquals(63, saved.module(ModuleType.INVENTORY_CONTROLS).get("height").asInt)
        assertEquals(162, saved.module(ModuleType.INVENTORY_MAIN).get("width").asInt)
        val reopened = LayoutStore(directory).open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(GridOffset(2, 1), reopened.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.gridOffset)
        assertEquals(ModuleSize(36, 63), reopened.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.size)

        val legacy = saved.deepCopy()
        legacy.module(ModuleType.INVENTORY_CONTROLS).apply { addProperty("width", 32); addProperty("height", 60) }
        val legacyBytes = legacy.toString()
        Files.writeString(file, legacyBytes)
        val recoveringStore = LayoutStore(directory)
        val defaults = recoveringStore.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertEquals(LayoutWarning.CORRUPT_DEFAULTS, recoveringStore.warning(defaults))
        assertEquals(UiRect(9.0, 9.0, 36.0, 63.0),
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
        assertEquals(63, repaired.module(ModuleType.INVENTORY_CONTROLS).get("height").asInt)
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
    fun `scope and kind isolate inventory edits including default-less overlay`() {
        val store = LayoutStore(directory)
        val one = scope("one")
        val remote = LayoutScope.multiplayer("Example.Org:25565")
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
        assertEquals(LayoutScope.multiplayer("example.org"), remote)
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
        val valid = """{"version":1,"kind":"backpack","modules":[{"type":"inventory_main","instanceId":"main-1","gridX":0,"gridY":0,"anchor":"CENTER","width":162,"height":54,"hidden":false}]}"""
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
        requireNotNull(reopened.addModule(ModuleType.INVENTORY_HOTBAR))
        assertFalse(store.saveIfChanged(reopened))
        assertEquals(LayoutWarning.SAVE_FAILED, store.warning(reopened))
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
