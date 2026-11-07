package com.nullsora.latticeui.client.extensions
import com.nullsora.latticeui.client.extensions.settings.settingsPort
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.shared.catalog.ModuleType

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.client.interaction.ClientModuleHostContent
import net.minecraft.client.gui.GuiGraphics
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.layout.*
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ClientModuleAvailabilityTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `failing availability during host opening excludes only that provider and is not reprobed every tick`() {
        val common = ModuleRegistry.Builder(includeBuiltIns = false)
        listOf("bad", "good").forEach { id -> common.register(ModuleDefinition("othermod:$id", "othermod.$id", setOf(LayoutKind.BACKPACK),
            InstancePolicy.MULTIPLE, listOf(DisplayVariant("fixed", "othermod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))))) }
        val definitions = common.freeze()
        val clients = ClientModuleRegistry.Builder(definitions)
        var reads = 0
        var goodTicks = 0
        clients.register("othermod:bad", ClientModuleFactory { error("bad factory must not be created") }, object : ClientModuleAvailability {
            override fun read(kind: LayoutKind): ModuleAvailability { reads++; error("availability unavailable") }
            override fun listen(changed: Runnable): AutoCloseable = AutoCloseable {}
        })
        clients.register("othermod:good", ClientModuleFactory { object : ClientModule {
            override fun render(frame: ModuleRenderFrame) {}
            override fun tick(state: ModuleClientSnapshot) { goodTicks++ }
        } })
        val factories = clients.freeze()
        var available: List<ModuleType> = emptyList()
        assertDoesNotThrow { available = ClientModuleContent.availableTypes(definitions, factories, LayoutKind.BACKPACK) }
        assertEquals(listOf("othermod:good"), available.map { it.definition.id })
        val store = LayoutStore(directory, registry = definitions)
        val session = store.open(LayoutEnvironment.singleplayer(directory.resolve("world")), LayoutKind.BACKPACK, available)
            .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        requireNotNull(session.addModule(available.single()))
        store.saveEdit(session); session.setMode(LayoutMode.USE)
        val host = ClientModuleHostContent(session, LayoutKind.BACKPACK, definitions, factories, store, { _, _ -> error("no commands") },
            { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
        try {
            ClientModuleDispatcher.tick(listOf(host.runtime))
            val once = reads
            ClientModuleDispatcher.tick(listOf(host.runtime))
            assertEquals(once, reads)
            assertEquals(2, goodTicks)
        } finally { host.close(); session.close() }
    }

    @Test
    fun `shared environment advances once with no active instances and render never reads or probes availability`() {
        val common = ModuleRegistry.Builder(includeBuiltIns = false)
        common.register(ModuleDefinition("othermod:environment", "othermod.environment", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("fixed", "othermod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
        val definitions = common.freeze()
        val store = LayoutStore(directory.resolve("layouts"), registry = definitions)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val tokens = mutableListOf<Long>()
        var ready = false
        var reads = 0
        var created = 0
        val source = object : ClientModuleAvailability {
            override fun advanceTick(clientTick: Long) { tokens += clientTick; ready = true }
            override fun read(kind: LayoutKind): ModuleAvailability { reads++; return if (ready) ModuleAvailability.Available else ModuleAvailability.Waiting(Component.literal("unbound")) }
            override fun listen(changed: Runnable): AutoCloseable = AutoCloseable {}
        }
        val clients = ClientModuleRegistry.Builder(definitions)
        clients.register("othermod:environment", ClientModuleFactory { _ -> created++; object : ClientModule { override fun render(frame: ModuleRenderFrame) {} } }, source)
        val factories = clients.freeze()
        val hosts = LayoutKind.entries.map { kind ->
            val seed = store.open(scope, kind).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            requireNotNull(seed.addModule(definitions.types.single()))
            assertTrue(store.saveEdit(seed)); seed.close()
            val session = store.open(scope, kind, ClientModuleContent.availableTypes(definitions, factories, kind)).also { it.resize(800, 600) }
            assertTrue(session.visibleModuleViews.isEmpty())
            ClientModuleHostContent(session, kind, definitions, factories, store, { _, _ -> error("no commands") },
                { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
        }
        try {
            ClientModuleDispatcher.tick(hosts.map { it.runtime })
            assertEquals(2, created, "environment must advance before any browser instance can tick")
            assertEquals(1, tokens.size, "both hosts sharing one source advance it only once per core token")
            val beforeRender = reads
            val target = object : ModuleRenderTarget {
                override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
                override fun tooltip(draw: (() -> GuiGraphics) -> Unit) {}
            }
            hosts.forEach { it.render(target, 400.0, 300.0, 0f) }
            assertEquals(beforeRender, reads)
            ClientModuleDispatcher.tick(hosts.map { it.runtime })
            assertEquals(2, tokens.size)
            assertTrue(tokens[1] > tokens[0])
            assertEquals(2, created)
        } finally { hosts.forEach { it.close() } }
    }

    @Test
    fun `unready and factoryless types sleep without occupying layout and recovery only constructs affected content`() {
        val text = StringSetting("text", "saved", 32, SettingSharing.SHARED_DISPLAY)
        val common = ModuleRegistry.Builder(includeBuiltIns = false)
        listOf("changing", "steady", "factoryless").forEach { id ->
            common.register(ModuleDefinition("othermod:$id", "othermod.$id", setOf(LayoutKind.BACKPACK), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("fixed", "othermod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))), settings = SettingsSchema(1, listOf(text))))
        }
        val registry = common.freeze()
        val store = LayoutStore(directory.resolve("layouts"), registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val ids = registry.types.associate { type -> type.definition.id to requireNotNull(session.addModule(type)).instanceId }
        assertTrue(store.saveEdit(session))
        val fullShare = store.exportLayout(session) as LayoutTransferResult.Exported
        session.setMode(LayoutMode.USE)
        val listeners = mutableListOf<Runnable>()
        var status: ModuleAvailability = ModuleAvailability.Waiting(Component.literal("waiting for runtime"))
        val source = object : ClientModuleAvailability {
            override fun read(kind: LayoutKind) = status
            override fun listen(changed: Runnable): AutoCloseable {
                listeners += changed
                return AutoCloseable { listeners -= changed }
            }
        }
        val created = mutableListOf<ModuleClientContext>()
        val closed = mutableListOf<ModuleClientContext>()
        val clients = ClientModuleRegistry.Builder(registry)
        val factory = ClientModuleFactory { context ->
            created += context
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) {}
                override fun close() { closed += context }
            }
        }
        clients.register("othermod:changing", factory, source)
        clients.register("othermod:steady", factory)
        val runtime = ClientModuleRuntime(session, LayoutKind.BACKPACK, clients.freeze(), { store.settingsPort(session, it) },
            { _, _ -> error("display-only content must not acquire command port") }, { true }, { _, _ -> UiSurface.MODULE },
            { available -> store.refreshAvailableTypes(session, registry.types.filter { it.definition.id in available }) })
        try {
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(listOf("othermod:steady"), session.moduleViews.map { it.type.definition.id }, "sleeping records must not occupy the layout")
            assertEquals(listOf("othermod:steady"), created.map { it.typeId })
            assertNull(store.settingsPort(session, ids.getValue("othermod:changing")))
            assertTrue(store.saveEdit(session))
            assertTrue(Files.readString(store.path(scope, LayoutKind.BACKPACK)).contains("othermod:changing"))
            assertTrue(Files.readString(store.path(scope, LayoutKind.BACKPACK)).contains("othermod:factoryless"))
            val steady = created.single()

            status = ModuleAvailability.Available
            listeners.toList().forEach(Runnable::run)
            ClientModuleDispatcher.tick(listOf(runtime))
            val changing = created.single { it.typeId == "othermod:changing" }
            assertEquals("saved", requireNotNull(changing.settings.snapshot()).settings[text])
            assertEquals(1, created.count { it.typeId == "othermod:steady" })
            assertTrue(steady === created.single { it.typeId == "othermod:steady" })
            assertEquals(2, session.moduleViews.size, "common definition without client factory remains asleep")

            status = ModuleAvailability.Waiting(Component.literal("runtime gone"))
            listeners.toList().forEach(Runnable::run)
            assertNull(changing.snapshot(), "notification revokes old context before the next tick")
            assertNull(changing.settings.snapshot())
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(listOf(changing), closed)
            assertEquals(listOf("othermod:steady"), session.moduleViews.map { it.type.definition.id })
            val partialShare = store.exportLayout(session) as LayoutTransferResult.Exported
            assertEquals(1, partialShare.moduleCount)
            assertEquals(setOf("othermod:changing", "othermod:factoryless"), partialShare.omittedTypeIds.toSet(),
                "sharing must report preserved local records it omitted")
            val target = store.open(LayoutEnvironment.singleplayer(directory.resolve("target")), LayoutKind.BACKPACK,
                registry.types.filter { it.definition.id == "othermod:steady" })
            val imported = store.importLayout(target, fullShare.path.fileName.toString()) as LayoutTransferResult.Imported
            assertEquals(1, imported.importedCount)
            assertEquals(2, imported.ignoredCount)
            target.close()
        } finally { runtime.close(); session.close() }
        assertTrue(listeners.isEmpty(), "host retirement detaches pre-factory availability listeners")
    }
}
