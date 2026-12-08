package com.nullsora.latticeui.client.extensions
import com.nullsora.latticeui.client.interaction.ClientModuleHostContent
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.GuiGraphics
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ClientModuleVariantTest {
    @TempDir lateinit var root: Path
    @TestFactory fun `same bounds arrangement changes revoke old input and tooltip before input tick or delayed drawing without recreating the client`() =
        LayoutKind.entries.flatMap { kind -> listOf("input", "tick", "tooltip").map { boundary -> DynamicTest.dynamicTest("$kind $boundary") {
            val common = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                register(ModuleDefinition("test:variant", "test.variant", LayoutKind.entries.toSet(), InstancePolicy.SINGLE,
                    listOf("a", "b").map { DisplayVariant(it, "test.$it", FootprintSpec.Fixed(ModuleGridSize(4, 4))) }))
            }.freeze()
            var created = 0
            var closed = 0
            lateinit var context: ModuleClientContext
            val invalidations = mutableListOf<ModuleInvalidation>()
            val frames = mutableListOf<String?>()
            val clients = ClientModuleRegistry.Builder(common).apply { register("test:variant", ClientModuleFactory {
                context = it; created++
                object : ClientModule {
                    override fun render(frame: ModuleRenderFrame) {
                        frames += frame.state.variantId
                        frame.tooltip { error("headless tooltip target") }
                    }
                    override fun input(event: ModuleInput) = if (event is ModuleInput.PointerPressed)
                        ModuleInputReply(focus = ModuleFocusRequest.TEXT, capturePointer = true) else ModuleInputReply()
                    override fun invalidated(reason: ModuleInvalidation) { invalidations += reason }
                    override fun close() { closed++ }
                }
            }) }.freeze()
            val store = LayoutStore(root.resolve("$kind-$boundary"), registry = common)
            val session = store.open(LayoutEnvironment.singleplayer(root.resolve("world")), kind).also { it.resize(1000, 700); it.setMode(LayoutMode.EDIT) }
            val id = requireNotNull(session.addModule(common.types.single())).instanceId
            assertTrue(store.saveEdit(session)); session.setMode(LayoutMode.USE)
            val content = ClientModuleHostContent(session, kind, common, clients, store, { _, _ -> error("no inventory") },
                { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
            var tooltips = 0
            val target = object : ModuleRenderTarget {
                override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
                override fun tooltip(draw: (() -> GuiGraphics) -> Unit) { tooltips++ }
            }
            try {
                ClientModuleDispatcher.tick(listOf(content.runtime))
                val generation = context.generation
                val bounds = requireNotNull(session.visibleModuleViews.single().contentBounds)
                assertEquals("a", requireNotNull(context.snapshot()).variantId)
                assertTrue(content.press(bounds.left + 2, bounds.top + 2, 0) { false })
                assertTrue(content.key(65, 30, 0, bounds.left + 2, bounds.top + 2, false, {}, false) { false })
                content.render(target, bounds.left + 2, bounds.top + 2, 0f)
                session.setMode(LayoutMode.EDIT); assertTrue(session.setVariant(id, "b")); session.setMode(LayoutMode.USE)
                assertEquals(bounds, session.visibleModuleViews.single().contentBounds)
                when (boundary) {
                    "input" -> assertFalse(content.drag(bounds.left + 2, bounds.top + 2, 0, 1.0, 1.0) { false }, "The old arrangement's capture is invalid even at identical bounds")
                    "tick" -> ClientModuleDispatcher.tick(listOf(content.runtime))
                    else -> content.runtime.renderTooltips()
                }
                assertEquals(ModuleFocus.NONE, requireNotNull(context.snapshot()).focus)
                assertEquals("b", requireNotNull(context.snapshot()).variantId)
                assertEquals(0, tooltips, "An old arrangement cannot run its delayed renderer")
                assertEquals(listOf(ModuleInvalidation.GEOMETRY_CHANGED), invalidations)
                assertTrue(content.release(bounds.left + 2, bounds.top + 2, 0) { false })
                assertTrue(content.keyRelease(65, 30, 0))
                repeat(3) { content.render(target, bounds.left + 2, bounds.top + 2, 0f) }
                assertEquals(listOf("a", "b", "b", "b"), frames)
                assertEquals(1, invalidations.size)
                assertEquals(generation, context.generation)
                assertEquals(1, created); assertEquals(0, closed)
            } finally { content.close(); session.close(); ClientModuleInputRetirement.clear() }
        } } }
}
