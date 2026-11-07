package com.nullsora.latticeui.client.editing
import com.nullsora.latticeui.client.extensions.ClientModuleContent
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.shared.catalog.ModuleType

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.client.extensions.ClientModuleDispatcher
import com.nullsora.latticeui.client.interaction.ClientModuleHostContent
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.*
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ManagementNamespaceTabsTest {
    @TempDir lateinit var root: Path

    @TestFactory fun `public namespace groups retain dormant and missing clients with cached reasons and independent runtime scroll`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val builder = ModuleRegistry.Builder()
            repeat(14) { builder.register(definition("alpha:x$it", LayoutKind.entries.toSet())) }
            builder.register(definition("sleeping:waiting", LayoutKind.entries.toSet()))
            builder.register(definition("sleeping:disabled", LayoutKind.entries.toSet()))
            builder.register(definition("missing:view", LayoutKind.entries.toSet()))
            builder.register(definition("otherkind:only", setOf(LayoutKind.entries.single { it != kind })))
            val definitions = builder.freeze()
            assertFalse(ModuleType.INVENTORY_CONTROLS.stableId.contains(':'))
            val waiting = Component.literal("Waiting for the provider index; it recovers when the provider publishes readiness.").withStyle(ChatFormatting.YELLOW)
            val disabled = Component.translatable("test.disabled", Component.literal("Enable this provider's client configuration."))
            var reads = 0
            var advances = 0
            var displaying = false
            var created = 0
            fun source(value: ModuleAvailability) = object : ClientModuleAvailability {
                override fun read(kind: LayoutKind): ModuleAvailability { reads++; check(!displaying); return value }
                override fun advanceTick(clientTick: Long) { advances++; check(!displaying) }
                override fun listen(changed: Runnable): AutoCloseable = AutoCloseable {}
            }
            val clients = ClientModuleRegistry.Builder(definitions)
            val factory = ClientModuleFactory { created++; object : ClientModule { override fun render(frame: ModuleRenderFrame) {} } }
            repeat(14) { clients.register("alpha:x$it", factory) }
            clients.register("sleeping:waiting", factory, source(ModuleAvailability.Waiting(waiting)))
            clients.register("sleeping:disabled", factory, source(ModuleAvailability.Unavailable(disabled)))
            val registry = clients.freeze()
            val store = LayoutStore(root.resolve(kind.fileId), registry = definitions)
            val session = store.open(LayoutEnvironment.singleplayer(root.resolve("world")), kind,
                ClientModuleContent.availableTypes(definitions, registry, kind)).also { it.resize(1100, 800); it.setMode(LayoutMode.EDIT) }
            requireNotNull(session.addModule(requireNotNull(definitions.find("alpha:x0"))))
            assertTrue(store.saveEdit(session)); session.setMode(LayoutMode.USE)
            val host = ClientModuleHostContent(session, kind, definitions, registry, store,
                { _, _ -> error("tabs do not confer inventory authority") }, { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
            val panel = ManagementPanel(session, {}, {}, inputFont = { null }, moduleAvailability = host::availabilitySnapshot,
                knownModuleTypes = { definitions.types.filter { kind in it.allowedKinds } })
            val ui = NativeAdd(panel, 400, 240)
            try {
                ClientModuleDispatcher.tick(listOf(host.runtime))
                assertEquals(1, created)
                val revision = session.layoutRevision
                val instances = session.moduleViews.map { it.instanceId }
                val beforeReads = reads; val beforeAdvances = advances
                displaying = true
                ui.open()
                ui.select("latticeui")
                ui.select("alpha")
                assertTrue(ui.buttons.any { it.message == Component.translatable(requireNotNull(definitions.find("alpha:x0")).addTranslationKey) })
                repeat(4) { assertTrue(panel.mouseScrolled(300.0, 100.0, -1.0)); ui.rebuild() }
                val positions = ui.buttons.filter { (it.message.contents as? TranslatableContents)?.key?.startsWith("test.alpha:x") == true }
                    .associate { it.message to it.y }
                assertTrue(positions.isNotEmpty())
                ui.select("sleeping")
                val feedback = requireNotNull(panel.managementStatus)
                assertTrue(contains(feedback, waiting), "An entirely sleeping namespace retains the exact provider recovery reason")
                assertTrue(contains(feedback, disabled))
                assertTrue(ui.buttons.filter { it.message == Component.translatable("test.sleeping:waiting") }.all { !it.active })
                ui.select("missing")
                assertTrue(ui.buttons.any { it.message == Component.translatable("test.missing:view") && !it.active })
                assertTrue(hasKey(requireNotNull(panel.managementStatus), "screen.latticeui.module.client_missing"), "Known metadata without a factory has a visible explanation, not a vanished tab")
                ui.select("alpha")
                assertEquals(positions, ui.buttons.filter { (it.message.contents as? TranslatableContents)?.key?.startsWith("test.alpha:x") == true }.associate { it.message to it.y })
                panel.toggleOpen(); ui.rebuild(); panel.toggleOpen(); ui.rebuild()
                assertEquals(positions, ui.buttons.filter { (it.message.contents as? TranslatableContents)?.key?.startsWith("test.alpha:x") == true }.associate { it.message to it.y })
                assertFalse(ui.buttons.any { hasKey(it.message, "screen.otherkind.module_tab") })
                assertEquals(beforeReads, reads); assertEquals(beforeAdvances, advances)
                assertEquals(revision, session.layoutRevision); assertEquals(instances, session.moduleViews.map { it.instanceId })
                assertEquals(1, created)
            } finally { displaying = false; panel.close(); host.close(); session.close() }
        } }

    @TestFactory fun `narrow add tabs remain reachable when every known namespace has no factory and none is in available types`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val definitions = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                repeat(9) { register(definition("unknown$it:view", setOf(kind))) }
            }.freeze()
            val session = LayoutSession(kind, emptyList()).also { it.resize(156, 400) }
            val host = ClientModuleHostContent(session, kind, definitions, ClientModuleRegistry.Builder(definitions).freeze(), null,
                { _, _ -> error("no commands") }, { true }, { true }, { true }, { false }, { _, _ -> null })
            val panel = ManagementPanel(session, {}, {}, inputFont = { null }, moduleAvailability = host::availabilitySnapshot,
                knownModuleTypes = { definitions.types })
            val ui = NativeAdd(panel, 156, 400)
            try {
                ClientModuleDispatcher.tick(listOf(host.runtime))
                ui.open()
                repeat(9) { index ->
                    ui.select("unknown$index")
                    assertTrue(ui.buttons.any { it.message == Component.translatable("test.unknown$index:view") && it.visible && !it.active })
                    val bounds = requireNotNull(panel.pointerBounds)
                    assertTrue(ui.buttons.filter { it.visible && (it.message.contents as? TranslatableContents)?.key?.endsWith(".module_tab") == true }
                        .all { it.x >= bounds.left && it.x + it.width <= bounds.right })
                }
                assertTrue(session.moduleViews.isEmpty())
            } finally { panel.close(); host.close(); session.close() }
        } }

    private fun definition(id: String, kinds: Set<LayoutKind>) = ModuleDefinition(id, "test.$id", kinds, InstancePolicy.MULTIPLE,
        listOf(DisplayVariant("default", "test.default", FootprintSpec.Fixed(ModuleGridSize(4, 4)))))
    private inner class NativeAdd(val panel: ManagementPanel, val width: Int, val height: Int) {
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(width, height) { it.also(buttons::add) } }
        fun click(button: Button) {
            assertTrue(button.visible && button.active)
            assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
            assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0)); rebuild()
        }
        fun open() {
            panel.toggleOpen(); rebuild()
            click(buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") })
            assertEquals(ManagementPage.ADD, panel.page)
        }
        fun select(namespace: String) {
            repeat(40) {
                val tab = buttons.singleOrNull { hasKey(it.message, "screen.$namespace.module_tab") && it.visible }
                if (tab != null) {
                    if (namespace != "latticeui") assertEquals(namespace, tab.message.string, "Missing translations fall back to the namespace, never the raw translation key")
                    if (tab.active) click(tab)
                    return
                }
                val next = buttons.singleOrNull { it.message == Component.literal("›") && it.visible && it.active }
                if (next != null) click(next) else {
                    val previous = buttons.singleOrNull { it.message == Component.literal("‹") && it.visible && it.active }
                    assertNotNull(previous, "A known namespace needs a reachable native tab: $namespace")
                    while (buttons.any { it.message == Component.literal("‹") && it.visible && it.active })
                        click(buttons.single { it.message == Component.literal("‹") && it.visible && it.active })
                }
            }
            fail<Unit>("Unreachable namespace: $namespace")
        }
    }
    private fun contains(value: Component, expected: Component): Boolean = value == expected || value.siblings.any { contains(it, expected) } ||
        (value.contents as? TranslatableContents)?.args.orEmpty().filterIsInstance<Component>().any { contains(it, expected) }
    private fun hasKey(value: Component, key: String): Boolean = (value.contents as? TranslatableContents)?.key == key || value.siblings.any { hasKey(it, key) }
}
