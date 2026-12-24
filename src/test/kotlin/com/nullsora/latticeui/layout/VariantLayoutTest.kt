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
    fun `adding prefers the full footprint then the closest stepped fit preserving a side and saves that size`() {
        val definition = ModuleDefinition("examplemod:fit", "examplemod.fit", setOf(LayoutKind.SHARED_OVERLAY), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("fixed", "examplemod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))),
                DisplayVariant("stepped", "examplemod.stepped", FootprintSpec.Resizable(
                    ModuleGridSize(8, 8), ModuleGridSize(20, 20), ModuleGridSize(2, 2), ModuleGridSize(16, 14)))))
        val registry = ModuleRegistry.Builder(includeBuiltIns = false).also { it.register(definition) }.freeze()
        val type = requireNotNull(registry.find(definition.id))
        val kind = LayoutKind.SHARED_OVERLAY
        val initialSize = ModuleSize(162, 144)
        val initial = ModuleDefaults.author(type, kind).copy(
            variantId = "stepped", size = initialSize, anchor = LayoutAnchor.BOTTOM_RIGHT)
        val defaults = ModuleDefaults(mapOf((definition.id to kind) to initial))
        val store = LayoutStore(directory.resolve("layouts"), registry = registry, defaults = defaults)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, kind).also { it.resize(360, 180); it.setMode(LayoutMode.EDIT) }

        fun rooms(leftWidth: Double, leftHeight: Double, rightWidth: Double, rightHeight: Double) {
            session.setProtectedRegions(listOf(
                UiRect(0.0, 0.0, leftWidth, 180.0 - leftHeight - MODULE_TITLE_HEIGHT),
                UiRect(leftWidth, 0.0, 360.0 - leftWidth - rightWidth, 180.0),
                UiRect(360.0 - rightWidth, 0.0, rightWidth, 180.0 - rightHeight - MODULE_TITLE_HEIGHT),
            ))
        }

        rooms(162.0, 144.0, 144.0, 144.0)
        val full = requireNotNull(session.addModule(type))
        assertEquals(initialSize, full.size, "use the original size away from its preferred position rather than shrink")
        assertTrue(session.removeModule(full.instanceId))

        rooms(126.0, 144.0, 144.0, 126.0)
        assertTrue(session.canAdd(type))
        val keepsHeight = requireNotNull(session.addModule(type))
        assertEquals(ModuleSize(126, 144), keepsHeight.size, "14×16 keeps a side; 16×14 preserves more area")
        assertTrue(session.removeModule(keepsHeight.instanceId))

        rooms(162.0, 126.0, 144.0, 144.0)
        val keepsWidth = requireNotNull(session.addModule(type))
        assertEquals(ModuleSize(162, 126), keepsWidth.size, "both keep one side; preserve width over area")
        assertEquals(UiRect(0.0, 45.0, 162.0, 135.0), keepsWidth.displayBounds)
        assertEquals(UiRect(0.0, 54.0, 162.0, 126.0), keepsWidth.contentBounds)
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, keepsWidth.anchor)
        assertEquals("stepped", keepsWidth.variantId)
        assertTrue(store.saveEdit(session))

        val loaded = store.open(scope, kind).also { it.resize(900, 600); it.setMode(LayoutMode.EDIT) }
        assertEquals(keepsWidth.size, loaded.moduleViews.single().size)
        assertEquals(initialSize, requireNotNull(loaded.addModule(type)).size, "the next add still uses the configured size")

        val centered = ModuleDefaults(mapOf((definition.id to kind) to initial.copy(anchor = LayoutAnchor.CENTER)))
        val tight = LayoutSession(kind, registry.types, defaults = centered).also { it.resize(181, 154) }
        tight.setProtectedBounds(UiRect(108.5, 0.0, 72.5, 154.0))
        val tall = requireNotNull(tight.addModule(type))
        assertEquals(ModuleSize(108, 144), tall.size, "the 153px occupied height fits with half a pixel on either side")
        assertEquals(UiRect(0.5, 0.5, 108.0, 153.0), tall.displayBounds)
        assertTrue(tight.closeModule(tall.instanceId))
        tight.setProtectedBounds(UiRect(0.0, 0.0, 181.0, 9.0))
        val shorter = requireNotNull(tight.addModule(type))
        assertEquals(ModuleSize(162, 126), shorter.size)
        assertEquals(14.0, shorter.displayBounds!!.top, "smaller stepped sizes must use the ordinary center grid")
    }

    @Test
    fun `automatic placement can touch an advisory line when fitting a new footprint`() {
        val registry = ModuleRegistry.Builder(includeBuiltIns = false).apply {
            register(ModuleDefinition("examplemod:fit_line", "examplemod.fit_line", setOf(LayoutKind.SHARED_OVERLAY), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", "examplemod.default", FootprintSpec.Resizable(
                    ModuleGridSize(8, 8), ModuleGridSize(14, 8), ModuleGridSize(2, 2), ModuleGridSize(14, 8))))))
        }.freeze()
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY, registry).also { it.resize(180, 90); it.setMode(LayoutMode.EDIT) }
        // Positive input can round onto the grid line at this GUI coordinate.
        val line = UiRect(90.0, 0.0, Double.MIN_VALUE, 90.0)
        session.setProtectedRegions(listOf(line))
        val added = requireNotNull(session.addModule(session.moduleTypes.single()))
        assertEquals(ModuleSize(90, 72), added.size)
        assertFalse(requireNotNull(added.displayBounds).intersects(line))
    }

    @Test
    fun `public manual additions can use the top left corner without a fallback blocker`() {
        val kind = LayoutKind.SHARED_OVERLAY
        val registry = ModuleRegistry.Builder().apply {
            register(ModuleDefinition("examplemod:fit_public", "examplemod.fit_public", setOf(kind), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", "examplemod.default", FootprintSpec.Resizable(
                    ModuleGridSize(8, 8), ModuleGridSize(18, 16), ModuleGridSize(2, 2), ModuleGridSize(18, 16))))))
        }.freeze()
        val type = requireNotNull(registry.find("examplemod:fit_public"))
        val defaults = ModuleDefaults(mapOf(
            (type.definition.id to kind) to ModuleDefaults.author(type, kind).copy(anchor = LayoutAnchor.TOP_LEFT),
        ))
        val layout = LayoutSession(kind, registry.types, defaults = defaults).also { it.resize(360, 240) }
        layout.setProtectedRegions(listOf(UiRect(92.0, 37.0, 176.0, 166.0)))
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.moduleViews.isEmpty())
        val added = requireNotNull(layout.addModule(type))
        assertEquals(UiRect(0.0, 0.0, 90.0, 153.0), added.displayBounds)
    }

    @Test
    fun `manual add honors overlapping preferred presentations and falls back only for oversize windows`() {
        val kind = LayoutKind.SHARED_OVERLAY
        val definition = ModuleDefinition("examplemod:preferred", "examplemod.preferred", setOf(kind), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("small", "examplemod.small", FootprintSpec.Fixed(ModuleGridSize(2, 2))),
                DisplayVariant("wide", "examplemod.wide", FootprintSpec.Fixed(ModuleGridSize(4, 2)))),
            supportsHoverTitle = true, defaultTitleDisplay = ModuleTitleDisplay.ON_HOVER)
        val registry = ModuleRegistry.Builder(includeBuiltIns = false).apply { register(definition) }.freeze()
        val type = registry.types.single()
        val layout = LayoutSession(kind, registry).also { it.resize(181, 91) }
        val preferred = ModulePresentation(type, CarriedContainerPosition(LayoutAnchor.BOTTOM_RIGHT, GridOffset(-1, -1)),
            ModuleSize(36, 18), "wide", ModuleTitleDisplay.ALWAYS)
        assertEquals(preferred, (layout.planModuleAddition(type, preferred) as ModuleAddition.Ready).presentation)
        assertTrue(layout.moduleViews.isEmpty())
        val exact = requireNotNull(layout.addModule(type, preferred))
        assertEquals(preferred, layout.captureModulePresentation(exact.instanceId))
        layout.setProtectedBounds(exact.displayBounds)
        val overlapping = requireNotNull(layout.addModule(type, preferred))
        assertEquals(preferred, layout.captureModulePresentation(overlapping.instanceId))
        assertEquals(exact.displayBounds, overlapping.displayBounds)
        assertEquals(exact, layout.visibleModuleView(exact.instanceId))

        val narrow = LayoutSession(kind, registry).also { it.resize(27, 63) }
        val fallback = requireNotNull(narrow.addModule(type, preferred))
        assertEquals("small", fallback.variantId)
        assertEquals(ModuleTitleDisplay.ON_HOVER, fallback.titleDisplay)
        assertEquals(LayoutMode.USE, narrow.mode)
        narrow.setProtectedBounds(UiRect(0.0, 0.0, 27.0, 63.0))
        assertNotNull(narrow.addModule(type, preferred))
        narrow.resize(17, 63)
        val before = narrow.savedModules()
        val revision = narrow.layoutRevision
        assertNull(narrow.addModule(type, preferred))
        assertEquals(before, narrow.savedModules())
        assertEquals(revision, narrow.layoutRevision)
    }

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
            assertTrue(store.saveEdit(source))
            assertTrue(requireNotNull(store.settingsPort(source, first.instanceId)).submit(0, 1, mapOf("query" to "raw query")) is SettingsCommitResult.Applied)
            val expected = source.moduleViews.map { it.copy(settingsRevision = 0) } // revisions belong to the live instance, not the file
            assertTrue(source.minimizeModule(second.instanceId))
            assertTrue(store.saveEdit(source))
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
    fun `variant switches can overlap windows and native UI but viewport overflow and failed saves restore live values`() {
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
        val neighbor = session.visibleModuleView(second.instanceId)!!
        session.setProtectedRegions(listOf(UiRect(bounds.left + 27, bounds.top, 18.0, 18.0)))
        assertTrue(session.commitEdit(persist = { store.saveEdit(session) }) { session.setVariant(first.instanceId, "large") })
        val large = session.moduleViews.single { it.instanceId == first.instanceId }
        assertTrue(large.displayBounds!!.intersects(neighbor.displayBounds!!))
        assertEquals(neighbor, session.visibleModuleView(second.instanceId))
        assertEquals(ModuleSize(54, 54), large.size)
        assertEquals(first.gridOffset, large.gridOffset)
        assertEquals(first.anchor, large.anchor)
        assertEquals(bounds.left, large.displayBounds!!.left)
        assertEquals(bounds.top, large.displayBounds.top)
        val before = session.moduleViews
        val bytes = Files.readAllBytes(file)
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
