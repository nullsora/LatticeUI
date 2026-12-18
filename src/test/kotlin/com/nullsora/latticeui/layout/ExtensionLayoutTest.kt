package com.nullsora.latticeui.layout
import com.nullsora.latticeui.client.extensions.settings.settingsPort
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.layout.LayoutWarning

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.carried.CarriedLocationProvider
import com.nullsora.latticeui.api.carried.CarriedLocationProviders
import com.google.gson.JsonParser
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import java.nio.file.Files
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ExtensionLayoutTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `idle extension geometry survives restart and falls back for incompatible sources without consuming on preflight`() {
        val builder = ModuleRegistry.Builder()
        val small = ModuleGridSize(20, 6)
        val definition = ModuleDefinition("test:viewport", "test.viewport", LayoutKind.entries.toSet(),
            InstancePolicy.MULTIPLE, listOf(
                DisplayVariant("basic", "test.basic", FootprintSpec.Fixed(small)),
                DisplayVariant("scroll", "test.scroll", FootprintSpec.Resizable(small, ModuleGridSize(20, 10),
                    ModuleGridSize(1, 2), small))
            ), supportsHoverTitle = true, carried = true)
        assertTrue(builder.register(definition) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val type = requireNotNull(registry.find(definition.id))
        val scope = LayoutEnvironment.singleplayer(directory.resolve("viewport"))
        for (kind in LayoutKind.entries) {
            val store = LayoutStore(directory, registry = registry)
            val first = store.open(scope, kind, listOf(type)).also { it.resize(900, 600) }
            val original = first.activateCarriedContainer(first.planCarriedContainerOpen(type = type)!!)!!
            first.setMode(LayoutMode.EDIT)
            assertTrue(first.setVariant(original.instanceId, "scroll"))
            assertTrue(first.resizeModule(original.instanceId, 180, 90))
            assertTrue(first.setTitleDisplay(original.instanceId, ModuleTitleDisplay.ON_HOVER))
            val expected = first.captureModulePresentation(original.instanceId)!!
            val persistence = LayoutPresentationPersistence(first, { store }, CarriedContainerTabs(first))
            assertTrue(first.endCarriedContainer(original.instanceId))
            assertTrue(persistence.savePending(), "an idle extension entry alone must trigger a layout save")

            val next = LayoutStore(directory, registry = registry)
            val layout = next.open(scope, kind, listOf(type)).also { it.resize(900, 600) }
            layout.setProtectedBounds(UiRect(0.0, 81.0, 900.0, 519.0))
            assertEquals(type.defaultSize, layout.planCarriedContainerOpen(type = type)!!.size)
            layout.setProtectedBounds(null)
            val fallback = layout.planCarriedContainerOpen(type = type, preferred = null,
                supportsDisplay = { variant, _ -> variant == "basic" })!!
            assertEquals("basic", fallback.variantId)
            assertEquals(type.defaultSize, fallback.size)
            assertTrue(layout.moduleViews.none { it.type.isCarried })
            val exported = next.exportLayout(layout) as LayoutTransferResult.Exported
            assertFalse(Files.readString(exported.path).contains("carriedPositions"))
            val reopened = layout.activateCarriedContainer(layout.planCarriedContainerOpen(type = type)!!)!!
            assertEquals(expected, layout.captureModulePresentation(reopened.instanceId))
            assertTrue(next.saveIfChanged(layout))
            assertTrue(next.open(scope, kind, listOf(type)).positionPools.isEmpty())
        }
    }

    @Test
    fun `external carried modules require access placement and restore the edited viewport size`() {
        val builder = ModuleRegistry.Builder()
        val columns = ModuleGridSize(20, 6)
        val definition = ModuleDefinition("provider:carried", "provider.carried", LayoutKind.entries.toSet(),
            InstancePolicy.MULTIPLE, listOf(DisplayVariant("standard", "provider.standard",
                FootprintSpec.Resizable(columns, ModuleGridSize(20, 10), ModuleGridSize(1, 2), columns))),
            carried = true)
        assertTrue(builder.register(definition) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val type = requireNotNull(registry.find(definition.id))
        for (kind in LayoutKind.entries) {
            val layout = LayoutSession(kind, registry).also { it.resize(1000, 800) }
            assertFalse(type in layout.moduleTypes)
            val view = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(type = type))))
            layout.setMode(LayoutMode.EDIT)
            assertTrue(layout.resizeModule(view.instanceId, 180, 72))
            val saved = requireNotNull(layout.captureCarriedContainerPresentation(view.instanceId))
            assertTrue(layout.endCarriedContainer(view.instanceId))
            layout.setMode(LayoutMode.USE)
            val restored = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerRestore(saved))))
            assertEquals(ModuleSize(180, 72), restored.size)
        }
    }

    @Test
    fun `a dormant carried group survives another module preference save with distinct qualified positions`() {
        val sourceDomain = ResourceLocation.parse("test:carried_layout_source")
        CarriedLocationProviders.register(object : CarriedLocationProvider {
            override val domain = sourceDomain
            override fun contains(address: SourceAddress) = address.domain == domain && address.position == 0
            override fun resolve(player: Player, address: SourceAddress): ItemStack? = null
        })
        val builder = ModuleRegistry.Builder()
        val grid = ModuleGridSize(21, 8)
        val definition = ModuleDefinition("test:dormant_carried", "test.dormant_carried", setOf(LayoutKind.BACKPACK),
            InstancePolicy.MULTIPLE, listOf(DisplayVariant("standard", "test.standard", FootprintSpec.Fixed(grid))),
            carried = true)
        assertTrue(builder.register(definition) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val type = requireNotNull(registry.find(definition.id))
        val scope = LayoutEnvironment.singleplayer(directory.resolve("dormant-scope"))
        val player = UUID(0, 14)
        val first = SourceAddress(sourceDomain, 0, "functional:back")
        val second = SourceAddress(sourceDomain, 0, "functional:charm")
        val position = CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(4, 4))
        val original = CarriedGroupPresentation(listOf(first, second), second,
            CarriedContainerPresentation(type, position, "standard"))
        val present = LayoutStore(directory, registry = registry)
        val originalLayout = present.open(scope, LayoutKind.BACKPACK, playerId = player)
        assertTrue(present.saveCarriedContainerPresentationsEdit(originalLayout, listOf(original)))

        val absent = LayoutStore(directory, registry = ModuleRegistry.Builder().freeze())
        val absentLayout = absent.open(scope, LayoutKind.BACKPACK, playerId = player)
        assertTrue(absent.carriedContainerPresentations(absentLayout).isEmpty())
        assertFalse(absentLayout.moduleViews.any { it.type.isCarried })
        val other = CarriedGroupPresentation(playerMain(0), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            position, "default"))
        assertTrue(absent.saveCarriedContainerPresentationsEdit(absentLayout, listOf(other)))
        val returned = LayoutStore(directory, registry = registry)
        val reopened = returned.open(scope, LayoutKind.BACKPACK, playerId = player)
        assertEquals(setOf(original, other), returned.carriedContainerPresentations(reopened).toSet())
    }

    @Test
    fun `settings port rejects background reads and writes while its owner can still commit`() {
        val text = StringSetting("text", "original", 16, SettingSharing.SHARED_DISPLAY)
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        builder.register(ModuleDefinition("provider:thread_bound", "provider.thread_bound", setOf(LayoutKind.BACKPACK), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("fixed", "provider.fixed", FootprintSpec.Fixed(ModuleGridSize(2, 2)))), settings = SettingsSchema(1, listOf(text))))
        val registry = builder.freeze()
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(session.addModule(requireNotNull(registry.find("provider:thread_bound"))))
        assertTrue(store.saveEdit(session))
        val port = requireNotNull(store.settingsPort(session, module.instanceId))
        val original = requireNotNull(port.snapshot())
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        val modified = Files.getLastModifiedTime(file)
        Executors.newSingleThreadExecutor().use { worker ->
            val (snapshot, submitted) = worker.submit(Callable {
                port.snapshot() to port.submit(original.revision, 1, mapOf("text" to "background"))
            }).get(5, TimeUnit.SECONDS)
            assertNull(snapshot, "a background caller cannot read the host's live settings")
            assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.WRONG_THREAD)), submitted)
            assertEquals(original, port.snapshot())
            assertEquals("original", session.moduleViews.single().settings[text])
            assertArrayEquals(bytes, Files.readAllBytes(file))
            assertEquals(modified, Files.getLastModifiedTime(file))
            assertNull(store.warning(session))
            assertTrue(port.submit(original.revision, 1, mapOf("text" to "owner")) is SettingsCommitResult.Applied)
            val ownerSnapshot = requireNotNull(port.snapshot())
            assertEquals(1L, ownerSnapshot.revision)
            assertEquals("owner", ownerSnapshot.settings[text])
            assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.WRONG_THREAD)), worker.submit(Callable {
                port.submit(ownerSnapshot.revision, 1, mapOf("text" to "background"))
            }).get(5, TimeUnit.SECONDS))
        }
        assertEquals("owner", LayoutStore(directory, registry = registry).open(scope, LayoutKind.BACKPACK).moduleViews.single().settings[text])
    }

    @Test
    fun `namespaced path IDs persist and external file changes reject settings without changing live state`() {
        val text = StringSetting("text", "", 16, SettingSharing.SHARED_DISPLAY)
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        builder.register(ModuleDefinition("provider:panels/status", "provider.status", setOf(LayoutKind.BACKPACK), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("fixed", "provider.fixed", FootprintSpec.Fixed(ModuleGridSize(2, 2)))), settings = SettingsSchema(1, listOf(text))))
        val registry = builder.freeze()
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(session.addModule(requireNotNull(registry.find("provider:panels/status"))))
        val port = requireNotNull(store.settingsPort(session, module.instanceId))
        assertTrue(port.submit(0, 1, mapOf("text" to "original")) is SettingsCommitResult.Applied)
        val file = store.path(scope, LayoutKind.BACKPACK)
        val external = Files.readString(file) + "\n "
        Files.writeString(file, external)
        assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.SAVE_FAILED)), port.submit(1, 1, mapOf("text" to "rejected")))
        assertEquals("original", requireNotNull(port.snapshot()).settings[text])
        assertEquals(1L, requireNotNull(port.snapshot()).revision)
        assertEquals(external, Files.readString(file))
        assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.READ_ONLY)), port.submit(1, 1, mapOf("text" to "rejected")))
        assertEquals("original", LayoutStore(directory, registry = registry).open(scope, LayoutKind.BACKPACK).moduleViews.single().settings[text])
    }

    @Test
    fun `external instances and dormant records share the bounded layout capacity`() {
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        builder.register(ModuleDefinition("thirdparty:tiny", "thirdparty.tiny", setOf(LayoutKind.BACKPACK), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("fixed", "thirdparty.fixed", FootprintSpec.Fixed(ModuleGridSize(2, 2))))))
        val registry = builder.freeze()
        val type = requireNotNull(registry.find("thirdparty:tiny"))
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val dormant = (1..1023).joinToString(",") { index ->
            """{"type":"missing:panel","instanceId":"dormant-$index","gridX":0,"gridY":0,"anchor":"CENTER","width":18,"height":18}"""
        }
        Files.writeString(store.path(scope, LayoutKind.BACKPACK), """{"version":1,"kind":"backpack","modules":[$dormant]}""")
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(session.addModule(type))
        assertTrue(session.minimizeModule(module.instanceId))
        assertFalse(session.canAdd(type))
        assertNull(session.addModule(type))
        assertTrue(store.saveEdit(session), "an accepted edit must remain writer-valid at the global bound")
        assertTrue(session.removeModule(module.instanceId))
        assertTrue(session.canAdd(type))
        assertNotNull(session.addModule(type))
        assertTrue(store.saveEdit(session))
        assertEquals(1, LayoutStore(directory, registry = registry).open(scope, LayoutKind.BACKPACK).moduleViews.size)
    }

    @Test
    fun `known provider validates complete shared settings before replacing any target instance`() {
        val query = StringSetting("query", "", 8, SettingSharing.SHARED_DISPLAY)
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        builder.register(ModuleDefinition("custom:query", "custom.query", setOf(LayoutKind.BACKPACK), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("fixed", "custom.fixed", FootprintSpec.Fixed(ModuleGridSize(2, 2)))), settings = SettingsSchema(1, listOf(query))))
        val registry = builder.freeze()
        val store = LayoutStore(directory.resolve("layouts"), registry = registry)
        val source = store.open(LayoutEnvironment.singleplayer(directory.resolve("source")), LayoutKind.BACKPACK)
            .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val sourceModule = requireNotNull(source.addModule(requireNotNull(registry.find("custom:query"))))
        assertTrue(requireNotNull(store.settingsPort(source, sourceModule.instanceId)).submit(0, 1, mapOf("query" to "new")) is SettingsCommitResult.Applied)
        val export = store.exportLayout(source) as LayoutTransferResult.Exported
        val valid = JsonParser.parseString(Files.readString(export.path)).asJsonObject
        val targetScope = LayoutEnvironment.singleplayer(directory.resolve("target"))
        val target = store.open(targetScope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val targetModule = requireNotNull(target.addModule(requireNotNull(registry.find("custom:query"))))
        val targetPort = requireNotNull(store.settingsPort(target, targetModule.instanceId))
        assertTrue(targetPort.submit(0, 1, mapOf("query" to "old")) is SettingsCommitResult.Applied)
        val before = target.moduleViews
        val bytes = Files.readAllBytes(store.path(targetScope, LayoutKind.BACKPACK))
        val invalid = listOf<(com.google.gson.JsonObject) -> Unit>(
            { it.remove("settings"); it.remove("schemaVersion") },
            { it.getAsJsonObject("settings").addProperty("unknown", true) },
            { it.getAsJsonObject("settings").addProperty("query", 12) },
            { it.getAsJsonObject("settings").addProperty("query", "x".repeat(9)) },
        )
        for (mutate in invalid) {
            val root = valid.deepCopy()
            mutate(root.getAsJsonArray("modules")[0].asJsonObject)
            Files.writeString(export.path, root.toString())
            assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA), store.importLayout(target, export.path.fileName.toString()))
            assertEquals(before, target.moduleViews)
            assertEquals("old", requireNotNull(targetPort.snapshot()).settings[query])
            assertArrayEquals(bytes, Files.readAllBytes(store.path(targetScope, LayoutKind.BACKPACK)))
        }
    }

    @Test
    fun `registered definitions freeze and enforce context variants and singleton limits without native privileges`() {
        val contexts = mutableSetOf(LayoutKind.SHARED_OVERLAY)
        val variants = mutableListOf(DisplayVariant("small", "author.small", FootprintSpec.Fixed(ModuleGridSize(2, 2))),
            DisplayVariant("wide", "author.wide", FootprintSpec.Fixed(ModuleGridSize(4, 2))))
        val definition = ModuleDefinition("author:single", "author.single", contexts, InstancePolicy.SINGLE, variants)
        val builder = ModuleRegistry.Builder()
        val result = builder.register(definition) as ModuleRegistrationResult.Registered
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.DUPLICATE_ID), builder.register(definition))
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.INVALID_DEFINITION), builder.register(
            ModuleDefinition("not_namespaced", "author.bad", contexts, InstancePolicy.MULTIPLE, definition.variants)))
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.INVALID_DEFINITION), builder.register(
            ModuleDefinition("author:oversized", "author.bad", contexts, InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", "author.bad", FootprintSpec.Resizable(ModuleGridSize(1, 1), ModuleGridSize(Int.MAX_VALUE, 2), ModuleGridSize(1, 1), ModuleGridSize(1, 1)))))))
        val registry = builder.freeze()
        assertSame(registry, builder.freeze())
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.FROZEN), builder.register(definition))
        contexts.clear()
        variants.clear()
        val type = result.type
        assertFalse(type.isCarried)
        assertTrue(type.variants.all { it.expectedSlotCount == 0 && it.slotOffsets.isEmpty() })
        assertThrows(UnsupportedOperationException::class.java) { (type.variants as MutableList).clear() }
        assertEquals(9, registry.types.size, "the frozen directory includes external providers, not just built-ins")
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val backpack = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        assertFalse(backpack.moduleTypes.contains(type))
        assertNull(backpack.addModule(type))
        val overlay = store.open(scope, LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(overlay.addModule(type))
        assertTrue(overlay.minimizeModule(module.instanceId))
        assertFalse(overlay.canAdd(type), "minimized instances still count")
        assertNull(overlay.addModule(type))
        assertTrue(overlay.restoreModule(module.instanceId))
        assertTrue(overlay.setVariant(module.instanceId, "wide"))
        assertFalse(overlay.resizeModule(module.instanceId, 27, 18))
        assertTrue(store.saveEdit(overlay))
        val reopened = LayoutStore(directory, registry = registry).open(scope, LayoutKind.SHARED_OVERLAY)
        assertEquals("wide", reopened.moduleViews.single { it.type === type }.variantId)
    }

    @Test
    fun `missing provider sleeps locally skips shares and revalidates settings when it returns`() {
        val text = StringSetting("text", "", 32, SettingSharing.SHARED_DISPLAY)
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        builder.register(ModuleDefinition("outsider:panel", "outsider.panel", setOf(LayoutKind.BACKPACK), InstancePolicy.SINGLE,
            listOf(DisplayVariant("tiny", "outsider.tiny", FootprintSpec.Fixed(ModuleGridSize(2, 2)))), settings = SettingsSchema(7, listOf(text))))
        val registry = builder.freeze()
        val scope = LayoutEnvironment.singleplayer(directory.resolve("source"))
        val store = LayoutStore(directory.resolve("layouts"), registry = registry)
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(session.addModule(requireNotNull(registry.find("outsider:panel"))))
        assertTrue(requireNotNull(store.settingsPort(session, module.instanceId)).submit(0, 7, mapOf("text" to "remember me")) is SettingsCommitResult.Applied)
        val share = store.exportLayout(session) as LayoutTransferResult.Exported
        val file = store.path(scope, LayoutKind.BACKPACK)
        val original = Files.readAllBytes(file)
        val missing = LayoutStore(directory.resolve("layouts"), registry = ModuleRegistry.Builder(includeBuiltIns = false).freeze())
        val dormant = missing.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertTrue(dormant.moduleViews.isEmpty())
        assertFalse(dormant.hasVisibleModuleAt(400.0, 300.0))
        assertNull(missing.settingsPort(dormant, module.instanceId))
        assertTrue(missing.saveEdit(dormant))
        assertArrayEquals(original, Files.readAllBytes(file), "opaque local record survives without normalization")
        assertEquals(0, (missing.exportLayout(dormant) as LayoutTransferResult.Exported).moduleCount)
        val target = missing.open(LayoutEnvironment.singleplayer(directory.resolve("target")), LayoutKind.BACKPACK)
        assertEquals(LayoutTransferResult.Imported(0, 1, listOf("outsider:panel")), missing.importLayout(target, share.path.fileName.toString()))
        assertTrue(target.moduleViews.isEmpty())
        assertEquals("remember me", LayoutStore(directory.resolve("layouts"), registry = registry).open(scope, LayoutKind.BACKPACK).moduleViews.single().settings[text])

        val changed = JsonParser.parseString(Files.readString(file)).asJsonObject
        changed.getAsJsonArray("modules")[0].asJsonObject.addProperty("schemaVersion", 8)
        Files.writeString(file, changed.toString())
        val unsupportedBytes = Files.readAllBytes(file)
        val unsupportedStore = LayoutStore(directory.resolve("layouts"), registry = registry)
        val unsupported = unsupportedStore.open(scope, LayoutKind.BACKPACK)
        assertEquals(LayoutWarning.READ_ONLY, unsupportedStore.warning(unsupported))
        assertFalse(unsupportedStore.saveEdit(unsupported), "unknown schema must not be replaced by defaults")
        assertArrayEquals(unsupportedBytes, Files.readAllBytes(file))
    }

    @Test
    fun `bounded scalar commits reject invalid stale and failed saves without publishing live settings`() {
        val text = StringSetting("text", "default", 16, SettingSharing.SHARED_DISPLAY)
        val count = IntSetting("count", 1, 0, 4, SettingSharing.SHARED_DISPLAY)
        val enabled = BooleanSetting("enabled", false, SettingSharing.SHARED_DISPLAY)
        val scale = DecimalSetting("scale", 1.0, 0.5, 2.0, SettingSharing.SHARED_DISPLAY)
        val order = EnumSetting("order", "name", setOf("name", "amount"), SettingSharing.SHARED_DISPLAY)
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        builder.register(ModuleDefinition("independent:status", "independent.status", setOf(LayoutKind.BACKPACK),
            InstancePolicy.MULTIPLE, listOf(DisplayVariant("small", "independent.small", FootprintSpec.Fixed(ModuleGridSize(2, 2)))),
            settings = SettingsSchema(2, listOf(text, count, enabled, scale, order))))
        val registry = builder.freeze()
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val store = LayoutStore(directory.resolve("layouts"), registry = registry)
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(session.addModule(requireNotNull(registry.find("independent:status"))))
        assertTrue(store.saveEdit(session))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        val port = requireNotNull(store.settingsPort(session, module.instanceId))
        val original = requireNotNull(port.snapshot())
        val invalid = listOf(
            mapOf("unknown" to true) to SettingsError(SettingsFailure.UNKNOWN_KEY, "unknown"),
            mapOf("text" to "x".repeat(17)) to SettingsError(SettingsFailure.INVALID_VALUE, "text"),
            mapOf("count" to "2") to SettingsError(SettingsFailure.INVALID_VALUE, "count"),
            mapOf("count" to 5) to SettingsError(SettingsFailure.INVALID_VALUE, "count"),
            mapOf("enabled" to 1) to SettingsError(SettingsFailure.INVALID_VALUE, "enabled"),
            mapOf("scale" to Double.NaN) to SettingsError(SettingsFailure.INVALID_VALUE, "scale"),
            mapOf("scale" to 2.1) to SettingsError(SettingsFailure.INVALID_VALUE, "scale"),
            mapOf("order" to "private") to SettingsError(SettingsFailure.INVALID_VALUE, "order"),
        )
        for ((values, error) in invalid) assertEquals(SettingsCommitResult.Rejected(error), port.submit(0, 2, values))
        assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.UNSUPPORTED_SCHEMA)), port.submit(0, 3, emptyMap<String, Any>()))
        assertEquals(original, port.snapshot())
        assertArrayEquals(bytes, Files.readAllBytes(file))

        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.SAVE_FAILED)), port.submit(0, 2, mapOf("text" to "new")))
                assertEquals(original, port.snapshot())
                assertArrayEquals(bytes, Files.readAllBytes(file))
            }
        }
        val values = mutableMapOf<String, Any>("text" to "new", "count" to 4, "enabled" to true, "scale" to 1.5, "order" to "amount")
        assertTrue(port.submit(0, 2, values) is SettingsCommitResult.Applied)
        values["text"] = "mutated"
        assertEquals("new", requireNotNull(port.snapshot()).settings[text])
        assertEquals(1L, requireNotNull(port.snapshot()).revision)
        assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.STALE_INSTANCE)), port.submit(0, 2, values))
        val export = store.exportLayout(session) as LayoutTransferResult.Exported
        assertTrue(store.importLayout(session, export.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertNull(port.snapshot(), "import rebuilt this textual instance ID")
        assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.STALE_INSTANCE)), port.submit(1, 2, values))
        val current = requireNotNull(store.settingsPort(session, module.instanceId))
        session.close()
        val saved = Files.readAllBytes(file)
        assertNull(current.snapshot(), "a closed host cannot retain a settings writer")
        assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.STALE_INSTANCE)), current.submit(0, 2, values))
        assertArrayEquals(saved, Files.readAllBytes(file))
    }

    @Test
    fun `sharing only carries declared shared display fields and never restores local preferences`() {
        val query = StringSetting("query", "", 128, SettingSharing.SHARED_DISPLAY)
        val local = StringSetting("local_preference", "unbound", 128, SettingSharing.LOCAL_DISPLAY)
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        builder.register(ModuleDefinition("anotherauthor:catalog", "anotherauthor.catalog", setOf(LayoutKind.BACKPACK),
            InstancePolicy.MULTIPLE, listOf(DisplayVariant("default", "anotherauthor.catalog", FootprintSpec.Resizable(ModuleGridSize(2, 2), ModuleGridSize(2, 2),
                ModuleGridSize(1, 1), ModuleGridSize(2, 2)))), settings = SettingsSchema(3, listOf(query, local))))
        val registry = builder.freeze()
        val store = LayoutStore(directory.resolve("layouts"), registry = registry)
        val sourceScope = LayoutEnvironment.singleplayer(directory.resolve("source"))
        val source = store.open(sourceScope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val module = requireNotNull(source.addModule(requireNotNull(registry.find("anotherauthor:catalog"))))
        val port = requireNotNull(store.settingsPort(source, module.instanceId))
        assertTrue(port.submit(0, 3, mapOf("query" to "public text", "local_preference" to "private-source")) is SettingsCommitResult.Applied)
        val export = store.exportLayout(source) as LayoutTransferResult.Exported
        val root = JsonParser.parseString(Files.readString(export.path)).asJsonObject
        val settings = root.getAsJsonArray("modules")[0].asJsonObject.getAsJsonObject("settings")
        assertEquals(setOf("query"), settings.keySet())
        val targetScope = LayoutEnvironment.singleplayer(directory.resolve("target"))
        val target = store.open(targetScope, LayoutKind.BACKPACK)
        assertTrue(store.importLayout(target, export.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertEquals("public text", target.moduleViews.single().settings[query])
        assertEquals("unbound", target.moduleViews.single().settings[local])
        assertEquals("private-source", LayoutStore(directory.resolve("layouts"), registry = registry)
            .open(sourceScope, LayoutKind.BACKPACK).moduleViews.single().settings[local])

        settings.addProperty("local_preference", "forged-source")
        Files.writeString(export.path, root.toString())
        val before = target.moduleViews
        val bytes = Files.readAllBytes(store.path(targetScope, LayoutKind.BACKPACK))
        assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA), store.importLayout(target, export.path.fileName.toString()))
        assertEquals(before, target.moduleViews)
        assertArrayEquals(bytes, Files.readAllBytes(store.path(targetScope, LayoutKind.BACKPACK)))
    }

    @Test
    fun `independent provider adds edits and reopens isolated display settings in both layouts`() {
        val query = StringSetting("query", "", 128, SettingSharing.SHARED_DISPLAY)
        val definition = ModuleDefinition(
            id = "examplemod:player_status",
            titleTranslationKey = "examplemod.status",
            contexts = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
            instances = InstancePolicy.MULTIPLE,
            variants = listOf(DisplayVariant("default", "examplemod.status", FootprintSpec.Resizable(ModuleGridSize(2, 2), ModuleGridSize(8, 8),
                ModuleGridSize(1, 1), ModuleGridSize(4, 4)))),
            settings = SettingsSchema(1, listOf(query)),
        )
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        assertTrue(builder.register(definition) is ModuleRegistrationResult.Registered)
        val registry = builder.freeze()
        val type = requireNotNull(registry.find("examplemod:player_status"))
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val store = LayoutStore(directory, registry = registry)
        for (kind in LayoutKind.entries) {
            val session = store.open(scope, kind).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            assertEquals(listOf(type), session.moduleTypes)
            val first = requireNotNull(session.addModule(type))
            assertTrue(session.resizeModule(first.instanceId, 45, 45))
            val second = requireNotNull(session.addModule(type))
            val port = requireNotNull(store.settingsPort(session, first.instanceId))
            val snapshot = requireNotNull(port.snapshot())
            val initialView = requireNotNull(session.visibleModuleView(first.instanceId))
            val before = session.layoutMetrics.calculationCount
            assertTrue(port.submit(snapshot.revision, 1, mapOf("query" to "raw @Example Text")) is SettingsCommitResult.Applied)
            val updated = requireNotNull(session.visibleModuleView(first.instanceId))
            assertEquals("raw @Example Text", updated.settings[query])
            assertEquals(initialView.settingsRevision + 1, updated.settingsRevision)
            assertEquals("", initialView.settings[query])
            assertSame(updated, session.visibleModuleViews.first())
            assertEquals(before, session.layoutMetrics.calculationCount, "content settings do not recalculate geometry")
            assertEquals("", session.moduleViews.single { it.instanceId == second.instanceId }.settings[query])
            val reopened = LayoutStore(directory, registry = registry).open(scope, kind)
            assertEquals("raw @Example Text", reopened.moduleViews.single { it.instanceId == first.instanceId }.settings[query])
            assertEquals(ModuleSize(45, 45), reopened.moduleViews.single { it.instanceId == first.instanceId }.size)
            assertEquals("", reopened.moduleViews.single { it.instanceId == second.instanceId }.settings[query])
        }
    }
}
