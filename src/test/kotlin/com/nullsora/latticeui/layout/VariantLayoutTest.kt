package com.nullsora.latticeui.layout
import com.nullsora.latticeui.client.extensions.settings.settingsPort
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.layout.LayoutWarning
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.api.*
import com.google.gson.JsonParser
import java.nio.file.Path
import java.nio.file.Files
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VariantLayoutTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `sharing and reopening keep each instances selected rules size and settings and reject mismatched records atomically`() {
        val query = StringSetting("query", "", 32, SettingSharing.SHARED_DISPLAY)
        val range = FootprintSpec.Resizable(ModuleGridSize(4, 4), ModuleGridSize(12, 12), ModuleGridSize(1, 1), ModuleGridSize(4, 4))
        val definition = ModuleDefinition("examplemod:shared", "examplemod.shared", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("compact", "examplemod.compact", range), DisplayVariant("roomy", "examplemod.roomy", range),
                DisplayVariant("stepped", "examplemod.stepped", FootprintSpec.Resizable(ModuleGridSize(4, 4), ModuleGridSize(12, 12), ModuleGridSize(2, 2), ModuleGridSize(4, 4))),
                DisplayVariant("fixed", "examplemod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))), settings = SettingsSchema(1, listOf(query)))
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        assertTrue(builder.register(definition) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val store = LayoutStore(directory.resolve("layouts"), registry = registry)
        val type = requireNotNull(registry.find(definition.id))
        for (kind in LayoutKind.entries) {
            val scope = LayoutEnvironment.singleplayer(directory.resolve("source-${kind.fileId}"))
            val source = store.open(scope, kind).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
            val first = requireNotNull(source.addModule(type))
            assertTrue(source.resizeModule(first.instanceId, 63, 54))
            assertTrue(source.setVariant(first.instanceId, "roomy"))
            val second = requireNotNull(source.addModule(type))
            assertTrue(requireNotNull(store.settingsPort(source, first.instanceId)).submit(0, 1, mapOf("query" to "raw query")) is SettingsCommitResult.Applied)
            assertTrue(source.hideModule(second.instanceId))
            assertTrue(store.saveEdit(source))
            val expected = source.moduleViews.map { it.copy(settingsRevision = 0) } // revisions belong to the live instance, not the file
            val local = LayoutStore(directory.resolve("layouts"), registry = registry).open(scope, kind).also { it.resize(801, 601) }
            assertEquals(expected, local.moduleViews)
            val export = store.exportLayout(source) as LayoutTransferResult.Exported
            val targetScope = LayoutEnvironment.singleplayer(directory.resolve("target-${kind.fileId}"))
            val target = store.open(targetScope, kind).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
            assertEquals(LayoutTransferResult.Imported(2, 0, emptyList<String>()), store.importLayout(target, export.path.fileName.toString()))
            assertEquals(expected, target.moduleViews)
            assertEquals("roomy", target.moduleViews.first().variantId)
            assertEquals(ModuleSize(63, 54), target.moduleViews.first().size)
            assertEquals("raw query", target.moduleViews.first().settings[query])
            assertEquals("compact", target.moduleViews.last().variantId)
            assertEquals(ModuleSize(36, 36), target.moduleViews.last().size)
            assertEquals("", target.moduleViews.last().settings[query])
            val targetFile = store.path(targetScope, kind)
            val bytes = Files.readAllBytes(targetFile)
            val valid = JsonParser.parseString(Files.readString(export.path)).asJsonObject
            val mutations = listOf<(com.google.gson.JsonObject) -> Unit>(
                { it.addProperty("variant", "fixed") },
                { it.addProperty("variant", "stepped") },
                { it.addProperty("variant", "missing") },
                { it.remove("variant") },
            )
            for (mutate in mutations) {
                val invalid = valid.deepCopy()
                mutate(invalid.getAsJsonArray("modules")[0].asJsonObject)
                Files.writeString(export.path, invalid.toString())
                assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA), store.importLayout(target, export.path.fileName.toString()))
                assertEquals(expected, target.moduleViews)
                assertArrayEquals(bytes, Files.readAllBytes(targetFile))
            }
            val localFile = store.path(scope, kind)
            val missingVariant = JsonParser.parseString(Files.readString(localFile)).asJsonObject
            missingVariant.getAsJsonArray("modules")[0].asJsonObject.remove("variant")
            Files.writeString(localFile, missingVariant.toString())
            val unsupportedBytes = Files.readAllBytes(localFile)
            val rejectedStore = LayoutStore(directory.resolve("layouts"), registry = registry)
            val rejected = rejectedStore.open(scope, kind)
            assertEquals(LayoutWarning.RECOVERED_BACKUP, rejectedStore.warning(rejected))
            assertEquals("roomy", rejected.moduleViews.first().variantId, "recover the validated backup, never migrate a missing variant to the default")
            assertEquals(ModuleSize(63, 54), rejected.moduleViews.first().size)
            assertArrayEquals(unsupportedBytes, Files.readAllBytes(localFile))
        }
    }

    @Test
    fun `registration rejects invalid per-variant rules and defaults without publishing partial entries and freezes copied declarations`() {
        val small = DisplayVariant("small", "examplemod.small", FootprintSpec.Fixed(ModuleGridSize(2, 2)))
        val wide = DisplayVariant("wide", "examplemod.wide", FootprintSpec.Fixed(ModuleGridSize(4, 2)))
        val source = mutableListOf(small, wide)
        val contexts = mutableSetOf(LayoutKind.BACKPACK)
        val definition = ModuleDefinition("examplemod:registered", "examplemod.registered", contexts, InstancePolicy.MULTIPLE, source, "wide")
        source.clear()
        contexts.clear()
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        assertTrue(builder.register(definition) is ModuleRegistrationResult.Registered)
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.DUPLICATE_ID), builder.register(definition))
        val invalid = listOf(
            ModuleDefinition("examplemod:empty", "examplemod.empty", LayoutKind.entries.toSet(), InstancePolicy.SINGLE, emptyList()),
            ModuleDefinition("examplemod:default", "examplemod.default", LayoutKind.entries.toSet(), InstancePolicy.SINGLE, listOf(small), "missing"),
            ModuleDefinition("examplemod:duplicate", "examplemod.duplicate", LayoutKind.entries.toSet(), InstancePolicy.SINGLE, listOf(small, small.copy())),
            ModuleDefinition("examplemod:fixed", "examplemod.fixed", LayoutKind.entries.toSet(), InstancePolicy.SINGLE,
                listOf(small.copy(footprint = FootprintSpec.Fixed(ModuleGridSize(Int.MAX_VALUE, 2))))),
        )
        invalid.forEach { assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.INVALID_DEFINITION), builder.register(it)) }
        val invalidRanges = listOf(
            FootprintSpec.Resizable(ModuleGridSize(4, 4), ModuleGridSize(8, 8), ModuleGridSize(2, 2), ModuleGridSize(5, 4)),
            FootprintSpec.Resizable(ModuleGridSize(4, 4), ModuleGridSize(8, 8), ModuleGridSize(2, 2), ModuleGridSize(4, 9)),
            FootprintSpec.Resizable(ModuleGridSize(9, 4), ModuleGridSize(8, 8), ModuleGridSize(1, 1), ModuleGridSize(9, 4)),
        )
        invalidRanges.forEachIndexed { index, rule ->
            val bad = ModuleDefinition("examplemod:bad_$index", "examplemod.bad", LayoutKind.entries.toSet(), InstancePolicy.SINGLE,
                listOf(small, wide.copy(footprint = rule)))
            assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.INVALID_DEFINITION), builder.register(bad), "all variants, not only the default, must validate")
        }
        val registry = builder.freeze()
        assertSame(registry, builder.freeze())
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.FROZEN), builder.register(invalid.first()))
        assertEquals(1, registry.types.size)
        assertThrows(UnsupportedOperationException::class.java) { (definition.variants as MutableList).clear() }
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val type = session.moduleTypes.single()
        assertEquals("examplemod", definition.namespace)
        assertEquals("screen.examplemod.module_tab", definition.moduleTabTranslationKey)
        assertEquals(definition.moduleTabTranslationKey, type.moduleTabTranslationKey)
        val module = requireNotNull(session.addModule(type))
        assertEquals("wide", module.variantId)
        assertEquals(ModuleSize(36, 18), module.size)
        assertTrue(store.saveEdit(session))
        assertEquals("wide", LayoutStore(directory, registry = registry).open(scope, LayoutKind.BACKPACK).moduleViews.single().variantId)
    }

    @Test
    fun `variant switches reject collisions protected regions and viewport overflow in place and failed saves restore live values`() {
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        assertTrue(builder.register(ModuleDefinition("examplemod:atomic", "examplemod.atomic", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("small", "examplemod.small", FootprintSpec.Fixed(ModuleGridSize(2, 2))),
                DisplayVariant("large", "examplemod.large", FootprintSpec.Resizable(ModuleGridSize(6, 6), ModuleGridSize(12, 12), ModuleGridSize(1, 1), ModuleGridSize(8, 8)))))) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val type = requireNotNull(registry.find("examplemod:atomic"))
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val first = requireNotNull(session.addModule(type))
        val second = requireNotNull(session.addModule(type))
        val bounds = first.displayBounds!!
        val other = second.displayBounds!!
        assertTrue(session.mouseClicked(other.left + 1, other.top + 1, 0))
        assertTrue(session.mouseReleased(bounds.left + 28, bounds.top + 1, 0))
        assertTrue(store.saveEdit(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        var before = session.moduleViews
        var bytes = Files.readAllBytes(file)
        assertFalse(session.commitEdit(persist = { store.saveEdit(session) }) { session.setVariant(first.instanceId, "large") })
        assertEquals(before, session.moduleViews)
        assertArrayEquals(bytes, Files.readAllBytes(file))
        assertTrue(session.hideModule(second.instanceId))
        session.setProtectedRegions(listOf(UiRect(bounds.left + 27, bounds.top, 18.0, 18.0)))
        before = session.moduleViews
        assertFalse(session.setVariant(first.instanceId, "large"))
        assertEquals(before, session.moduleViews)
        session.setProtectedRegions(emptyList())
        assertTrue(session.commitEdit(persist = { store.saveEdit(session) }) { session.setVariant(first.instanceId, "large") })
        val large = session.moduleViews.single { it.instanceId == first.instanceId }
        assertEquals(ModuleSize(54, 54), large.size)
        assertEquals(first.gridOffset, large.gridOffset)
        assertEquals(first.anchor, large.anchor)
        assertEquals(bounds.left, large.displayBounds!!.left)
        assertEquals(bounds.top, large.displayBounds.top)
        before = session.moduleViews
        bytes = Files.readAllBytes(file)
        val port = requireNotNull(store.settingsPort(session, first.instanceId))
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertFalse(session.commitEdit(persist = { store.saveEdit(session) }) { session.resizeModule(first.instanceId, 63, 54) })
                assertEquals(before, session.moduleViews)
                assertFalse(session.commitEdit(persist = { store.saveEdit(session) }) { session.setVariant(first.instanceId, "small") })
                assertEquals(before, session.moduleViews)
                assertNotNull(port.snapshot(), "rollback retains the original live instance")
                assertArrayEquals(bytes, Files.readAllBytes(file))
            }
        }
        assertEquals("large", LayoutStore(directory, registry = registry).open(scope, LayoutKind.BACKPACK).moduleViews.first().variantId)

        val compact = store.open(scope, LayoutKind.SHARED_OVERLAY).also { it.resize(60, 60); it.setMode(LayoutMode.EDIT) }
        val tiny = requireNotNull(compact.addModule(type))
        assertTrue(store.saveEdit(compact))
        val compactBytes = Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY))
        assertFalse(compact.commitEdit(persist = { store.saveEdit(compact) }) { compact.setVariant(tiny.instanceId, "large") })
        assertEquals(tiny, compact.moduleViews.single())
        assertArrayEquals(compactBytes, Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY)))
    }

    @Test
    fun `switching footprint rules clamps then snaps down from the target minimum and fixed remains fixed`() {
        val variants = listOf(
            DisplayVariant("loose", "examplemod.loose", FootprintSpec.Resizable(ModuleGridSize(2, 2), ModuleGridSize(14, 14), ModuleGridSize(1, 1), ModuleGridSize(4, 4))),
            DisplayVariant("stepped", "examplemod.stepped", FootprintSpec.Resizable(ModuleGridSize(4, 3), ModuleGridSize(10, 8), ModuleGridSize(3, 2), ModuleGridSize(4, 3))),
            DisplayVariant("fixed", "examplemod.fixed", FootprintSpec.Fixed(ModuleGridSize(6, 4))),
            DisplayVariant("larger", "examplemod.larger", FootprintSpec.Resizable(ModuleGridSize(8, 6), ModuleGridSize(14, 12), ModuleGridSize(2, 3), ModuleGridSize(10, 9))),
        )
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        assertTrue(builder.register(ModuleDefinition("examplemod:rules", "examplemod.rules", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE, variants)) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(session.addModule(requireNotNull(registry.find("examplemod:rules"))))
        assertTrue(session.resizeModule(module.instanceId, 99, 81))
        val position = session.moduleViews.single().gridOffset
        assertTrue(session.setVariant(module.instanceId, "stepped"))
        assertEquals(ModuleSize(90, 63), session.moduleViews.single().size, "10x7 is legal, the target's 4x3 default is not a switch reset")
        assertTrue(session.resizeModule(module.instanceId, 63, 45))
        val stepped = session.moduleViews.single()
        for (invalid in listOf(ModuleSize(72, 45), ModuleSize(63, 54), ModuleSize(27, 45), ModuleSize(63, 81))) {
            assertFalse(session.resizeModule(module.instanceId, invalid.width, invalid.height))
            assertEquals(stepped, session.moduleViews.single())
        }
        assertTrue(session.setVariant(module.instanceId, "fixed"))
        val fixed = session.moduleViews.single()
        assertEquals(ModuleSize(54, 36), fixed.size)
        assertFalse(session.resizeModule(module.instanceId, 63, 36))
        assertEquals(fixed, session.moduleViews.single())
        assertTrue(session.setVariant(module.instanceId, "larger"))
        assertEquals(ModuleSize(72, 54), session.moduleViews.single().size, "grow to 8x6 minimum, not 10x9 default")
        assertEquals(position, session.moduleViews.single().gridOffset)
        assertTrue(store.saveEdit(session))
        val reopened = LayoutStore(directory, registry = registry).open(scope, LayoutKind.BACKPACK)
        assertEquals("larger", reopened.moduleViews.single().variantId)
        assertEquals(ModuleSize(72, 54), reopened.moduleViews.single().size)
    }

    @Test
    fun `resizable display variants resize and switch modes without changing the committed outer frame`() {
        val rule = FootprintSpec.Resizable(ModuleGridSize(4, 4), ModuleGridSize(12, 12), ModuleGridSize(1, 1), ModuleGridSize(4, 4))
        val modes = listOf("roomy_top", "compact_top", "compact_bottom", "roomy_bottom")
        val definition = ModuleDefinition("examplemod:catalog", "examplemod.catalog", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
            modes.map { DisplayVariant(it, "examplemod.$it", rule) }, defaultVariantId = "compact_top")
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        assertTrue(builder.register(definition) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val type = requireNotNull(registry.find(definition.id))
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        for (kind in LayoutKind.entries) {
            val session = store.open(scope, kind).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
            val added = requireNotNull(session.addModule(type))
            assertEquals("compact_top", added.variantId)
            assertTrue(session.resizeModule(added.instanceId, 63, 54), "variants do not forbid resizing their declared Resizable footprint")
            val resized = session.moduleViews.single()
            for (mode in listOf("compact_bottom", "roomy_top", "roomy_bottom")) {
                assertTrue(session.setVariant(added.instanceId, mode))
                val selected = session.moduleViews.single()
                assertEquals(mode, selected.variantId)
                assertEquals(ModuleSize(63, 54), selected.size)
                assertEquals(resized.gridOffset, selected.gridOffset)
                assertEquals(resized.anchor, selected.anchor)
                assertEquals(resized.displayBounds, selected.displayBounds)
            }
            assertTrue(store.saveEdit(session))
            val reopened = LayoutStore(directory, registry = registry).open(scope, kind).also { it.resize(801, 601) }
            assertEquals("roomy_bottom", reopened.moduleViews.single().variantId)
            assertEquals(ModuleSize(63, 54), reopened.moduleViews.single().size)
            assertEquals(resized.displayBounds, reopened.moduleViews.single().displayBounds)
        }
    }
}
