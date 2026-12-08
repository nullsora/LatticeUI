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
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ManagementModuleAvailabilityTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `management shows registered waiting and unavailable reasons from cached host state without probing or granting access`() {
        val common = ModuleRegistry.Builder(includeBuiltIns = false)
        listOf("available", "waiting", "disabled").forEach { id ->
            assertTrue(common.register(ModuleDefinition("examplemod:$id", "examplemod.$id.title", setOf(LayoutKind.BACKPACK),
                InstancePolicy.MULTIPLE, listOf(DisplayVariant("fixed", "examplemod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
                is ModuleRegistrationResult.Registered)
        }
        val definitions = common.freeze()
        val waiting = requireNotNull(definitions.find("examplemod:waiting"))
        val disabled = requireNotNull(definitions.find("examplemod:disabled"))
        val store = LayoutStore(directory.resolve("layouts"), registry = definitions)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val seed = store.open(scope, LayoutKind.BACKPACK).also { it.resize(1200, 800); it.setMode(LayoutMode.EDIT) }
        definitions.types.forEach { requireNotNull(seed.addModule(it)) }
        assertTrue(store.saveEdit(seed))
        seed.close()

        val waitingReason = Component.literal("Index is not ready. It will recover when its runtime publishes a new index.")
            .withStyle(ChatFormatting.YELLOW)
        val unavailableReason = Component.translatable("examplemod.provider_disabled",
            Component.literal("Restore this provider's configuration before it can become available again."))
            .withStyle(ChatFormatting.RED)
        var displaying = false
        var reads = 0
        var advances = 0
        var commandPorts = 0
        val created = mutableListOf<String>()
        fun source(state: ModuleAvailability) = object : ClientModuleAvailability {
            override fun advanceTick(clientTick: Long) {
                advances++
                check(!displaying) { "management display must not advance an availability probe" }
            }
            override fun read(kind: LayoutKind): ModuleAvailability {
                reads++
                check(!displaying) { "management display must read the cached snapshot, not the provider" }
                return state
            }
            override fun listen(changed: Runnable): AutoCloseable = AutoCloseable {}
        }
        val clients = ClientModuleRegistry.Builder(definitions)
        val factory = ClientModuleFactory { context ->
            created += context.typeId
            object : ClientModule { override fun render(frame: ModuleRenderFrame) {} }
        }
        clients.register("examplemod:available", factory)
        clients.register(waiting.definition.id, factory, source(ModuleAvailability.Waiting(waitingReason)))
        clients.register(disabled.definition.id, factory, source(ModuleAvailability.Unavailable(unavailableReason)))
        val factories = clients.freeze()
        val session = store.open(scope, LayoutKind.BACKPACK,
            ClientModuleContent.availableTypes(definitions, factories, LayoutKind.BACKPACK)).also { it.resize(1200, 800) }
        val host = ClientModuleHostContent(session, LayoutKind.BACKPACK, definitions, factories, store,
            { _, _ -> commandPorts++; error("display availability must not acquire command authority") },
            { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
        val panel = ManagementPanel(session, {}, {}, inputFont = { null }, moduleAvailability = host.runtime::availabilitySnapshot)
        try {
            ClientModuleDispatcher.tick(listOf(host.runtime))
            assertEquals(listOf("examplemod:available"), created)
            assertEquals(setOf(waiting.definition.id, disabled.definition.id), session.dormantModuleTypeIds.values.toSet())
            assertFalse(session.moduleTypes.contains(waiting))
            assertFalse(session.moduleTypes.contains(disabled))
            assertEquals(ModuleAvailability.Waiting(waitingReason), host.runtime.availabilitySnapshot()[waiting])
            assertEquals(ModuleAvailability.Unavailable(unavailableReason), host.runtime.availabilitySnapshot()[disabled])
            val beforeReads = reads
            val beforeAdvances = advances
            displaying = true
            val widgets = mutableListOf<Button>()
            fun rebuild() { widgets.clear(); panel.rebuild(1200, 800) { it.also(widgets::add) } }
            panel.toggleOpen()
            rebuild()
            val add = widgets.single { it.message == Component.translatable("screen.latticeui.manage.add.open") }
            assertTrue(add.visible && add.active)
            assertTrue(withNativeWidgetAudio { panel.mouseClicked(add.x + 1.0, add.y + 1.0, 0) })
            assertTrue(panel.mouseReleased(add.x + 1.0, add.y + 1.0, 0))
            rebuild()
            assertEquals(ManagementPage.ADD, panel.page)
            assertEquals(LayoutMode.USE, session.mode)
            for (type in listOf(waiting, disabled)) {
                val row = widgets.single { it.message == Component.translatable(type.addTranslationKey) }
                assertTrue(row.visible)
                assertFalse(row.active)
            }
            // Observe actual native widget labels and the status text consumed by ManagementPanel.render.
            // No alternative layout, private-field reflection or GPU is needed to inspect that feedback.
            val feedback = Component.empty()
            widgets.filter { it.visible }.forEach { feedback.append(it.message) }
            panel.managementStatus?.let { feedback.append(it) }
            assertTrue(containsComponent(feedback, waitingReason),
                "management must expose the exact cached Waiting reason and provider-supplied recovery condition")
            assertTrue(containsComponent(feedback, unavailableReason),
                "management must preserve the registered provider's Component reason instead of silently hiding it")
            assertTrue(containsComponent(feedback, Component.translatable(waiting.typeTitleKey())))
            assertTrue(containsComponent(feedback, Component.translatable(disabled.typeTitleKey())))
            assertEquals(beforeReads, reads)
            assertEquals(beforeAdvances, advances)
            assertEquals(0, commandPorts)
            assertEquals(listOf("examplemod:available"), created)
        } finally {
            displaying = false
            panel.close()
            host.close()
            session.close()
        }
    }

    private fun ModuleType.typeTitleKey(): String = definition.titleTranslationKey

    private fun containsComponent(message: Component, expected: Component): Boolean {
        if (message == expected || message.siblings.any { containsComponent(it, expected) }) return true
        val contents = message.contents
        return contents is TranslatableContents && contents.args.filterIsInstance<Component>().any { containsComponent(it, expected) }
    }
}
