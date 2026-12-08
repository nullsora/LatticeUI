package com.nullsora.latticeui.client.host
import com.nullsora.latticeui.client.extensions.ClientModuleDispatcher
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.interaction.ClientModuleHostContent
import com.nullsora.latticeui.client.interaction.ScreenInputRetirement
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.editing.ManagementPage
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW
import java.nio.file.Path
import java.nio.file.Files

class ClientCloseRoutingTest {
    @TempDir lateinit var root: Path

    @TestFactory fun `installed screen retirement followed by physical release without a screen does not eat the next host close`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            fixture(kind).use { fixture ->
                for (key in listOf(GLFW.GLFW_KEY_ESCAPE, GLFW.GLFW_KEY_E, GLFW.GLFW_KEY_I)) {
                    val tracker = ScreenInputRetirement<Any> { true } // Same tracker used by NativeScreenLifecycle.installed.
                    val first = Any()
                    tracker.installed(first)
                    tracker.keyPressed(first, key, 17)
                    tracker.installed(null) // The original native onClose actually replaced the Screen.
                    tracker.rawKey(key, 17, GLFW.GLFW_REPEAT)
                    assertTrue(fixture.content.key(key, 17, 0, 0.0, 0.0, true, {}, false) { false }, "Still-held repeat remains retired")
                    tracker.rawKey(key, 17, GLFW.GLFW_RELEASE) // KeyboardHandler's global event, no ScreenEvent exists here.
                    tracker.installed(Any())
                    assertFalse(fixture.content.key(key, 17, 0, 0.0, 0.0, true, {}, false) { false },
                        "After a real no-Screen release the first close must reach the original native callback")
                }
            }
        } }

    @TestFactory fun `an editor drop key cannot repeat into gameplay when the server closes the screen`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            fixture(kind).use { fixture ->
                val panel = ManagementPanel(fixture.session, {}, {}, inputFont = { null })
                val screen = Any()
                val tracker = ScreenInputRetirement<Any> { true }
                val key = GLFW.GLFW_KEY_Q
                val scan = 16
                var nativeClicks = 0
                fun gameplayKey(action: Int) {
                    if (ClientModuleInputRetirement.blocksGameRepeat(key, scan, action)) return
                    if (action != GLFW.GLFW_RELEASE) nativeClicks++
                    tracker.rawKey(key, scan, action)
                }

                panel.openTitleProperties(fixture.session, fixture.session.visibleModuleViews.single().instanceId, 1000, 700)
                tracker.installed(screen)
                tracker.keyPressed(screen, key, scan)
                assertTrue(panel.routeKey(key, scan, 0, closeKey = false))
                panel.close()
                tracker.installed(null)

                gameplayKey(GLFW.GLFW_REPEAT)
                assertEquals(0, nativeClicks)
                assertTrue(ClientModuleInputRetirement.isRetiredKey(key, scan))
                gameplayKey(GLFW.GLFW_RELEASE)
                assertFalse(ClientModuleInputRetirement.isRetiredKey(key, scan))
                gameplayKey(GLFW.GLFW_PRESS)
                assertEquals(1, nativeClicks)
            }
        } }

    @TestFactory fun `a title drag retired by screen replacement cannot release into the successor`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            fixture(kind).use { old ->
                fixture(LayoutKind.entries.single { it != kind }).use { next ->
                    val panel = ManagementPanel(old.session, {}, {}, inputFont = { null })
                    val before = old.session.visibleModuleViews.single()
                    panel.syncGeometry(1000, 700)
                    val hit = old.session.titleInput(before.instanceId, 1000, 700, 0)
                    val tracker = ScreenInputRetirement<Any> { true }
                    val oldScreen = Any()
                    tracker.installed(oldScreen)
                    tracker.mousePressed(oldScreen, 0)
                    assertTrue(panel.pressTitle(hit.title, hit.x, hit.y, 0))
                    assertTrue(panel.mouseDragged(hit.x + 36, hit.y + 18, 0))
                    assertTrue(panel.showGrid)
                    tracker.installed(Any())
                    panel.close()
                    assertEquals(LayoutMode.USE, old.session.mode)
                    assertEquals(before, old.session.visibleModuleViews.single(), "retiring does not commit a preview")
                    tracker.mouseReleased(0)
                    var downstreamReleases = 0
                    fun release() = next.content.release(hit.x, hit.y, 0) { downstreamReleases++; false }
                    assertTrue(release(), "a physical release must be fenced before successor routing")
                    assertEquals(0, downstreamReleases)
                    assertFalse(release(), "the retirement fence is single-use")
                    assertEquals(1, downstreamReleases)
                }
            }
        } }

    @TestFactory fun `collapsed native management subpages do not consume invisible escape navigation`() =
        LayoutKind.entries.flatMap { kind -> listOf("screen.latticeui.manage.add.open", "screen.latticeui.transfer.open").map { entry ->
            DynamicTest.dynamicTest("$kind $entry") {
                fixture(kind).use { fixture ->
                    val panel = ManagementPanel(fixture.session, {}, {}, inputFont = { null })
                    val buttons = mutableListOf<Button>()
                    panel.toggleOpen() // The production gear action.
                    panel.rebuild(1000, 700) { it.also(buttons::add) }
                    val button = buttons.single { it.message == Component.translatable(entry) }
                    assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
                    assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
                    assertNotEquals(ManagementPage.MAIN, panel.page)
                    panel.toggleOpen()
                    val retained = panel.page
                    assertFalse(panel.isOpen)
                    assertFalse(fixture.content.key(GLFW.GLFW_KEY_ESCAPE, 1, 0, 0.0, 0.0, true, {}, false) {
                        panel.keyPressed(GLFW.GLFW_KEY_ESCAPE, 1, 0)
                    }, "A hidden page is retained state, not a local handler consuming this native close")
                    assertEquals(retained, panel.page)
                    panel.close()
                }
            }
        } }

    @TestFactory fun `unhandled keyboard focus close reaches native on this event without changing text focus semantics`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            fixture(kind, ModuleFocusRequest.KEYBOARD).use { fixture ->
                 val bounds = requireNotNull(fixture.session.visibleModuleViews.single().contentBounds)
                assertTrue(fixture.content.press(bounds.left + 2, bounds.top + 2, 0) { false })
                assertTrue(fixture.content.release(bounds.left + 2, bounds.top + 2, 0) { false })
                assertFalse(fixture.content.key(GLFW.GLFW_KEY_ESCAPE, 1, 0, bounds.left + 2, bounds.top + 2, true, {}, false) { false },
                    "KEYBOARD focus with NotHandled and no local action must not consume a native close")
            }
        } }

    private data class Fixture(val content: ClientModuleHostContent, val session: LayoutSession) : AutoCloseable {
        override fun close() { content.close(); session.close(); ClientModuleInputRetirement.clear() }
    }
    private fun fixture(kind: LayoutKind, focus: ModuleFocusRequest = ModuleFocusRequest.KEEP): Fixture {
        val common = ModuleRegistry.Builder(includeBuiltIns = false).apply {
            register(ModuleDefinition("example:close", "example.close", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", "example.default", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
        }.freeze()
        val clients = ClientModuleRegistry.Builder(common).apply { register("example:close", ClientModuleFactory { object : ClientModule {
            override fun render(frame: ModuleRenderFrame) {}
            override fun input(event: ModuleInput) = if (event is ModuleInput.PointerPressed) ModuleInputReply(focus = focus) else ModuleInputReply()
        } }) }.freeze()
        val store = LayoutStore(Files.createTempDirectory(root, "${kind.fileId}-$focus"), registry = common)
        val session = store.open(LayoutEnvironment.singleplayer(root.resolve("world")), kind).also { it.resize(1000, 700) }
        requireNotNull(session.addModule(common.types.single()))
        assertTrue(store.saveEdit(session))
        val content = ClientModuleHostContent(session, kind, common, clients, store, { _, _ -> error("no inventory") },
            { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
        ClientModuleDispatcher.tick(listOf(content.runtime))
        return Fixture(content, session)
    }
}
