package com.nullsora.latticeui.layout

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.ModuleDefaultsStore
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.shared.catalog.ModuleType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import com.nullsora.latticeui.client.session.resetLayout
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.support.readCompiledClass
import org.objectweb.asm.tree.MethodInsnNode

class ModuleDefaultsTest {
    @Test fun `MD-R1 file backed reset can leave an empty layout without carrying over minimized windows`() {
        val registry = registry()
        val absent = ModuleType.entries.filter { !it.isCarried }.joinToString(",") {
            """"${it.definition.id}":{"backpack":{"present":false}}"""
        }
        config("""{"schema":1,"modules":{$absent}}""")
        val warnings = mutableListOf<String>()
        val defaults = ModuleDefaultsStore(directory, warnings::add).load(registry)
        assertTrue(warnings.isEmpty(), warnings.joinToString())
        val store = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = defaults)
        val scope = LayoutScope("singleplayer", "MD-R1-reset")
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800,600); it.setMode(LayoutMode.EDIT) }
        try {
            assertTrue(session.moduleViews.isEmpty())
            val added = requireNotNull(session.addModule(ModuleType.INVENTORY_MAIN))
            assertTrue(session.minimizeModule(added.instanceId))
            assertTrue(store.resetLayout(session), "actual reset candidate must commit through the file store")
            assertTrue(session.moduleViews.isEmpty())
            assertTrue(session.minimizedModuleViews.isEmpty())
            assertNotNull(session.addModule(ModuleType.INVENTORY_MAIN), "the empty layout remains editable without another resize")
            val beforeFailedReset = session.moduleViews
            Files.writeString(store.path(scope, LayoutKind.BACKPACK), "external reset conflict")
            assertFalse(store.resetLayout(session))
            assertEquals(beforeFailedReset, session.moduleViews, "failed persistence restores the checkpoint and original instance IDs")
            assertEquals("external reset conflict", Files.readString(store.path(scope, LayoutKind.BACKPACK)))
        } finally { session.close() }
        val noSpace = LayoutSession(LayoutKind.BACKPACK, registry.types)
        try {
            assertTrue(noSpace.resetToDefaultLayout())
            assertTrue(noSpace.visibleModuleViews.isEmpty(), "zero viewport is not required to make impossible space visible")
        } finally { noSpace.close() }
    }

    @TestFactory fun `MD-R2 numeric conversion failures are local and retain exact number identity`() =
        (listOf("order" to "8", "count" to "7", "scale" to "2.5").flatMap { (field, original) ->
            listOf("1e9999999999", "1e-9999999999").map { literal -> Triple(field, original, literal) }
        } + listOf(Triple("count", "7", "2.000000000000000000000000000001"),
            Triple("scale", "2.5", "4.000000000000000000000000000001"))).mapIndexed { index, (field, original, literal) ->
            DynamicTest.dynamicTest("MD-R2 $field=$literal") {
                val path = directory.resolve("numeric-$index"); Files.createDirectories(path)
                val registry = registry(); val equipment = ModuleType.INVENTORY_EQUIPMENT
                val type = requireNotNull(registry.find(definition.id))
                val invalid = entry.replace("\"$field\":$original", "\"$field\":$literal")
                val valid = entry.replace("\"count\":7", "\"count\":7e0").replace("\"scale\":2.5", "\"scale\":25e-1")
                val raw = """{"schema":1,"modules":{"example:panel":{"backpack":$invalid,"shared_overlay":$valid},"${equipment.definition.id}":{"backpack":{"variant":"square"}}}}"""
                val file = path.resolve("module-defaults.json"); val bytes = raw.toByteArray(Charsets.UTF_8); Files.write(file, bytes)
                val warnings = mutableListOf<String>()
                val defaults = ModuleDefaultsStore(path, warnings::add).load(registry)
                assertAll(
                    { assertEquals("square", defaults.forModule(equipment, LayoutKind.BACKPACK).variantId, "invalid numeric entry cannot erase a valid sibling") },
                    { assertEquals(7, defaults.forModule(type, LayoutKind.SHARED_OVERLAY).settings[count], "finite integer exponent remains a JSON number") },
                    { assertEquals(2.5, defaults.forModule(type, LayoutKind.SHARED_OVERLAY).settings[scale], "finite decimal exponent remains numeric") },
                    { assertEquals(ModuleDefaults.author(type, LayoutKind.BACKPACK), defaults.forModule(type, LayoutKind.BACKPACK), "invalid or inexact integer must not round into valid preferences") },
                    { assertEquals(1, warnings.size) },
                    { assertTrue(warnings.singleOrNull()?.contains("/example:panel/backpack:") == true, "warning must locate the affected entry: $warnings") },
                    { assertArrayEquals(bytes, Files.readAllBytes(file)) },
                )
            }
        }

    @Test fun `MD-R3 malformed UTF8 string bytes are rejected with warning and original bytes intact`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        val raw = """{"schema":1,"modules":{"example:panel":{"backpack":${entry.replace("\"file\"", "\"bad#\"")}}}}"""
        val bytes = raw.toByteArray(Charsets.UTF_8).also { it[raw.indexOf('#')] = 0xFF.toByte() }
        val file = directory.resolve("module-defaults.json"); Files.write(file, bytes)
        val warnings = mutableListOf<String>()
        val defaults = ModuleDefaultsStore(directory, warnings::add).load(registry)
        assertAll(
            { assertSame(ModuleDefaults.AUTHOR, defaults, "invalid UTF8 is a file error, not a repaired StringSetting") },
            { assertEquals("canonical", defaults.forModule(type, LayoutKind.BACKPACK).settings[caption]) },
            { assertTrue(warnings.singleOrNull()?.contains("module-defaults.json") == true, "must not silently apply bad plus U+FFFD") },
            { assertArrayEquals(bytes, Files.readAllBytes(file)) },
        )
    }

    @Test fun `MD-R3 valid Chinese supplementary Unicode and intentional replacement characters load unchanged`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        for (value in listOf("合法中文", "é😀𐐷\uFFFD")) {
            val raw = """{"schema":1,"modules":{"example:panel":{"backpack":${entry.replace("\"file\"", "\"$value\"")}}}}"""
            config(raw)
            val file = directory.resolve("module-defaults.json"); val bytes = Files.readAllBytes(file)
            val warnings = mutableListOf<String>()
            val defaults = ModuleDefaultsStore(directory, warnings::add).load(registry)
            assertEquals(value, defaults.forModule(type, LayoutKind.BACKPACK).settings[caption])
            assertEquals(7, defaults.forModule(type, LayoutKind.BACKPACK).settings[count])
            assertEquals(2.5, defaults.forModule(type, LayoutKind.BACKPACK).settings[scale])
            assertTrue(warnings.isEmpty(), warnings.joinToString())
            assertArrayEquals(bytes, Files.readAllBytes(file))
        }
    }

    @Test fun `duplicate module entry falls back only that module and preserves unrelated valid preferences`() {
        val registry = registry(); val equipment = ModuleType.INVENTORY_EQUIPMENT
        val variant = equipment.variants.last().stableId
        config("""{"schema":1,"modules":{"example:panel":{"backpack":$entry},"example:panel":{"backpack":$entry},"${equipment.definition.id}":{"backpack":{"variant":"$variant"}}}}""")
        val warnings = mutableListOf<String>()
        val defaults = ModuleDefaultsStore(directory, warnings::add).load(registry)
        assertEquals(variant, defaults.forModule(equipment, LayoutKind.BACKPACK).variantId)
        assertEquals(ModuleDefaults.author(requireNotNull(registry.find(definition.id)), LayoutKind.BACKPACK),
            defaults.forModule(requireNotNull(registry.find(definition.id)), LayoutKind.BACKPACK))
        assertTrue(warnings.isNotEmpty())
    }

    @TempDir lateinit var directory: Path
    private val caption = StringSetting("caption", "canonical", 64, SettingSharing.SHARED_DISPLAY)
    private val enabled = BooleanSetting("enabled", false, SettingSharing.LOCAL_DISPLAY)
    private val count = IntSetting("count", 2, 0, 9, SettingSharing.SHARED_DISPLAY)
    private val scale = DecimalSetting("scale", 1.0, 0.1, 4.0, SettingSharing.LOCAL_DISPLAY)
    private val style = EnumSetting("style", "a", setOf("a", "b"), SettingSharing.SHARED_DISPLAY)
    private val definition = ModuleDefinition("example:panel", "example.panel", setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        InstancePolicy.MULTIPLE, listOf(DisplayVariant("small", "small", FootprintSpec.Resizable(ModuleGridSize(2,2), ModuleGridSize(12,12), ModuleGridSize(2,2), ModuleGridSize(4,4))),
            DisplayVariant("fixed", "fixed", FootprintSpec.Fixed(ModuleGridSize(6,4)))), settings = SettingsSchema(1, listOf(caption, enabled, count, scale, style)))
    private fun registry() = ModuleRegistry.Builder().apply { register(definition) }.freeze()
    private fun config(text: String) { Files.createDirectories(directory); Files.writeString(directory.resolve("module-defaults.json"), text) }
    private val entry = """{"variant":"small","size":[8,6],"anchor":"TOP_LEFT","gridOffset":[3,9],"present":true,"order":8,"settings":{"caption":"file","enabled":true,"count":7,"scale":2.5,"style":"b"}}"""

    @Test fun `real share import and explicit variant choice beat defaults while LOCAL DISPLAY stays out of exports`() {
        config("""{"schema":1,"modules":{"example:panel":{"backpack":$entry}}}""")
        val registry = registry(); val defaults = ModuleDefaultsStore(directory).load(registry)
        val store = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = defaults)
        val source = store.open(LayoutScope("singleplayer", "share-source"), LayoutKind.BACKPACK).also { it.resize(1200,900); it.setMode(LayoutMode.EDIT) }
        val panel = source.moduleViews.single { it.type.definition.id == definition.id }
        assertTrue(source.setVariant(panel.instanceId, "fixed"), "an explicit user choice is not forced back to the file's small variant")
        val exported = store.exportLayout(source) as LayoutTransferResult.Exported
        val text = Files.readString(exported.path)
        assertFalse(text.contains("\"enabled\"") || text.contains("\"scale\"") || text.contains("module-defaults"))
        config("""{"schema":1,"modules":{"example:panel":{"backpack":${entry.replace("\"file\"", "\"newfile\"")}}}}""")
        val changed = ModuleDefaultsStore(directory).load(registry)
        val destinationStore = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = changed)
        val destination = destinationStore.open(LayoutScope("singleplayer", "share-target"), LayoutKind.BACKPACK).also { it.resize(1200,900); it.setMode(LayoutMode.EDIT) }
        assertTrue(destinationStore.importLayout(destination, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        val imported = destination.moduleViews.single { it.type.definition.id == definition.id }
        assertEquals("fixed", imported.variantId); assertEquals(ModuleSize(54,36), imported.size)
        assertEquals("file", imported.settings[caption]); assertFalse(imported.settings[enabled], "share missing LOCAL_DISPLAY uses canonical schema, not creation defaults")
        source.close(); destination.close()
    }

    @Test fun `layout kind presence order and unavailable context remain separate creation preferences`() {
        val registry = registry(); val type = requireNotNull(registry.find(definition.id))
        config("""{"schema":1,"modules":{"example:panel":{"backpack":$entry,"shared_overlay":{"present":false,"anchor":"BOTTOM_RIGHT","gridOffset":[-12,-12]}}}}""")
        val defaults = ModuleDefaultsStore(directory).load(registry)
        val backpack = LayoutSession(LayoutKind.BACKPACK, registry.types, defaults = defaults).also { it.resize(1200,900) }
        assertEquals(type, backpack.visibleModuleViews.last().type)
        assertTrue(backpack.minimizedModuleViews.isEmpty())
        assertEquals(ModuleType.INVENTORY_MAIN, backpack.moduleViews.first().type)
        val shared = LayoutSession(LayoutKind.SHARED_OVERLAY, registry.types, defaults = defaults).also { it.resize(1200,900); it.setMode(LayoutMode.EDIT) }
        assertTrue(shared.moduleViews.none { it.type == type })
        val added = requireNotNull(shared.addModule(type))
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, added.anchor); assertEquals(GridOffset(-12,-12), added.gridOffset)
        assertTrue(shared.moduleViews.none { it.type == ModuleType.INVENTORY_MAIN }, "native backpack-only content cannot enter the shared template")
        val unavailable = LayoutSession(LayoutKind.BACKPACK, registry.types.filter { it != type }, defaults = defaults)
        assertTrue(unavailable.moduleViews.none { it.type == type }, "preferences do not manufacture availability")
        backpack.close(); shared.close(); unavailable.close()
    }

    @Test fun `legacy title defaults have no second config or host source after unified profiles`() {
        val config = readCompiledClass("com/nullsora/latticeui/client/LatticeUIClientConfig")
        assertTrue(config.fields.none { it.name.contains("SHOW_TITLE") }, "title preference belongs only to module-defaults variant")
        for (host in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
            val node = readCompiledClass("com/nullsora/latticeui/client/host/$host")
            val calls = node.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
            assertFalse(calls.any { it.name == "showTitleByDefault" })
            assertTrue(calls.any { it.owner.endsWith("ClientModuleDefaults") && it.name == "getSnapshot" })
        }
        val startup = readCompiledClass("com/nullsora/latticeui/client/ClientModuleDefaults")
        assertEquals("(Lnet/neoforged/fml/event/lifecycle/FMLLoadCompleteEvent;)V", startup.methods.single { it.name == "loaded" }.desc)
        val getter = startup.methods.single { it.name == "getSnapshot" }
        assertTrue(getter.instructions.filterIsInstance<MethodInsnNode>().none { it.name == "load" }, "host/render getters never parse the file")
    }

    @Test fun `startup snapshot does not hot reload and saved explicit display takes precedence on the next startup`() {
        config("""{"schema":1,"modules":{"example:panel":{"backpack":$entry},"missing_mod:panel":{"backpack":{"keep":"unknown"}}}}""")
        val registry = registry()
        val loader = ModuleDefaultsStore(directory)
        val defaults = loader.load(registry)
        val store = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = defaults)
        val scope = LayoutScope("singleplayer", "saved-defaults")
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(1200,900) }
        assertTrue(store.saveEdit(session))
        val original = Files.readString(directory.resolve("module-defaults.json"))
        assertTrue(original.contains("missing_mod:panel"), "unknown entry was never rewritten")
        config(original.replace("\"file\"", "\"restart\""))
        assertSame(defaults, loader.load(registry))
        val changed = ModuleDefaultsStore(directory).load(registry)
        val nextStore = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = changed)
        val next = nextStore.open(scope, LayoutKind.BACKPACK)
        assertEquals("file", next.moduleViews.single { it.type.definition.id == definition.id }.settings[caption], "saved explicit values beat changed creation defaults")
        assertEquals("restart", changed.forModule(registry.find(definition.id)!!, LayoutKind.BACKPACK).settings[caption])
        session.close(); next.close()
    }

    @Test fun `invalid values duplicate fields fixed sizes and obsolete hidden defaults fall back without overwriting files`() {
        val registry = registry()
        val type = requireNotNull(registry.find(definition.id))
        for ((index, bad) in listOf(entry.replace("\"small\"", "\"unknown\""), entry.replace("[8,6]", "[9,6]"),
            entry.replace("\"small\"", "\"fixed\""), entry.replace("\"count\":7", "\"count\":\"7\""),
            entry.replace("\"style\":\"b\"", "\"style\":\"not_a_choice\""), entry.dropLast(1) + ",\"present\":false}",
            entry.dropLast(1) + ",\"authority\":true}", entry.dropLast(1) + ",\"hidden\":true}").withIndex()) {
            val path = directory.resolve("case-$index"); Files.createDirectories(path)
            val raw = """{"schema":1,"modules":{"example:panel":{"backpack":$bad}}}"""
            Files.writeString(path.resolve("module-defaults.json"), raw)
            val warnings = mutableListOf<String>()
            val defaults = ModuleDefaultsStore(path, warnings::add).load(registry)
            assertEquals(ModuleDefaults.author(type, LayoutKind.BACKPACK), defaults.forModule(type, LayoutKind.BACKPACK))
            assertTrue(warnings.isNotEmpty(), "invalid known entry must be located, not silently truncated")
            assertEquals(raw, Files.readString(path.resolve("module-defaults.json")))
        }
    }

    @Test fun `malformed and oversized files remain intact and an unsafe directory cannot publish a template`() {
        val registry = registry()
        for ((index, raw) in listOf("{", "{}".repeat(600000)).withIndex()) {
            val path = directory.resolve("bad-$index"); Files.createDirectories(path)
            val file = path.resolve("module-defaults.json"); Files.writeString(file, raw)
            val warnings = mutableListOf<String>()
            assertSame(ModuleDefaults.AUTHOR, ModuleDefaultsStore(path, warnings::add).load(registry))
            assertEquals(raw, Files.readString(file)); assertTrue(warnings.isNotEmpty())
        }
        val blocked = directory.resolve("blocked"); Files.writeString(blocked, "not a directory")
        val warnings = mutableListOf<String>()
        assertSame(ModuleDefaults.AUTHOR, ModuleDefaultsStore(blocked, warnings::add).load(registry))
        assertEquals("not a directory", Files.readString(blocked)); assertTrue(warnings.isNotEmpty())
    }

    @Test fun `ordinary carried open uses profile title but explicit choice and restore presentation win without granting access`() {
        val type = ModuleType.CARRIED_SHULKER
        val registry = registry()
        config("""{"schema":1,"modules":{"${type.definition.id}":{"backpack":{"titleDisplay":"on_hover"}}}}""")
        val defaults = ModuleDefaultsStore(directory).load(registry)
        val session = LayoutSession(LayoutKind.BACKPACK, registry.types, defaults = defaults).also { it.resize(1600,1000) }
        assertEquals(ModuleTitleDisplay.ON_HOVER, session.planCarriedContainerOpen(type = type)?.titleDisplay)
        assertEquals(ModuleTitleDisplay.ALWAYS, session.planCarriedContainerOpen(true, type)?.titleDisplay)
        assertEquals(ModuleTitleDisplay.ON_HOVER, session.planCarriedContainerOpen(false, type)?.titleDisplay)
        val explicit = CarriedContainerPresentation(type, CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(110,20)),
            "default", ModuleTitleDisplay.ALWAYS)
        assertEquals(explicit.titleDisplay, session.planCarriedContainerRestore(explicit)?.titleDisplay)
        assertTrue(session.moduleViews.none { it.type.isCarried }, "planning is display preference, not authority or activation")
        session.close()
    }

    @Test fun `title defaults apply by context and unsupported modes reject the affected entry`() {
        val registry = registry()
        val offhand = ModuleType.INVENTORY_OFFHAND
        val carried = ModuleType.CARRIED_SHULKER
        val alwaysOnly = requireNotNull(registry.find(definition.id))
        config("""{"schema":1,"modules":{
            "${offhand.definition.id}":{"backpack":{"titleDisplay":"always"}},
            "${carried.definition.id}":{"shared_overlay":{"titleDisplay":"on_hover"}},
            "${alwaysOnly.definition.id}":{"backpack":{"titleDisplay":"on_hover","order":1}}
        }}""")
        val warnings = mutableListOf<String>()
        val defaults = ModuleDefaultsStore(directory, warnings::add).load(registry)
        assertEquals(ModuleTitleDisplay.ALWAYS, defaults.forModule(offhand, LayoutKind.BACKPACK).titleDisplay)
        assertEquals(ModuleTitleDisplay.ALWAYS, defaults.forModule(carried, LayoutKind.BACKPACK).titleDisplay)
        assertEquals(ModuleTitleDisplay.ON_HOVER, defaults.forModule(carried, LayoutKind.SHARED_OVERLAY).titleDisplay)
        assertEquals(ModuleDefaults.author(alwaysOnly, LayoutKind.BACKPACK), defaults.forModule(alwaysOnly, LayoutKind.BACKPACK))
        assertTrue(warnings.any { "unsupported title display" in it })
        val layout = LayoutSession(availableTypes = listOf(offhand), defaults = defaults).also { it.resize(801, 601) }
        val initial = layout.visibleModuleViews.single()
        assertEquals(ModuleTitleDisplay.ALWAYS, initial.titleDisplay)
        assertEquals(initial.size.height + 9.0, initial.displayBounds?.height)
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.setTitleDisplay(initial.instanceId, ModuleTitleDisplay.ON_HOVER))
        assertTrue(layout.resetToDefaultLayout())
        assertEquals(ModuleTitleDisplay.ALWAYS, layout.visibleModuleViews.single().titleDisplay)
    }

    @Test fun `failed explicit reset rolls back live defaults and cannot publish its candidate`() {
        config("""{"schema":1,"modules":{"example:panel":{"backpack":$entry}}}""")
        val registry = registry(); val defaults = ModuleDefaultsStore(directory).load(registry)
        val store = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = defaults)
        val scope = LayoutScope("singleplayer", "failed-reset")
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(1200,900); it.setMode(LayoutMode.EDIT) }
        val id = session.moduleViews.single { it.type.definition.id == definition.id }.instanceId
        assertTrue(session.minimizeModule(id)); assertTrue(store.saveEdit(session))
        val before = session.moduleViews
        Files.writeString(store.path(scope, LayoutKind.BACKPACK), "externally changed")
        assertFalse(store.resetLayout(session))
        assertEquals(before, session.moduleViews)
        assertEquals("externally changed", Files.readString(store.path(scope, LayoutKind.BACKPACK)))
        session.close()
    }

    @Test fun `real defaults file drives new layout reset and ordinary creation with complete typed settings`() {
        config("""{"schema":1,"modules":{"example:panel":{"backpack":$entry}}}""")
        val registry = registry()
        val defaults = ModuleDefaultsStore(directory).load(registry)
        val store = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = defaults)
        val session = store.open(LayoutScope("world", "defaults-test"), LayoutKind.BACKPACK)
        session.resize(1200, 900)
        val first = session.moduleViews.firstOrNull { it.type.definition.id == definition.id }
        assertNotNull(first, "file present preference must drive the actual new template")
        first!!
        assertEquals(ModuleSize(72,54), first.size)
        assertEquals(LayoutAnchor.TOP_LEFT, first.anchor)
        assertEquals(GridOffset(3,9), first.gridOffset)
        assertEquals("file", first.settings[caption]); assertTrue(first.settings[enabled]); assertEquals(7, first.settings[count])
        assertEquals(2.5, first.settings[scale]); assertEquals("b", first.settings[style])
        session.setMode(LayoutMode.EDIT)
        val added = requireNotNull(session.addModule(first.type))
        assertEquals(first.settings, added.settings); assertEquals(first.size, added.size)
        assertTrue(session.resetToDefaultLayout())
        assertEquals(1, session.moduleViews.count { it.type == first.type })
        assertEquals(first.settings, session.moduleViews.single { it.type == first.type }.settings)
        assertEquals("canonical", definition.settings.defaults[caption], "schema remains canonical, not mutated by file preferences")
        session.close()
    }

    @Test fun `first startup emits a complete template for built in and external contexts without granting carried access`() {
        val registry = registry()
        val defaults = ModuleDefaultsStore(directory).load(registry)
        val file = directory.resolve("module-defaults.json")
        assertTrue(Files.isRegularFile(file), "first startup writes the editable full template atomically")
        val text = Files.readString(file)
        assertTrue(text.contains(definition.id) && text.contains("shared_overlay") && text.contains("caption"))
        assertFalse(text.contains("\"hidden\"") || text.contains("latticeui:inventory_controls"))
        for (kind in LayoutKind.entries) {
            val session = LayoutSession(kind, registry.types, defaults = defaults)
            assertTrue(session.moduleViews.none { it.type.isCarried })
            assertTrue(session.minimizedModuleViews.isEmpty())
            if (kind == LayoutKind.SHARED_OVERLAY) assertTrue(session.moduleViews.isEmpty())
            session.close()
        }
    }

    @Test fun `variant contexts are general declarations and every registered context needs an available variant`() {
        val base = DisplayVariant("ordinary", "ordinary", FootprintSpec.Fixed(ModuleGridSize(2, 2)))
        val restricted = base.copy(id = "arbitrary", contexts = setOf(LayoutKind.BACKPACK))
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        val type = (builder.register(ModuleDefinition("test:contextual", "test", LayoutKind.entries.toSet(),
            InstancePolicy.MULTIPLE, listOf(restricted, base), "arbitrary")) as ModuleRegistrationResult.Registered).type
        assertEquals(listOf("arbitrary", "ordinary"), type.variantsFor(LayoutKind.BACKPACK).map { it.stableId })
        assertEquals(listOf("ordinary"), type.variantsFor(LayoutKind.SHARED_OVERLAY).map { it.stableId })
        val initial = ModuleDefaults(mapOf((type.definition.id to LayoutKind.SHARED_OVERLAY) to
            ModuleDefaults.author(type, LayoutKind.BACKPACK).copy(present = true)))
        val shared = LayoutSession(LayoutKind.SHARED_OVERLAY, listOf(type), defaults = initial).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val id = requireNotNull(shared.addModule(type)).instanceId
        assertEquals("ordinary", shared.moduleViews.single().variantId)
        assertFalse(shared.setVariant(id, "arbitrary"))
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.INVALID_DEFINITION), builder.register(
            ModuleDefinition("test:unusable", "test", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE, listOf(restricted))))
        shared.close()
    }
}
